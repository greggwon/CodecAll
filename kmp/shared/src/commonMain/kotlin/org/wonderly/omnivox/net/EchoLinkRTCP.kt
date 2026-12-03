package org.wonderly.omnivox.net

/**
 * RTCP packets as the Windows client and Javecho build them. RTP version
 * 3, first byte 0xC0:
 *   5199  RR + SDES (CNAME "CALLSIGN", NAME call padded to 14 + name, TOOL,
 *         EMAIL "CALLSIGN", PHONE "08:30"), padded, every 8 s while
 *         connected; the station answers with its own SDES.
 *         RR + BYE (reason) to disconnect.
 */
object EchoLinkRTCP {
    /**
     * Pads a composite packet whose last part starts at 8: four more bytes,
     * padding bit on, last byte the pad count, length + 1.
     */
    private fun pad(p: ByteArray, declared: Int): ByteArray {
        val pl = declared + 4
        val q = p.copyOf(maxOf(p.size, pl))
        q[8] = (q[8].toInt() or 0x20).toByte()
        q[pl - 1] = (pl - declared).toByte()
        val len = ((q[10].toInt() and 0xFF) shl 8 or (q[11].toInt() and 0xFF)) + 1
        q[10] = (len shr 8).toByte()
        q[11] = len.toByte()
        return q
    }

    private fun item(p: ArrayList<Byte>, type: Int, s: String) {
        val b = s.encodeToByteArray()
        val n = minOf(255, b.size)
        p.add(type.toByte())
        p.add(n.toByte())
        for (i in 0 until n) p.add(b[i])
    }

    private fun header(type: Int) = listOf(0xC0, 201, 0, 1, 0, 0, 0, 0, 0xC1, type, 0, 0, 0, 0, 0, 0).map { it.toByte() }

    fun sdes(callsign: String, name: String, tool: String): ByteArray {
        val o = ArrayList(header(202)) // empty RR, then SDES with 1 chunk, SSRC 0
        item(o, 1, "CALLSIGN")
        item(o, 2, callsign.uppercase().padEnd(14) + name)
        item(o, 6, tool)
        item(o, 3, "CALLSIGN")
        item(o, 4, "08:30")
        o.add(0)
        o.add(0)
        val p = o.toByteArray()
        val l2 = (p.size - 8 + 3) / 4 - 1
        p[10] = (l2 shr 8).toByte()
        p[11] = l2.toByte()
        return pad(p, (l2 + 1) * 4 + 8)
    }

    fun bye(reason: String): ByteArray {
        val o = ArrayList(header(203)) // empty RR, then BYE, SSRC 0
        val r = reason.encodeToByteArray()
        val n = minOf(255, r.size)
        if (n > 0) {
            o.add(n.toByte())
            for (i in 0 until n) o.add(r[i])
        }
        while (o.size % 4 != 0) o.add(0)
        val p = o.toByteArray()
        val nl = (p.size - 8) / 4 - 1
        p[10] = (nl shr 8).toByte()
        p[11] = nl.toByte()
        return pad(p, p.size)
    }

    /** What a received packet was. */
    class Parsed(val bye: Boolean, /** SDES items by type; empty if none. */ val items: Map<Int, String>) {
        val isSDES get() = !bye && items.isNotEmpty()
    }

    /** Walks a composite RTCP packet (version 3 or 1, starting with SR/RR). */
    fun parse(p: ByteArray): Parsed {
        val items = HashMap<Int, String>()
        val v = (if (p.isNotEmpty()) p[0].toInt() and 0xFF else 0) shr 6
        if (p.size < 8 || (v != 3 && v != 1) || p[0].toInt() and 0x20 != 0 ||
            ((p[1].toInt() and 0xFF) != 200 && (p[1].toInt() and 0xFF) != 201)
        ) return Parsed(false, items)
        var base = 0
        var bye = false
        while (base + 4 <= p.size) {
            val len = (((p[base + 2].toInt() and 0xFF) shl 8 or (p[base + 3].toInt() and 0xFF)) + 1) * 4
            val type = p[base + 1].toInt() and 0xFF
            if (type == 203) bye = true
            if (type == 202) {
                var i = base + 8
                val end = minOf(p.size, base + len)
                while (i + 2 <= end && p[i].toInt() != 0) {
                    val n = p[i + 1].toInt() and 0xFF
                    if (i + 2 + n > end) break
                    items[p[i].toInt() and 0xFF] = p.decodeToString(i + 2, i + 2 + n)
                    i += 2 + n
                }
            }
            base += len
            if (base >= p.size || (p[base].toInt() and 0xFF) shr 6 != 3) break
        }
        return Parsed(bye, items)
    }
}
