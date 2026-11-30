package org.wonderly.vocals.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

/**
 * DMR Homebrew/MMDVM hotspot protocol (UDP, port 62031), as CodecAll's
 * DMRLink:
 *   RPTL id -> RPTACK salt; RPTK id sha256(salt|password) -> RPTACK;
 *   RPTC id config -> RPTACK; RPTO id options -> RPTACK; RPTPING / MSTPONG.
 *   DMRD: "DMRD", seq(1), src(3), dst(3), repeater(4), flags(1), stream(4),
 *   33-byte DMR burst.
 */
final class DMRLink extends Link {
    private enum State { LOGIN, AUTH, CONFIG, OPTIONS, RUNNING }

    private State state = State.LOGIN;
    private final long id;
    private final String password;
    private final String callsign;
    private final long talkgroup;
    private long stream;
    private int txSeq;
    private long txStream;
    private int ticks;

    DMRLink(String host, int port, long id, String password, String callsign, long talkgroup) {
        super(host, port);
        this.id = id;
        this.password = password;
        this.callsign = callsign.toUpperCase();
        this.talkgroup = talkgroup;
    }

    private void sendCmd(String tag, byte[] payload) {
        byte[] t = tag.getBytes(StandardCharsets.US_ASCII);
        byte[] d = new byte[t.length + 4 + payload.length];
        System.arraycopy(t, 0, d, 0, t.length);
        d[t.length] = (byte) (id >> 24);
        d[t.length + 1] = (byte) (id >> 16);
        d[t.length + 2] = (byte) (id >> 8);
        d[t.length + 3] = (byte) id;
        System.arraycopy(payload, 0, d, t.length + 4, payload.length);
        send(d);
    }

    private void sendCmd(String tag) { sendCmd(tag, new byte[0]); }

    @Override void didStart() { sendCmd("RPTL"); }

    @Override void willStop() { sendCmd("RPTCL"); }

    /** Keepalive every 10 s (every other tick), as MMDVM hotspots do. */
    @Override
    void tick() {
        ticks++;
        if (state == State.RUNNING && ticks % 2 == 0) {
            sendCmd("RPTPING");
        }
    }

    private static String pad(String s, int n) {
        StringBuilder t = new StringBuilder(s.length() > n ? s.substring(0, n) : s);
        while (t.length() < n) t.append(' ');
        return t.toString();
    }

    /** 294-byte hotspot configuration. The reported frequency is dashboard metadata only; there is no radio. */
    String configString() {
        String freq = "438800000";
        return pad(callsign, 8) + freq + freq + "01" + "01"
                + "000.0000" + "0000.0000" + "000"
                + pad("", 20) + pad("CodecAll", 19) + "4"
                + pad("", 124) + pad("CodecAll 1.0", 40) + pad("CodecAll", 40);
    }

    /** sha256(salt | password), the RPTK payload. */
    static byte[] digest(byte[] salt, String password) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            md.update(password.getBytes(StandardCharsets.UTF_8));
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void be(byte[] p, int off, long v, int n) {
        for (int i = 0; i < n; i++) p[off + i] = (byte) (v >> (8 * (n - 1 - i)));
    }

    /**
     * "DMRD" + sequence + source + talkgroup + our ID + flags (info) +
     * stream ID + 33-byte burst + BER + RSSI. A voice LC header starts a
     * new stream ID; the terminator (data type 2) ends it.
     */
    @Override
    void send(byte[] frame, int info) {
        boolean dataSync = (info >> 4 & 3) == 2;
        if (txStream == 0) {
            txStream = ThreadLocalRandom.current().nextLong(1, 0x1_0000_0000L);
        }
        byte[] p = new byte[20 + frame.length + 2];
        p[0] = 'D'; p[1] = 'M'; p[2] = 'R'; p[3] = 'D';
        p[4] = (byte) txSeq;
        be(p, 5, id, 3);
        be(p, 8, talkgroup, 3);
        be(p, 11, id, 4);
        p[15] = (byte) info;
        be(p, 16, txStream, 4);
        System.arraycopy(frame, 0, p, 20, frame.length);
        send(p);
        txSeq = (txSeq + 1) & 0xFF;
        if (dataSync && (info & 15) == 2) {
            txStream = 0;
            txSeq = 0;
        }
    }

    private static boolean starts(byte[] b, String s) {
        byte[] t = s.getBytes(StandardCharsets.US_ASCII);
        return b.length >= t.length && Arrays.equals(Arrays.copyOf(b, t.length), t);
    }

    @Override
    void received(byte[] b) {
        if (starts(b, "DMRD") && b.length >= 53) {
            handleDMRD(b);
        } else if (starts(b, "RPTACK")) {
            switch (state) {
            case LOGIN:
                if (b.length < 10) return;
                sendCmd("RPTK", digest(Arrays.copyOfRange(b, 6, 10), password));
                state = State.AUTH;
                break;
            case AUTH:
                sendCmd("RPTC", configString().getBytes(StandardCharsets.US_ASCII));
                state = State.CONFIG;
                break;
            case CONFIG:
                sendCmd("RPTO", ("TS2=" + talkgroup).getBytes(StandardCharsets.US_ASCII));
                state = State.OPTIONS;
                break;
            case OPTIONS:
                state = State.RUNNING;
                listener.linked("Logged in, requested TG " + talkgroup + " (TGIF: set the TG in Self Care)");
                break;
            default:
                break;
            }
        } else if (starts(b, "MSTNAK")) {
            switch (state) {
            case LOGIN: case AUTH: fail("Master refused the login (check DMR ID and hotspot password)"); break;
            case CONFIG: fail("Master refused the hotspot configuration"); break;
            case OPTIONS:
                state = State.RUNNING;
                listener.linked("Logged in (static TG option refused)");
                break;
            default: fail("Master dropped the session");
            }
        } else if (starts(b, "MSTCL")) {
            fail("Master closed the connection");
        }
        // MSTPONG and anything else: nothing to do.
    }

    private void handleDMRD(byte[] b) {
        int flags = b[15] & 0xFF;
        int frameType = flags >> 4 & 3;
        long stream = (b[16] & 0xFFL) << 24 | (b[17] & 0xFF) << 16 | (b[18] & 0xFF) << 8 | (b[19] & 0xFF);
        int src = (b[5] & 0xFF) << 16 | (b[6] & 0xFF) << 8 | (b[7] & 0xFF);
        int dst = (b[8] & 0xFF) << 16 | (b[9] & 0xFF) << 8 | (b[10] & 0xFF);
        if (frameType == 2) {                       // data sync
            int dataType = flags & 15;
            if (dataType == 1 && stream != this.stream) {        // voice LC header
                this.stream = stream;
                listener.talker("ID " + src + " → " + ((flags & 0x40) != 0 ? "" : "TG ") + dst, src);
            } else if (dataType == 2) {                          // terminator
                this.stream = 0;
                listener.talker(null, 0);
            }
            return;
        }
        listener.frame(Arrays.copyOfRange(b, 20, 53), flags);
    }
}
