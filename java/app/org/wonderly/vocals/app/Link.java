package org.wonderly.vocals.app;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.Arrays;
import javax.swing.SwingUtilities;

/**
 * A network transport (CodecAll's Links.swift): logs in, keeps the session
 * alive, hands over raw radio frames and sends the frames a FrameEngine
 * builds for transmission. This base class is the UDP plumbing: a socket
 * to the host, a receive thread and a 5 s tick. Every event reaches the
 * Listener on the Swing thread.
 */
abstract class Link {
    interface Listener {
        void linked(String what);
        void failed(String why);
        /** A step of a login that takes several ("Logging in to the directory"). */
        default void progress(String what) {}
        void packet();
        /** Someone started talking (who != null) or stopped (who == null); dmrID is 0 if none. */
        void talker(String who, int dmrID);
        void frame(byte[] frame, int info);
    }

    /** info bit for the last frame of a transmission. */
    static final int END_OF_TRANSMISSION = 0x100;

    Listener listener;
    final String host;
    final int port;
    private DatagramSocket socket;
    private volatile boolean stopped;
    private Thread receiver, ticker;

    Link(String host, int port) {
        this.host = host;
        this.port = port;
    }

    /** Opens the socket on a background thread (name lookup can block). */
    void start() {
        receiver = new Thread(() -> {
            try {
                socket = new DatagramSocket();
                socket.connect(new InetSocketAddress(host, port));
            } catch (SocketException | IllegalArgumentException e) {
                fail("Network error: " + e.getMessage());
                return;
            }
            if (socket.getInetAddress() == null) {
                fail("Cannot find " + host);
                return;
            }
            onEdt(this::didStart);
            ticker = new Thread(() -> {
                while (!stopped) {
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    onEdt(this::tick);
                }
            }, "link tick");
            ticker.setDaemon(true);
            ticker.start();
            byte[] buf = new byte[2048];
            while (!stopped) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(p);
                } catch (IOException e) {
                    if (!stopped) {
                        fail("Receive stopped: " + e.getMessage());
                    }
                    return;
                }
                byte[] b = Arrays.copyOf(p.getData(), p.getLength());
                onEdt(() -> {
                    if (!stopped && b.length > 0) {
                        listener.packet();
                        received(b);
                    }
                });
            }
        }, "link " + host);
        receiver.setDaemon(true);
        receiver.start();
    }

    /** Says goodbye (willStop) and closes. */
    void stop() {
        if (stopped) {
            return;
        }
        willStop();
        stopped = true;
        if (ticker != null) {
            ticker.interrupt();
        }
        if (socket != null) {
            socket.close();
        }
    }

    void send(byte[] b) {
        DatagramSocket s = socket;
        if (s == null || stopped) {
            return;
        }
        try {
            s.send(new DatagramPacket(b, b.length));
        } catch (IOException e) {
            System.err.println(host + ": send failed: " + e.getMessage());
        }
    }

    /** TX: one radio frame from the engine. Receive-only links ignore it. */
    void send(byte[] frame, int info) {}

    void fail(String why) {
        if (stopped) {
            return;
        }
        stop();
        onEdt(() -> listener.failed(why));
    }

    static void onEdt(Runnable r) {
        SwingUtilities.invokeLater(r);
    }

    // Overridden by the protocols; called on the Swing thread.
    void didStart() {}
    void tick() {}
    void willStop() {}
    abstract void received(byte[] b);
}
