package org.wonderly.vocals.app;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.swing.Timer;

/**
 * Connection to one EchoLink station, node or conference (CodecAll's
 * EchoLinkLink): directory login (port trigger, account check), station
 * lookup, then SDES every 8 s and GSM audio both ways until Disconnect
 * sends BYE.
 *   5199  RTCP: RR + SDES every 8 s; the station answers with its own
 *         SDES (that is the link); RR + BYE to disconnect.
 *   5198  audio: C0 03 + sequence(2) + 8 zero bytes + four 33-byte GSM
 *         frames (80 ms); "oNDATA" + text: station information.
 * Both UDP ports are bound locally to the same numbers, as EchoLink
 * requires (another EchoLink program running holds them).
 */
final class EchoLinkLink extends Link {
    static final int DATA_PORT = 5198, CONTROL_PORT = 5199;
    /** Audio gap that ends a received transmission (Javecho's receive hang), ms. */
    static final int RECEIVE_HANG_MS = 1200;

    private final EchoLinkDirectory.Account account;
    private final String destination;
    private volatile DatagramSocket data, control;
    private Timer timer, hang;
    private volatile boolean stopped;
    private boolean linked, receiving;
    private String remoteName;
    private int txSeq, sdesTries, heard5199, heard5198;
    private EchoLinkDirectory.Station station;

    EchoLinkLink(EchoLinkDirectory.Account account, String destination) {
        super(account.server, EchoLinkDirectory.PORT);
        this.account = account;
        this.destination = destination.trim().toUpperCase();
        remoteName = this.destination;
    }

    @Override
    void start() {
        listener.progress("Logging in to the EchoLink directory (TCP 5200)…");
        EchoLinkPresence.SHARED.login(account, true, r -> {
            if (stopped) return;
            if (r.error != null) {
                fail(r.error);
                return;
            }
            // The list comes from the server that took the login: the
            // rotating name could reach one that has not heard of it.
            listener.progress("Directory login OK (" + r.server + "); looking up " + destination + "…");
            Thread t = new Thread(() -> {
                try {
                    List<EchoLinkDirectory.Station> list = EchoLinkDirectory.stations(r.server);
                    EchoLinkDirectory.Station st = list.stream()
                            .filter(s -> s.callsign.toUpperCase().equals(destination) || s.node.equals(destination))
                            .findFirst().orElse(null);
                    onEdt(() -> {
                        if (stopped) return;
                        if (st == null) fail(destination + " is not logged in to EchoLink");
                        else open(st);
                    });
                } catch (Exception e) {
                    onEdt(() -> fail(e.getMessage() == null ? e.toString() : e.getMessage()));
                }
            }, "echolink list");
            t.setDaemon(true);
            t.start();
        });
    }

    private DatagramSocket bind(String ip, int port) throws SocketException {
        DatagramSocket s = new DatagramSocket(null);
        s.setReuseAddress(true);
        try {
            s.bind(new InetSocketAddress(port));
        } catch (SocketException e) {
            s.close();
            throw new SocketException("UDP " + port + ": " + e.getMessage() + ". Is another EchoLink program running?");
        }
        s.connect(new InetSocketAddress(ip, port));
        return s;
    }

    private void open(EchoLinkDirectory.Station st) {
        System.err.println("EchoLink " + st.callsign + " (node " + st.node + ") at " + st.ip + ": " + st.info);
        remoteName = st.callsign;
        station = st;
        EchoLinkPresence.SHARED.setBusy(account.callsign, true);
        try {
            control = bind(st.ip, CONTROL_PORT);
            data = bind(st.ip, DATA_PORT);
        } catch (SocketException e) {
            fail("Network error: " + e.getMessage());
            return;
        }
        receive(control, true);
        receive(data, false);
        sendSDES();
        timer = new Timer(8000, e -> sendSDES());
        timer.start();
    }

