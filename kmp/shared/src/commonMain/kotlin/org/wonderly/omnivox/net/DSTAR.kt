package org.wonderly.omnivox.net

import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.wonderly.omnivox.tcpExchange

/**
 * D-STAR frame engine. Each 20 ms voice frame is DVSI's 72-bit AMBE
 * (2400 bps voice + FEC) frame, laid out (found from our captures; see
 * docs/ROADMAP.md section 19) as 12 groups of 6 bits, slot s of group g
 * at bit 6g+s:
 *   s0  c0 data  (u0, 12 bits, group 0 first)   Golay(23,12), gen 0xC75
 *   s1  c0 parity (+ bit 67)
 *   s2  c1 data  (u1), XORed with a PN sequence seeded 16*u0
 *   s3  c1 parity (+ bit 69)
 *   s4  u2, s5  u3: unprotected
 * The 48 voice bits are u0 + u1 + u2 + u3. The vocals library's "dstar"
 * mode decodes them (pitch, gain, voicing and spectral tables estimated
 * from paired Kansas City Wide traffic; see src/dstar.c) and encodes them
 * by searching the same tables (docs/DSTAR.md D30).
 *
 * TX: each radio frame is the 9-byte voice frame + 3 bytes of slow data,
 * info = the DSVT sequence byte (0-20, 0x40 on the last frame). Slow data
 * (as in our captures): 55 2D 16 sync on frame 0 of every 21, the idle
 * filler 16 29 F5 otherwise; the last frame is the end pattern
 * 55 C8 7A 00.. with 25 1A C6.
 */
class DSTAREngine : FrameEngine {
    override val vocoder = "dstar"
    override var rejected = 0
        private set
    private var txSeq = 0

    /** Shown with the channel: voice it cannot (yet) play faithfully. */
    override val note: String? = "D-STAR decoding is experimental: its codebooks are estimated from captured traffic."

    override val canTransmit get() = true

    override fun begin(callsign: String, id: Long): List<FrameEngine.RadioFrame> {
        txSeq = 0
        return emptyList()
    }

    /** One 72-bit frame from the "dstar" encoder, already packed with FEC. */
    override fun encode(vocoderFrame: ByteArray): List<FrameEngine.RadioFrame> {
        val f = FrameEngine.pack(vocoderFrame).copyOf(9) + if (txSeq == 0) SYNC else IDLE
        val r = FrameEngine.RadioFrame(f, txSeq)
        txSeq = (txSeq + 1) % 21
        return listOf(r)
    }

    override fun end(): List<FrameEngine.RadioFrame> {
        val r = FrameEngine.RadioFrame(END_VOICE + END_DATA, txSeq or LAST_FRAME)
        txSeq = 0
        return listOf(r)
    }

    override fun process(frame: ByteArray, info: Int): List<ByteArray> {
        if (frame.size != 9) {
            rejected++
            return emptyList()
        }
        val b = FrameEngine.unpack(frame, 0, 9)
        // c0: data slots then parity slots form a Golay(23,12) codeword. A
        // corrupted c0 is counted here; the decoder conceals the frame.
        var v = 0
        for (i in 0 until 12) v = v shl 1 or b[6 * i].toInt()
        for (i in 0 until 11) v = v shl 1 or b[6 * i + 1].toInt()
        if (golaySyndrome(v) != 0) rejected++
        return listOf(b)
    }

    companion object {
        const val LAST_FRAME = 0x40
        private val SYNC = bytes(0x55, 0x2D, 0x16)
        private val IDLE = bytes(0x16, 0x29, 0xF5)
        private val END_VOICE = bytes(0x55, 0xC8, 0x7A, 0, 0, 0, 0, 0, 0)
        private val END_DATA = bytes(0x25, 0x1A, 0xC6)

        /** Remainder of the 23-bit word (first bit = x^22) modulo 0xC75. */
        fun golaySyndrome(word: Int): Int {
            var v = word
            for (i in 22 downTo 11) if (v shr i and 1 != 0) v = v xor (0xC75 shl (i - 11))
            return v
        }

        internal fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    }
}

