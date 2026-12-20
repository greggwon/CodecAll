package org.wonderly.omnivox.audio

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

class MicAgcTest {
    /** 20 ms of a 300 Hz tone at about db dBFS RMS. */
    private fun frame(db: Double, n: Int, t0: Int): ShortArray {
        val a = 32768 * 10.0.pow(db / 20) * 1.4142
        return ShortArray(160) { i -> (a * sin(2 * PI * 300 * (t0 + i) / 8000)).toInt().toShort() }
    }

    /** Speech about the median, -10 to +8 dB per syllable, with pauses at -70. */
    @Test
    fun hotMicLandsInRangeAndNeverOverCeiling() {
        val agc = MicAgc(0.0)
        val rnd = Random(7)
        val levels = ArrayList<Float>()
        var t = 0
        for (k in 0 until 1500) { // 30 s
            val pause = (k / 15) % 6 == 5
            val f = frame(if (pause) -70.0 else -22.0 + rnd.nextDouble(-10.0, 8.0), 160, t)
            t += 160
            agc.process(f)
            if (k >= 250 && !pause) levels.add(rmsDBFS(f))
        }
        val sorted = levels.sorted()
        val median = sorted[sorted.size / 2]
        assertTrue(median in -38.5f..-34.5f, "median $median")
        assertTrue(sorted.last() <= -29.9f, "loudest ${sorted.last()}")
    }
}
