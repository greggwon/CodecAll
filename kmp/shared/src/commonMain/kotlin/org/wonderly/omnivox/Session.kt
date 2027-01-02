package org.wonderly.omnivox

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.TimeSource
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.wonderly.omnivox.audio.LevelStats
import org.wonderly.omnivox.audio.MicInput
import org.wonderly.omnivox.audio.Player
import org.wonderly.omnivox.audio.rmsDBFS
import org.wonderly.omnivox.lookup.P25Hosts
import org.wonderly.omnivox.lookup.RadioIDs
import org.wonderly.omnivox.qrz.Qrz
import org.wonderly.omnivox.qrz.QrzStation
import org.wonderly.omnivox.net.BMTerminalLink
import org.wonderly.omnivox.net.DMREngine
import org.wonderly.omnivox.net.DMRLink
import org.wonderly.omnivox.net.DSTAREngine
import org.wonderly.omnivox.net.DStarLink
import org.wonderly.omnivox.net.EchoLinkDirectory
import org.wonderly.omnivox.net.EchoLinkEngine
import org.wonderly.omnivox.net.EchoLinkLink
import org.wonderly.omnivox.net.FrameEngine
import org.wonderly.omnivox.net.Link
import org.wonderly.omnivox.net.NXDNEngine
import org.wonderly.omnivox.net.NXDNLink
import org.wonderly.omnivox.net.P25Engine
import org.wonderly.omnivox.net.P25Link
import org.wonderly.omnivox.net.YSFEngine
import org.wonderly.omnivox.net.YSFLink

/** The longest transmission. */
const val MAX_SECONDS = 180

/** Transmissions kept in Last Heard. */
const val LAST_HEARD = 25

/** Someone talking, or who talked: what the link said and what radioid.net knows. */
class Talker(val who: String, val id: Int, val at: String) {
    var user by mutableStateOf<RadioIDs.User?>(null)
    /** QRZ.com's record, once looked up (at most once per callsign per run). */
    var qrz by mutableStateOf<QrzStation?>(null)

    /** The talker's callsign: from the radio ID lookup, or the first word the network gave. */
    val callsign: String?
        get() = user?.callsign ?: if (id != 0) null else who.trim().substringBefore(' ').uppercase().takeIf { w ->
            w.length in 3..12 && w.any(Char::isDigit) && w.any(Char::isLetter) && w.all { it.isLetterOrDigit() || it == '/' || it == '-' }
        }?.substringBefore('-')

    /** Looks the talker up on QRZ.com (cached per run). */
    fun lookUpQrz() {
        val c = callsign ?: return
        if (qrz == null) Qrz.lookup(c) { qrz = it }
    }
    var seconds by mutableStateOf(0)
    val started = TimeSource.Monotonic.markNow()
    /** The transmission's audio levels, for the Last Heard level picture. */
    val levels = LevelStats()
}

/**
 * One channel's live connection: Link + FrameEngine -> decoder -> Player.
 * Main thread; the state is Compose state, so screens follow it.
 */
class Session(val channel: Channel, val station: Station, private val password: String = "") {
    enum class Status { CONNECTING, CONNECTED, DISCONNECTED, FAILED }

    var status by mutableStateOf(Status.CONNECTING)
        private set
    var statusText by mutableStateOf("Connecting…")
        private set
    var talker by mutableStateOf<Talker?>(null)
        private set
    /** Newest first. */
    val lastHeard = mutableStateListOf<Talker>()
    var packets by mutableStateOf(0)
        private set
    var decodedFrames by mutableStateOf(0)
        private set
    var concealedFrames by mutableStateOf(0)
        private set
    var audioError by mutableStateOf<String?>(null)
        private set
    var transmitting by mutableStateOf(false)
        private set
    /** Why the last transmission did not start or stopped early, or null. */
    var txError by mutableStateOf<String?>(null)
        private set
    /** The microphone while transmitting (its level meter). */
    var mic by mutableStateOf<MicInput?>(null)
        private set
    var txStarted by mutableStateOf<TimeSource.Monotonic.ValueTimeMark?>(null)
        private set
    /**
     * Levels of the current transmission, or the last one once it ends, on
     * the same scale as each received one's [Talker.levels], so your own
     * level can be compared with the stations heard.
     */
    var txLevels by mutableStateOf<LevelStats?>(null)
        private set
    private var txEncoder: VoiceEncoder? = null

