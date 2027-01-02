package org.wonderly.omnivox.net

/** Text field, space padded, n ASCII bytes of s (upper-cased). */
private fun asciiField(s: String, n: Int): ByteArray {
    val b = ByteArray(n) { 0x20 }
    val c = s.uppercase().encodeToByteArray()
    c.copyInto(b, 0, 0, minOf(n, c.size))
    return b
}

/** Parts joined end to end. */
private fun cat(vararg parts: ByteArray): ByteArray {
    val out = ByteArray(parts.sumOf { it.size })
    var o = 0
    for (p in parts) {
        p.copyInto(out, o)
        o += p.size
    }
    return out
}

/**
 * NXDN frame engine for reflector traffic. Each 33-byte network frame
 * (80 ms) carries the LICH and four 49-bit AMBE+2 (EHR) voice frames,
 * unprotected, in the same bit order as YSF DN:
 *   [LICH 7 + 1][SACCH 32][49][49][14 spare][49][49][14 spare]
 * Layout found by matching simultaneous YSF traffic on the Kansas City
 * Wide bridge (all 428 NXDN frames identical to the YSF ones). LICH per
 * NXDN TS 1-A v2.1, Table 5.2-1: RF channel type (2), functional channel
 * type (2), option/steal flag (2), direction (1).
 *
 * TX: header and terminator frames carry VCALL / TX_REL in FACCH1 (both
 * halves); voice frames carry the first 72 bits of VCALL in a four-frame
 * SACCH superframe. CRCs from TS 1-A 4.5.2 (both preset to all ones);
 * tools/nxdn/nxdn_tx.py rebuilds every captured frame byte for byte.
 * RadioFrame.info is the reflector flags byte (0x04 header, 0x08
 * terminator, 0x01 voice), plus Link.END_OF_TRANSMISSION on the last.
 */
class NXDNEngine(radioID: Int, talkgroup: Int) : FrameEngine {
    private val source = radioID and 0xFFFF
    private val talkgroup = talkgroup and 0xFFFF
    override val vocoder = "hr"
    override var rejected = 0
        private set

    /** info is the reflector's flags byte (0x04 header, 0x08 terminator). */
    override fun process(frame: ByteArray, info: Int): List<ByteArray> {
        if (info and 0x0C != 0) return emptyList()
        if (frame.size != 33) {
            rejected++
            return emptyList()
        }
        val lich = (frame[0].toInt() and 0xFF) shr 1
        val rfChannel = lich shr 5            // 0 RCCH (control): no voice
        val functional = (lich shr 3) and 3   // 1 UDCH (data): no voice
        if (rfChannel == 0 || functional == 1) return emptyList()
        // Steal flag: 3 no steal, 2 second half is FACCH1, 1 first half is FACCH1, 0 both halves FACCH1.
        val voice = when ((lich shr 1) and 3) {
            3 -> intArrayOf(0, 1, 2, 3)
            2 -> intArrayOf(0, 1)
            1 -> intArrayOf(2, 3)
            else -> intArrayOf()
        }
        val bits = FrameEngine.unpack(frame, 0, 33)
        return voice.map { k -> bits.copyOfRange(OFFSETS[k], OFFSETS[k] + 49) }
    }

    // TX

    private val txPending = ArrayList<ByteArray>()
    private var txFN = 0

    override val canTransmit get() = source != 0 && talkgroup != 0

    override val txNeeds
        get() = when {
            source == 0 -> "Enter your NXDN ID (for TX) in Settings, then reconnect."
            talkgroup == 0 -> "Enter the talkgroup, then reconnect."
            else -> null
        }

    override fun begin(callsign: String, id: Long): List<FrameEngine.RadioFrame> {
        txPending.clear()
        txFN = 0
        return listOf(FrameEngine.RadioFrame(Codec.controlFrame(0x01, source, talkgroup), 0x05))
    }

    override fun encode(vocoderFrame: ByteArray): List<FrameEngine.RadioFrame> {
        txPending.add(vocoderFrame)
        if (txPending.size != 4) return emptyList()
        val f = Codec.voiceFrame(txFN, source, talkgroup, txPending.toList())
        txPending.clear()
        txFN++
        return listOf(FrameEngine.RadioFrame(f, 0x01))
    }

    override fun end(): List<FrameEngine.RadioFrame> {
        val out = ArrayList<FrameEngine.RadioFrame>()
        while (txPending.isNotEmpty()) out.addAll(encode(YSFCodec.SILENCE49))
        out.add(FrameEngine.RadioFrame(Codec.controlFrame(0x08, source, talkgroup), 0x09 or Link.END_OF_TRANSMISSION))
        return out
    }

    private companion object {
        val OFFSETS = intArrayOf(40, 89, 152, 201)
    }

    /** NXDN reflector frame building (NXDN TS 1-A v2.1), transmit direction. Bits are one per byte. */
    internal object Codec {
        const val RAN = 1
        private val SPARE = ByteArray(14)

        fun bitsOf(v: Long, n: Int) = ByteArray(n) { ((v shr (n - 1 - it)) and 1).toByte() }

        fun bitsOf(v: Int, n: Int) = bitsOf(v.toLong(), n)

