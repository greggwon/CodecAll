package org.wonderly.omnivox

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.wonderly.omnivox.net.EchoLinkDirectory
import org.wonderly.omnivox.net.EchoLinkPresence

/** The app's model: the channels, who we are, and the one live session. Main thread. */
class AppState {
    val channels = mutableStateListOf<Channel>().apply {
        addAll(Channel.load() ?: listOf(Channel.presets.first().second))
    }
    var station by mutableStateOf(Station.load())
        private set
    var selected by mutableStateOf<Channel?>(channels.firstOrNull())
    /** Only one channel is connected at a time. */
    var session by mutableStateOf<Session?>(null)
        private set

    /**
     * DMR hotspot and EchoLink passwords, by channel, from the system's
     * password store (Secrets). Each is filed under its network, host and
     * port, so it is only ever sent to the server it was entered for.
     */
    private val passwords = mutableStateMapOf<Long, String>()

    private fun secretAccount(c: Channel) = "${c.protocol.name}:${c.host.lowercase()}:${c.port}"

    fun password(c: Channel): String {
        if (!c.protocol.needsPassword) return ""
        passwords[c.key]?.let { return it }
        val saved = Secrets.get(secretAccount(c)) ?: ""
        if (saved.isNotEmpty()) passwords[c.key] = saved
        return saved
    }

    fun setPassword(c: Channel, password: String) {
        if (!c.protocol.needsPassword) return
        if (password.isEmpty()) passwords.remove(c.key) else passwords[c.key] = password
        Secrets.put(secretAccount(c), password.ifEmpty { null })
        syncEchoLink()
    }

    private val echoLinkListed = HashSet<Long>()

    /**
     * While an EchoLink channel has its password, our account stays logged
     * in to the directory, so stations accept connections from it.
     */
    private fun syncEchoLink() {
        val now = HashSet<Long>()
        if (station.callsign.isNotBlank()) {
            for (c in channels) {
                if (c.protocol != Protocol.ECHOLINK) continue
                val pw = password(c)
                if (pw.isEmpty()) continue
                EchoLinkPresence.register(c.key, EchoLinkDirectory.Account(c.host, station.callsign, pw, station.location))
                now.add(c.key)
            }
        }
        for (gone in echoLinkListed - now) EchoLinkPresence.unregister(gone)
        echoLinkListed.clear()
        echoLinkListed.addAll(now)
    }

    /** The app is closing: disconnect and log off the EchoLink directory. */
    fun shutdown() {
        disconnect()
        for (k in echoLinkListed) EchoLinkPresence.unregister(k)
        echoLinkListed.clear()
    }

    init {
        syncEchoLink()
        org.wonderly.omnivox.qrz.Qrz.start()
    }

    fun sessionFor(c: Channel): Session? = session?.takeIf { it.channel.key == c.key }

    /** Why c cannot connect, or null. */
    fun cannotConnect(c: Channel): String? = when {
        !c.protocol.ported -> "${c.protocol.label} is coming to this app soon."
        station.callsign.isBlank() -> "Set your callsign in Settings first."
        c.protocol == Protocol.DMR && station.dmrID == 0L -> "Set your DMR ID in Settings first."
        c.protocol.needsPassword && password(c).isEmpty() ->
            "Enter the ${if (c.protocol == Protocol.DMR) "hotspot" else "EchoLink"} password: Edit channel."
        else -> null
    }

    fun connect(c: Channel) {
        if (cannotConnect(c) != null) return
        session?.disconnect()
        session = Session(c, station, password(c)).also { it.connect() }
    }

    fun disconnect() {
        session?.disconnect()
    }

    fun updateStation(s: Station) {
        station = s
        s.save()
        syncEchoLink()
    }

    fun add(c: Channel) {
        channels.add(c)
        selected = c
        Channel.save(channels)
    }

    fun replace(old: Channel, new: Channel) {
        val i = channels.indexOfFirst { it.key == old.key }
        if (i < 0) return
        channels[i] = new
        if (selected?.key == old.key) selected = new
        Channel.save(channels)
        syncEchoLink()
    }

    fun remove(c: Channel) {
        if (sessionFor(c) != null) disconnect()
        channels.removeAll { it.key == c.key }
        passwords.remove(c.key)
        // Another channel may use the same server's password.
        if (channels.none { it.protocol == c.protocol && it.host.equals(c.host, true) && it.port == c.port }) {
            Secrets.put(secretAccount(c), null)
        }
        syncEchoLink()
        if (selected?.key == c.key) selected = channels.firstOrNull()
        Channel.save(channels)
    }
}
