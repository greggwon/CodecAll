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
 * Bit-level YSF channel coding, both directions. Bits are one per byte,
 * first transmitted first.
 */
object YSFCodec {
    val SYNC = FrameEngine.unpack(byteArrayOf(0xD4.toByte(), 0x71, 0xC9.toByte(), 0x63, 0x4D), 0, 5)

    /** AMBE+2 silence frame (NXDN TS 1-A 7.2.1.2), used to pad the last voice frame of a transmission. */
    val SILENCE49 = FrameEngine.unpack(
        byteArrayOf(0xF8.toByte(), 0x01, 0xA9.toByte(), 0x9F.toByte(), 0x8C.toByte(), 0xE0.toByte(), 0x80.toByte()), 0, 7,
    ).copyOf(49)

    /** FICH fields (Figure 4-9, Table 4-1). */
    class FICH(val raw: Long) {
        /** 0 HC, 1 CC, 2 TC, 3 test. */
        val frameType get() = (raw ushr 30).toInt()

        /** 0 V/D1, 1 data FR, 2 V/D2, 3 voice FR. */
        val dataType get() = ((raw ushr 8) and 3).toInt()

        companion object {
            /**
             * FI, CS=10 (callsigns), CM=00, BN=BT=0, FN, FT, MR=010 (busy),
             * VoIP=0, DT=10 (V/D type 2), SQL=0, SC=0: as every station on
             * US-KCWide sends it (captures of 2026-11 and 12). Our earlier VoIP=1,
             * MR=000, FT=5 frames reached the reflector but not the Wires-X room.
             */
            fun make(fi: Int, fn: Int, ft: Int): Long =
                (fi.toLong() shl 30) or (2L shl 28) or (fn.toLong() shl 19) or (ft.toLong() shl 16) or (2L shl 11) or (2L shl 8)
        }
    }

    // Primitives

    /** Text field, space padded, ASCII bits. */
    fun field(s: String, n: Int): ByteArray = FrameEngine.unpack(asciiField(s, n), 0, n)

    /** Dibits written row by row, width per row, depth rows; read column by column. */
    fun interleave(s: ByteArray, width: Int, depth: Int): ByteArray {
        val out = ByteArray(s.size)
        for (k in 0 until width * depth) {
            val src = (k % depth) * width + k / depth
            out[2 * k] = s[2 * src]
            out[2 * k + 1] = s[2 * src + 1]
        }
        return out
    }

    fun deinterleave(raw: ByteArray, width: Int, depth: Int): ByteArray {
        val out = ByteArray(raw.size)
        for (k in 0 until width * depth) {
            val dst = (k % depth) * width + k / depth
            out[2 * dst] = raw[2 * k]
            out[2 * dst + 1] = raw[2 * k + 1]
        }
        return out
    }

    /** CRC-16, x^16+x^12+x^5+1, registers start at 0, result inverted. */
    fun crc16(bits: ByteArray, from: Int, to: Int): Int {
        var reg = 0
        for (i in from until to) {
            val fb = (reg shr 15) and 1 xor bits[i].toInt()
            reg = (reg shl 1) and 0xFFFF
            if (fb != 0) reg = reg xor 0x1021
        }
        return reg.inv() and 0xFFFF
    }

    fun bits16(v: Int) = ByteArray(16) { ((v shr (15 - it)) and 1).toByte() }

    /** PN(9,5) whitening sequence (Figure 4-28), restarted per unit. */
    val WHITENING = ByteArray(160).also { w ->
        val r = intArrayOf(1, 1, 1, 0, 0, 1, 0, 0, 1) // S08 ... S00
        for (i in 0 until 160) {
            val s00 = r[8]
            w[i] = s00.toByte()
            val nb = s00 xor r[4]
            r.copyInto(r, 1, 0, 8)
            r[0] = nb
        }
    }

    fun whiten(bits: ByteArray) = ByteArray(bits.size) { (bits[it].toInt() xor WHITENING[it].toInt()).toByte() }

    /** Golay(24,12) parity rows of the Appendix A generator matrix, for data bits d11 ... d0. */
    private val GOLAY_ROWS = intArrayOf(0xC75, 0x63B, 0xF68, 0x7B4, 0x3DA, 0xD99, 0x6CD, 0x367, 0xDC6, 0xA97, 0x93E, 0x8EB)

    fun golay24(d: ByteArray, off: Int): ByteArray {
        var p = 0
        val out = ByteArray(24)
        for (i in 0 until 12) {
            out[i] = d[off + i]
            if (d[off + i].toInt() != 0) p = p xor GOLAY_ROWS[i]
        }
        for (i in 0 until 12) out[12 + i] = ((p shr (11 - i)) and 1).toByte()
        return out
    }

