package org.wonderly.omnivox

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.wonderly.omnivox.audio.LevelStats
import org.wonderly.omnivox.audio.rmsDBFS

class LevelStatsTest {
    /** A 20 ms frame of 1 kHz sine whose RMS is db dBFS. */
    private fun tone(db: Double): ShortArray {
        val amp = 32768 * 10.0.pow(db / 20) * sqrt(2.0)
        return ShortArray(160) { (amp * sin(2 * PI * 1000 * it / 8000)).roundToInt().toShort() }
    }

    @Test
    fun rmsOfAToneIsItsLevel() {
        assertEquals(-20f, rmsDBFS(tone(-20.0)), 0.2f)
        assertEquals(-45f, rmsDBFS(tone(-45.0)), 0.2f)
    }

    @Test
    fun trimsPausesAndPeaks() {
        val s = LevelStats()
        assertNull(s.summary)
        // 2 s of speech at -30, a 1 s pause, and a few loud frames.
        repeat(100) { s.add(tone(-30.0)) }
        repeat(50) { s.add(ShortArray(160)) }
        repeat(100) { s.add(tone(-30.0)) }
        repeat(5) { s.add(tone(-6.0)) }
        s.finish()
        val sum = s.summary!!
        // The pause is the noise floor; the voice range is the speech alone,
        // with the few loud frames trimmed off the top.
        assertTrue(sum.floor < -45f, "floor ${sum.floor}")
        assertEquals(-30f, sum.p10, 1f)
        assertEquals(-30f, sum.p90, 1f)
        assertEquals(-30f, sum.mean, 1f)
        assertEquals(1f, sum.density[(rmsDBFS(tone(-30.0)) + 60f).toInt()], 0.01f)
    }
}