    private var link: Link? = null
    private var engine: FrameEngine? = null
    private var decoder: VoiceDecoder? = null
    private val player = Player()
    private val scope = MainScope()
    // Counters at the current talker's start, so each over is logged on its own.
    private var overDecoded = 0
    private var overConcealed = 0

    /** Level of the received audio being heard now, in dBFS, for the AF meter. */
    fun heardLevelDBFS(): Float = player.heardLevelDBFS()

    val isActive get() = status == Status.CONNECTING || status == Status.CONNECTED

    /** The engine's note on voice it cannot play faithfully yet (read with packets, which change with each frame). */
    val voiceNote: String? get() = if (packets >= 0) engine?.note else null

    val canTransmit get() = status == Status.CONNECTED && engine?.canTransmit == true && Qrz.authorizes(station.callsign)

    /** What is still needed before it can transmit, when connected: the network's needs, then QRZ's. */
    val txNeeds: String?
        get() {
            if (status != Status.CONNECTED) return null
            engine?.takeIf { !it.canTransmit }?.let { return it.txNeeds }
            return Qrz.txNeeds(station.callsign)
        }

    fun connect() {
        scope.launch {
            try {
                open()
            } catch (e: IllegalArgumentException) {
                fail(e.message ?: "Cannot connect")
            }
        }
    }

    private suspend fun open() {
        val c = channel
        when (c.protocol) {
            Protocol.P25 -> {
                val tg = c.id.trim().toIntOrNull() ?: throw IllegalArgumentException("Enter a valid reflector number")
                var host = c.host
                var port = c.port
                if (host.isBlank()) {
                    statusText = "Finding reflector $tg…"
                    val h = P25Hosts.lookup(tg) ?: throw IllegalArgumentException("Reflector $tg is not in the Pi-Star P25 list; set its host and port.")
                    host = h.host
                    port = h.port
                }
                engine = P25Engine(tg, station.dmrID.toInt())
                link = P25Link(host, port, station.callsign)
            }
            Protocol.YSF -> {
                engine = YSFEngine()
                link = YSFLink(c.host, c.port, station.callsign)
            }
            Protocol.NXDN -> {
                val tg = c.id.trim().toIntOrNull()?.takeIf { it in 1..65535 }
                    ?: throw IllegalArgumentException("Enter a valid NXDN talkgroup (1-65535)")
                engine = NXDNEngine(station.nxdnID.toInt(), tg)
                link = NXDNLink(c.host, c.port, station.callsign, tg, station.nxdnID.toInt())
            }
            Protocol.DMR -> {
                val id = station.dmrID.toInt()
                if (id <= 0) throw IllegalArgumentException("Set your DMR ID in Settings")
                engine = DMREngine(c.talkgroup)
                link = if (c.port == BMTerminalLink.PORT) BMTerminalLink(c.host, c.port, id, password, c.talkgroup)
                else DMRLink(c.host, c.port, id, password, station.callsign, c.talkgroup)
            }
            Protocol.DSTAR -> {
                val m = c.module.trim().uppercase().firstOrNull()?.takeIf { it in 'A'..'Z' }
                    ?: throw IllegalArgumentException("Enter a module letter (A-Z)")
                engine = DSTAREngine()
                // Port 20001 is DPlus (REF), with the trust's auth step; others DExtra.
                link = DStarLink(c.host, c.port, station.callsign, c.id.trim(), m)
            }
            Protocol.ECHOLINK -> {
                engine = EchoLinkEngine()
                link = EchoLinkLink(EchoLinkDirectory.Account(c.host, station.callsign, password, station.location), c.id.trim())
            }
        }
        val e = engine!!
        decoder = Codecs.decoder(e.vocoder)
            ?: throw IllegalArgumentException("This build has no \"${e.vocoder}\" codec")
        val l = link!!
        l.listener = object : Link.Listener {
            override fun linked(what: String) {
                status = Status.CONNECTED
                statusText = what
            }

            override fun failed(why: String) = fail(why)

            override fun progress(what: String) {
                statusText = what
            }

            override fun packet() {
                packets++
            }

            override fun talker(who: String?, id: Int) = heard(who, id)

            override fun frame(frame: ByteArray, info: Int) = received(frame, info)
        }
        statusText = "Connecting to $host…"
        player.start { audioError = it }
        l.start()
    }