    private void receive(DatagramSocket s, boolean isControl) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[2048];
            while (!stopped) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (IOException e) {
                    if (!stopped) onEdt(() -> fail("Network error: UDP " + (isControl ? CONTROL_PORT : DATA_PORT) + ": " + e.getMessage()));
                    return;
                }
                byte[] b = Arrays.copyOf(p.getData(), p.getLength());
                onEdt(() -> {
                    if (stopped || b.length == 0) return;
                    if (isControl) controlPacket(b); else dataPacket(b);
                });
            }
        }, "echolink " + (isControl ? CONTROL_PORT : DATA_PORT));
        t.setDaemon(true);
        t.start();
    }

    private static void send(DatagramSocket s, byte[] b) {
        if (s == null) return;
        try {
            s.send(new DatagramPacket(b, b.length));
        } catch (IOException e) {
            System.err.println("EchoLink send failed: " + e.getMessage());
        }
    }

    /**
     * Our info text on the audio port, as Javecho sends on connecting
     * ("oNDATACONF" + "Station CALL\r\rNAME\rQTH\r\r" + info). Being outbound
     * on UDP 5198, it also opens the router's NAT mapping for the audio
     * coming back, which nothing else we send would do until we transmit.
     */
    private void sendInfo() {
        String text = "Station " + account.callsign.toUpperCase() + "\r\r\r" + account.location + "\r\rCodecAll";
        send(data, ("oNDATACONF" + text).getBytes(StandardCharsets.UTF_8));
    }

    private void sendSDES() {
        send(control, EchoLinkRTCP.sdes(account.callsign, "", "CodecAll"));
        if (linked || station == null) return;
        sdesTries++;
        String to = station.callsign + " (node " + station.node + ", " + station.ip + ")";
        // The station answers station info with its own; no answer means the
        // UDP ports are not getting through. Keep sending until a reply or Disconnect.
        if (sdesTries == 1) {
            listener.progress("Calling " + to + ": sent station info to UDP 5199, waiting for its reply…");
        } else {
            listener.progress("Port check failing: no station-info reply from " + to + " after " + sdesTries + " tries. "
                    + "UDP 5198/5199 is not getting through to this computer; check the router's port "
                    + "forwarding (or port triggering). Still trying every 8 s.");
        }
    }

    /** The connected status line: which UDP ports have carried traffic. */
    private String connectedText() {
        String audio = heard5198 > 0 ? "UDP 5198 audio arriving"
                : "UDP 5198: nothing received yet (no one has talked, or the router is blocking it)";
        return "Connected to " + remoteName + ". UDP 5199 replies arriving; " + audio;
    }

    @Override
    void stop() {
        if (stopped) return;
        stopped = true;
        if (timer != null) timer.stop();
        if (hang != null) hang.stop();
        DatagramSocket c = control, d = data;
        if (c != null) {
            String reason = LocalDate.now().format(DateTimeFormatter.ofPattern("MMMyyyy", Locale.US));
            send(c, EchoLinkRTCP.bye(reason));
            c.close();
            if (d != null) d.close();
            EchoLinkPresence.SHARED.setBusy(account.callsign, false);
        }
    }

    @Override
    void fail(String why) {
        if (stopped) return;
        System.err.println("EchoLink " + destination + ": " + why);
        stop();
        listener.failed(why);
    }

    private void controlPacket(byte[] b) {
        listener.packet();
        heard5199++;
        EchoLinkRTCP.Parsed p = EchoLinkRTCP.parse(b);
        if (p.bye) {
            fail(remoteName + " disconnected");
        } else if (p.isSDES() && !linked) {
            linked = true;
            String name = p.items.get(2);
            if (name != null && !name.trim().isEmpty()) {
                remoteName = String.join(" ", name.trim().split("\\s+"));
            }
            listener.linked(connectedText());
            sendInfo();
        }
    }

    void dataPacket(byte[] b) {
        listener.packet();
        heard5198++;
        if (heard5198 == 1 && linked) {
            listener.linked(connectedText());
        }
        if (b.length >= 6 && b[0] == 'o' && b[1] == 'N') {
            int end = 6;
            while (end < b.length && b[end] != 0) end++;
            String text = new String(b, 6, end - 6, StandardCharsets.UTF_8).replace('\r', '\n').trim();
            if (!text.isEmpty()) {
                System.err.println("EchoLink info from " + remoteName + ": " + text.replace('\n', ' '));
            }
            return;
        }
        if (b.length < 12 + 33 || (b[0] & 0xFF) != 0xC0) return;
        int frames = (b.length - 12) / 33, off = b.length - frames * 33;
        if (!receiving) {
            receiving = true;
            listener.talker(remoteName, 0);
        }
        if (hang != null) hang.stop();
        hang = new Timer(RECEIVE_HANG_MS, e -> {
            if (receiving) {
                receiving = false;
                listener.talker(null, 0);
            }
        });
        hang.setRepeats(false);
        hang.start();
        listener.frame(Arrays.copyOfRange(b, off, b.length), 0);
    }

    /** The RTP audio packet for four GSM frames. */
    static byte[] audioPacket(int seq, byte[] gsm) {
        byte[] p = new byte[12 + gsm.length];
        p[0] = (byte) 0xC0;
        p[1] = 0x03;
        p[2] = (byte) (seq >> 8);
        p[3] = (byte) seq;
        System.arraycopy(gsm, 0, p, 12, gsm.length);
        return p;
    }

    /** TX: the frame is four 33-byte GSM frames. */
    @Override
    void send(byte[] frame, int info) {
        if (!linked || frame.length == 0 || data == null) return;
        send(data, audioPacket(txSeq, frame));
        txSeq = (txSeq + 1) & 0xFFFF;
    }

    @Override
    void received(byte[] b) {}
}
