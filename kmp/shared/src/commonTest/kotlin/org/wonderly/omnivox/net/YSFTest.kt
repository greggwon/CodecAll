package org.wonderly.omnivox.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class YSFTest {
    private fun voice(seed: Int) = ByteArray(49) { ((it * 7 + seed) % 3 and 1).toByte() }

    @Test
    fun fichRoundTrips() {
        val info = YSFCodec.FICH.make(1, 3, 5)
        val f = assertNotNull(YSFCodec.decodeFICH(YSFCodec.encodeFICH(info)))
        assertEquals(info, f.raw)
        assertEquals(1, f.frameType)
        assertEquals(2, f.dataType)
    }

    @Test
    fun fichSurvivesBitErrors() {
        val info = YSFCodec.FICH.make(0, 0, 5)
        val raw = YSFCodec.encodeFICH(info)
        for (i in listOf(3, 50, 120, 180)) raw[i] = (raw[i].toInt() xor 1).toByte()
        assertEquals(info, assertNotNull(YSFCodec.decodeFICH(raw)).raw)
    }

    @Test
    fun dchRoundTrips() {
        for (n in listOf(80, 160)) {
            val unit = ByteArray(n) { (it % 5 and 1).toByte() }
            assertEquals(unit.toList(), assertNotNull(YSFCodec.decodeDCH(YSFCodec.encodeDCH(unit), n)).toList())
        }
    }

    @Test
    fun voiceFramesRoundTrip() {
        val engine = YSFEngine()
        val header = engine.begin("W5GGW", 0).single()
        assertEquals(120, header.bytes.size)
        assertTrue(engine.process(header.bytes, 0).isEmpty())
        val sent = ArrayList<ByteArray>()
        val got = ArrayList<ByteArray>()
        for (k in 0 until 23) {
            val v = voice(k)
            sent.add(v)
            for (f in engine.encode(v)) got.addAll(engine.process(f.bytes, f.info))
        }
        val tail = engine.end()
        assertEquals(Link.END_OF_TRANSMISSION, tail.last().info and Link.END_OF_TRANSMISSION)
        for (f in tail) got.addAll(engine.process(f.bytes, f.info))
        // 23 frames plus two of silence pad the last radio frame.
        assertEquals(25, got.size)
        for (k in sent.indices) assertEquals(sent[k].toList(), got[k].toList())
        assertEquals(YSFCodec.SILENCE49.toList(), got.last().toList())
        assertEquals(0, engine.rejected)
    }
}
