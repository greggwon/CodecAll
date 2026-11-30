package org.wonderly.vocals.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;
import javax.swing.Timer;

/**
 * D-STAR reflector over DExtra (XRF/XLX, UDP 30001), as CodecAll's DStarLink:
 *   link   callsign(7) + local module, local module, reflector module, 0x00
 *   poll   callsign(8) + 0x00, every tick
 *   unlink as link, with reflector module ' '
 *   reflector -> client: 14-byte link reply ("ACK"/"NAK" at offset 10),
 *   polls, "DSVT" streams: 56-byte header (MY callsign at 42, suffix at
 *   50) and 27-byte voice packets (sequence at 14, bit 6 = last frame;
 *   9-byte AMBE frame at 15, 3 bytes slow data).
 *   TX uses the same packets, as captured from the reflector:
 *   header "DSVT" 10 00 00 00 20 00 01 02 + stream(2) + 80 + flags(3)
 *   + RPT2 (reflector + module) + RPT1 (our callsign + local module)
 *   + UR "CQCQCQ" + MY(8) + suffix(4) + CRC(2);
 *   voice  "DSVT" 20 00 00 00 20 00 01 02 + stream(2) + sequence
 *   + 9 voice + 3 slow-data bytes.
 *
 * Or over DPlus (REF, UDP 20001), when the port is 20001:
 *   connect 05 00 18 00 01 (echoed back), then login 1C C0 04 00 +
 *   callsign(16, zero-padded) + "DV019999"; reply 08 C0 04 00 + "OKRW"
 *   (may transmit), "OKRO" (receive only: the callsign is not registered
 *   for transmit there), or a refusal ("BUSY").
 *   poll 03 60 00 every second, both ways; disconnect 05 00 18 00 00.
 *   The same DSVT packets, each after a 2-byte length (0x80 in the high
 *   bits): header 3A 80, voice 1D 80. The reflector sends every module's
 *   traffic, so headers are filtered on the module in RPT1/RPT2; the
 *   header we send carries RPT1 reflector + module, RPT2 reflector + G.
 *   Before linking, DPlus clients tell the trust's auth server (TCP
 *   auth.dstargateway.org:20001) the callsign they use from this address:
 *   38 C0 01 00 + callsign(8, space-padded) + "DV019999" and client
 *   fields, 56 bytes; the reply (the reflector list) is read to the end
 *   and not used.
 */
final class DStarLink extends Link {
    private static final byte LOCAL_MODULE = 'B';
    static final String AUTH_HOST = "auth.dstargateway.org";
    private static final byte[] DSVT = "DSVT".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PREFIX = { 0x00, 0x00, 0x00, 0x20, 0x00, 0x01, 0x02 };
    private static final byte[] DPLUS_CONNECT = { 0x05, 0x00, 0x18, 0x00, 0x01 };
    private static final byte[] DPLUS_DISCONNECT = { 0x05, 0x00, 0x18, 0x00, 0x00 };
    private final byte[] call8 = new byte[8], my8 = new byte[8], reflector8 = new byte[8];
    private final byte[] callsign;
    private final byte module;
    /** DPlus framing (REF) instead of DExtra. */
    private final boolean dplus;
    private boolean linked, readOnly;
    private int stream = -1, txStream;
    private Timer pollTimer;

    DStarLink(String host, int port, String callsign, String reflector, char module) {
        super(host, port);
        dplus = port == 20001;
        byte[] c = callsign.toUpperCase().getBytes(StandardCharsets.US_ASCII);
        this.callsign = Arrays.copyOf(c, Math.min(8, c.length));
        Arrays.fill(call8, (byte) ' ');
        System.arraycopy(c, 0, call8, 0, Math.min(7, c.length));
        call8[7] = LOCAL_MODULE;
        Arrays.fill(my8, (byte) ' ');
        System.arraycopy(c, 0, my8, 0, Math.min(7, c.length));
        this.module = (byte) (module >= 'A' && module <= 'Z' ? module : 'A');
        byte[] r = reflector.toUpperCase().getBytes(StandardCharsets.US_ASCII);
        Arrays.fill(reflector8, (byte) ' ');
        System.arraycopy(r, 0, reflector8, 0, Math.min(7, r.length));
        reflector8[7] = this.module;
    }

