package org.wonderly.vocals.app;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * RTCP packets as the Windows client and Javecho build them (CodecAll's
 * EchoLinkRTCP). RTP version 3, first byte 0xC0:
 *   5199  RR + SDES (CNAME "CALLSIGN", NAME call padded to 14 + name, TOOL,
 *         EMAIL "CALLSIGN", PHONE "08:30"), padded, every 8 s while
 *         connected; the station answers with its own SDES.
 *         RR + BYE (reason) to disconnect.
 */
final class EchoLinkRTCP {
    private EchoLinkRTCP() {}

    /**
     * Pads a composite packet whose last part starts at 8: four more bytes,
     * padding bit on, last byte the pad count, length + 1.
     */
    private static byte[] pad(byte[] p, int declared) {
        int pl = declared + 4;
        byte[] q = Arrays.copyOf(p, Math.max(p.length, pl));
        q[8] |= 0x20;
        q[pl - 1] = (byte) (pl - declared);
        int len = ((q[10] & 0xFF) << 8 | (q[11] & 0xFF)) + 1;
        q[10] = (byte) (len >> 8);
        q[11] = (byte) len;
        return q;
    }

    private static void item(ByteArrayOutputStream p, int type, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        int n = Math.min(255, b.length);
        p.write(type);
        p.write(n);
        p.write(b, 0, n);
    }

    static byte[] sdes(String callsign, String name, String tool) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(new byte[] { (byte) 0xC0, (byte) 201, 0, 1, 0, 0, 0, 0 });     // empty RR
        o.writeBytes(new byte[] { (byte) 0xC1, (byte) 202, 0, 0, 0, 0, 0, 0 });     // SDES, 1 chunk, SSRC 0
        String call = callsign.toUpperCase();
        StringBuilder padded = new StringBuilder(call);
        while (padded.length() < 14) padded.append(' ');
        item(o, 1, "CALLSIGN");
        item(o, 2, padded + name);
        item(o, 6, tool);
        item(o, 3, "CALLSIGN");
        item(o, 4, "08:30");
        o.write(0);
        o.write(0);
        byte[] p = o.toByteArray();
        int l2 = (p.length - 8 + 3) / 4 - 1;
        p[10] = (byte) (l2 >> 8);
        p[11] = (byte) l2;
        return pad(p, (l2 + 1) * 4 + 8);
    }

    static byte[] bye(String reason) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(new byte[] { (byte) 0xC0, (byte) 201, 0, 1, 0, 0, 0, 0 });
        o.writeBytes(new byte[] { (byte) 0xC1, (byte) 203, 0, 0, 0, 0, 0, 0 });     // BYE, SSRC 0
        byte[] r = reason.getBytes(StandardCharsets.UTF_8);
        int n = Math.min(255, r.length);
        if (n > 0) {
            o.write(n);
            o.write(r, 0, n);
        }
        while (o.size() % 4 != 0) o.write(0);
        byte[] p = o.toByteArray();
        int nl = (p.length - 8) / 4 - 1;
        p[10] = (byte) (nl >> 8);
        p[11] = (byte) nl;
        return pad(p, p.length);
    }

    /** What a received packet was. */
    static final class Parsed {
        final boolean bye;
        /** SDES items by type; empty if none. */
        final Map<Integer, String> items;

        Parsed(boolean bye, Map<Integer, String> items) { this.bye = bye; this.items = items; }

        boolean isSDES() { return !bye && !items.isEmpty(); }
    }

    /** Walks a composite RTCP packet (version 3 or 1, starting with SR/RR). */
    static Parsed parse(byte[] p) {
        Map<Integer, String> items = new HashMap<>();
        int v = (p.length > 0 ? p[0] & 0xFF : 0) >> 6;
        if (p.length < 8 || (v != 3 && v != 1) || (p[0] & 0x20) != 0 || ((p[1] & 0xFF) != 200 && (p[1] & 0xFF) != 201)) {
            return new Parsed(false, items);
        }
        int base = 0;
        boolean bye = false;
        while (base + 4 <= p.length) {
            int len = (((p[base + 2] & 0xFF) << 8 | (p[base + 3] & 0xFF)) + 1) * 4;
            int type = p[base + 1] & 0xFF;
            if (type == 203) bye = true;
            if (type == 202) {
                int i = base + 8, end = Math.min(p.length, base + len);
                while (i + 2 <= end && p[i] != 0) {
                    int n = p[i + 1] & 0xFF;
                    if (i + 2 + n > end) break;
                    items.put(p[i] & 0xFF, new String(p, i + 2, n, StandardCharsets.UTF_8));
                    i += 2 + n;
                }
            }
            base += len;
            if (base >= p.length || (p[base] & 0xFF) >> 6 != 3) break;
        }
        return new Parsed(bye, items);
    }
}
