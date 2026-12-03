package org.wonderly.omnivox.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.wonderly.omnivox.UdpSocket
import org.wonderly.omnivox.localNow

/**
 * EchoLink audio: each RTP payload is whole 33-byte GSM 06.10 frames
 * (RFC 3551 packing, first nibble 0xD), decoded by the vocals "gsm" mode.
 * TX packs four frames (80 ms) per packet; a partial packet at the end is
 * dropped.
 */
class EchoLinkEngine : FrameEngine {
    override val vocoder = "gsm"
    override var rejected = 0
        private set
    private var pending = ByteArray(0)

    override fun process(frame: ByteArray, info: Int): List<ByteArray> {
        if (frame.size % 33 != 0) {
            rejected++
            return emptyList()
        }
        val out = ArrayList<ByteArray>()
        for (o in frame.indices step 33) {
            if ((frame[o].toInt() and 0xFF) shr 4 != 0xD) {
                rejected++
                continue
            }
            out.add(FrameEngine.unpack(frame, o, 33))
        }
        return out
    }

    override val canTransmit get() = true

    override fun begin(callsign: String, id: Long): List<FrameEngine.RadioFrame> {
        pending = ByteArray(0)
        return emptyList()
    }

    override fun encode(vocoderFrame: ByteArray): List<FrameEngine.RadioFrame> {
        pending += FrameEngine.pack(vocoderFrame)
        if (pending.size < 4 * 33) return emptyList()
        val p = pending
        pending = ByteArray(0)
        return listOf(FrameEngine.RadioFrame(p, 0))
    }

    override fun end(): List<FrameEngine.RadioFrame> {
        pending = ByteArray(0)
        return emptyList()
    }
}

/**
 * Connection to one EchoLink station, node or conference: directory
 * login (port trigger, account check), station lookup, then SDES every
 * 8 s and GSM audio both ways until Disconnect sends BYE.
 *   5199  RTCP: RR + SDES every 8 s; the station answers with its own
 *         SDES (that is the link); RR + BYE to disconnect.
 *   5198  audio: C0 03 + sequence(2) + 8 zero bytes + four 33-byte GSM
 *         frames (80 ms); "oNDATA" + text: station information.
 * Both UDP ports are bound locally to the same numbers, as EchoLink
 * requires (another EchoLink program running holds them). It runs its
 * own two sockets rather than the base class's one: receive loops on
 * Dispatchers.IO, handling on the main thread, sends through a queue off it.
 */
