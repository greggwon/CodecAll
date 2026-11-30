package org.wonderly.vocals.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * EchoLink directory (TCP 5200, one request per connection), as CodecAll's
 * EchoLink.swift (protocol facts from the user's Javecho, which follows
 * the Windows client and theBridge). servers.echolink.org rotates its
 * A/AAAA records, so each request resolves it again, except that a
 * Connect fetches the list from the address that took its login:
 *   login   "l" + call + AC AC + password + CR + "ONLINE"|"BUSY" + version
 *           + "(HH:mm)" + CR + location + CR  ->  "OK"
 *   logoff  the same with "OFF-V" + version in place of the status
 *   list    "S"  ->  4-byte length (little-endian) + zlib stream:
 *           "@@@", count, then per station call, info, node number, IP
 *           (one line each), "+++". Only for a logged-in address.
 * The calls block: run them off the Swing thread. The password is never
 * logged.
 */
final class EchoLinkDirectory {
    static final int PORT = 5200;
    static final String VERSION = "1.0C";

    /** One directory account (an EchoLink channel's login). */
    static final class Account {
        final String server, callsign, password, location;

        Account(String server, String callsign, String password, String location) {
            this.server = server == null || server.isEmpty() ? "servers.echolink.org" : server;
            this.callsign = callsign.trim();
            this.password = password;
            this.location = location;
        }

        String key() { return callsign.toUpperCase(); }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Account)) return false;
            Account a = (Account) o;
            return server.equals(a.server) && callsign.equals(a.callsign) && password.equals(a.password)
                    && location.equals(a.location);
        }

        @Override
        public int hashCode() { return (server + callsign + location).hashCode() * 31 + password.hashCode(); }
    }

    static final class Station {
        final String callsign, info, node, ip;

        Station(String callsign, String info, String node, String ip) {
            this.callsign = callsign; this.info = info; this.node = node; this.ip = ip;
        }
    }

    static final class DirectoryException extends Exception {
        DirectoryException(String m) { super(m); }
    }

    /** The reply, and the address of the server that gave it. */
    static final class Reply {
        final byte[] data;
        final String server;

        Reply(byte[] data, String server) { this.data = data; this.server = server; }
    }

    private EchoLinkDirectory() {}

    static Reply exchange(String server, byte[] request) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(server, PORT), 15000);
            s.setSoTimeout(20000);
            String used = s.getInetAddress().getHostAddress();
            s.getOutputStream().write(request);
            s.getOutputStream().flush();
            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            InputStream in = s.getInputStream();
            byte[] buf = new byte[65536];
            try {
                for (int n; (n = in.read(buf)) > 0; ) {
                    reply.write(buf, 0, n);
                }
            } catch (IOException e) {
                if (reply.size() == 0) throw e;
            }
            return new Reply(reply.toByteArray(), used);
        }
    }

    /** The login (or logoff) request. Javecho's clock format, HH:mm. */
    static byte[] loginRequest(Account a, String status, LocalTime now) {
        ByteArrayOutputStream d = new ByteArrayOutputStream();
        String time = now.format(DateTimeFormatter.ofPattern("HH:mm"));
        String location = a.location.trim();
        d.writeBytes(("l" + a.callsign.toUpperCase()).getBytes(StandardCharsets.UTF_8));
        d.write(0xAC);
        d.write(0xAC);
        d.writeBytes(a.password.getBytes(StandardCharsets.UTF_8));
        d.write(0x0D);
        d.writeBytes((status + "(" + time + ")\r" + (location.isEmpty() ? "CodecAll" : location) + "\r")
                .getBytes(StandardCharsets.UTF_8));
        return d.toByteArray();
    }

    /** Logs in as ONLINE or BUSY; returns the address of the server that answered "OK". */
    static String login(Account a, boolean busy) throws IOException, DirectoryException {
        Reply r = exchange(a.server, loginRequest(a, (busy ? "BUSY" : "ONLINE") + VERSION, LocalTime.now()));
        System.err.println("EchoLink " + a.server + " (" + r.server + "): login " + a.key() + (busy ? " BUSY" : " ONLINE"));
        if (r.data.length >= 2 && r.data[0] == 'O' && r.data[1] == 'K') {
            return r.server;
        }
        String text = new String(r.data, 0, Math.min(80, r.data.length), StandardCharsets.UTF_8).trim();
        throw new DirectoryException("Directory login refused" + (text.isEmpty() ? "" : ": " + text));
    }

    static void logoff(Account a) {
        try {
            exchange(a.server, loginRequest(a, "OFF-V" + VERSION, LocalTime.now()));
            System.err.println("EchoLink " + a.server + ": logoff " + a.key());
        } catch (IOException e) {
            System.err.println("EchoLink " + a.server + ": logoff failed: " + e.getMessage());
        }
    }

    /** The station list (log in first: a logged-out address gets a "NOT LOGGED IN" message list). */
    static List<Station> stations(String server) throws IOException, DirectoryException {
        return parseList(exchange(server, new byte[] { 'S' }).data);
    }

    static List<Station> parseList(byte[] b) throws DirectoryException {
        String text;
        if (b.length >= 3 && b[0] == '@' && b[1] == '@' && b[2] == '@') {
            text = new String(b, StandardCharsets.UTF_8);
        } else {
            // 4-byte length, then a zlib stream (2-byte header + deflate).
            if (b.length <= 6) throw new DirectoryException("Short station list");
            long size = (b[0] & 0xFF) | (b[1] & 0xFF) << 8 | (b[2] & 0xFF) << 16 | (long) (b[3] & 0xFF) << 24;
            if (size <= 0 || size >= 64 << 20) throw new DirectoryException("Bad station list length");
            byte[] out = new byte[(int) size];
            Inflater inf = new Inflater();
            inf.setInput(b, 4, b.length - 4);
            int n;
            try {
                n = inf.inflate(out);
            } catch (DataFormatException e) {
                n = 0;
            } finally {
                inf.end();
            }
            if (n <= 0) throw new DirectoryException("Station list did not decompress");
            text = new String(out, 0, n, StandardCharsets.UTF_8);
        }
        List<String> lines = new ArrayList<>();
        for (String l : text.split("\n", -1)) {
            lines.add(l.replace("\r", ""));
        }
        int count;
        try {
            if (lines.size() < 2 || !lines.get(0).equals("@@@")) throw new NumberFormatException();
            count = Integer.parseInt(lines.get(1).trim());
        } catch (NumberFormatException e) {
            throw new DirectoryException("Unexpected station list");
        }
        lines = lines.subList(2, lines.size());
        List<Station> list = new ArrayList<>();
        for (int i = 0; i < count && i * 4 + 3 < lines.size(); i++) {
            list.add(new Station(lines.get(i * 4).trim(), lines.get(i * 4 + 1).trim(), lines.get(i * 4 + 2).trim(),
                    lines.get(i * 4 + 3).trim()));
        }
        if (list.stream().allMatch(s -> s.ip.equals("127.0.0.1"))) {
            StringBuilder msg = new StringBuilder();
            for (Station s : list) {
                for (String w : s.info.split(" ")) {
                    if (!w.isEmpty()) msg.append(msg.length() == 0 ? "" : " ").append(w);
                }
            }
            throw new DirectoryException(msg.length() == 0 ? "Directory sent no stations" : msg.toString());
        }
        return list;
    }

    /** For tests: bytes equal. */
    static boolean same(byte[] a, byte[] b) { return Arrays.equals(a, b); }
}
