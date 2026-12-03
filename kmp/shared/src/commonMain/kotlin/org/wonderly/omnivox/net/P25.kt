package org.wonderly.omnivox.net

/**
 * P25 reflector (MMDVM P25Reflector, UDP 41000):
 *   client -> reflector  0xF0 + callsign(10)  poll, every 5 s
 *                        0xF1 + callsign(10)  unlink
 *   reflector -> client  the poll echoed; voice records, one IMBE frame
 *   each: LDU1 0x62-0x6A, LDU2 0x6B-0x73; terminator 0x80. 0x65 carries
 *   the talkgroup and 0x66 the source ID (3 bytes from offset 1).
 *   TX sends the same records, one per datagram (P25Engine builds them).
 */
class P25Link(host: String, port: Int, callsign: String) : Link(host, port) {
    private val call = ByteArray(10) { ' '.code.toByte() }.also {
        val c = callsign.uppercase().encodeToByteArray()
        c.copyInto(it, 0, 0, minOf(10, c.size))
    }
    private var linked = false
    private var source = -1
    private var talkgroup = 0

    private fun poll(op: Int) = byteArrayOf(op.toByte()) + call

    override fun didStart() = send(poll(0xF0))

    override fun tick() = send(poll(0xF0))

    override fun willStop() = send(poll(0xF1))

    override fun send(frame: ByteArray, info: Int) = send(frame)

    override fun received(b: ByteArray) {
        val type = b[0].toInt() and 0xFF
        when {
            type == 0xF0 -> if (!linked) {
                linked = true
                listener.linked("Linked to reflector")
            }
            type == 0x80 -> if (source >= 0) {
                source = -1
                listener.talker(null, 0)
            }
            type in 0x62..0x73 -> {
                if (type == 0x65 && b.size >= 4) {
                    talkgroup = id24(b)
                } else if (type == 0x66 && b.size >= 4) {
                    val src = id24(b)
                    if (src != source) {
                        source = src
                        // P25 radio IDs are DMR IDs.
                        listener.talker("P25 ID $src → TG $talkgroup", src)
                    }
                }
                listener.frame(b, type)
            }
        }
    }

    private fun id24(b: ByteArray) = (b[1].toInt() and 0xFF shl 16) or (b[2].toInt() and 0xFF shl 8) or (b[3].toInt() and 0xFF)
}

/**
 * P25 Phase 1 frame engine for reflector traffic. Each voice record
 * carries one IMBE frame: the 88 information bits (TIA-102.BABA), FEC
 * already removed, in 11 bytes at a fixed offset per record type.
 *
 * TX builds the same records, one per IMBE frame:
 *   0x62/0x6B  type + 02 02 0C 0B 12 64 00 00 80 (constant) + voice + 00
 *   0x63/0x6C  type + voice + 00 02
 *   0x64-0x69  type + 3 bytes + 00 + voice + 02: link control in LDU1
 *              (opcode, MFID, service options | reserved, talkgroup(16) |
 *              source(24) | RS(24,12,13) parity), encryption sync in LDU2
 *              0x6D-0x72 (MI(72) | algorithm 0x80, key ID(16) | RS(24,16,9))
 *   0x6A/0x73  type + low-speed data(2) + 02 + voice + 00
 * and a 17-byte 0x80 terminator.
 */
class P25Engine(private val talkgroup: Int, private val source: Int) : FrameEngine {
    override val vocoder = "imbe"
    override var rejected = 0
        private set
    private var txN = 0
    private var lc = ByteArray(0)

    /** Offset of the IMBE frame in each record type (LDU1, LDU2), or -1. */
    private fun offset(type: Int) = when (type) {
        0x62, 0x6B -> 10
        0x63, 0x6C -> 1
        in 0x64..0x69, in 0x6D..0x72 -> 5
        0x6A, 0x73 -> 4
        else -> -1
    }

