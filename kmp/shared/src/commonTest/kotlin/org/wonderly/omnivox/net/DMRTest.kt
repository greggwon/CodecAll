package org.wonderly.omnivox.net

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DMRTest {
    private fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun frame72(seed: Int) = ByteArray(72) { ((it * 5 + seed) % 3 and 1).toByte() }

    @Test
    fun voiceBurstsRoundTrip() {
        val engine = DMREngine(313136)
        val header = engine.begin("W5GGW", 3219103)
        assertEquals(2, header.size)
        for (f in header) {
            assertEquals(2, f.info shr 4 and 3)             // data sync: no voice
            assertTrue(engine.process(f.bytes, f.info).isEmpty())
        }
        for (burst in 0 until 7) {
            val sent = List(3) { frame72(burst * 3 + it) }
            assertTrue(engine.encode(sent[0]).isEmpty())
            assertTrue(engine.encode(sent[1]).isEmpty())
            val f = engine.encode(sent[2]).single()
            assertEquals(33, f.bytes.size)
            assertEquals(DMRCodec.SLOT2, f.info and DMRCodec.SLOT2)
            assertEquals(if (burst % 6 == 0) 1 else 0, f.info shr 4 and 3)
            val got = engine.process(f.bytes, f.info)
            assertEquals(sent.map { it.toList() }, got.map { it.toList() })
        }
        // One frame left over: padded with silence, then the terminator.
        engine.encode(frame72(99))
        val end = engine.end()
        assertEquals(2, end.size)
        assertEquals(DMRCodec.SILENCE72.toList(), engine.process(end[0].bytes, end[0].info)[2].toList())
        assertEquals(DMRCodec.SLOT2 or 0x20 or 2, end[1].info)
        assertEquals(0, engine.rejected)
    }

    @Test
    fun rewindTriplesSplitIntoThreeFrames() {
        val engine = DMREngine(91)
        val sent = List(3) { FrameEngine.pack(frame72(it)) }
        val got = engine.process(sent[0] + sent[1] + sent[2], 0)
        assertEquals(sent.map { FrameEngine.unpack(it, 0, 9).toList() }, got.map { it.toList() })
    }

    @Test
    fun dataBurstCarriesTheSyncAndValidBptc() {
        val lc = DMRCodec.groupVoiceLC(313136, 3219103)
        val bits = FrameEngine.unpack(DMRCodec.dataBurst(lc, DMRCodec.MASK_HEADER, 1), 0, 33)
        assertContentEquals(DMRCodec.SYNC_MS_DATA, bits.copyOfRange(108, 156))
        // Undo the interleave and check every row and column of the product code.
        val info = bits.copyOfRange(0, 98) + bits.copyOfRange(166, 264)
        val flat = ByteArray(196) { i -> info[i * 181 % 196] }
        val m = Array(13) { r -> flat.copyOfRange(1 + r * 15, 16 + r * 15) }
        for (r in 0 until 9) assertContentEquals(DMRCodec.parity(DMRCodec.HAMMING1511, 4, m[r].copyOf(11)), m[r].copyOfRange(11, 15))
        for (c in 0 until 15) {
            val col = ByteArray(13) { m[it][c] }
            assertContentEquals(DMRCodec.parity(DMRCodec.HAMMING139, 4, col.copyOf(9)), col.copyOfRange(9, 13))
        }
        // The 96 information bits: LC then RS parity masked for a header.
        val data = ByteArray(99) { m[it / 11][it % 11] }.copyOfRange(3, 99)
        val p = DMRCodec.rs129(lc)
        val expect = lc + byteArrayOf((p[0].toInt() xor 0x96).toByte(), (p[1].toInt() xor 0x96).toByte(), (p[2].toInt() xor 0x96).toByte())
        assertContentEquals(FrameEngine.unpack(expect, 0, 12), data)
        // Slot type: colour code 1, data type 1, Golay(20,8) parity.
        val st = bits.copyOfRange(98, 108) + bits.copyOfRange(156, 166)
        assertContentEquals(DMRCodec.bitsOf(0x11, 8), st.copyOf(8))
        assertContentEquals(DMRCodec.parity(DMRCodec.GOLAY208, 12, st.copyOf(8)), st.copyOfRange(8, 20))
    }

    @Test
    fun embeddedLcReassembles() {
        val lc = DMRCodec.groupVoiceLC(313136, 3219103)
        val t = DMRCodec.embeddedLC(lc).reduce { a, b -> a + b }
        val m = Array(8) { r -> ByteArray(16) { c -> t[c * 8 + r] } }
        for (r in 0 until 7) assertContentEquals(DMRCodec.parity(DMRCodec.HAMMING1611, 5, m[r].copyOf(11)), m[r].copyOfRange(11, 16))
        for (c in 0 until 16) assertEquals(0, (0 until 8).fold(0) { x, r -> x xor m[r][c].toInt() })
        val bits = m[0].copyOf(11) + m[1].copyOf(11) + (2 until 7).map { m[it].copyOf(10) }.reduce { a, b -> a + b }
        assertContentEquals(FrameEngine.unpack(lc, 0, 9), bits)
        val cs = (2 until 7).fold(0) { x, r -> x shl 1 or m[r][10].toInt() }
        assertEquals(lc.sumOf { it.toInt() and 0xFF } % 31, cs)
        val mid = DMRCodec.embeddedMiddle(1, t.copyOf(32))
        assertEquals(48, mid.size)
        val emb = mid.copyOf(8) + mid.copyOfRange(40, 48)
        assertContentEquals(DMRCodec.parity(DMRCodec.QR167, 9, emb.copyOf(7)), emb.copyOfRange(7, 16))
    }

    @Test
    fun loginDigest() {
        // printf '\x01\x02\x03\x04passw0rd' | shasum -a 256
        assertEquals(
            "3bee14ffd8e5cfe58a54e3420b826556c4a585fb37474ed28db2f653f303213d",
            hex(DMRLink.digest(byteArrayOf(1, 2, 3, 4), "passw0rd")),
        )
    }

    @Test
    fun rewindHeader() {
        val link = BMTerminalLink("example.invalid", BMTerminalLink.PORT, 3219103, "passw0rd", 91)
        val p = link.rewind(BMTerminalLink.SUBSCRIPTION, byteArrayOf(7, 0, 0, 0))
        assertEquals("REWIND01", p.copyOf(8).decodeToString())
        assertEquals("0109" + "0000" + "00000000" + "0400" + "07000000", hex(p.copyOfRange(8, 22)))
        assertEquals("01000000", hex(link.rewind(BMTerminalLink.KEEP_ALIVE, ByteArray(0)).copyOfRange(12, 16)))
    }
}