/**
 * D-STAR reflector over DExtra (XRF/XLX, UDP 30001):
 *   link   callsign(7) + local module, local module, reflector module, 0x00
 *   poll   callsign(8) + 0x00, every tick
 *   unlink as link, with reflector module ' '
 *   reflector -> client: 14-byte link reply ("ACK"/"NAK" at offset 10),
 *   polls, "DSVT" streams: 56-byte header (MY callsign at 42, suffix at
 *   50) and 27-byte voice packets (sequence at 14, bit 6 = last frame;
 *   9-byte AMBE frame at 15, 3 bytes slow data).
 *   TX uses the same packets, as captured from the reflector:
 *   header "DSVT" 10 00 00 00 20 00 01 02 + stream(2) + 80 + flags(3)
 *   + RPT2 (reflector + module) + RPT1 (our callsign + local module)
 *   + UR "CQCQCQ" + MY(8) + suffix(4) + CRC(2);
 *   voice  "DSVT" 20 00 00 00 20 00 01 02 + stream(2) + sequence
 *   + 9 voice + 3 slow-data bytes.
 *
 * Or over DPlus (REF, UDP 20001), when the port is 20001:
 *   connect 05 00 18 00 01 (echoed back), then login 1C C0 04 00 +
 *   callsign(16, zero-padded) + "DV019999"; reply 08 C0 04 00 + "OKRW"
 *   (may transmit), "OKRO" (receive only: the callsign is not registered
 *   for transmit there), or a refusal ("BUSY").
 *   poll 03 60 00 every second, both ways; disconnect 05 00 18 00 00.
 *   The same DSVT packets, each after a 2-byte length (0x80 in the high
 *   bits): header 3A 80, voice 1D 80. The reflector sends every module's
 *   traffic, so headers are filtered on the module in RPT1/RPT2; the
 *   header we send carries RPT1 reflector + module, RPT2 reflector + G.
 *   Before linking, DPlus clients tell the trust's auth server (TCP
 *   auth.dstargateway.org:20001) the callsign they use from this address:
 *   38 C0 01 00 + callsign(8, space-padded) + "DV019999" and client
 *   fields, 56 bytes; the reply (the reflector list) is read to the end
 *   and not used.
 */
class DStarLink(host: String, port: Int, callsign: String, reflector: String, module: Char) : Link(host, port) {
    private val call8 = ByteArray(8) { ' '.code.toByte() }
    private val my8 = ByteArray(8) { ' '.code.toByte() }
    private val reflector8 = ByteArray(8) { ' '.code.toByte() }
    private val callsign: ByteArray
    private val module: Byte = (if (module in 'A'..'Z') module else 'A').code.toByte()
    /** DPlus framing (REF) instead of DExtra. */
    private val dplus = port == 20001
    private var linked = false
    private var readOnly = false
    private var stream = -1
    private var txStream = 0
    private var pollJob: Job? = null

    init {
        val c = callsign.uppercase().encodeToByteArray()
        this.callsign = c.copyOf(minOf(8, c.size))
        c.copyInto(call8, 0, 0, minOf(7, c.size))
        call8[7] = LOCAL_MODULE
        c.copyInto(my8, 0, 0, minOf(7, c.size))
        val r = reflector.uppercase().encodeToByteArray()
        r.copyInto(reflector8, 0, 0, minOf(7, r.size))
        reflector8[7] = this.module
    }

    /**
     * The 41-byte D-STAR radio header (flags, RPT2, RPT1, UR, MY, suffix,
     * CRC-CCITT reflected, poly 0x8408, preset 0xFFFF, inverted, low byte
     * first; the JARL header layout).
     */
    internal fun radioHeader(): ByteArray {
        val rpt2 = reflector8.copyOf()
        if (dplus) rpt2[7] = 'G'.code.toByte()
        val rpt1 = if (dplus) reflector8 else call8
        val h = ByteArray(3) + rpt2 + rpt1 + "CQCQCQ  ".encodeToByteArray() + my8 + "    ".encodeToByteArray()
        val crc = crc(h)
        return h + byteArrayOf(crc.toByte(), (crc shr 8).toByte())
    }

    /**
     * One radio frame from DSTAREngine: 9 voice + 3 slow-data bytes, info =
     * sequence byte (0x40 = last). A new transmission starts with the
     * header, sent twice: one lost header loses the whole transmission.
     */
    override fun send(frame: ByteArray, info: Int) {
        if (readOnly) return
        if (txStream == 0) {
            txStream = Random.nextInt(1, 0x10000)
            val hdr = (if (dplus) DSTAREngine.bytes(0x3A, 0x80) else ByteArray(0)) + DSVT + byteArrayOf(0x10) + PREFIX +
                byteArrayOf(txStream.toByte(), (txStream shr 8).toByte(), 0x80.toByte()) + radioHeader()
            send(hdr)
            send(hdr)
        }
        send((if (dplus) DSTAREngine.bytes(0x1D, 0x80) else ByteArray(0)) + DSVT + byteArrayOf(0x20) + PREFIX +
            byteArrayOf(txStream.toByte(), (txStream shr 8).toByte(), info.toByte()) + frame)
        if (info and DSTAREngine.LAST_FRAME != 0) txStream = 0
    }

    private fun sendLink(remote: Byte) = send(call8 + byteArrayOf(LOCAL_MODULE, remote, 0))

    override fun didStart() {
        if (dplus) authenticate { send(DPLUS_CONNECT) } else sendLink(module)
    }

