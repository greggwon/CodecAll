package org.wonderly.omnivox.audio

import kotlin.concurrent.Volatile
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.wonderly.omnivox.AudioSource
import org.wonderly.omnivox.Settings

/**
 * Microphone capture as 8 kHz PCM in vocoder-sized frames: 200 Hz
 * high-pass (4th order), the 350 Hz cut, the tone tilt ([Tone]), the AGC (speech to -38 to -35 dBFS, never over -30),
 * then the optional compressor.
 * Frames go to onFrame on the capture thread, which alone touches the
 * device: stop() ends the loop and the loop closes it.
 */
class MicInput(private val frameSamples: Int, private val onFrame: (ShortArray) -> Unit) {
    // The newest frame's RMS level and when it was taken, for the AF meter.
    // Written by the capture thread, read by the UI.
    @Volatile private var frameDB = SILENT_DBFS
    @Volatile private var frameAt = 0L
    private val origin = TimeSource.Monotonic.markNow()

    @Volatile private var running = false
    private var job: Job? = null
    private val highPass = Settings.txHighPass
    private val lowMidCut = Settings.txLowMidCut
    private val compress = Settings.txCompressor
    private val hpf = arrayOf(Biquad.highPass(200.0, 0.5412, 8000.0), Biquad.highPass(200.0, 1.3066, 8000.0))
    private val cut = Biquad.peaking(350.0, -5.0, 1.0, 8000.0)
    private val tone = Tone(Settings.txTone)
    private val toneLows = Biquad.lowShelf(Tone.LOWS_HZ, tone.lowsDB, 8000.0)
    private val toneHighs = Biquad.peaking(Tone.HIGHS_HZ, tone.highsDB, Tone.HIGHS_Q, 8000.0)
    private val toneOn = !tone.flat
    private val comp = Compressor()
    private val agc = if (Settings.txAgc) MicAgc(Settings.txAgcGainDB) else null

    /** onError (main thread) gets the reason the microphone did not start. */
    fun start(onError: (String) -> Unit) {
        running = true
        job = CoroutineScope(Dispatchers.IO).launch {
            val source = AudioSource()
            source.open(frameSamples)?.let {
                withContext(Dispatchers.Main) { onError(it) }
                return@launch
            }
            try {
                val raw = ShortArray(frameSamples)
                while (running && source.read(raw)) {
                    val frame = ShortArray(frameSamples) { i ->
                        var x = raw[i].toFloat()
                        if (highPass) x = hpf[1].process(hpf[0].process(x))
                        if (lowMidCut) x = cut.process(x)
                        if (toneOn) x = toneHighs.process(toneLows.process(x))
                        x.roundToInt().coerceIn(-32768, 32767).toShort()
                    }
                    agc?.process(frame)
                    if (compress) comp.process(frame)
                    meter(frame)
                    onFrame(frame)
                }
            } finally {
                source.close()
            }
        }
    }

    /** Stops capture; returns once the last frame has gone to onFrame. */
    suspend fun stop() {
        running = false
        job?.join()
        job = null
        agc?.let { Settings.txAgcGainDB = it.gainDB }
    }

    private fun meter(frame: ShortArray) {
        frameDB = rmsDBFS(frame)
        frameAt = origin.elapsedNow().inWholeMicroseconds
    }

    /**
     * RMS level in dBFS of the newest frame going to the encoder (after the
     * filters and compressor), measured like [Player.heardLevelDBFS] so the
     * same meter shows both; [SILENT_DBFS] once frames stop coming.
     */
    fun levelDBFS(): Float {
        val age = origin.elapsedNow().inWholeMicroseconds - frameAt
        return if (frameAt != 0L && age < 100_000L) frameDB else SILENT_DBFS
    }
}

/**
 * Compressor after the microphone: 3:1 over a 6 dB soft knee, mean-square
 * detector with 10 ms attack and 150 ms release, threshold -17 dBFS.
 * Nothing is ever raised.
 */
class Compressor(private val thresholdDBFS: Double = -17.0, private val ratio: Double = 3.0, private val kneeDB: Double = 6.0) {
    private val attack = 1 - exp(-1 / (0.010 * 8000))
    private val release = 1 - exp(-1 / (0.150 * 8000))
    private var env = 0.0

    fun process(frame: ShortArray) {
        for (i in frame.indices) {
            val g = gain(frame[i] / 32768.0)
            if (g < 1) frame[i] = (frame[i] * g).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    /** The gain (at most 1) for the next sample, x on a full scale of 1. */
    fun gain(x: Double): Double {
        val p = x * x
        env += (if (p > env) attack else release) * (p - env)
        val over = 10 * log10(env + 1e-12) - thresholdDBFS
        val gr = when {
            over >= kneeDB / 2 -> (1 - 1 / ratio) * over
            over > -kneeDB / 2 -> (1 - 1 / ratio) * (over + kneeDB / 2).pow(2) / (2 * kneeDB)
            else -> 0.0
        }
        return if (gr > 0) 10.0.pow(-gr / 20) else 1.0
    }
}

/**
 * The transmit tone slider, -1 ... +1, centre flat. It takes away from one
 * end of the spectrum before adding to the other: the first 40% of the
 * travel from centre dims (up to DIM_DB) the end it moves away from (the
 * lows moving right, the highs moving left); the rest of the travel then
 * lifts the end it moves toward, up to BOOST_DB. Lows: a shelf below
 * LOWS_HZ. Highs: a broad bell at HIGHS_HZ, not a treble shelf, so hiss
 * over 3.2 kHz is not lifted. Moving right suits a muffled microphone:
 * the UNIWA F400 held 6-8 in away came out 6-9 dB short at 1.2-3.2 kHz
 * against six KCW stations (decoded YSF, 2026-12-20).
 */
class Tone(position: Double) {
    val lowsDB: Double
    val highsDB: Double

    init {
        val p = position.coerceIn(-1.0, 1.0)
        val a = kotlin.math.abs(p)
        val dim = -DIM_DB * minOf(a, INNER) / INNER
        val boost = BOOST_DB * maxOf(a - INNER, 0.0) / (1 - INNER)
        lowsDB = if (p > 0) dim else if (p < 0) boost else 0.0
        highsDB = if (p > 0) boost else if (p < 0) dim else 0.0
    }

    val flat get() = lowsDB == 0.0 && highsDB == 0.0

    companion object {
        const val INNER = 0.4
        const val DIM_DB = 6.0
        const val BOOST_DB = 3.0
        const val LOWS_HZ = 500.0
        const val HIGHS_HZ = 2300.0
        const val HIGHS_Q = 0.9
    }
}
