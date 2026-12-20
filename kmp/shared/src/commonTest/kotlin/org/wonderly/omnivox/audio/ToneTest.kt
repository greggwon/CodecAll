package org.wonderly.omnivox.audio

import kotlin.test.Test
import kotlin.test.assertEquals

class ToneTest {
    private fun check(p: Double, lows: Double, highs: Double) {
        val t = Tone(p)
        assertEquals(lows, t.lowsDB, 1e-9, "lows at $p")
        assertEquals(highs, t.highsDB, 1e-9, "highs at $p")
    }

    /** One end comes down first (40% of the travel), then the other goes up. */
    @Test
    fun dimsBeforeBoosting() {
        check(0.0, 0.0, 0.0)
        check(0.2, -3.0, 0.0)
        check(0.4, -6.0, 0.0)
        check(0.7, -6.0, 1.5)
        check(1.0, -6.0, 3.0)
        check(-0.2, 0.0, -3.0)
        check(-0.4, 0.0, -6.0)
        check(-1.0, 3.0, -6.0)
    }
}
