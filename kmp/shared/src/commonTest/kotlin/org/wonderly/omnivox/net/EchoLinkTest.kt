package org.wonderly.omnivox.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.wonderly.omnivox.LocalNow

class EchoLinkTest {
    @Test
    fun gsmPacketsRoundTrip() {
        val engine = EchoLinkEngine()
        engine.begin("W5GGW", 0)
        val frames = (0 until 4).map { n -> ByteArray(33) { i -> if (i == 0) (0xD0 + n).toByte() else (i * n).toByte() } }
        val out = frames.flatMap { engine.encode(FrameEngine.unpack(it, 0, 33)) }
        assertEquals(1, out.size)
        assertEquals(132, out[0].bytes.size)
        val back = engine.process(out[0].bytes, 0)
        assertEquals(frames.map { FrameEngine.unpack(it, 0, 33).toList() }, back.map { it.toList() })
        // Not GSM (first nibble not 0xD), and not whole frames.
        assertEquals(0, engine.process(ByteArray(33), 0).size)
        assertEquals(0, engine.process(ByteArray(40), 0).size)
        assertEquals(2, engine.rejected)
        val p = EchoLinkLink.audioPacket(0x1234, out[0].bytes)
        assertEquals(listOf(0xC0, 0x03, 0x12, 0x34), p.copyOf(4).map { it.toInt() and 0xFF })
    }

    @Test
    fun rtcpSdesAndBye() {
        val s = EchoLinkRTCP.sdes("w5ggw", "", "Omnivox")
        assertEquals(0, s.size % 4)
        val p = EchoLinkRTCP.parse(s)
        assertTrue(p.isSDES)
        assertEquals("CALLSIGN", p.items[1])
        assertEquals("W5GGW         ", p.items[2])
        assertEquals("Omnivox", p.items[6])
        assertEquals("08:30", p.items[4])
        val b = EchoLinkRTCP.bye("Dec2026")
        assertEquals(0, b.size % 4)
        assertTrue(EchoLinkRTCP.parse(b).bye)
        assertTrue(!EchoLinkRTCP.parse(ByteArray(4)).isSDES)
    }

    @Test
    fun loginRequestBytes() {
        val a = EchoLinkDirectory.Account("", " w5ggw ", "passw0rd", "Kansas City")
        assertEquals("servers.echolink.org", a.server)
        val r = EchoLinkDirectory.loginRequest(a, "ONLINE" + EchoLinkDirectory.VERSION, LocalNow(2026, 12, 2, 9, 5, 0))
        val expected = "lW5GGW".encodeToByteArray() + byteArrayOf(0xAC.toByte(), 0xAC.toByte()) + "passw0rd".encodeToByteArray() +
            byteArrayOf(0x0D) + "ONLINE1.0C(09:05)\rKansas City\r".encodeToByteArray()
        assertEquals(expected.toList(), r.toList())
        assertTrue(!a.toString().contains("passw0rd"))
    }

    @Test
    fun stationLists() {
        val plain = "@@@\n2\nW5GGW\nKansas City\n123\n1.2.3.4\nK0ABC-L\nLink\n456\n5.6.7.8\n+++\n".encodeToByteArray()
        val list = EchoLinkDirectory.parseList(plain)
        assertEquals(listOf("W5GGW", "K0ABC-L"), list.map { it.callsign })
        assertEquals("456", list[1].node)
        assertEquals("5.6.7.8", list[1].ip)

        val zipped = byteArrayOf(
            45, 0, 0, 0, 120, -100, 115, 112, 112, -32, 50, -28, 10, 55, 112, -13, -48, -11, -31, -14, 78, -52, 43, 78, 44,
            86, 112, -50, 44, -87, -28, 50, 52, 50, 54, 49, 53, -29, 50, 52, -48, 3, 65, 67, 46, 109, 109, 109, 46, 0, -6,
            -26, 10, 18,
        )
        val z = EchoLinkDirectory.parseList(zipped).single()
        assertEquals("W0FH-L", z.callsign)
        assertEquals("123456", z.node)
        assertEquals("10.0.0.1", z.ip)

        val refused = "@@@\n1\nNOT\nNOT LOGGED   IN\n0\n127.0.0.1\n+++\n".encodeToByteArray()
        assertEquals("NOT LOGGED IN", assertFailsWith<EchoLinkDirectory.DirectoryException> { EchoLinkDirectory.parseList(refused) }.message)
    }
}
