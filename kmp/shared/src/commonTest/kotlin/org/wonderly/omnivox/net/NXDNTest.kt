package org.wonderly.omnivox.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NXDNTest {
    private fun voice(seed: Int) = ByteArray(49) { ((it * 5 + seed) % 3 and 1).toByte() }

    @Test
    fun voiceFramesRoundTrip() {
        val engine = NXDNEngine(1234, 31313)
        val header = engine.begin("W5GGW", 0).single()
        assertEquals(33, header.bytes.size)
        assertEquals(0x05, header.info)
        assertTrue(engine.process(header.bytes, header.info).isEmpty())
        val sent = ArrayList<ByteArray>()
        val got = ArrayList<ByteArray>()
        for (k in 0 until 10) {
            val v = voice(k)
            sent.add(v)
            for (f in engine.encode(v)) {
                assertEquals(33, f.bytes.size)
                got.addAll(engine.process(f.bytes, f.info))
            }
        }
        val tail = engine.end()
        assertEquals(0x09 or Link.END_OF_TRANSMISSION, tail.last().info)
        for (f in tail) got.addAll(engine.process(f.bytes, f.info and 0xFF))
        // 10 frames plus two of silence complete the last network frame.
        assertEquals(12, got.size)
        for (k in sent.indices) assertEquals(sent[k].toList(), got[k].toList())
        assertEquals(0, engine.rejected)
    }

    @Test
    fun lichParity() {
        val l = NXDNEngine.Codec.lich(2, 2, 3)
        assertEquals((l[0] + l[1] + l[2] + l[3]) % 2, l[7].toInt())
    }

    @Test
    fun canTransmitNeedsIDs() {
        assertEquals(false, NXDNEngine(0, 31313).canTransmit)
        assertTrue(NXDNEngine(0, 31313).txNeeds!!.contains("NXDN ID"))
        assertTrue(NXDNEngine(1234, 31313).canTransmit)
    }
}