    static byte[] cat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int o = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, o, p.length);
            o += p.length;
        }
        return out;
    }

    /**
     * The 41-byte D-STAR radio header (flags, RPT2, RPT1, UR, MY, suffix,
     * CRC-CCITT reflected, poly 0x8408, preset 0xFFFF, inverted, low byte
     * first; the JARL header layout).
     */
    byte[] radioHeader() {
        byte[] rpt2 = dplus ? Arrays.copyOf(reflector8, 8) : reflector8;
        if (dplus) rpt2[7] = 'G';
        byte[] rpt1 = dplus ? reflector8 : call8;
        byte[] h = cat(new byte[3], rpt2, rpt1, "CQCQCQ  ".getBytes(StandardCharsets.US_ASCII), my8,
                "    ".getBytes(StandardCharsets.US_ASCII));
        int crc = 0xFFFF;
        for (byte b : h) {
            crc ^= b & 0xFF;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 1) != 0 ? crc >> 1 ^ 0x8408 : crc >> 1;
            }
        }
        crc = ~crc & 0xFFFF;
        return cat(h, new byte[] { (byte) crc, (byte) (crc >> 8) });
    }

    /**
     * One radio frame from DSTAREngine: 9 voice + 3 slow-data bytes, info =
     * sequence byte (0x40 = last). A new transmission starts with the
     * header, sent twice: one lost header loses the whole transmission.
     */
    @Override
    void send(byte[] frame, int info) {
        if (readOnly) {
            return;
        }
        if (txStream == 0) {
            txStream = ThreadLocalRandom.current().nextInt(1, 0x10000);
            byte[] hdr = cat(dplus ? new byte[] { 0x3A, (byte) 0x80 } : new byte[0], DSVT, new byte[] { 0x10 }, PREFIX,
                    new byte[] { (byte) txStream, (byte) (txStream >> 8), (byte) 0x80 }, radioHeader());
            send(hdr);
            send(hdr);
        }
        byte[] p = cat(dplus ? new byte[] { 0x1D, (byte) 0x80 } : new byte[0], DSVT, new byte[] { 0x20 }, PREFIX,
                new byte[] { (byte) txStream, (byte) (txStream >> 8), (byte) info }, frame);
        send(p);
        if ((info & DSTAREngine.LAST_FRAME) != 0) {
            txStream = 0;
        }
    }

    private void sendLink(byte remote) {
        send(cat(call8, new byte[] { LOCAL_MODULE, remote, 0 }));
    }

    @Override
    void didStart() {
        if (dplus) {
            authenticate(() -> send(DPLUS_CONNECT));
        } else {
            sendLink(module);
        }
    }

    /** The auth server step, then next on the Swing thread (also when it fails: REF069 links without it). */
    private void authenticate(Runnable next) {
        byte[] p = new byte[56];
        p[0] = 0x38; p[1] = (byte) 0xC0; p[2] = 0x01; p[3] = 0x00;
        Arrays.fill(p, 4, 12, (byte) ' ');
        System.arraycopy(callsign, 0, p, 4, callsign.length);
        System.arraycopy("DV019999".getBytes(StandardCharsets.US_ASCII), 0, p, 12, 8);
        System.arraycopy("W7IB2".getBytes(StandardCharsets.US_ASCII), 0, p, 28, 5);
        System.arraycopy("DHS0257".getBytes(StandardCharsets.US_ASCII), 0, p, 40, 7);
        Thread t = new Thread(() -> {
            int got = 0;
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(AUTH_HOST, 20001), 10000);
                s.setSoTimeout(15000);
                OutputStream out = s.getOutputStream();
                out.write(p);
                out.flush();
                InputStream in = s.getInputStream();
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) {
                    got += n;
                }
                System.err.println("DPlus auth: " + got + " bytes from " + AUTH_HOST);
            } catch (IOException e) {
                System.err.println("DPlus auth: " + got + " bytes from " + AUTH_HOST + " (" + e.getMessage() + ")");
            }
            onEdt(next);
        }, "dplus auth");
        t.setDaemon(true);
        t.start();
    }

    @Override
    void tick() {
        if (!dplus) {
            send(cat(call8, new byte[] { 0 }));
        }
    }

    @Override
    void willStop() {
        if (pollTimer != null) {
            pollTimer.stop();
            pollTimer = null;
        }
        if (dplus) {
            send(DPLUS_DISCONNECT);
        } else {
            sendLink((byte) ' ');
        }
    }

    private static boolean startsWith(byte[] b, byte[] p) {
        if (b.length < p.length) return false;
        for (int i = 0; i < p.length; i++) if (b[i] != p[i]) return false;
        return true;
    }

    /** DPlus control packets; true when b was one. */
    private boolean dplusControl(byte[] b) {
        if (Arrays.equals(b, DPLUS_CONNECT)) {
            byte[] login = new byte[28];
            login[0] = 0x1C; login[1] = (byte) 0xC0; login[2] = 0x04; login[3] = 0x00;
            System.arraycopy(callsign, 0, login, 4, callsign.length);
            System.arraycopy("DV019999".getBytes(StandardCharsets.US_ASCII), 0, login, 20, 8);
            send(login);
            return true;
        }
        if (b.length == 8 && startsWith(b, new byte[] { 0x08, (byte) 0xC0, 0x04, 0x00 })) {
            String reply = new String(b, 4, 4, StandardCharsets.US_ASCII);
            if (!reply.startsWith("OK")) {
                fail("Reflector refused the login (" + reply + ")");
                return true;
            }
            readOnly = reply.equals("OKRO");
            if (!linked) {
                linked = true;
                pollTimer = new Timer(1000, e -> send(new byte[] { 0x03, 0x60, 0x00 }));
                pollTimer.start();
                listener.linked("Linked to module " + (char) module
                        + (readOnly ? " (receive only: callsign not registered for transmit)" : ""));
            }
            return true;
        }
        return b.length < 8;
    }

    @Override
    void received(byte[] p) {
        byte[] b = p;
        if (dplus) {
            if (dplusControl(b)) {
                return;
            }
            if (b.length <= 2) return;
            b = Arrays.copyOfRange(b, 2, b.length);
        } else if (b.length == 14) {
            String reply = new String(b, 10, 3, StandardCharsets.US_ASCII);
            if (reply.equals("ACK")) {
                if (!linked) {
                    linked = true;
                    listener.linked("Linked to module " + (char) module);
                }
            } else {
                fail("Reflector refused the link (" + reply + ")");
            }
            return;
        }
        if (b.length < 27 || !startsWith(b, DSVT)) return;
        int sid = (b[12] & 0xFF) | (b[13] & 0xFF) << 8;
        if (b.length == 56) {
            // DPlus carries every module: only ours (RPT1 or RPT2).
            if (dplus && b[25] != module && b[33] != module) {
                return;
            }
            if (stream != sid) {
                stream = sid;
                String my = new String(b, 42, 8, StandardCharsets.US_ASCII).trim();
                String sfx = new String(b, 50, 4, StandardCharsets.US_ASCII).trim();
                listener.talker(sfx.isEmpty() ? my : my + "/" + sfx, 0);
            }
        } else {
            if (dplus && stream != sid) {
                return;
            }
            listener.frame(Arrays.copyOfRange(b, 15, 24), b[14] & 0xFF);
            if ((b[14] & 0x40) != 0) {
                stream = -1;
                listener.talker(null, 0);
            }
        }
    }
}