    /** Rate 1/2, K=5 trellis encoder (Appendix B) with 4 zero tail bits. */
    fun convEncode(input: ByteArray): ByteArray {
        var st = 0 // bit j = input delayed by j+1
        val out = ByteArray(2 * (input.size + 4))
        for (i in 0 until input.size + 4) {
            val u = if (i < input.size) input[i].toInt() else 0
            val x1 = st and 1
            val x2 = (st shr 1) and 1
            val x3 = (st shr 2) and 1
            val x4 = (st shr 3) and 1
            out[2 * i] = (u xor x3 xor x4).toByte()
            out[2 * i + 1] = (u xor x1 xor x2 xor x4).toByte()
            st = ((st shl 1) or u) and 15
        }
        return out
    }

    /** Hard-decision Viterbi decoder for the trellis code above. */
    fun viterbi(code: ByteArray, outputBits: Int): ByteArray {
        val steps = code.size / 2
        val inf = Int.MAX_VALUE / 2
        var metric = IntArray(16) { inf }
        metric[0] = 0
        val history = Array(steps) { ByteArray(16) }
        val prevState = Array(steps) { ByteArray(16) }
        for (i in 0 until steps) {
            val r1 = code[2 * i].toInt()
            val r2 = code[2 * i + 1].toInt()
            val next = IntArray(16) { inf }
            for (st in 0 until 16) {
                if (metric[st] >= inf) continue
                for (u in 0..1) {
                    val x1 = st and 1
                    val x2 = (st shr 1) and 1
                    val x3 = (st shr 2) and 1
                    val x4 = (st shr 3) and 1
                    val g1 = u xor x3 xor x4
                    val g2 = u xor x1 xor x2 xor x4
                    val ns = ((st shl 1) or u) and 15
                    val m = metric[st] + (if (g1 != r1) 1 else 0) + (if (g2 != r2) 1 else 0)
                    if (m < next[ns]) {
                        next[ns] = m
                        history[i][ns] = u.toByte()
                        prevState[i][ns] = st.toByte()
                    }
                }
            }
            metric = next
        }
        var st = 0
        val bits = ByteArray(steps)
        for (i in steps - 1 downTo 0) {
            bits[i] = history[i][st]
            st = prevState[i][st].toInt()
        }
        return bits.copyOf(outputBits)
    }

    // FICH

    fun encodeFICH(info: Long): ByteArray {
        val d48 = ByteArray(48)
        for (i in 0 until 32) d48[i] = ((info ushr (31 - i)) and 1).toByte()
        bits16(crc16(d48, 0, 32)).copyInto(d48, 32)
        val coded = ByteArray(96)
        for (j in 0 until 4) golay24(d48, 12 * j).copyInto(coded, 24 * j)
        return interleave(convEncode(coded), 5, 20)
    }

    fun decodeFICH(raw: ByteArray): FICH? {
        val decoded = viterbi(deinterleave(raw, 5, 20), 96)
        val data = ByteArray(48)
        for (j in 0 until 4) decoded.copyInto(data, 12 * j, 24 * j, 24 * j + 12) // systematic: data first
        var info = 0L
        for (i in 0 until 32) info = (info shl 1) or data[i].toLong()
        var crc = 0
        for (i in 32 until 48) crc = (crc shl 1) or data[i].toInt()
        return if (crc16(data, 0, 32) == crc) FICH(info) else null
    }

    // DCH

    /** unit: plain 80 or 160 bits -> 200 or 360 channel bits. */
    fun encodeDCH(unit: ByteArray): ByteArray {
        val w = whiten(unit)
        val input = w.copyOf(w.size + 16)
        bits16(crc16(w, 0, w.size)).copyInto(input, w.size)
        return interleave(convEncode(input), if (unit.size == 80) 5 else 9, 20)
    }

    /** The plain unit, or null if the CRC fails. */
    fun decodeDCH(raw: ByteArray, unitBits: Int): ByteArray? {
        val d = viterbi(deinterleave(raw, if (unitBits == 80) 5 else 9, 20), unitBits + 16)
        var crc = 0
        for (i in unitBits until unitBits + 16) crc = (crc shl 1) or d[i].toInt()
        if (crc16(d, 0, unitBits) != crc) return null
        return whiten(d.copyOf(unitBits))
    }

    // Voice (VCH + VeCH)

    fun encodeVoice(v: ByteArray): ByteArray {
        val s = ByteArray(104)
        for (i in 0 until 27) {
            s[3 * i] = v[i]
            s[3 * i + 1] = v[i]
            s[3 * i + 2] = v[i]
        }
        v.copyInto(s, 81, 27, 49)
        for (i in 0 until 104) s[i] = (s[i].toInt() xor WHITENING[i].toInt()).toByte()
        return ByteArray(104) { k -> s[(k % 4) * 26 + k / 4] }
    }