        /** MSB-first CRC with all-ones preset. */
        fun crc(data: ByteArray, poly: Int, n: Int): Int {
            val mask = (1 shl n) - 1
            var r = mask
            for (d in data) {
                val fb = (r shr (n - 1) and 1) xor d.toInt()
                r = (r shl 1) and mask
                if (fb != 0) r = r xor (poly and mask)
            }
            return r
        }

        /** 4.5.3: 7 bits plus even parity over the 4 most significant. */
        fun lich(rf: Int, functional: Int, option: Int): ByteArray {
            val b = bitsOf(rf shl 5 or (functional shl 3) or (option shl 1), 7).copyOf(8)
            b[7] = (b[0].toInt() xor b[1].toInt() xor b[2].toInt() xor b[3].toInt()).toByte()
            return b
        }

        /** 4.5.2.1: structure, RAN, 18 data bits, CRC-6 X6+X5+X2+X+1. */
        fun sacch(structure: Int, data: ByteArray): ByteArray {
            val d = cat(bitsOf(structure, 2), bitsOf(RAN, 6), data)
            return cat(d, bitsOf(crc(d, 0x67, 6), 6))
        }

        /** VCALL (0x01) or TX_REL (0x08): group call, no cipher (as captured). */
        fun message(type: Int, source: Int, talkgroup: Int): ByteArray = FrameEngine.unpack(
            byteArrayOf(type.toByte(), 0x00, 0x20, (source shr 8).toByte(), source.toByte(),
                (talkgroup shr 8).toByte(), talkgroup.toByte(), 0, 0, 0), 0, 10,
        )

        /** Header (VCALL) or terminator (TX_REL): FACCH1 in both halves, 4.5.2.2 CRC-12 X12+X11+X3+X2+X+1, four tail bits, padded to 98. */
        fun controlFrame(type: Int, source: Int, talkgroup: Int): ByteArray {
            val m = message(type, source, talkgroup)
            val f = cat(m, bitsOf(crc(m, 0x80F, 12), 12), ByteArray(6))
            val s = sacch(0, bitsOf(0x04000, 18)) // as captured
            return FrameEngine.pack(cat(lich(2, 0, 0), s, f, SPARE, f, SPARE))
        }

        /** Voice frame n of the transmission: four 49-bit frames, SACCH part n % 4 of VCALL's first 72 bits. */
        fun voiceFrame(n: Int, source: Int, talkgroup: Int, voice: List<ByteArray>): ByteArray {
            val m = message(0x01, source, talkgroup)
            val part = n % 4
            val s = sacch(3 - part, m.copyOfRange(part * 18, (part + 1) * 18))
            return FrameEngine.pack(cat(lich(2, 2, 3), s, voice[0], voice[1], SPARE, voice[2], voice[3], SPARE))
        }
    }
}

/**
 * NXDN reflector (UDP, port 41400):
 *   client -> reflector  "NXDNP" + callsign(10) + talkgroup(2, big-endian)
 *                        every 5 s; "NXDNU" + same on exit
 *   reflector -> client  "NXDNP" ... poll reply
 *                        "NXDND" + source(2) + destination(2) + flags(1)
 *                        + 33-byte frame                     (43 bytes)
 *   flags: 0x01 voice, 0x04 header, 0x08 terminator (as observed:
 *   header 0x05, voice 0x01, terminator 0x09). Sent the same way for TX.
 */
class NXDNLink(host: String, port: Int, callsign: String, talkgroup: Int, radioID: Int) : Link(host, port) {
    private val poll = asciiField(callsign, 10) + byteArrayOf((talkgroup shr 8).toByte(), talkgroup.toByte())
    private val txHeader = byteArrayOf((radioID shr 8).toByte(), radioID.toByte(), (talkgroup shr 8).toByte(), talkgroup.toByte())
    private var linked = false
    private var source = -1

    private fun sendTag(tag: String) = send(tag.encodeToByteArray() + poll)

    override fun didStart() = sendTag("NXDNP")

    override fun tick() = sendTag("NXDNP")

    override fun willStop() = sendTag("NXDNU")

    /** "NXDND" + source + talkgroup + flags (the low byte of info) + 33-byte frame. */
    override fun send(frame: ByteArray, info: Int) =
        send(cat("NXDND".encodeToByteArray(), txHeader, byteArrayOf(info.toByte()), frame))

    override fun received(b: ByteArray) {
        if (b.size < 5) return
        val tag = b.decodeToString(0, 5)
        if (tag == "NXDNP") {
            if (!linked) {
                linked = true
                listener.linked("Linked to talkgroup")
            }
        } else if (tag == "NXDND" && b.size == 43) {
            val src = (b[5].toInt() and 0xFF shl 8) or (b[6].toInt() and 0xFF)
            if (src != source) {
                source = src
                // NXDN IDs are their own plan, not DMR IDs: Session looks
                // them up in radioid.net's NXDN registry.
                listener.talker("NXDN ID $src", src)
            }
            listener.frame(b.copyOfRange(10, 43), b[9].toInt() and 0xFF)
            if (b[9].toInt() and 0x08 != 0) {
                source = -1
                listener.talker(null, 0)
            }
        }
    }
}
