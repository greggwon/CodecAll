package org.wonderly.omnivox.audio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.Volatile
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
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
 * high-pass (4th order), the 350 Hz cut, then the optional compressor.
 * Frames go to onFrame on the capture thread, which alone touches the
 * device: stop() ends the loop and the loop closes it.
 */
class MicInput(private val frameSamples: Int, private val onFrame: (ShortArray) -> Unit) {
    /** Speech level, dBFS, smoothed; Compose state for the meter. */
    var levelDBFS by mutableStateOf(-90.0)
        private set

    @Volatile private var running = false
    private var job: Job? = null
    private val highPass = Settings.txHighPass
    private val lowMidCut = Settings.txLowMidCut
    private val compress = Settings.txCompressor
    private val hpf = arrayOf(Biquad.highPass(200.0, 0.5412, 8000.0), Biquad.highPass(200.0, 1.3066, 8000.0))
    private val cut = Biquad.peaking(350.0, -5.0, 1.0, 8000.0)
    private val comp = Compressor()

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
                        x.roundToInt().coerceIn(-32768, 32767).toShort()
                    }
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
    }

    private fun meter(frame: ShortArray) {
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s
        val level = 20 * log10(max(sqrt(sum / frame.size), 1e-3) / 32768)
        levelDBFS = if (level > levelDBFS) level else levelDBFS + 0.15 * (level - levelDBFS)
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