    /** 104 received bits from raw[off] -> 49-bit AMBE+2 voice frame (majority vote). */
    fun decodeVoice(raw: ByteArray, off: Int): ByteArray {
        val s = ByteArray(104)
        for (k in 0 until 104) {
            val j = (k % 4) * 26 + k / 4
            s[j] = (raw[off + k].toInt() xor WHITENING[j].toInt()).toByte()
        }
        val v = ByteArray(49)
        for (i in 0 until 27) v[i] = if (s[3 * i] + s[3 * i + 1] + s[3 * i + 2] >= 2) 1 else 0
        s.copyInto(v, 27, 81, 103)
        return v
    }

    // Frames

    /** Header (fi 0) or terminator (fi 2) carrying CSD1 and CSD2. */
    fun headerFrame(fi: Int, ft: Int, csd1: ByteArray, csd2: ByteArray): ByteArray =
        FrameEngine.pack(cat(SYNC, encodeFICH(FICH.make(fi, 0, ft)), headerPayload(csd1, csd2)))

    fun headerPayload(csd1: ByteArray, csd2: ByteArray): ByteArray {
        val d1 = encodeDCH(csd1)
        val d2 = encodeDCH(csd2)
        val p = ByteArray(720)
        for (k in 0 until 5) {
            d1.copyInto(p, 144 * k, 72 * k, 72 * k + 72)
            d2.copyInto(p, 144 * k + 72, 72 * k, 72 * k + 72)
        }
        return p
    }

    /** V/D mode type 2 communication frame: one 80-bit data unit and five 49-bit voice frames. */
    fun voiceFrame(fn: Int, ft: Int, unit: ByteArray, voice: List<ByteArray>): ByteArray =
        FrameEngine.pack(cat(SYNC, encodeFICH(FICH.make(1, fn, ft)), voicePayload(unit, voice)))

    fun voicePayload(unit: ByteArray, voice: List<ByteArray>): ByteArray {
        val d = encodeDCH(unit)
        val p = ByteArray(720)
        for (k in 0 until 5) {
            d.copyInto(p, 144 * k, 40 * k, 40 * k + 40)
            encodeVoice(voice[k]).copyInto(p, 144 * k + 40)
        }
        return p
    }
}

/**
 * System Fusion frame engine, from Yaesu "Amateur Radio Digital Specs"
 * rev. 1.01 (2014):
 *   frame (960 bits) = FS 40 | FICH 200 | payload 720
 *   HC/TC payload    = 5 x (DCH-1 72 | DCH-2 72)       CSD1 / CSD2 units
 *   CC payload, V/D mode type 2 ("DN")
 *                    = 5 x (DCH 40 | VCH 72 | VeCH 32)
 *   FICH (sec. 4.5(1)): 32 info bits + CRC-16 (x^16+x^12+x^5+1, init 0,
 *     inverted), 4 x Golay(24,12) (Appendix A matrix, data first), 4 tail
 *     bits, rate 1/2 K=5 trellis code (G1 = 1+x^3+x^4, G2 = 1+x+x^2+x^4,
 *     G1 first), dibits interleaved 5 wide x 20 deep.
 *   DCH (sec. 4.5(2)): unit whitened with PN(9,5), CRC-16, trellis code,
 *     interleaved 9 x 20 (HC/TC, 160-bit units) or 5 x 20 (DN, 80-bit).
 *   VCH+VeCH (sec. 4.5(3)): the 49-bit AMBE+2 voice frame; first 27 bits
 *     each sent three times, then the other 22, then one 0 bit (104);
 *     whitened with PN(9,5); interleaved 26 wide x 4 deep.
 * Verified on US-KCWide traffic: every received frame is regenerated bit
 * for bit by the encoder below from its decoded contents.
 *
 * Not handled: V/D mode type 1 and Voice FR (VW) mode; Golay correction
 * of the FICH (the trellis decoder already corrects channel errors).
 */
class YSFEngine : FrameEngine {
    override val vocoder = "hr"
    override var rejected = 0
        private set

    /** Why voice cannot be played (a mode not decoded yet), or null. */
    override var note: String? = null
        private set

    override fun process(frame: ByteArray, info: Int): List<ByteArray> {
        if (frame.size != 120) {
            rejected++
            return emptyList()
        }
        val bits = FrameEngine.unpack(frame, 0, 120)
        val fich = YSFCodec.decodeFICH(bits.copyOfRange(40, 240))
        if (fich == null) {
            rejected++
            return emptyList()
        }
        if (fich.frameType != 1) return emptyList() // header/terminator: no voice
        if (fich.dataType != 2) {
            rejected++
            note = if (fich.dataType == 3) "This station is sending Voice FR (VW) mode, which is not decoded yet."
            else "This station is sending a YSF mode without DN voice; not decoded yet."
            return emptyList()
        }
        note = null
        return List(5) { unit -> YSFCodec.decodeVoice(bits, 240 + unit * 144 + 40) }
    }

