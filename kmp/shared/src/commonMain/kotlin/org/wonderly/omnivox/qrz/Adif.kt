package org.wonderly.omnivox.qrz

import org.wonderly.omnivox.Protocol
import org.wonderly.omnivox.utcNow

/** ADIF records for the QRZ logbook. */
object Adif {
    /** ADIF's MODE and SUBMODE for a network's voice. */
    fun mode(p: Protocol): Pair<String, String?> = when (p) {
        Protocol.DMR -> "DIGITALVOICE" to "DMR"
        Protocol.YSF -> "DIGITALVOICE" to "C4FM"
        Protocol.DSTAR -> "DIGITALVOICE" to "DSTAR"
        else -> "DIGITALVOICE" to null
    }

    private fun field(name: String, value: String): String {
        val v = value.replace("<", "").replace(">", "").replace("\n", " ").trim()
        return if (v.isEmpty()) "" else "<$name:${v.length}>$v"
    }

    /**
     * One contact with [call], now (UTC), on [protocol]: band VOIP as
     * MSeven logs it; the network and channel go in the comment.
     */
    fun contact(
        call: String,
        myCall: String,
        protocol: Protocol,
        via: String,
        comment: String,
        station: QrzStation?,
    ): String {
        val t = utcNow()
        fun two(n: Int) = n.toString().padStart(2, '0')
        val (mode, submode) = mode(protocol)
        val note = listOf(comment.trim(), "via ${protocol.label} $via".trim()).filter { it.isNotEmpty() }.joinToString("; ")
        return buildString {
            append(field("CALL", call.uppercase()))
            append(field("QSO_DATE", "${t.year}${two(t.month)}${two(t.day)}"))
            append(field("TIME_ON", "${two(t.hour)}${two(t.minute)}"))
            append(field("BAND", "VOIP"))
            append(field("MODE", mode))
            if (submode != null) append(field("SUBMODE", submode))
            append(field("RST_SENT", "59"))
            append(field("RST_RCVD", "59"))
            if (myCall.isNotBlank()) {
                append(field("STATION_CALLSIGN", myCall.uppercase()))
                append(field("OPERATOR", myCall.uppercase()))
            }
            if (station != null) {
                append(field("NAME", station.name))
                append(field("QTH", station.qth))
                append(field("GRIDSQUARE", station.grid))
            }
            append(field("COMMENT", note))
            append("<EOR>")
        }
    }
}