    private val host get() = link?.host ?: channel.host

    fun disconnect() {
        stopTransmit()
        link?.stop()
        teardown()
        status = Status.DISCONNECTED
        statusText = "Disconnected"
    }

    private fun fail(why: String) {
        stopTransmit()
        link?.stop()
        teardown()
        status = Status.FAILED
        statusText = why
    }

    private fun teardown() {
        heard(null, 0)
        link = null
        engine = null
        player.stop()
        decoder?.close()
        decoder = null
    }

    private fun heard(who: String?, id: Int) {
        talker?.let { t ->
            t.seconds = t.started.elapsedNow().inWholeSeconds.toInt()
            t.levels.finish()
            val name = t.user?.let { "${it.callsign} ${it.name} · " } ?: ""
            println("${clockTime()} $name${t.who} ended: ${decodedFrames - overDecoded} decoded, " +
                "${concealedFrames - overConcealed} concealed")
        }
        overDecoded = decodedFrames
        overConcealed = concealedFrames
        if (who == null) {
            talker = null
            return
        }
        println("${clockTime()} talker: $who")
        val t = Talker(who, id, clockTime())
        talker = t
        lastHeard.add(0, t)
        while (lastHeard.size > LAST_HEARD) lastHeard.removeAt(lastHeard.size - 1)
        // NXDN's IDs are a plan of their own; DMR and P25 share DMR IDs.
        val ids = if (channel.protocol == Protocol.NXDN) RadioIDs.NXDN else RadioIDs.DMR
        if (id != 0) ids.lookup(id) { t.user = it; t.lookUpQrz() } else t.lookUpQrz()
    }

    /** PTT pressed: microphone -> encoder -> engine -> link until stopTransmit(). */
    fun startTransmit() {
        if (!canTransmit || transmitting) return
        if (!MicPermission.granted()) {
            MicPermission.request()
            txError = "Allow microphone access, then press again."
            return
        }
        val e = engine ?: return
        val l = link ?: return
        val enc = Codecs.encoder(e.vocoder) ?: run {
            txError = "This build has no \"${e.vocoder}\" encoder"
            return
        }
        val bits = ByteArray(maxOf(enc.frameBits, 1))
        txError = null
        txEncoder = enc
        transmitting = true
        txStarted = TimeSource.Monotonic.markNow()
        val levels = LevelStats()
        txLevels = levels
        for (f in e.begin(station.callsign, station.dmrID)) l.send(f.bytes, f.info)
        var frames = 0
        // Capture thread: the microphone paces the frames, one per 20 ms.
        val m = MicInput(enc.frameSamples) { pcm ->
            val db = rmsDBFS(pcm)
            scope.launch { levels.add(db) }
            enc.encode(pcm, bits)
            for (f in e.encode(bits.copyOf())) l.send(f.bytes, f.info)
            if (++frames * enc.frameSamples >= MAX_SECONDS * 8000) {
                scope.launch {
                    stopTransmit()
                    txError = "Transmit stops after ${MAX_SECONDS / 60} minutes."
                }
            }
        }
        mic = m
        println("${clockTime()} transmitting as ${station.callsign}")
        m.start { why ->
            if (mic === m) {
                txError = why
                transmitting = false
                mic = null
                txStarted = null
                txEncoder = null
                enc.close()
            }
        }
    }

    /** PTT released: the last frames, then the terminator. */
    fun stopTransmit() {
        if (!transmitting) return
        transmitting = false
        val m = mic
        val enc = txEncoder
        val e = engine
        val l = link
        mic = null
        txEncoder = null
        txStarted?.let { println("${clockTime()} transmitted ${it.elapsedNow().inWholeSeconds} s") }
        txStarted = null
        val levels = txLevels
        scope.launch {
            m?.stop()
            levels?.finish() // after the last frames' levels, queued before stop() returned
            enc?.close()
            if (e != null && l != null) for (f in e.end()) l.send(f.bytes, f.info)
        }
    }

    private fun received(frame: ByteArray, info: Int) {
        val e = engine ?: return
        val d = decoder ?: return
        for (bits in e.process(frame, info)) {
            val pcm = ShortArray(d.frameSamples)
            if (d.decode(bits, pcm) < 0) concealedFrames++
            decodedFrames++
            talker?.levels?.add(pcm)
            player.play(pcm)
        }
    }
}
