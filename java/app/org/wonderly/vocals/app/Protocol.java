package org.wonderly.vocals.app;

/**
 * The networks a channel can use, with what the app knows about each: the
 * vocoder mode, the field names, defaults and the protocol description
 * shown on the Channel tab. The descriptions follow CodecAll's engines and
 * links (FrameEngine, Links.swift, EchoLink.swift).
 */
public enum Protocol {
    DMR("DMR", "DMR ID", "hr72", "3104.master.brandmeister.network", 54006,
        "Digital Mobile Radio (ETSI TS 102 361), TDMA, two slots",
        "BrandMeister Open DMR Terminal (Rewind, UDP 54006): \"REWIND01\" + type, flags, sequence, length; "
            + "keep-alive with the DMR ID every 5 s, sha256(salt|password) login, talkgroup subscription. "
            + "Or the Homebrew/MMDVM hotspot protocol (UDP 62031): RPTL / RPTK / RPTC / RPTO, RPTPING; "
            + "voice in DMRD packets with a 33-byte burst.",
        "A 33-byte voice burst (264 bits = 108 voice + 48 sync/embedded signalling + 108 voice) carries "
            + "three 72-bit AMBE+2 channel frames: 60 ms. A call is a voice LC header, superframes of six "
            + "bursts (sync, then embedded LC in B-E) and a terminator with LC.",
        "AMBE+2 half rate: 49 voice bits in a 72-bit channel frame (Golay and Hamming FEC), 20 ms."),
    YSF("YSF", "Reflector", "hr", "76.196.111.155", 42000,
        "Yaesu System Fusion (C4FM), V/D mode type 2 (\"DN\")",
        "YSF reflector (UDP 42000): \"YSFP\" + callsign poll every 5 s, \"YSFU\" to unlink; voice in "
            + "155-byte \"YSFD\" packets: gateway, source, destination (10 each), end-of-transmission flag "
            + "and a 120-byte radio frame.",
        "Frame (960 bits) = FS 40 | FICH 200 | payload 720; the DN payload is 5 x (DCH 40 | VCH 72 | "
            + "VeCH 32): five voice frames per 100 ms. FICH has CRC-16, Golay(24,12) and a rate 1/2 K=5 "
            + "trellis code; voice is whitened with PN(9,5) and interleaved 26 x 4.",
        "AMBE+2 half rate, 49-bit voice frame, 20 ms; the first 27 bits are sent three times."),
    NXDN("NXDN", "Talkgroup", "hr", "172.236.106.61", 41400,
        "NXDN (Kenwood NEXEDGE / Icom IDAS), 4-level FSK",
        "NXDN reflector (UDP 41400): \"NXDNP\" + callsign + talkgroup poll every 5 s, \"NXDNU\" on exit; "
            + "voice in 43-byte \"NXDND\" packets: source, destination, flags (header 0x05, voice 0x01, "
            + "terminator 0x09) and a 33-byte frame.",
        "Each 33-byte network frame (80 ms) carries the LICH, the SACCH and four 49-bit voice frames, "
            + "unprotected: [LICH 8][SACCH 32][49][49][14][49][49][14]. Header and terminator carry VCALL "
            + "and TX_REL in FACCH1.",
        "AMBE+2 half rate (EHR), 49-bit voice frame, 20 ms."),
    P25("P25", "Reflector", "imbe", "172.238.171.106", 41000,
        "APCO Project 25 Phase 1 (C4FM)",
        "MMDVM P25Reflector (UDP 41000): 0xF0 + callsign poll every 5 s, 0xF1 to unlink. One voice "
            + "record per datagram, one IMBE frame each: LDU1 0x62-0x6A, LDU2 0x6B-0x73, terminator 0x80. "
            + "A reflector carries one talkgroup, its number.",
        "LDU1 carries link control (talkgroup, source ID) with RS(24,12,13) parity, LDU2 the encryption "
            + "sync with RS(24,16,9); nine IMBE frames per LDU (180 ms). The RS codes are over GF(64), "
            + "x^6 + x + 1.",
        "IMBE full rate: 88 information bits per 20 ms (4400 bit/s), FEC removed by the network."),
    DSTAR("D-STAR", "Reflector", "dstar", "136.35.141.187", 30001,
        "D-STAR digital voice (JARL), GMSK",
        "DExtra (XRF/XLX, UDP 30001): link with callsign and modules, poll every 3 s; or DPlus (REF, UDP "
            + "20001) with a login and the trust's auth server. Voice in \"DSVT\" streams: a 56-byte header "
            + "(MY, UR, RPT1, RPT2 callsigns) and 27-byte voice packets.",
        "Each 20 ms voice packet carries a 9-byte AMBE frame and 3 bytes of slow data; sequence 0-20, "
            + "sync on frame 0 of every 21, bit 6 marks the last frame.",
        "AMBE 3600 bit/s: 72-bit frame, 48 voice bits; Golay(23,12) on the first two vectors."),
    ECHOLINK("EchoLink", "Station or node", "gsm", "servers.echolink.org", 5200,
        "EchoLink (VoIP linking for amateur radio)",
        "Directory login and station lookup on TCP 5200; the station connection is RTCP on UDP 5199 and "
            + "RTP on UDP 5198 (RTP version 3, first byte 0xC0).",
        "Each RTP packet carries four GSM frames (80 ms).",
        "GSM 06.10 full rate: 260 bits per 20 ms (13 kbit/s), 264-bit RTP frame; no FEC.");

    public final String label;
    public final String idLabel;
    /** The vocals library mode its voice uses. */
    public final String vocoder;
    public final String defaultHost;
    public final int defaultPort;
    public final String air;
    public final String transport;
    public final String framing;
    public final String voice;

    Protocol(String label, String idLabel, String vocoder, String defaultHost, int defaultPort,
             String air, String transport, String framing, String voice) {
        this.label = label;
        this.idLabel = idLabel;
        this.vocoder = vocoder;
        this.defaultHost = defaultHost;
        this.defaultPort = defaultPort;
        this.air = air;
        this.transport = transport;
        this.framing = framing;
        this.voice = voice;
    }
}
