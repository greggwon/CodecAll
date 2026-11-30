package org.wonderly.vocals.app;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * P25 reflector (MMDVM P25Reflector, UDP 41000), as CodecAll's P25Link:
 *   client -> reflector  0xF0 + callsign(10)  poll, every 5 s
 *                        0xF1 + callsign(10)  unlink
 *   reflector -> client  the poll echoed; voice records, one IMBE frame
 *   each: LDU1 0x62-0x6A, LDU2 0x6B-0x73; terminator 0x80. 0x65 carries
 *   the talkgroup and 0x66 the source ID (3 bytes from offset 1).
 *   TX sends the same records, one per datagram (P25Engine builds them).
 */
final class P25Link extends Link {
    private final byte[] call = new byte[10];
    private boolean linked;
    private int source = -1, talkgroup;

    P25Link(String host, int port, String callsign) {
        super(host, port);
        Arrays.fill(call, (byte) ' ');
        byte[] c = callsign.toUpperCase().getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(c, 0, call, 0, Math.min(10, c.length));
    }

    private byte[] poll(int op) {
        byte[] b = new byte[11];
        b[0] = (byte) op;
        System.arraycopy(call, 0, b, 1, 10);
        return b;
    }

    @Override void didStart() { send(poll(0xF0)); }

    @Override void tick() { send(poll(0xF0)); }

    @Override void willStop() { send(poll(0xF1)); }

    @Override void send(byte[] frame, int info) { send(frame); }

    private static int id24(byte[] b) {
        return (b[1] & 0xFF) << 16 | (b[2] & 0xFF) << 8 | (b[3] & 0xFF);
    }

    @Override
    void received(byte[] b) {
        int type = b[0] & 0xFF;
        if (type == 0xF0) {
            if (!linked) {
                linked = true;
                listener.linked("Linked to reflector");
            }
        } else if (type == 0x80) {
            if (source >= 0) {
                source = -1;
                listener.talker(null, 0);
            }
        } else if (type >= 0x62 && type <= 0x73) {
            if (type == 0x65 && b.length >= 4) {
                talkgroup = id24(b);
            } else if (type == 0x66 && b.length >= 4) {
                int src = id24(b);
                if (src != source) {
                    source = src;
                    // P25 radio IDs are DMR IDs.
                    listener.talker("P25 ID " + src + " → TG " + talkgroup, src);
                }
            }
            listener.frame(b, type);
        }
    }
}
