package org.wonderly.omnivox

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.wonderly.omnivox.qrz.Adif
import org.wonderly.omnivox.qrz.Qrz

class QrzTest {
    @Test
    fun baseCalls() {
        assertEquals("W5GGW", Qrz.baseCall("w5ggw/p"))
        assertEquals("W5GGW", Qrz.baseCall("VE3/W5GGW"))
        assertEquals("W5GGW", Qrz.baseCall("W5GGW"))
    }

    @Test
    fun forms() {
        assertEquals("a=b%20c&k=%3C%26%3E%C3%A9", Qrz.form(mapOf("a" to "b c", "k" to "<&>é")))
        val f = Qrz.answer("RESULT=FAIL&REASON=wrong%20key&COUNT=0")
        assertEquals("FAIL", f["RESULT"])
        assertEquals("wrong key", f["REASON"])
    }

    @Test
    fun xmlTags() {
        val xml = "<QRZDatabase><Session><Key>abc123</Key><SubExp>non-subscriber</SubExp></Session>" +
            "<Callsign><call>W5GGW</call><fname>Gregg &amp; Co</fname></Callsign></QRZDatabase>"
        assertEquals("abc123", Qrz.tag(xml, "Key"))
        assertEquals("Gregg & Co", Qrz.tag(xml, "fname"))
        assertEquals(null, Qrz.tag(xml, "Error"))
    }

    @Test
    fun images() {
        val html = """<p><img src="https://cdn-bio.qrz.com/a/b/c.jpg" width=10><IMG SRC='/i/x.png'>""" +
            """<img alt="" src=//cdn-xml.qrz.com/p.jpeg><img src="data:image/gif;base64,AAAA"><img src="https://cdn-bio.qrz.com/a/b/c.jpg"></p>"""
        assertEquals(
            listOf("https://cdn-bio.qrz.com/a/b/c.jpg", "https://www.qrz.com/i/x.png", "https://cdn-xml.qrz.com/p.jpeg"),
            Qrz.imgSources(html, "https://www.qrz.com/"),
        )
    }

    @Test
    fun adifRecord() {
        val r = Adif.contact("k9hks", "W5GGW", Protocol.DMR, "TG 313136", "nice <signal>", null)
        assertTrue(r.startsWith("<CALL:5>K9HKS<QSO_DATE:8>"), r)
        assertTrue(r.contains("<MODE:12>DIGITALVOICE<SUBMODE:3>DMR"), r)
        assertTrue(r.contains("<STATION_CALLSIGN:5>W5GGW"), r)
        assertTrue(r.contains("<COMMENT:30>nice signal; via DMR TG 313136"), r)
        assertTrue(r.endsWith("<EOR>"), r)
    }
}
