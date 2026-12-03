package org.wonderly.omnivox.net

import org.wonderly.omnivox.LocalNow
import org.wonderly.omnivox.inflate
import org.wonderly.omnivox.localNow
import org.wonderly.omnivox.tcpExchange

/**
 * EchoLink directory (TCP 5200, one request per connection), protocol
 * facts from the user's Javecho, which follows the Windows client and
 * theBridge. servers.echolink.org rotates its A/AAAA records, so each
 * request resolves it again, except that a Connect fetches the list from
 * the address that took its login:
 *   login   "l" + call + AC AC + password + CR + "ONLINE"|"BUSY" + version
 *           + "(HH:mm)" + CR + location + CR  ->  "OK"
 *   logoff  the same with "OFF-V" + version in place of the status
 *   list    "S"  ->  4-byte length (little-endian) + zlib stream:
 *           "@@@", count, then per station call, info, node number, IP
 *           (one line each), "+++". Only for a logged-in address.
 * The calls block: run them off the main thread. The password is never
 * logged.
 */
object EchoLinkDirectory {
    const val PORT = 5200
    const val VERSION = "1.0C"

    /** One directory account (an EchoLink channel's login). */
    class Account(server: String, callsign: String, val password: String, val location: String) {
        val server = server.ifEmpty { "servers.echolink.org" }
        val callsign = callsign.trim()

        fun key() = callsign.uppercase()

        override fun equals(other: Any?) = other is Account && server == other.server && callsign == other.callsign &&
            password == other.password && location == other.location

        override fun hashCode() = (server + callsign + location).hashCode() * 31 + password.hashCode()

        // No password in logs.
        override fun toString() = "Account($callsign@$server)"
    }

    class Station(val callsign: String, val info: String, val node: String, val ip: String)

    class DirectoryException(message: String) : Exception(message)

    /** The reply, and the address of the server that gave it. */
    class Reply(val data: ByteArray, val server: String)

    fun exchange(server: String, request: ByteArray): Reply {
        val r = tcpExchange(server, PORT, request, 15000, 20000)
        return Reply(r.data, r.address)
    }

    /** The login (or logoff) request. Javecho's clock format, HH:mm. */
    fun loginRequest(a: Account, status: String, now: LocalNow): ByteArray {
        val time = now.hour.toString().padStart(2, '0') + ":" + now.minute.toString().padStart(2, '0')
        val location = a.location.trim()
        return ("l" + a.callsign.uppercase()).encodeToByteArray() + byteArrayOf(0xAC.toByte(), 0xAC.toByte()) +
            a.password.encodeToByteArray() + byteArrayOf(0x0D) +
            (status + "(" + time + ")\r" + location.ifEmpty { "Omnivox" } + "\r").encodeToByteArray()
    }

    /** Logs in as ONLINE or BUSY; returns the address of the server that answered "OK". */
    fun login(a: Account, busy: Boolean): String {
        val r = exchange(a.server, loginRequest(a, (if (busy) "BUSY" else "ONLINE") + VERSION, localNow()))
        println("EchoLink ${a.server} (${r.server}): login ${a.key()}" + if (busy) " BUSY" else " ONLINE")
        if (r.data.size >= 2 && r.data[0] == 'O'.code.toByte() && r.data[1] == 'K'.code.toByte()) return r.server
        val text = r.data.decodeToString(0, minOf(80, r.data.size)).trim()
        throw DirectoryException("Directory login refused" + if (text.isEmpty()) "" else ": $text")
    }

    fun logoff(a: Account) {
        try {
            exchange(a.server, loginRequest(a, "OFF-V$VERSION", localNow()))
            println("EchoLink ${a.server}: logoff ${a.key()}")
        } catch (e: Exception) {
            println("EchoLink ${a.server}: logoff failed: ${e.message}")
        }
    }

    /** The station list (log in first: a logged-out address gets a "NOT LOGGED IN" message list). */
    fun stations(server: String): List<Station> = parseList(exchange(server, byteArrayOf('S'.code.toByte())).data)

    fun parseList(b: ByteArray): List<Station> {
        val text = if (b.size >= 3 && b[0] == '@'.code.toByte() && b[1] == '@'.code.toByte() && b[2] == '@'.code.toByte()) {
            b.decodeToString()
        } else {
            // 4-byte length, then a zlib stream (2-byte header + deflate).
            if (b.size <= 6) throw DirectoryException("Short station list")
            val size = (b[0].toLong() and 0xFF) or (b[1].toLong() and 0xFF shl 8) or
                (b[2].toLong() and 0xFF shl 16) or (b[3].toLong() and 0xFF shl 24)
            if (size <= 0 || size >= 64 shl 20) throw DirectoryException("Bad station list length")
            val out = inflate(b, 4, b.size - 4, size.toInt())
            if (out == null || out.isEmpty()) throw DirectoryException("Station list did not decompress")
            out.decodeToString()
        }
        var lines = text.split("\n").map { it.replace("\r", "") }
        if (lines.size < 2 || lines[0] != "@@@") throw DirectoryException("Unexpected station list")
        val count = lines[1].trim().toIntOrNull() ?: throw DirectoryException("Unexpected station list")
        lines = lines.subList(2, lines.size)
        val list = ArrayList<Station>()
        var i = 0
        while (i < count && i * 4 + 3 < lines.size) {
            list.add(Station(lines[i * 4].trim(), lines[i * 4 + 1].trim(), lines[i * 4 + 2].trim(), lines[i * 4 + 3].trim()))
            i++
        }
        if (list.all { it.ip == "127.0.0.1" }) {
            val msg = list.flatMap { it.info.split(" ") }.filter { it.isNotEmpty() }.joinToString(" ")
            throw DirectoryException(msg.ifEmpty { "Directory sent no stations" })
        }
        return list
    }
}
