package org.wonderly.omnivox.audio

import kotlin.concurrent.Volatile
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.wonderly.omnivox.AudioSink
import org.wonderly.omnivox.Settings

/**
 * Plays received voice as it arrives: the output filters and gain from
 * Settings, and a lead of silence whenever playback restarts after running
 * dry, since network voice arrives with jitter. Running dry
 * mid-transmission (new audio within half a second) grows the lead by
 * 0.2 s, up to 1 s. After the boost, an optional compressor (3:1 over
 * -24 dBFS, then 8 dB of make-up) brings soft syllables and quiet talkers
 * up against loud ones, and a peak limiter holds the output under -1 dBFS,
 * so speech plays at a normal listening level (about -18 dBFS) without
 * clipping the loudest syllables.
 */
class Player {
    private var queue = Channel<ShortArray>(Channel.UNLIMITED)
    private var job: Job? = null
    private var prebuffer = 0.3
    private val hpf = Biquad.highPass(180.0, 1 / sqrt(2.0), 8000.0)
    private val cut = Biquad.peaking(250.0, -4.0, 1.4, 8000.0)
    private val lpf = arrayOf(Biquad.lowPass(3000.0, 0.5412, 8000.0), Biquad.lowPass(3000.0, 1.3066, 8000.0))
    private var peak = 0f
    private val comp = Compressor(thresholdDBFS = -24.0, ratio = 3.0, kneeDB = 6.0)

    // Level of each received frame and when it will be heard (microseconds
    // since origin), so the AF meter moves with the sound, not ahead of it by
    // the jitter lead. Written by the playback loop, read by the UI; a torn
    // read only misplaces one meter sample.
    private val origin = TimeSource.Monotonic.markNow()
    private val levelStart = LongArray(LEVELS)
    private val levelEnd = LongArray(LEVELS)
    private val levelDB = FloatArray(LEVELS)
    @Volatile private var levels = 0

    /**
     * RMS level in dBFS of the received audio being heard right now, as
     * decoded (before the output filters, gain and mute); [SILENT_DBFS] when
     * nothing is playing.
     */
    fun heardLevelDBFS(): Float {
        val now = origin.elapsedNow().inWholeMicroseconds
        val n = levels
        for (k in 1..minOf(n, LEVELS)) {
            val i = (n - k) % LEVELS
            if (levelStart[i] <= now) return if (now < levelEnd[i]) levelDB[i] else SILENT_DBFS
        }
        return SILENT_DBFS
    }

    private fun noteLevel(pcm: ShortArray, startsAt: TimeSource.Monotonic.ValueTimeMark) {
        val i = levels % LEVELS
        levelStart[i] = (startsAt - origin).inWholeMicroseconds
        levelEnd[i] = levelStart[i] + pcm.size * 125L
        levelDB[i] = rmsDBFS(pcm)
        levels++
    }

    /** Starts the output; onError gets the reason if there is none. */
    fun start(onError: (String) -> Unit) {
        if (job != null) return
        val q = Channel<ShortArray>(Channel.UNLIMITED)
        queue = q
        job = CoroutineScope(Dispatchers.IO).launch {
            val sink = AudioSink()
            sink.open()?.let {
                onError(it)
                return@launch
            }
            val clock = TimeSource.Monotonic
            var endAt = clock.markNow()
            var dry = true
            var dryAt: TimeSource.Monotonic.ValueTimeMark? = null
            try {
                while (isActive) {
                    val pcm = withTimeoutOrNull(50) { q.receive() }
                    if (pcm == null) {
                        if (!dry && endAt.hasPassedNow()) {
                            dry = true
                            dryAt = clock.markNow()
                        }
                        continue
                    }
                    if (dry) {
                        val since = dryAt?.elapsedNow()?.inWholeMilliseconds
                        if (since != null && since < 500 && prebuffer < MAX_PREBUFFER) {
                            prebuffer = minOf(MAX_PREBUFFER, prebuffer + 0.2)
                        }
                        val silence = ShortArray((prebuffer * 8000).toInt())
                        endAt = clock.markNow() + seconds(silence.size)
                        sink.write(silence)
                        dry = false
                    }
                    val now = clock.markNow()
                    val startsAt = if (endAt < now) now else endAt
                    noteLevel(pcm, startsAt)
                    endAt = startsAt + seconds(pcm.size)
                    sink.write(shape(pcm))
                }
            } finally {
                sink.close()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        queue.close()
    }

    fun play(pcm: ShortArray) {
        queue.trySend(pcm)
    }

    private fun seconds(samples: Int) = (samples * 125).microseconds

    private fun shape(pcm: ShortArray): ShortArray {
        val highPass = Settings.outHighPass
        val lowMidCut = Settings.outLowMidCut
        val lowPass = Settings.outLowPass
        val compress = Settings.outCompressor
        val gain = if (Settings.muted) 0.0 else 10.0.pow(Settings.outGainDB / 20)
        return ShortArray(pcm.size) { i ->
            var x = pcm[i].toFloat()
            if (highPass) x = hpf.process(x)
            if (lowMidCut) x = cut.process(x)
            if (lowPass) x = lpf[1].process(lpf[0].process(x))
            x *= gain.toFloat()
            if (compress) x *= (comp.gain(x / 32768.0) * MAKEUP).toFloat()
            // Peak limiter: instant attack, 100 ms release.
            val a = kotlin.math.abs(x)
            peak = if (a > peak) a else peak * LIMIT_RELEASE + a * (1 - LIMIT_RELEASE)
            if (peak > LIMIT_CEILING) x *= LIMIT_CEILING / peak
            x.roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private companion object {
        const val MAX_PREBUFFER = 1.0
        const val MAKEUP = 2.512 // +8 dB after the compressor
        const val LIMIT_CEILING = 29200f // -1 dBFS
        const val LIMIT_RELEASE = 0.99875f // exp(-1 / (0.1 s * 8000))
        const val LEVELS = 128 // frames of level history: more than the longest lead
    }
}

/** What [Player.heardLevelDBFS] reports when nothing is playing. */
const val SILENT_DBFS = -100f
