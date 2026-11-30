package org.wonderly.vocals.app;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * NXDN reflector (UDP, port 41400), as CodecAll's NXDNLink:
 *   client -> reflector  "NXDNP" + callsign(10) + talkgroup(2, big-endian)
 *                        every 5 s; "NXDNU" + same on exit
 *   reflector -> client  "NXDNP" ... poll reply
 *                        "NXDND" + source(2) + destination(2) + flags(1)
 *                        + 33-byte frame                     (43 bytes)
 *   flags: 0x01 voice, 0x04 header, 0x08 terminator (as observed:
 *   header 0x05, voice 0x01, terminator 0x09). Sent the same way for TX.
 */
final class NXDNLink extends Link {
    private final byte[] poll = new byte[12];
    private final byte[] txHeader;
    private boolean linked;
    private int source = -1;

    NXDNLink(String host, int port, String callsign, int talkgroup, int source) {
        super(host, port);
        txHeader = new byte[] { (byte) (source >> 8), (byte) source, (byte) (talkgroup >> 8), (byte) talkgroup };
        Arrays.fill(poll, 0, 10, (byte) 0x20);
        byte[] c = callsign.toUpperCase().getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(c, 0, poll, 0, Math.min(10, c.length));
        poll[10] = (byte) (talkgroup >> 8);
        poll[11] = (byte) talkgroup;
    }

    private void sendTag(String tag) {
        byte[] b = Arrays.copyOf(tag.getBytes(StandardCharsets.US_ASCII), 5 + poll.length);
        System.arraycopy(poll, 0, b, 5, poll.length);
        send(b);
    }

    @Override void didStart() { sendTag("NXDNP"); }

    @Override void tick() { sendTag("NXDNP"); }

    @Override void willStop() { sendTag("NXDNU"); }

    /** "NXDND" + source + talkgroup + flags (the low byte of info) + 33-byte frame. */
    @Override
    void send(byte[] frame, int info) {
        byte[] p = new byte[10 + frame.length];
        System.arraycopy("NXDND".getBytes(StandardCharsets.US_ASCII), 0, p, 0, 5);
        System.arraycopy(txHeader, 0, p, 5, 4);
        p[9] = (byte) info;
        System.arraycopy(frame, 0, p, 10, frame.length);
        send(p);
    }

    @Override
    void received(byte[] b) {
        if (b.length < 5) {
            return;
        }
        String tag = new String(b, 0, 5, StandardCharsets.UTF_8);
        if (tag.equals("NXDNP")) {
            if (!linked) {
                linked = true;
                listener.linked("Linked to talkgroup");
            }
        } else if (tag.equals("NXDND") && b.length == 43) {
            int src = (b[5] & 0xFF) << 8 | (b[6] & 0xFF);
            if (src != source) {
                source = src;
                // NXDN IDs are their own plan, not DMR IDs: no radioid.net DMR lookup.
                listener.talker("NXDN ID " + src, 0);
            }
            listener.frame(Arrays.copyOfRange(b, 10, 43), b[9] & 0xFF);
            if ((b[9] & 0x08) != 0) {
                source = -1;
                listener.talker(null, 0);
            }
        }
    }
}
