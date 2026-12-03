package org.wonderly.omnivox.net

/**
 * DMR burst coding (ETSI TS 102 361-1), transmit direction. Bits are one
 * per byte, first transmitted first.
 */
object DMRCodec {
    const val SLOT2 = 0x80
    const val COLOUR_CODE = 1
    const val MASK_HEADER = 0x969696       // table B.21
    const val MASK_TERMINATOR = 0x999999

    /** Table 9.2, MS sourced (as hotspots send). */
    val SYNC_MS_VOICE = bitsOf(0x7F7D5DD57DFDL, 48)
    val SYNC_MS_DATA = bitsOf(0xD5D7F77FD757L, 48)

    /** AMBE+2 silence, 72-bit channel form (NXDN TS 1-A 7.2.1.2). */
    val SILENCE72 = FrameEngine.unpack(byteArrayOf(0xB9.toByte(), 0xE8.toByte(), 0x81.toByte(), 0x52, 0x61, 0x73, 0x00, 0x2A, 0x6B), 0, 9)

    /** Parity parts of the generator matrices, one entry per data bit (tables B.11, B.12, B.14, B.15, B.16). */
    val GOLAY208 = intArrayOf(0x3DA, 0xD99, 0x6CD, 0x367, 0xDC6, 0xA97, 0x93E, 0x8EB)
    val QR167 = intArrayOf(0x4F, 0x11E, 0x1B7, 0x1E2, 0x1C9, 0xE5, 0x73)
    val HAMMING139 = intArrayOf(0xF, 0xE, 0x7, 0xA, 0x5, 0xB, 0xC, 0x6, 0x3)
    val HAMMING1511 = intArrayOf(0x9, 0xD, 0xF, 0xE, 0x7, 0xA, 0x5, 0xB, 0xC, 0x6, 0x3)
    val HAMMING1611 = intArrayOf(0x13, 0x1A, 0x1F, 0x1C, 0xE, 0x15, 0xB, 0x16, 0x19, 0xD, 0x7)

    fun bitsOf(v: Long, n: Int) = ByteArray(n) { i -> (v shr (n - 1 - i) and 1).toByte() }

    fun parity(rows: IntArray, bits: Int, data: ByteArray): ByteArray {
        var p = 0
        for (i in data.indices) if (data[i].toInt() != 0) p = p xor rows[i]
        return bitsOf(p.toLong(), bits)
    }

