package org.wonderly.omnivox.net

import kotlin.random.Random

/**
 * DMR Homebrew/MMDVM hotspot protocol (UDP, port 62031):
 *   RPTL id -> RPTACK salt; RPTK id sha256(salt|password) -> RPTACK;
 *   RPTC id config -> RPTACK; RPTO id options -> RPTACK; RPTPING / MSTPONG.
 *   DMRD: "DMRD", seq(1), src(3), dst(3), repeater(4), flags(1), stream(4),
 *   33-byte DMR burst.
 * The password goes only to this link's host, in the RPTK digest.
 */
class DMRLink(
    host: String,
    port: Int,
    private val id: Int,
    private val password: String,
    callsign: String,
    private val talkgroup: Long,
) : Link(host, port) {
    private enum class State { LOGIN, AUTH, CONFIG, OPTIONS, RUNNING }

    private var state = State.LOGIN
    private val callsign = callsign.uppercase()
    private var stream = 0L
    private var txSeq = 0
    private var txStream = 0L
    private var ticks = 0

    private fun sendCmd(tag: String, payload: ByteArray = ByteArray(0)) {
        val t = tag.encodeToByteArray()
        val d = ByteArray(t.size + 4 + payload.size)
        t.copyInto(d)
        be(d, t.size, id.toLong(), 4)
        payload.copyInto(d, t.size + 4)
        send(d)
    }

    override fun didStart() = sendCmd("RPTL")

    override fun willStop() = sendCmd("RPTCL")

    /** Keepalive every 10 s (every other tick), as MMDVM hotspots do. */
    override fun tick() {
        ticks++
        if (state == State.RUNNING && ticks % 2 == 0) sendCmd("RPTPING")
    }

    /** 294-byte hotspot configuration. The reported frequency is dashboard metadata only; there is no radio. */
    internal fun configString(): String {
        val freq = "438800000"
        return pad(callsign, 8) + freq + freq + "01" + "01" +
            "000.0000" + "0000.0000" + "000" +
            pad("", 20) + pad("Omnivox", 19) + "4" +
            pad("", 124) + pad("Omnivox 1.0", 40) + pad("Omnivox", 40)
    }

    /**
     * "DMRD" + sequence + source + talkgroup + our ID + flags (info) +
     * stream ID + 33-byte burst + BER + RSSI. A voice LC header starts a
     * new stream ID; the terminator (data type 2) ends it.
     */
    override fun send(frame: ByteArray, info: Int) {
        val dataSync = (info shr 4 and 3) == 2
        if (txStream == 0L) txStream = Random.nextLong(1, 0x1_0000_0000L)
        val p = ByteArray(20 + frame.size + 2)
        "DMRD".encodeToByteArray().copyInto(p)
        p[4] = txSeq.toByte()
        be(p, 5, id.toLong(), 3)
        be(p, 8, talkgroup, 3)
        be(p, 11, id.toLong(), 4)
        p[15] = info.toByte()
        be(p, 16, txStream, 4)
        frame.copyInto(p, 20)
        send(p)
        txSeq = (txSeq + 1) and 0xFF
        if (dataSync && (info and 15) == 2) {
            txStream = 0
            txSeq = 0
        }
    }

    override fun received(b: ByteArray) {
        when {
            starts(b, "DMRD") && b.size >= 53 -> handleDMRD(b)
            starts(b, "RPTACK") -> when (state) {
                State.LOGIN -> {
                    if (b.size < 10) return
                    sendCmd("RPTK", digest(b.copyOfRange(6, 10), password))
                    state = State.AUTH
                }
                State.AUTH -> {
                    sendCmd("RPTC", configString().encodeToByteArray())
                    state = State.CONFIG
                }
                State.CONFIG -> {
                    sendCmd("RPTO", "TS2=$talkgroup".encodeToByteArray())
                    state = State.OPTIONS
                }
                State.OPTIONS -> {
                    state = State.RUNNING
                    listener.linked("Logged in, requested TG $talkgroup (TGIF: set the TG in Self Care)")
                }
                State.RUNNING -> {}
            }
            starts(b, "MSTNAK") -> when (state) {
                State.LOGIN, State.AUTH -> fail("Master refused the login (check DMR ID and hotspot password)")
                State.CONFIG -> fail("Master refused the hotspot configuration")
                State.OPTIONS -> {
                    state = State.RUNNING
                    listener.linked("Logged in (static TG option refused)")
                }
                State.RUNNING -> fail("Master dropped the session")
            }
            starts(b, "MSTCL") -> fail("Master closed the connection")
            // MSTPONG and anything else: nothing to do.
        }
    }

    private fun handleDMRD(b: ByteArray) {
        val flags = b[15].toInt() and 0xFF
        val frameType = flags shr 4 and 3
        val stream = (b[16].toLong() and 0xFF shl 24) or (b[17].toLong() and 0xFF shl 16) or
            (b[18].toLong() and 0xFF shl 8) or (b[19].toLong() and 0xFF)
        val src = u24(b, 5)
        val dst = u24(b, 8)
        if (frameType == 2) {                       // data sync
            val dataType = flags and 15
            if (dataType == 1 && stream != this.stream) {        // voice LC header
                this.stream = stream
                listener.talker("ID $src → " + (if (flags and 0x40 != 0) "" else "TG ") + dst, src)
            } else if (dataType == 2) {                          // terminator
                this.stream = 0
                listener.talker(null, 0)
            }
            return
        }
        listener.frame(b.copyOfRange(20, 53), flags)
    }

    companion object {
        /** sha256(salt | password), the RPTK (and Rewind authentication) payload. */
        fun digest(salt: ByteArray, password: String): ByteArray = Sha256.digest(salt + password.encodeToByteArray())

        internal fun be(p: ByteArray, off: Int, v: Long, n: Int) {
            for (i in 0 until n) p[off + i] = (v shr (8 * (n - 1 - i))).toByte()
        }

        private fun pad(s: String, n: Int) = (if (s.length > n) s.substring(0, n) else s).padEnd(n, ' ')

        private fun starts(b: ByteArray, s: String): Boolean {
            val t = s.encodeToByteArray()
            return b.size >= t.size && b.copyOf(t.size).contentEquals(t)
        }

        private fun u24(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF shl 16) or (b[o + 1].toInt() and 0xFF shl 8) or (b[o + 2].toInt() and 0xFF)
    }
}

