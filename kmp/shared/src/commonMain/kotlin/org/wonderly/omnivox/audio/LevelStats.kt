package org.wonderly.omnivox.audio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** Bottom and top of the AF scale, dBFS. */
const val LEVEL_FLOOR_DB = -60f
const val LEVEL_TOP_DB = 0f

/** How fast the AF meter falls back after a peak, dB per second. */
const val METER_FALL_DB_PER_S = 40f

/** RMS level of 8 kHz PCM in dBFS, no lower than [SILENT_DBFS]. */
fun rmsDBFS(pcm: ShortArray): Float {
    var sum = 0.0
    for (s in pcm) sum += s.toDouble() * s
    val rms = sqrt(sum / max(pcm.size, 1))
    return max(20 * log10(max(rms, 1e-3) / 32768), SILENT_DBFS.toDouble()).toFloat()
}

/**
 * One transmission's levels: the raw RMS level of each decoded 20 ms frame
 * (not the AF meter's held peaks, which bunch readings near the top and
 * hide the spread). Like MSeven's station levels: the
 * noise floor is the P10 of every reading (the gaps between words); readings
 * at least 10 dB above it are the voice, and the voice's P10..P90 (trimming
 * its quietest and loudest 10%) is the talker's working range, with the mean
 * of the readings inside it.
 */
class LevelStats {
    private val bins = IntArray(BINS) // 1 dB each, LEVEL_FLOOR_DB up
    private var count = 0

    /** The latest summary; updated about twice a second while audio comes in. */
    var summary by mutableStateOf<LevelSummary?>(null)
        private set

    /** Adds one decoded frame (8 kHz). */
    fun add(pcm: ShortArray) = add(rmsDBFS(pcm))

    /** Adds one 20 ms frame's RMS level, dBFS. */
    fun add(db: Float) {
        val heard = db.coerceIn(LEVEL_FLOOR_DB, LEVEL_TOP_DB)
        bins[((heard - LEVEL_FLOOR_DB).toInt()).coerceIn(0, BINS - 1)]++
        if (++count % PUBLISH_EVERY == 0) publish()
    }

    /** Brings the summary up to date (end of the transmission). */
    fun finish() {
        if (count > 0) publish()
    }

    private fun publish() {
        val floor = percentileBin(0.1, 0)
        // The voice: readings well above the floor. Too few (a key-up with no
        // speech) and everything counts.
        var from = minOf(floor + VOICE_ABOVE_FLOOR_DB, BINS - 1)
        if (countFrom(from) < MIN_VOICE) from = 0
        val lo = percentileBin(0.1, from)
        val hi = percentileBin(0.9, from)
        var n = 0L
        var sum = 0.0
        for (b in lo..hi) {
            n += bins[b]
            sum += bins[b] * binDB(b).toDouble()
        }
        // Scale to the busiest step inside the range, so a long pause piled up
        // at the floor doesn't shrink the speech; outside it, cap at full.
        var most = 1
        for (b in lo..hi) most = max(most, bins[b])
        summary = LevelSummary(
            floor = binDB(floor),
            p10 = binDB(lo),
            p90 = binDB(hi),
            mean = if (n > 0) (sum / n).toFloat() else binDB(lo),
            density = FloatArray(BINS) { minOf(1f, bins[it].toFloat() / most) },
            readings = count,
        )
    }

    private fun countFrom(from: Int): Int {
        var n = 0
        for (b in from until BINS) n += bins[b]
        return n
    }

    /** The bin holding the p-th fraction of the readings at bin from and up. */
    private fun percentileBin(p: Double, from: Int): Int {
        val want = p * countFrom(from)
        var seen = 0
        for (b in from until BINS) {
            seen += bins[b]
            if (seen >= want && seen > 0) return b
        }
        return BINS - 1
    }

    private fun binDB(b: Int) = LEVEL_FLOOR_DB + b + 0.5f

    companion object {
        /** 1 dB bins across the scale. */
        const val BINS = (LEVEL_TOP_DB - LEVEL_FLOOR_DB).toInt()
        private const val PUBLISH_EVERY = 25 // frames: half a second at 20 ms
        private const val VOICE_ABOVE_FLOOR_DB = 10
        private const val MIN_VOICE = 10 // readings: 0.2 s
    }
}

/**
 * A transmission's levels in dBFS: its noise floor, the voice's P10 and P90,
 * the mean of the voice readings between them, and how often each 1 dB step was read (0..1 of the busiest
 * step between P10 and P90, bottom of the scale first).
 */
class LevelSummary(val floor: Float, val p10: Float, val p90: Float, val mean: Float, val density: FloatArray, val readings: Int)