class EchoLinkLink(private val account: EchoLinkDirectory.Account, destination: String) :
    Link(account.server, EchoLinkDirectory.PORT) {
    private val destination = destination.trim().uppercase()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outgoing = Channel<Pair<UdpSocket, ByteArray>>(Channel.UNLIMITED)
    private var data: UdpSocket? = null
    private var control: UdpSocket? = null
    private var hang: Job? = null
    private var linked = false
    private var receiving = false
    private var remoteName = this.destination
    private var txSeq = 0
    private var sdesTries = 0
    private var heard5198 = 0
    private var station: EchoLinkDirectory.Station? = null

    override fun start() {
        listener.progress("Logging in to the EchoLink directory (TCP 5200)…")
        EchoLinkPresence.login(account, true) { r ->
            if (stopped) return@login
            if (r.error != null || r.server == null) {
                fail(r.error ?: "Directory login failed")
                return@login
            }
            // The list comes from the server that took the login: the
            // rotating name could reach one that has not heard of it.
            listener.progress("Directory login OK (${r.server}); looking up $destination…")
            scope.launch {
                val st = try {
                    withContext(Dispatchers.IO) { EchoLinkDirectory.stations(r.server) }
                        .firstOrNull { it.callsign.uppercase() == destination || it.node == destination }
                } catch (e: Exception) {
                    fail(e.message ?: e.toString())
                    return@launch
                }
                if (stopped) return@launch
                if (st == null) fail("$destination is not logged in to EchoLink") else open(st)
            }
        }
    }

    private fun open(st: EchoLinkDirectory.Station) {
        println("EchoLink ${st.callsign} (node ${st.node}) at ${st.ip}: ${st.info}")
        remoteName = st.callsign
        station = st
        EchoLinkPresence.setBusy(account.callsign, true)
        scope.launch {
            val c = UdpSocket()
            val d = UdpSocket()
            try {
                withContext(Dispatchers.IO) {
                    c.connect(st.ip, CONTROL_PORT, CONTROL_PORT)
                    d.connect(st.ip, DATA_PORT, DATA_PORT)
                }
            } catch (e: Exception) {
                c.close()
                d.close()
                fail("Network error: ${e.message}. Is another EchoLink program running?")
                return@launch
            }
            if (stopped) {
                c.close()
                d.close()
                return@launch
            }
            control = c
            data = d
            // The send queue closes both sockets once stop() has queued the BYE.
            io.launch {
                for ((s, b) in outgoing) {
                    try {
                        s.send(b)
                    } catch (e: Exception) {
                        println("EchoLink send failed: ${e.message}")
                    }
                }
                c.close()
                d.close()
            }
            receive(c, true)
            receive(d, false)
            sendSDES()
            launch {
                while (isActive) {
                    delay(8000)
                    sendSDES()
                }
            }
        }
    }

    private fun receive(s: UdpSocket, isControl: Boolean) {
        io.launch {
            val buf = ByteArray(2048)
            while (isActive) {
                val n = try {
                    s.receive(buf)
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        if (!stopped) fail("Network error: UDP ${if (isControl) CONTROL_PORT else DATA_PORT}: ${e.message}")
                    }
                    break
                }
                if (n <= 0) continue
                val b = buf.copyOf(n)
                withContext(Dispatchers.Main) {
                    if (!stopped) {
                        if (isControl) controlPacket(b) else dataPacket(b)
                    }
                }
            }
        }
    }

    private fun send(s: UdpSocket?, b: ByteArray) {
        if (s != null) outgoing.trySend(s to b)
    }

    /**
     * Our info text on the audio port, as Javecho sends on connecting
     * ("oNDATACONF" + "Station CALL\r\rNAME\rQTH\r\r" + info). Being outbound
     * on UDP 5198, it also opens the router's NAT mapping for the audio
     * coming back, which nothing else we send would do until we transmit.
     */
    private fun sendInfo() {
        val text = "Station ${account.callsign.uppercase()}\r\r\r${account.location}\r\rOmnivox"
        send(data, ("oNDATACONF$text").encodeToByteArray())
    }

    private fun sendSDES() {
        send(control, EchoLinkRTCP.sdes(account.callsign, "", "Omnivox"))
        val st = station
        if (linked || st == null) return
        sdesTries++
        val to = "${st.callsign} (node ${st.node}, ${st.ip})"
        // The station answers station info with its own; no answer means the
        // UDP ports are not getting through. Keep sending until a reply or Disconnect.
        if (sdesTries == 1) {
            listener.progress("Calling $to: sent station info to UDP 5199, waiting for its reply…")
        } else {
            listener.progress(
                "Port check failing: no station-info reply from $to after $sdesTries tries. " +
                    "UDP 5198/5199 is not getting through to this device; check the router's port " +
                    "forwarding (or port triggering). Still trying every 8 s."
            )
        }
    }

    /** The connected status line: which UDP ports have carried traffic. */
    private fun connectedText(): String {
        val audio = if (heard5198 > 0) "UDP 5198 audio arriving"
        else "UDP 5198: nothing received yet (no one has talked, or the router is blocking it)"
        return "Connected to $remoteName. UDP 5199 replies arriving; $audio"
    }

    override fun stop() {
        if (stopped) return
        hang?.cancel()
        val c = control
        if (c != null) {
            val now = localNow()
            send(c, EchoLinkRTCP.bye(MONTHS[now.month - 1] + now.year))
            EchoLinkPresence.setBusy(account.callsign, false)
        }
        outgoing.close()
        super.stop() // marks stopped; cancels the timers
    }

    private fun controlPacket(b: ByteArray) {
        listener.packet()
        val p = EchoLinkRTCP.parse(b)
        if (p.bye) {
            fail("$remoteName disconnected")
        } else if (p.isSDES && !linked) {
            linked = true
            val name = p.items[2]
            if (name != null && name.isNotBlank()) remoteName = name.trim().split(Regex("\\s+")).joinToString(" ")
            listener.linked(connectedText())
            sendInfo()
        }
    }

    internal fun dataPacket(b: ByteArray) {
        listener.packet()
        heard5198++
        if (heard5198 == 1 && linked) listener.linked(connectedText())
        if (b.size >= 6 && b[0] == 'o'.code.toByte() && b[1] == 'N'.code.toByte()) {
            var end = 6
            while (end < b.size && b[end].toInt() != 0) end++
            val text = b.decodeToString(6, end).replace('\r', '\n').trim()
            if (text.isNotEmpty()) println("EchoLink info from $remoteName: ${text.replace('\n', ' ')}")
            return
        }
        if (b.size < 12 + 33 || (b[0].toInt() and 0xFF) != 0xC0) return
        val frames = (b.size - 12) / 33
        val off = b.size - frames * 33
        if (!receiving) {
            receiving = true
            listener.talker(remoteName, 0)
        }
        hang?.cancel()
        hang = scope.launch {
            delay(RECEIVE_HANG_MS.toLong())
            if (receiving) {
                receiving = false
                listener.talker(null, 0)
            }
        }
        listener.frame(b.copyOfRange(off, b.size), 0)
    }

    /** TX: the frame is four 33-byte GSM frames. */
    override fun send(frame: ByteArray, info: Int) {
        if (!linked || frame.isEmpty() || data == null) return
        send(data, audioPacket(txSeq, frame))
        txSeq = (txSeq + 1) and 0xFFFF
    }

    override fun received(b: ByteArray) {}

    companion object {
        const val DATA_PORT = 5198
        const val CONTROL_PORT = 5199
        /** Audio gap that ends a received transmission (Javecho's receive hang), ms. */
        const val RECEIVE_HANG_MS = 1200
        private val MONTHS = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

        /** The RTP audio packet for four GSM frames. */
        fun audioPacket(seq: Int, gsm: ByteArray): ByteArray {
            val p = ByteArray(12 + gsm.size)
            p[0] = 0xC0.toByte()
            p[1] = 0x03
            p[2] = (seq shr 8).toByte()
            p[3] = seq.toByte()
            gsm.copyInto(p, 12)
            return p
        }
    }
}