    override fun process(frame: ByteArray, info: Int): List<ByteArray> {
        val o = offset(info)
        if (o < 0) return emptyList()
        if (frame.size < o + 11) {
            rejected++
            return emptyList()
        }
        return listOf(FrameEngine.unpack(frame, o, 11))
    }

    override val canTransmit get() = source != 0 && talkgroup != 0

    override val txNeeds
        get() = when {
            source == 0 -> "Enter your DMR ID in Settings, then reconnect."
            talkgroup == 0 -> "Enter the reflector number, then reconnect."
            else -> null
        }

    override fun begin(callsign: String, id: Long): List<FrameEngine.RadioFrame> {
        txN = 0
        val tg = talkgroup and 0xFFFF
        lc = RS.encode(byteArrayOf(0, 0, 0, 0, (tg shr 8).toByte(), tg.toByte(),
            (source shr 16).toByte(), (source shr 8).toByte(), source.toByte()), 12)
        return emptyList()
    }

    override fun encode(vocoderFrame: ByteArray): List<FrameEngine.RadioFrame> {
        val voice = FrameEngine.pack(vocoderFrame)
        val k = txN++ % 18
        val type = 0x62 + k
        val rec = when (k) {
            0, 9 -> bytes(type, 0x02, 0x02, 0x0C, 0x0B, 0x12, 0x64, 0x00, 0x00, 0x80) + voice + bytes(0)
            1, 10 -> bytes(type) + voice + bytes(0x00, 0x02)
            8, 17 -> bytes(type, 0x00, 0x00, 0x02) + voice + bytes(0)
            else -> {
                val words = if (k < 9) lc else ES
                val w = (if (k < 9) k else k - 9) - 2
                byteArrayOf(type.toByte(), words[w * 3], words[w * 3 + 1], words[w * 3 + 2], 0) + voice + bytes(0x02)
            }
        }
        return listOf(FrameEngine.RadioFrame(rec, type))
    }

    override fun end(): List<FrameEngine.RadioFrame> {
        val t = ByteArray(17)
        t[0] = 0x80.toByte()
        return listOf(FrameEngine.RadioFrame(t, 0x80 or Link.END_OF_TRANSMISSION))
    }

    private companion object {
        val ES = RS.encode(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0x80.toByte(), 0, 0), 8)

        fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    }

    /**
     * Systematic Reed-Solomon over GF(64) (x^6 + x + 1, generator roots
     * alpha^1..alpha^parity) on 6-bit symbols packed most significant first.
     */
    internal object RS {
        private val EXP = IntArray(126)
        private val LOG = IntArray(64)

        init {
            var x = 1
            for (k in 0 until 63) {
                EXP[k] = x
                EXP[k + 63] = x
                x = x shl 1
                if (x and 64 != 0) x = x xor 0x43
            }
            for (k in 0 until 63) LOG[EXP[k]] = k
        }

        private fun mul(a: Int, b: Int) = if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]

        /** data (whole bytes, a multiple of 3) followed by its n parity symbols. */
        fun encode(data: ByteArray, n: Int): ByteArray {
            var g = intArrayOf(1)
            for (k in 1..n) {
                val ng = g.copyOf(g.size + 1)
                for (j in g.indices) ng[j + 1] = ng[j + 1] xor mul(g[j], EXP[k])
                g = ng
            }
            val bits = FrameEngine.unpack(data, 0, data.size)
            val r = IntArray(n)
            for (s in bits.indices step 6) {
                var d = 0
                for (i in 0 until 6) d = d shl 1 or bits[s + i].toInt()
                val fb = d xor r[0]
                r.copyInto(r, 0, 1, n)
                r[n - 1] = 0
                for (j in 0 until n) r[j] = r[j] xor mul(fb, g[j + 1])
            }
            val pbits = ByteArray(n * 6)
            for (j in 0 until n) for (i in 0 until 6) pbits[j * 6 + i] = (r[j] shr (5 - i) and 1).toByte()
            return data + FrameEngine.pack(pbits)
        }
    }
}
