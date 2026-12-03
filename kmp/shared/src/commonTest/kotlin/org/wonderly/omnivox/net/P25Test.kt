package org.wonderly.omnivox.net

import kotlin.test.Test
import kotlin.test.assertEquals

class P25Test {
    private fun hex(b: ByteArray) = b.joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun ldu2ParityMatchesTheReflectors() {
        // Encryption sync for "no encryption" (algorithm 0x80): RS(24,16,9) parity seen on air.
        val es = P25Engine.RS.encode(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0x80.toByte(), 0, 0), 8)
        assertEquals("ac b8 a4 9b dc 75", hex(es.copyOfRange(12, 18)))
    }

    @Test
    fun voiceRecordsRoundTrip() {
        val engine = P25Engine(31313, 3219103)
        engine.begin("W5GGW", 0)
        val bits = ByteArray(88) { (it * 7 % 3 and 1).toByte() }
        for (k in 0 until 18) {
            val rec = engine.encode(bits).single()
            assertEquals(0x62 + k, rec.info)
            assertEquals(bits.toList(), engine.process(rec.bytes, rec.info).single().toList())
        }
    }
}