/**
 * BrandMeister's Open DMR Terminal interface (Rewind, UDP 54006): our own
 * DMR ID and the SelfCare hotspot password, no hotspot emulation.
 *   "REWIND01" + type(2) + flags(2) + sequence(4) + length(2), little-endian.
 *   keep-alive (our DMR ID, service 0x21) every 5 s -> challenge (salt);
 *   authentication sha256(salt|password) -> empty keep-alive;
 *   subscription (7, TG) -> subscription. Voice header (LC), audio frames
 *   (three 9-byte AMBE+2 channel frames), terminator.
 * Voice arrives as triples of 9-byte channel frames ("mode 33"), not as
 * DMR bursts, so the link takes the frames out of the engine's bursts for
 * TX. Talkgroup 9990 (Parrot) is a private call: nothing to subscribe to.
 * The password goes only to this link's host, in the authentication digest.
 */
class BMTerminalLink(
    host: String,
    port: Int,
    private val id: Int,
    private val password: String,
    private val talkgroup: Long,
) : Link(host, port) {
    private enum class State { LOGIN, AUTH, SUBSCRIBE, RUNNING }

    private var state = State.LOGIN
    /** Sequence counters: routine, real time. */
    private val seq = LongArray(2)
    private var challenges = 0
    private var inCall = false

    private val privateCall get() = talkgroup == PARROT

    /** "REWIND01", type, flags, sequence, length (little-endian), data. */
    internal fun rewind(type: Int, data: ByteArray, flags: Int = 0): ByteArray {
        val counter = flags and REAL_TIME
        val p = ByteArray(18 + data.size)
        "REWIND01".encodeToByteArray().copyInto(p)
        le(p, 8, type.toLong(), 2)
        le(p, 10, flags.toLong(), 2)
        le(p, 12, seq[counter], 4)
        le(p, 16, data.size.toLong(), 2)
        data.copyInto(p, 18)
        seq[counter] = (seq[counter] + 1) and 0xFFFFFFFFL
        return p
    }

    private fun sendRewind(type: Int, data: ByteArray, flags: Int = 0) = send(rewind(type, data, flags))

    /** Our DMR ID, the terminal service and the software name. */
    private fun sendKeepAlive() {
        val name = "Omnivox 1.0".encodeToByteArray()
        val d = ByteArray(5 + name.size)
        le(d, 0, id.toLong(), 4)
        d[4] = OPEN_TERMINAL.toByte()
        name.copyInto(d, 5)
        sendRewind(KEEP_ALIVE, d)
    }

    override fun didStart() = sendKeepAlive()

    override fun tick() = sendKeepAlive()

    override fun willStop() = sendRewind(CLOSE, ByteArray(0))

    override fun received(b: ByteArray) {
        if (b.size < 18 || !b.copyOf(8).contentEquals("REWIND01".encodeToByteArray())) return
        val type = (b[8].toInt() and 0xFF) or (b[9].toInt() and 0xFF shl 8)
        val length = (b[16].toInt() and 0xFF) or (b[17].toInt() and 0xFF shl 8)
        val data = b.copyOfRange(18, minOf(b.size, 18 + length))
        when (type) {
            CHALLENGE -> {
                challenges++
                // A wrong password gets no reply, just a new challenge on the next keep-alive.
                if (challenges > 3) {
                    fail("BrandMeister did not accept the password (use the SelfCare hotspot security password)")
                    return
                }
                sendRewind(AUTHENTICATION, DMRLink.digest(data, password))
                state = State.AUTH
            }
            KEEP_ALIVE -> if (state == State.AUTH && privateCall) {
                state = State.RUNNING
                listener.linked("Logged in to BrandMeister; push to talk for a private call to Parrot ($talkgroup)")
            } else if (state == State.AUTH) {
                state = State.SUBSCRIBE
                val d = ByteArray(8)
                le(d, 0, 7, 4)
                le(d, 4, talkgroup, 4)
                sendRewind(SUBSCRIPTION, d)
            }
            SUBSCRIPTION -> if (state == State.SUBSCRIBE) {
                state = State.RUNNING
                listener.linked("Logged in to BrandMeister, listening to TG $talkgroup")
            }
            VOICE_HEADER -> {
                // LC: FLCO, FID, options, destination(3), source(3), CRC(3); repeated 2-3 times per call.
                if (data.size < 9 || inCall) return
                inCall = true
                val dst = (data[3].toInt() and 0xFF shl 16) or (data[4].toInt() and 0xFF shl 8) or (data[5].toInt() and 0xFF)
                val src = (data[6].toInt() and 0xFF shl 16) or (data[7].toInt() and 0xFF shl 8) or (data[8].toInt() and 0xFF)
                val group = (data[0].toInt() and 0x3F) == 0
                listener.talker("ID $src → " + (if (group) "TG " else "") + dst, src)
            }
            VOICE_TERMINATOR -> if (inCall) {
                inCall = false
                listener.talker(null, 0)
            }
            AUDIO_FRAME -> if (data.size == 27) listener.frame(data, 0)
            // Cancelling, report, failure code, embedded data, text: nothing to do.
        }
    }

    /**
     * The engine's DMR bursts (DMRD flags in info): the voice LC header and
     * terminator become the terminal's header and terminator, voice bursts
     * give up their three 72-bit frames.
     */
    override fun send(frame: ByteArray, info: Int) {
        if (state != State.RUNNING || frame.size != 33) return
        if ((info shr 4 and 3) == 2) {
            when (info and 15) {
                1 -> {
                    val lc = DMRCodec.groupVoiceLC(talkgroup, id.toLong())
                    if (privateCall) lc[0] = 3               // FLCO: unit to unit voice
                    sendRewind(VOICE_HEADER, DMRCodec.cat(lc, ByteArray(3)), REAL_TIME)
                }
                2 -> sendRewind(VOICE_TERMINATOR, ByteArray(0), REAL_TIME)
            }
            return
        }
        val bits = FrameEngine.unpack(frame, 0, 33)
        val voice = DMRCodec.cat(DMRCodec.slice(bits, 0, 108), DMRCodec.slice(bits, 156, 264))
        sendRewind(AUDIO_FRAME, FrameEngine.pack(voice), REAL_TIME)
    }

    companion object {
        const val KEEP_ALIVE = 0x0000
        const val CLOSE = 0x0001
        const val CHALLENGE = 0x0002
        const val AUTHENTICATION = 0x0003
        const val REPORT = 0x0100
        const val SUBSCRIPTION = 0x0901
        const val CANCELLING = 0x0902
        const val VOICE_HEADER = 0x0911
        const val VOICE_TERMINATOR = 0x0912
        const val AUDIO_FRAME = 0x0920
        const val EMBEDDED_DATA = 0x0927
        const val FAILURE_CODE = 0x0929
        const val MESSAGE_TEXT = 0x0a10
        private const val OPEN_TERMINAL = 0x21
        private const val REAL_TIME = 0x0001
        /** BrandMeister's Parrot: a private call, answered with a private call to our ID. */
        const val PARROT = 9990L
        const val PORT = 54006

        private fun le(p: ByteArray, off: Int, v: Long, n: Int) {
            for (i in 0 until n) p[off + i] = (v shr (8 * i)).toByte()
        }
    }
}