    fun cat(vararg parts: ByteArray): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var o = 0
        for (p in parts) {
            p.copyInto(out, o)
            o += p.size
        }
        return out
    }

    fun slice(b: ByteArray, from: Int, to: Int) = b.copyOfRange(from, to)

    /** TS 102 361-2 Group Voice Channel User LC (FLCO 0, FID 0). */
    fun groupVoiceLC(talkgroup: Long, source: Long) = byteArrayOf(
        0, 0, 0, (talkgroup shr 16).toByte(), (talkgroup shr 8).toByte(), talkgroup.toByte(),
        (source shr 16).toByte(), (source shr 8).toByte(), source.toByte(),
    )

    // B.3.6 Reed-Solomon (12,9) over GF(2^8), alpha^8 = alpha^4 + alpha^3 + alpha^2 + 1.
    private val EXP = IntArray(510)
    private val LOG = IntArray(256)
    private val RS_G = arrayOf(
        intArrayOf(0x1C, 0xBC, 0xFD), intArrayOf(0x89, 0x31, 0x08), intArrayOf(0xAD, 0x41, 0x36),
        intArrayOf(0x7D, 0x71, 0x16), intArrayOf(0xF3, 0xA6, 0x3A), intArrayOf(0x08, 0x83, 0x7B), intArrayOf(0x3F, 0x6F, 0x02),
        intArrayOf(0x6C, 0x0D, 0xA7), intArrayOf(0x0E, 0x38, 0x40),
    )

    init {
        var x = 1
        for (e in 0 until 255) {
            EXP[e] = x
            EXP[e + 255] = x
            LOG[x] = e
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
    }

    fun rs129(m: ByteArray): ByteArray {
        val p = IntArray(3)
        for (i in m.indices) {
            val s = m[i].toInt() and 0xFF
            if (s == 0) continue
            for (j in 0 until 3) p[j] = p[j] xor EXP[LOG[s] + LOG[RS_G[i][j]]]
        }
        return byteArrayOf(p[0].toByte(), p[1].toByte(), p[2].toByte())
    }

    /** B.1.1 BPTC (196,96): 96 information bits -> 196 transmitted bits. */
    fun bptc196(info: ByteArray): ByteArray {
        val data = cat(ByteArray(3), info)                   // R(2) R(1) R(0), I(95)...
        val m = Array(13) { ByteArray(15) }
        for (r in 0 until 9) {
            val row = slice(data, r * 11, (r + 1) * 11)
            m[r] = cat(row, parity(HAMMING1511, 4, row))
        }
        for (c in 0 until 15) {
            val col = ByteArray(9) { r -> m[r][c] }
            val p = parity(HAMMING139, 4, col)
            for (r in 0 until 4) m[9 + r][c] = p[r]
        }
        val flat = ByteArray(196)                            // R(3) at index 0
        for (r in 0 until 13) m[r].copyInto(flat, 1 + r * 15)
        val out = ByteArray(196)
        for (i in 0 until 196) out[i * 181 % 196] = flat[i]
        return out
    }

    /** Voice LC header or terminator: LC + masked RS parity, BPTC, slot type around the data sync. 33 bytes. */
    fun dataBurst(lc: ByteArray, mask: Int, dataType: Int): ByteArray {
        val p = rs129(lc)
        val full = cat(lc, byteArrayOf((p[0].toInt() xor (mask shr 16)).toByte(), (p[1].toInt() xor (mask shr 8)).toByte(), (p[2].toInt() xor mask).toByte()))
        val info = bptc196(FrameEngine.unpack(full, 0, full.size))
        val st = cat(bitsOf(COLOUR_CODE.toLong(), 4), bitsOf(dataType.toLong(), 4))
        val slot = cat(st, parity(GOLAY208, 12, st))
        return FrameEngine.pack(cat(slice(info, 0, 98), slice(slot, 0, 10), SYNC_MS_DATA, slice(slot, 10, 20), slice(info, 98, 196)))
    }

    /** B.2.1: 72-bit LC -> the four 32-bit fragments for bursts B-E. */
    fun embeddedLC(lc: ByteArray): Array<ByteArray> {
        val b = FrameEngine.unpack(lc, 0, lc.size)
        var sum = 0
        for (x in lc) sum += x.toInt() and 0xFF
        val cs = bitsOf((sum % 31).toLong(), 5)
        val rows = Array(7) { ByteArray(0) }
        rows[0] = slice(b, 0, 11)
        rows[1] = slice(b, 11, 22)
        for (r in 0 until 5) rows[2 + r] = cat(slice(b, 22 + r * 10, 32 + r * 10), byteArrayOf(cs[r]))
        val m = Array(8) { ByteArray(16) }
        for (r in 0 until 7) m[r] = cat(rows[r], parity(HAMMING1611, 5, rows[r]))
        for (c in 0 until 16) {
            var x = 0
            for (r in 0 until 7) x = x xor m[r][c].toInt()
            m[7][c] = x.toByte()
        }
        val t = ByteArray(128)
        for (c in 0 until 16) for (r in 0 until 8) t[c * 8 + r] = m[r][c]
        return Array(4) { i -> slice(t, i * 32, (i + 1) * 32) }
    }

    /** EMB (CC, PI = 0, LCSS, QR parity) split around a 32-bit fragment. */
    fun embeddedMiddle(lcss: Int, fragment: ByteArray): ByteArray {
        val d = cat(bitsOf(COLOUR_CODE.toLong(), 4), byteArrayOf(0), bitsOf(lcss.toLong(), 2))
        val e = cat(d, parity(QR167, 9, d))
        return cat(slice(e, 0, 8), fragment, slice(e, 8, 16))
    }
}