    /** The auth server step, then next on the main thread (also when it fails: REF069 links without it). */
    private fun authenticate(next: () -> Unit) {
        val p = ByteArray(56)
        p[0] = 0x38; p[1] = 0xC0.toByte(); p[2] = 0x01; p[3] = 0x00
        p.fill(' '.code.toByte(), 4, 12)
        callsign.copyInto(p, 4)
        "DV019999".encodeToByteArray().copyInto(p, 12)
        "W7IB2".encodeToByteArray().copyInto(p, 28)
        "DHS0257".encodeToByteArray().copyInto(p, 40)
        scope.launch {
            withContext(Dispatchers.IO) {
                try {
                    println("DPlus auth: ${tcpExchange(AUTH_HOST, 20001, p, 10000, 15000).data.size} bytes from $AUTH_HOST")
                } catch (e: Exception) {
                    println("DPlus auth: 0 bytes from $AUTH_HOST (${e.message})")
                }
            }
            if (!stopped) next()
        }
    }

    override fun tick() {
        if (!dplus) send(call8 + byteArrayOf(0))
    }

    override fun willStop() {
        pollJob?.cancel()
        pollJob = null
        if (dplus) send(DPLUS_DISCONNECT) else sendLink(' '.code.toByte())
    }

    /** DPlus control packets; true when b was one. */
    private fun dplusControl(b: ByteArray): Boolean {
        if (b.contentEquals(DPLUS_CONNECT)) {
            val login = ByteArray(28)
            login[0] = 0x1C; login[1] = 0xC0.toByte(); login[2] = 0x04; login[3] = 0x00
            callsign.copyInto(login, 4)
            "DV019999".encodeToByteArray().copyInto(login, 20)
            send(login)
            return true
        }
        if (b.size == 8 && startsWith(b, DSTAREngine.bytes(0x08, 0xC0, 0x04, 0x00))) {
            val reply = b.decodeToString(4, 8)
            if (!reply.startsWith("OK")) {
                fail("Reflector refused the login ($reply)")
                return true
            }
            readOnly = reply == "OKRO"
            if (!linked) {
                linked = true
                pollJob = scope.launch {
                    while (isActive) {
                        delay(1000)
                        send(byteArrayOf(0x03, 0x60, 0x00))
                    }
                }
                listener.linked("Linked to module ${module.toInt().toChar()}" +
                    if (readOnly) " (receive only: callsign not registered for transmit)" else "")
            }
            return true
        }
        return b.size < 8
    }

    override fun received(b: ByteArray) {
        var p = b
        if (dplus) {
            if (dplusControl(p)) return
            if (p.size <= 2) return
            p = p.copyOfRange(2, p.size)
        } else if (p.size == 14) {
            val reply = p.decodeToString(10, 13)
            if (reply == "ACK") {
                if (!linked) {
                    linked = true
                    listener.linked("Linked to module ${module.toInt().toChar()}")
                }
            } else {
                fail("Reflector refused the link ($reply)")
            }
            return
        }
        if (p.size < 27 || !startsWith(p, DSVT)) return
        val sid = (p[12].toInt() and 0xFF) or (p[13].toInt() and 0xFF shl 8)
        if (p.size == 56) {
            // DPlus carries every module: only ours (RPT1 or RPT2).
            if (dplus && p[25] != module && p[33] != module) return
            if (stream != sid) {
                stream = sid
                val my = p.decodeToString(42, 50).trim()
                val sfx = p.decodeToString(50, 54).trim()
                listener.talker(if (sfx.isEmpty()) my else "$my/$sfx", 0)
            }
        } else {
            if (dplus && stream != sid) return
            listener.frame(p.copyOfRange(15, 24), p[14].toInt() and 0xFF)
            if (p[14].toInt() and 0x40 != 0) {
                stream = -1
                listener.talker(null, 0)
            }
        }
    }

    companion object {
        private const val LOCAL_MODULE = 'B'.code.toByte()
        const val AUTH_HOST = "auth.dstargateway.org"
        private val DSVT = "DSVT".encodeToByteArray()
        private val PREFIX = DSTAREngine.bytes(0x00, 0x00, 0x00, 0x20, 0x00, 0x01, 0x02)
        private val DPLUS_CONNECT = DSTAREngine.bytes(0x05, 0x00, 0x18, 0x00, 0x01)
        private val DPLUS_DISCONNECT = DSTAREngine.bytes(0x05, 0x00, 0x18, 0x00, 0x00)

        private fun startsWith(b: ByteArray, p: ByteArray) = b.size >= p.size && p.indices.all { b[it] == p[it] }

        /** CRC-CCITT reflected (poly 0x8408, preset 0xFFFF, inverted), as the header carries it. */
        internal fun crc(h: ByteArray): Int {
            var crc = 0xFFFF
            for (b in h) {
                crc = crc xor (b.toInt() and 0xFF)
                for (i in 0 until 8) crc = if (crc and 1 != 0) crc shr 1 xor 0x8408 else crc shr 1
            }
            return crc.inv() and 0xFFFF
        }
    }
}
