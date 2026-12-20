package org.wonderly.omnivox.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Automatic gain for the microphone, in software (phones offer no input
 * level control an app can set), staged like CodecAll's MicAGC:
 *
 * - Level: the RMS of each frame before the gain. Frames openDB over the
 *   room's noise floor (the quietest of the last 2 s) are speech; pauses
 *   and room noise are never counted, so silence never turns the gain up.
 * - Sound check: after checkFrames speech frames (1 s) the gain is set so
 *   the typical (median) frame sits at targetDBFS (-36.5, the middle of
 *   -38 to -35) and the loud (95th percentile) frames no higher than
 *   peakDBFS (-26); the limiter takes care of the rest.
 * - After that, once per checkFrames speech frames it judges the last
 *   window (5 s) the same way and moves at most stepDB, nothing within
 *   deadbandDB; an error of recheckDB or more in the last 2 s (the speaker
 *   moved) is mostly put right in one move.
 * - Raising never lifts the room's noise over noisyDBFS while speech
 *   would still reach softDBFS: the fix for that is a closer microphone.
 * - A sample at clipDBFS after the gain drops it clipStepDB at once, at
 *   most once per 3 s.
 * - The gain ramps across a frame, so changes do not click, and the next
 *   transmission starts with the last one's gain.
 * - Limiter, last: no frame leaves louder than ceilingDBFS (-30). A
 *   louder frame is turned down to it at once; the limiter lets go by
 *   releaseDB a frame (6 dB in 100 ms).
 */
class MicAgc(startDB: Double) {
    var targetDBFS = -36.5
    var peakDBFS = -26.0
    var ceilingDBFS = -30.0
    var releaseDB = 1.2
    var minDB = -30.0
    var maxDB = 20.0
    var checkFrames = 50
    var window = 250
    var recheckFrames = 100
    var deadbandDB = 3.0
    var stepDB = 3.0
    var recheckDB = 8.0
    var recheckGain = 0.7
    var openDB = 9.0
    var softDBFS = -45.0
    var noisyDBFS = -55.0
    var silenceDBFS = -85.0
    var clipDBFS = -1.0
    var clipStepDB = 6.0
    var overDriveFrames = 150

    /** The gain now, dB. */
    var gainDB = startDB.coerceIn(minDB, maxDB)
        private set
    private var applied = 10.0.pow(gainDB / 20)
    private val heard = ArrayDeque<Double>()
    private val recent = ArrayDeque<Double>()
    private var noiseDBFS = -60.0
    private var checked = false
    private var sinceCheck = 0
    private var sinceOverDrive = Int.MAX_VALUE / 2
    /** The limiter's gain now, dB (0 or less). */
    private var limitDB = 0.0

    /** Applies the gain to frame in place, after measuring it. */
    fun process(frame: ShortArray) {
        if (frame.isEmpty()) return
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s
        val level = 20 * log10(max(sqrt(sum / frame.size), 1e-3) / 32768)
        if (level > silenceDBFS) {
            recent.addLast(level)
            if (recent.size > 100) recent.removeFirst()
            noiseDBFS = recent.min()
        }
        val voiced = level > silenceDBFS && level > noiseDBFS + openDB
        sinceOverDrive++
        if (voiced) {
            heard.addLast(level)
            if (heard.size > window) heard.removeFirst()
            sinceCheck++
            if (sinceCheck >= checkFrames) {
                sinceCheck = 0
                judge()
            }
        }
        apply(frame)
        limit(frame)
    }

    /** Holds the frame's RMS at or under ceilingDBFS, ramping from the last frame's limit. */
    private fun limit(frame: ShortArray) {
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s
        val level = 20 * log10(max(sqrt(sum / frame.size), 1e-3) / 32768)
        val from = limitDB
        val to = min(0.0, min(from + releaseDB, ceilingDBFS - level))
        if (from == 0.0 && to == 0.0) return
        val g0 = 10.0.pow(from / 20)
        val g1 = 10.0.pow(to / 20)
        // Ramp, then make sure the ramp's start did not leave it over.
        sum = 0.0
        val out = DoubleArray(frame.size) { i -> frame[i] * (g0 + (g1 - g0) * (i + 1) / frame.size) }
        for (x in out) sum += x * x
        val over = 20 * log10(max(sqrt(sum / frame.size), 1e-3) / 32768) - ceilingDBFS
        val fix = if (over > 0) 10.0.pow(-over / 20) else 1.0
        for (i in frame.indices) frame[i] = (out[i] * fix).roundToInt().coerceIn(-32768, 32767).toShort()
        limitDB = to
    }

    private fun judge() {
        val error = wanted(heard) - gainDB
        if (!checked) {
            checked = true
            if (abs(error) >= 2) gainDB += error
        } else if (abs(error) >= deadbandDB) {
            val last = wanted(heard.takeLast(recheckFrames)) - gainDB
            gainDB += if (abs(last) >= recheckDB && last * error > 0) {
                while (heard.size > recheckFrames) heard.removeFirst()
                recheckGain * last
            } else error.coerceIn(-stepDB, stepDB)
        }
        gainDB = gainDB.coerceIn(minDB, maxDB)
    }

    /** The gain that puts these speech levels (before the gain) where they belong. */
    private fun wanted(levels: List<Double>): Double {
        val sorted = levels.sorted()
        val typical = sorted[sorted.size / 2]
        val loud = sorted[sorted.size * 95 / 100]
        val forSpeech = min(targetDBFS - typical, peakDBFS - loud)
        // Room noise no louder than noisyDBFS, unless that leaves speech soft.
        return min(forSpeech, max(noisyDBFS - noiseDBFS, softDBFS - typical))
    }

    private fun apply(frame: ShortArray) {
        val target = 10.0.pow(gainDB / 20)
        val from = applied
        val clip = 32768 * 10.0.pow(clipDBFS / 20)
        var clipped = false
        for (i in frame.indices) {
            val g = from + (target - from) * (i + 1) / frame.size
            val x = frame[i] * g
            if (abs(x) >= clip) clipped = true
            frame[i] = x.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        applied = target
        if (clipped && sinceOverDrive >= overDriveFrames && gainDB > minDB) {
            sinceOverDrive = 0
            gainDB = max(gainDB - clipStepDB, minDB)
        }
    }
}
