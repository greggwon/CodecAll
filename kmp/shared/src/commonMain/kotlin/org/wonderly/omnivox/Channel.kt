package org.wonderly.omnivox

/**
 * One network target: the protocol, its ID (reflector, talkgroup, station),
 * host and port, and the fields that belong to one network each. Who we
 * are (callsign, radio IDs) is the Station, shared by every channel.
 */
data class Channel(
    val protocol: Protocol,
    val id: String,
    val host: String = protocol.defaultHost,
    val port: Int = protocol.defaultPort,
    /** DMR: the talkgroup. */
    val talkgroup: Long = 0,
    /** D-STAR: the reflector module. */
    val module: String = "A",
    /** Shown instead of the generated name when not empty ("Kansas City Wide"). */
    val title: String = "",
    /** Distinguishes channels that are otherwise alike. */
    val key: Long = nextKey(),
) {
    /** "P25 31313", "DMR 313136", "XRF458 A". */
    val name: String
        get() = when (protocol) {
            Protocol.DMR -> "DMR $talkgroup"
            Protocol.DSTAR -> "$id $module"
            else -> "${protocol.label} $id"
        }

    /** One line of the saved channel list. */
    internal fun encode(): String =
        listOf(protocol.name, id, host, port, talkgroup, module, title).joinToString("\t") { it.toString().replace('\t', ' ') }

    companion object {
        private var keys = 0L
        private fun nextKey() = ++keys

        internal fun decode(line: String): Channel? {
            val f = line.split('\t')
            if (f.size < 7) return null
            val p = Protocol.entries.firstOrNull { it.name == f[0] } ?: return null
            return Channel(p, f[1], f[2], f[3].toIntOrNull() ?: p.defaultPort, f[4].toLongOrNull() ?: 0, f[5], f[6])
        }

        fun load(): List<Channel>? = Store.get("channels")?.lines()?.mapNotNull { decode(it) }

        fun save(channels: List<Channel>) = Store.put("channels", channels.joinToString("\n") { it.encode() })

        /** The Add menu. */
        val presets: List<Pair<String, Channel>> = listOf(
            "P25 31313 · Kansas City Wide" to Channel(Protocol.P25, "31313", title = "Kansas City Wide"),
            "P25 10200 · North America" to Channel(Protocol.P25, "10200", host = "", title = "North America"),
            "P25 10100 · World Wide" to Channel(Protocol.P25, "10100", host = "", title = "World Wide"),
            "NXDN 31313 · Kansas City Wide" to Channel(Protocol.NXDN, "31313", title = "Kansas City Wide"),
            "YSF US-KCWide · Kansas City Wide" to Channel(Protocol.YSF, "32453", "76.196.111.155", 42000, title = "Kansas City Wide"),
            "YSF DE-Parrot · echo test" to Channel(Protocol.YSF, "99999", "207.180.235.10", 42020, title = "YSF Parrot"),
            "YSF US-PA Parrot · echo test" to Channel(Protocol.YSF, "22022", "24.229.253.31", 42101, title = "YSF Parrot (US)"),
            "DMR BrandMeister TG 313136 · Kansas City Wide" to Channel(Protocol.DMR, "", "3104.master.brandmeister.network", 54006, talkgroup = 313136, title = "Kansas City Wide"),
            "DMR BrandMeister Parrot (TG 9990)" to Channel(Protocol.DMR, "", "3104.master.brandmeister.network", 54006, talkgroup = 9990, title = "BrandMeister Parrot"),
            "DMR TGIF (talkgroup from TGIF Self Care)" to Channel(Protocol.DMR, "", "tgif.network", 62031, title = "TGIF"),
            "DMR XLX458 TG 4001 · Kansas City Wide" to Channel(Protocol.DMR, "", "136.35.141.187", 62030, talkgroup = 4001, title = "XLX458"),
            "D-STAR XRF458 A · Kansas City Wide" to Channel(Protocol.DSTAR, "XRF458", "136.35.141.187", 30001, module = "A", title = "Kansas City Wide"),
            "D-STAR XLX245 Z · Japan" to Channel(Protocol.DSTAR, "XLX245", "153.171.107.170", 30001, module = "Z", title = "Japan"),
            "D-STAR XLX301 C · Canberra" to Channel(Protocol.DSTAR, "XLX301", "44.32.9.156", 30001, module = "C", title = "Canberra"),
            "EchoLink *ECHOTEST* · echo test" to Channel(Protocol.ECHOLINK, "*ECHOTEST*", title = "EchoLink test"),
            "EchoLink W0FH-L" to Channel(Protocol.ECHOLINK, "W0FH-L"),
        )
    }
}

/** Who we are on the air, for every channel. */
data class Station(
    val callsign: String = "",
    /** DMR ID: DMR's login, and the source ID P25 transmits. */
    val dmrID: Long = 0,
    val nxdnID: Long = 0,
    /** EchoLink: our location in the station list. */
    val location: String = "",
) {
    fun save() {
        Store.put("callsign", callsign)
        Store.put("dmrID", dmrID.toString())
        Store.put("nxdnID", nxdnID.toString())
        Store.put("location", location)
    }

    companion object {
        fun load() = Station(
            Store.get("callsign") ?: "",
            Store.get("dmrID")?.toLongOrNull() ?: 0,
            Store.get("nxdnID")?.toLongOrNull() ?: 0,
            Store.get("location") ?: "",
        )
    }
}