/**
 * DMR frame engine: a 33-byte voice burst (264 bits = 108 voice + 48
 * sync/embedded signalling + 108 voice, ETSI TS 102 361-1) carries three
 * 72-bit AMBE+2 channel frames, decoded by the vocals "hr72" mode.
 *
 * TX builds the bursts an MS-sourced (hotspot) stream carries: voice LC
 * header, superframes of six voice bursts (sync, then embedded LC in B-E),
 * terminator with LC. Coding is from ETSI TS 102 361-1 V2.7.1 annex B and
 * checked bit for bit against TGIF traffic by tools/dmr/dmr_tx.py.
 * RadioFrame.info is the DMRD flags byte, slot 2 (bit 7) included.
 */
class DMREngine(private val talkgroup: Long) : FrameEngine {
    override val vocoder = "hr72"
    override var rejected = 0
        private set
    private var txLC = ByteArray(0)
    private var txEmbedded: Array<ByteArray> = emptyArray()
    private val txPending = ArrayList<ByteArray>()
    private var txSeq = 0          // voice burst A-F

    /**
     * info is the DMRD flags byte: bits 5-4 frame type (0 voice, 1 voice
     * sync, 2 data sync). BrandMeister's Open DMR Terminal sends the three
     * 9-byte channel frames without the burst (27 bytes, info 0).
     */
    override fun process(frame: ByteArray, info: Int): List<ByteArray> {
        val frameType = info shr 4 and 3
        if (frameType > 1) return emptyList()
        if (frame.size == 27) return List(3) { i -> FrameEngine.unpack(frame, i * 9, 9) }
        if (frame.size != 33) {
            rejected++
            return emptyList()
        }
        val bits = FrameEngine.unpack(frame, 0, 33)
        return listOf(
            DMRCodec.slice(bits, 0, 72),
            DMRCodec.cat(DMRCodec.slice(bits, 72, 108), DMRCodec.slice(bits, 156, 192)),
            DMRCodec.slice(bits, 192, 264),
        )
    }

    override val canTransmit get() = true

    override fun begin(callsign: String, id: Long): List<FrameEngine.RadioFrame> {
        txLC = DMRCodec.groupVoiceLC(talkgroup, id)
        txEmbedded = DMRCodec.embeddedLC(txLC)
        txPending.clear()
        txSeq = 0
        val header = DMRCodec.dataBurst(txLC, DMRCodec.MASK_HEADER, 1)
        val f = FrameEngine.RadioFrame(header, DMRCodec.SLOT2 or 0x20 or 1)
        return listOf(f, f)
    }

    override fun encode(vocoderFrame: ByteArray): List<FrameEngine.RadioFrame> {
        txPending.add(vocoderFrame)
        if (txPending.size < 3) return emptyList()
        val voice = DMRCodec.cat(txPending[0], txPending[1], txPending[2])
        txPending.clear()
        val middle: ByteArray
        val info: Int
        when {
            txSeq == 0 -> {
                middle = DMRCodec.SYNC_MS_VOICE
                info = DMRCodec.SLOT2 or 0x10
            }
            txSeq <= 4 -> {
                middle = DMRCodec.embeddedMiddle(intArrayOf(1, 3, 3, 2)[txSeq - 1], txEmbedded[txSeq - 1])
                info = DMRCodec.SLOT2 or txSeq
            }
            else -> {
                middle = DMRCodec.embeddedMiddle(0, ByteArray(32))
                info = DMRCodec.SLOT2 or txSeq
            }
        }
        txSeq = (txSeq + 1) % 6
        val burst = FrameEngine.pack(DMRCodec.cat(DMRCodec.slice(voice, 0, 108), middle, DMRCodec.slice(voice, 108, 216)))
        return listOf(FrameEngine.RadioFrame(burst, info))
    }

    override fun end(): List<FrameEngine.RadioFrame> {
        val out = ArrayList<FrameEngine.RadioFrame>()
        while (txPending.isNotEmpty()) out.addAll(encode(DMRCodec.SILENCE72.copyOf()))
        val term = DMRCodec.dataBurst(txLC, DMRCodec.MASK_TERMINATOR, 2)
        out.add(FrameEngine.RadioFrame(term, DMRCodec.SLOT2 or 0x20 or 2))
        return out
    }
}
