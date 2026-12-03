package org.wonderly.omnivox

/**
 * The networks a channel can use: the vocoder mode, the ID field's name,
 * default host and port, and the protocol description shown with a
 * channel (from the Java app's Protocol and CodecAll's engines).
 */
enum class Protocol(
    val label: String,
    val idLabel: String,
    /** The vocals mode its voice uses. */
    val vocoder: String,
    val defaultHost: String,
    val defaultPort: Int,
    val air: String,
    val transport: String,
    val framing: String,
    val voice: String,
    /** In this app yet. */
    val ported: Boolean = true,
) {
    DMR(
        "DMR", "Talkgroup", "hr72", "3104.master.brandmeister.network", 54006,
        "Digital Mobile Radio (ETSI TS 102 361), TDMA, two slots",
        "BrandMeister Open DMR Terminal (Rewind, UDP 54006), or the Homebrew/MMDVM hotspot protocol " +
            "(UDP 62031): RPTL / RPTK / RPTC / RPTO, RPTPING; voice in DMRD packets with a 33-byte burst.",
        "A 33-byte voice burst carries three 72-bit AMBE+2 channel frames: 60 ms. A call is a voice LC " +
            "header, superframes of six bursts and a terminator with LC.",
        "AMBE+2 half rate: 49 voice bits in a 72-bit channel frame (Golay and Hamming FEC), 20 ms.",
    ),
    YSF(
        "YSF", "Reflector", "hr", "76.196.111.155", 42000,
        "Yaesu System Fusion (C4FM), V/D mode type 2 (\"DN\")",
        "YSF reflector (UDP 42000): \"YSFP\" poll every 5 s, \"YSFU\" to unlink; voice in 155-byte " +
            "\"YSFD\" packets carrying a 120-byte radio frame.",
        "Frame = FS 40 | FICH 200 | payload 720; the DN payload is five voice frames per 100 ms, " +
            "whitened and interleaved.",
        "AMBE+2 half rate, 49-bit voice frame, 20 ms; the first 27 bits are sent three times.",
    ),
    NXDN(
        "NXDN", "Talkgroup", "hr", "172.236.106.61", 41400,
        "NXDN (Kenwood NEXEDGE / Icom IDAS), 4-level FSK",
        "NXDN reflector (UDP 41400): \"NXDNP\" poll every 5 s, \"NXDNU\" on exit; voice in 43-byte " +
            "\"NXDND\" packets with a 33-byte frame.",
        "Each 33-byte network frame (80 ms) carries the LICH, the SACCH and four 49-bit voice frames.",
        "AMBE+2 half rate (EHR), 49-bit voice frame, 20 ms.",
    ),
    P25(
        "P25", "Reflector", "imbe", "172.238.171.106", 41000,
        "APCO Project 25 Phase 1 (C4FM)",
        "MMDVM P25Reflector (UDP 41000): 0xF0 + callsign poll every 5 s, 0xF1 to unlink. One voice " +
            "record per datagram, one IMBE frame each: LDU1 0x62-0x6A, LDU2 0x6B-0x73, terminator 0x80. " +
            "A reflector carries one talkgroup, its number.",
        "LDU1 carries link control (talkgroup, source ID) with RS(24,12,13) parity, LDU2 the encryption " +
            "sync with RS(24,16,9); nine IMBE frames per LDU (180 ms).",
        "IMBE full rate: 88 information bits per 20 ms (4400 bit/s), FEC removed by the network.",
    ),
    DSTAR(
        "D-STAR", "Reflector", "dstar", "136.35.141.187", 30001,
        "D-STAR digital voice (JARL), GMSK",
        "DExtra (XRF/XLX, UDP 30001) or DPlus (REF, UDP 20001). Voice in \"DSVT\" streams: a 56-byte " +
            "header and 27-byte voice packets.",
        "Each 20 ms voice packet carries a 9-byte AMBE frame and 3 bytes of slow data.",
        "AMBE 3600 bit/s: 72-bit frame, 48 voice bits; Golay(23,12) on the first two vectors.",
    ),
    ECHOLINK(
        "EchoLink", "Station or node", "gsm", "servers.echolink.org", 5200,
        "EchoLink (VoIP linking for amateur radio)",
        "Directory login and station lookup on TCP 5200; the station connection is RTCP on UDP 5199 and " +
            "RTP on UDP 5198.",
        "Each RTP packet carries four GSM frames (80 ms).",
        "GSM 06.10 full rate: 260 bits per 20 ms (13 kbit/s); no FEC.",
    );

    /** DMR's hotspot password, EchoLink's account password. */
    val needsPassword get() = this == DMR || this == ECHOLINK
}