    // TX

    private var txCSD1 = ByteArray(0)
    private var txCSD2 = ByteArray(0)
    private var txUnits = emptyList<ByteArray>()
    private val txPending = ArrayList<ByteArray>()
    private var txFN = 0

    override val canTransmit get() = true

    override fun begin(callsign: String, id: Long): List<FrameEngine.RadioFrame> {
        val dest = YSFCodec.field("**********", 10) // all stations
        val src = YSFCodec.field(callsign, 10)
        val blank = YSFCodec.field("", 10)
        txCSD1 = cat(dest, src)
        txCSD2 = cat(blank, blank)
        // CC data units by frame number: Dest, Src, Down (the gateway: us,
        // as hotspots send it), Up, Rem1+2, Rem3+4, then two more (DT).
        txUnits = listOf(dest, src, src, blank, blank, blank, blank, blank)
        txPending.clear()
        txFN = 0
        return listOf(FrameEngine.RadioFrame(YSFCodec.headerFrame(0, HC_FT, txCSD1, txCSD2), 0))
    }

    override fun encode(vocoderFrame: ByteArray): List<FrameEngine.RadioFrame> {
        txPending.add(vocoderFrame)
        if (txPending.size != 5) return emptyList()
        val frame = YSFCodec.voiceFrame(txFN, TX_FT, txUnits[txFN], txPending.toList())
        txPending.clear()
        txFN = (txFN + 1) % txUnits.size
        return listOf(FrameEngine.RadioFrame(frame, 0))
    }

    override fun end(): List<FrameEngine.RadioFrame> {
        val out = ArrayList<FrameEngine.RadioFrame>()
        // Complete the last voice frame with silence.
        while (txPending.isNotEmpty()) out.addAll(encode(YSFCodec.SILENCE49))
        out.add(FrameEngine.RadioFrame(YSFCodec.headerFrame(2, HC_FT, txCSD1, txCSD2), Link.END_OF_TRANSMISSION))
        return out
    }

    private companion object {
        /**
         * FT as KCW traffic carries it: 7 in the header and terminator, 6
         * in communication frames, whose FN still runs 0...7.
         */
        const val HC_FT = 7
        const val TX_FT = 6
    }
}

/**
 * YSF reflector (UDP, port 42000):
 *   client -> reflector  "YSFP" + callsign(10)  poll, every 5 s
 *                        "YSFU" + callsign(10)  unlink
 *   reflector -> client  "YSFP" + name          poll reply
 *                        "YSFD" + gateway(10) + source(10) + destination(10)
 *                        + 1 byte (bit 0: end of transmission)
 *                        + 120-byte radio frame                (155 bytes)
 * TX sends "YSFD" the same way (YSFEngine builds the frames).
 */
class YSFLink(host: String, port: Int, callsign: String) : Link(host, port) {
    private val call10 = asciiField(callsign, 10)
    private var linked = false
    private var talker: ByteArray? = null
    private var txCounter = 0

    private fun sendTag(tag: String) = send(tag.encodeToByteArray() + call10)

    override fun didStart() = sendTag("YSFP")

    override fun tick() = sendTag("YSFP")

    override fun willStop() = sendTag("YSFU")

    /** "YSFD" + gateway + source + destination + (counter << 1 | end) + frame. */
    override fun send(frame: ByteArray, info: Int) {
        val end = if (info and END_OF_TRANSMISSION != 0) 1 else 0
        val p = cat("YSFD".encodeToByteArray(), call10, call10, "ALL       ".encodeToByteArray(),
            byteArrayOf(((txCounter and 0x7F) shl 1 or end).toByte()), frame)
        send(p)
        txCounter = if (end != 0) 0 else txCounter + 1
    }

    private fun text(b: ByteArray, from: Int, to: Int) = b.decodeToString(from, to).trim()

    override fun received(b: ByteArray) {
        if (b.size < 4) return
        val tag = b.decodeToString(0, 4)
        if (tag == "YSFP") {
            if (!linked) {
                linked = true
                val name = text(b, 4, b.size)
                listener.linked("Linked to " + name.ifEmpty { "reflector" })
            }
        } else if (tag == "YSFD" && b.size == 155) {
            val src = b.copyOfRange(14, 24)
            if (!(talker?.contentEquals(src) ?: false)) {
                talker = src
                val s = text(b, 14, 24)
                val gw = text(b, 4, 14)
                listener.talker(if (gw.isEmpty() || gw == s) s else "$s via $gw", 0)
            }
            listener.frame(b.copyOfRange(35, 155), 0)
            if (b[34].toInt() and 1 != 0) {
                talker = null
                listener.talker(null, 0)
            }
        }
    }
}
