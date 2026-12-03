package org.wonderly.omnivox.audio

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
 * 0.2 s, up to 1 s.
 */
class Player {
    private var queue = Channel<ShortArray>(Channel.UNLIMITED)
    private var job: Job? = null
    private var prebuffer = 0.3
    private val hpf = Biquad.highPass(180.0, 1 / sqrt(2.0), 8000.0)
    private val cut = Biquad.peaking(250.0, -4.0, 1.4, 8000.0)
    private val lpf = arrayOf(Biquad.lowPass(3000.0, 0.5412, 8000.0), Biquad.lowPass(3000.0, 1.3066, 8000.0))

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
                    endAt = (if (endAt < now) now else endAt) + seconds(pcm.size)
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
        val gain = if (Settings.muted) 0.0 else 10.0.pow(Settings.outGainDB / 20)
        return ShortArray(pcm.size) { i ->
            var x = pcm[i].toFloat()
            if (highPass) x = hpf.process(x)
            if (lowMidCut) x = cut.process(x)
            if (lowPass) x = lpf[1].process(lpf[0].process(x))
            (x * gain).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private companion object {
        const val MAX_PREBUFFER = 1.0
    }
}
