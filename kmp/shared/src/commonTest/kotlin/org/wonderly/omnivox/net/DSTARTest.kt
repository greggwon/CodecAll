package org.wonderly.omnivox.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DSTARTest {
    @Test
    fun golayCodewordsHaveNoSyndrome() {
        for (d in listOf(0, 1, 0x555, 0xABC, 0xFFF)) {
            val shifted = d shl 11
            val word = shifted or DSTAREngine.golaySyndrome(shifted)
            assertEquals(0, DSTAREngine.golaySyndrome(word))
            assertTrue(DSTAREngine.golaySyndrome(word xor (1 shl 5)) != 0)
        }
    }

    @Test
    fun voiceFramesRoundTripWithSlowData() {
        val engine = DSTAREngine()
        engine.begin("W5GGW", 0)
        val bits = ByteArray(72) { (it * 5 % 7 and 1).toByte() }
        for (k in 0 until 25) {
            val f = engine.encode(bits).single()
            assertEquals(12, f.bytes.size)
            assertEquals(k % 21, f.info)
            val slow = f.bytes.copyOfRange(9, 12).map { it.toInt() and 0xFF }
            assertEquals(if (k % 21 == 0) listOf(0x55, 0x2D, 0x16) else listOf(0x16, 0x29, 0xF5), slow)
            assertEquals(bits.toList(), engine.process(f.bytes.copyOf(9), f.info).single().toList())
        }
        val end = engine.end().single()
        assertEquals(DSTAREngine.LAST_FRAME, end.info and DSTAREngine.LAST_FRAME)
        assertEquals(listOf(0x55, 0xC8, 0x7A), end.bytes.copyOf(3).map { it.toInt() and 0xFF })
        assertEquals(1, DSTAREngine().apply { process(ByteArray(8), 0) }.rejected)
    }

    @Test
    fun headerCrcIsX25() {
        assertEquals(0x906E, DStarLink.crc("123456789".encodeToByteArray()))
        val h = DStarLink("127.0.0.1", 30001, "w5ggw", "XRF458", 'A').radioHeader()
        assertEquals(41, h.size)
        val crc = DStarLink.crc(h.copyOf(39))
        assertEquals(crc, (h[39].toInt() and 0xFF) or (h[40].toInt() and 0xFF shl 8))
        // RPT2 reflector + module, RPT1 our callsign + local module B, UR CQCQCQ, MY.
        assertEquals("XRF458 A", h.decodeToString(3, 11))
        assertEquals("W5GGW  B", h.decodeToString(11, 19))
        assertEquals("CQCQCQ  ", h.decodeToString(19, 27))
        assertEquals("W5GGW   ", h.decodeToString(27, 35))
        // DPlus: RPT1 reflector + module, RPT2 reflector + G.
        val d = DStarLink("127.0.0.1", 20001, "W5GGW", "REF001", 'C').radioHeader()
        assertEquals("REF001 G", d.decodeToString(3, 11))
        assertEquals("REF001 C", d.decodeToString(11, 19))
    }
}
