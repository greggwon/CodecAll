package org.wonderly.vocals.app;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * YSF reflector (UDP, port 42000), as CodecAll's YSFLink:
 *   client -> reflector  "YSFP" + callsign(10)  poll, every 5 s
 *                        "YSFU" + callsign(10)  unlink
 *   reflector -> client  "YSFP" + name          poll reply
 *                        "YSFD" + gateway(10) + source(10) + destination(10)
 *                        + 1 byte (bit 0: end of transmission)
 *                        + 120-byte radio frame                (155 bytes)
 * TX sends "YSFD" the same way (YSFEngine builds the frames).
 */
final class YSFLink extends Link {
    private final byte[] call10 = new byte[10];
    private boolean linked;
    private byte[] talker;
    private int txCounter;

    YSFLink(String host, int port, String callsign) {
        super(host, port);
        Arrays.fill(call10, (byte) 0x20);
        byte[] c = callsign.toUpperCase().getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(c, 0, call10, 0, Math.min(10, c.length));
    }

    private void sendTag(String tag) {
        byte[] b = Arrays.copyOf(tag.getBytes(StandardCharsets.US_ASCII), 14);
        System.arraycopy(call10, 0, b, 4, 10);
        send(b);
    }

    @Override void didStart() { sendTag("YSFP"); }

    @Override void tick() { sendTag("YSFP"); }

    @Override void willStop() { sendTag("YSFU"); }

    /** "YSFD" + gateway + source + destination + (counter << 1 | end) + frame. */
    @Override
    void send(byte[] frame, int info) {
        int end = (info & END_OF_TRANSMISSION) != 0 ? 1 : 0;
        byte[] p = new byte[35 + frame.length];
        System.arraycopy("YSFD".getBytes(StandardCharsets.US_ASCII), 0, p, 0, 4);
        System.arraycopy(call10, 0, p, 4, 10);
        System.arraycopy(call10, 0, p, 14, 10);
        System.arraycopy("ALL       ".getBytes(StandardCharsets.US_ASCII), 0, p, 24, 10);
        p[34] = (byte) ((txCounter & 0x7F) << 1 | end);
        System.arraycopy(frame, 0, p, 35, frame.length);
        send(p);
        txCounter = end != 0 ? 0 : txCounter + 1;
    }

    private static String text(byte[] b, int from, int to) {
        return new String(b, from, to - from, StandardCharsets.UTF_8).trim();
    }

    @Override
    void received(byte[] b) {
        if (b.length < 4) {
            return;
        }
        String tag = new String(b, 0, 4, StandardCharsets.UTF_8);
        if (tag.equals("YSFP")) {
            if (!linked) {
                linked = true;
                String name = text(b, 4, b.length);
                listener.linked("Linked to " + (name.isEmpty() ? "reflector" : name));
            }
        } else if (tag.equals("YSFD") && b.length == 155) {
            byte[] src = Arrays.copyOfRange(b, 14, 24);
            if (!Arrays.equals(talker, src)) {
                talker = src;
                String s = text(b, 14, 24), gw = text(b, 4, 14);
                listener.talker(gw.isEmpty() || gw.equals(s) ? s : s + " via " + gw, 0);
            }
            listener.frame(Arrays.copyOfRange(b, 35, 155), 0);
            if ((b[34] & 1) != 0) {
                talker = null;
                listener.talker(null, 0);
            }
        }
    }
}
