package org.wonderly.vocals.app;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.Timer;

/**
 * Keeps each registered account logged in to its directory while at least
 * one EchoLink channel uses it, so other stations accept connections from
 * it (CodecAll's EchoLinkPresence): a login at once, then every 360 s
 * (BUSY while a station connection is up), and a logoff when the last
 * channel goes. Swing thread only; the directory exchanges run on
 * background threads.
 */
final class EchoLinkPresence {
    static final EchoLinkPresence SHARED = new EchoLinkPresence();
    static final int REFRESH_SECONDS = 360;

    /** The outcome of a login: the server address, or the error. */
    static final class Result {
        final String server, error;

        Result(String server, String error) { this.server = server; this.error = error; }
    }

    /** By callsign: the last good login time (ms) and the last error. */
    final Map<String, Long> lastLogin = new HashMap<>();
    final Map<String, String> lastError = new HashMap<>();
    private final Map<Object, EchoLinkDirectory.Account> channels = new HashMap<>();
    private final Set<String> busy = new HashSet<>();
    private Timer timer;

    private EchoLinkPresence() {}

    private Map<String, EchoLinkDirectory.Account> accounts() {
        Map<String, EchoLinkDirectory.Account> a = new HashMap<>();
        for (EchoLinkDirectory.Account s : channels.values()) {
            if (!s.callsign.isEmpty() && !s.password.isEmpty()) {
                a.put(s.key(), s);
            }
        }
        return a;
    }

    /** Adds or updates a channel's account; logs it in if it is new or changed. */
    void register(Object id, EchoLinkDirectory.Account account) {
        Map<String, EchoLinkDirectory.Account> before = accounts();
        channels.put(id, account);
        String key = account.key();
        EchoLinkDirectory.Account now = accounts().get(key);
        if (now != null && !now.equals(before.get(key))) {
            login(key);
        }
        if (timer == null) {
            timer = new Timer(REFRESH_SECONDS * 1000, e -> accounts().keySet().forEach(this::login));
            timer.start();
        }
    }

    void unregister(Object id) {
        EchoLinkDirectory.Account old = channels.remove(id);
        if (old == null) {
            return;
        }
        if (!accounts().containsKey(old.key()) && !old.password.isEmpty()) {
            background(() -> EchoLinkDirectory.logoff(old));
            lastLogin.remove(old.key());
            lastError.remove(old.key());
        }
        if (channels.isEmpty() && timer != null) {
            timer.stop();
            timer = null;
        }
    }

    /** A station connection for this callsign started or ended. */
    void setBusy(String callsign, boolean on) {
        String key = callsign.toUpperCase();
        if (on) busy.add(key); else busy.remove(key);
        if (!on && accounts().containsKey(key)) {
            login(key);
        }
    }

    /** Logs in now (also before every station contact); done gets the result on the Swing thread. */
    void login(EchoLinkDirectory.Account account, boolean busy, Consumer<Result> done) {
        String key = account.key();
        background(() -> {
            Result r;
            try {
                r = new Result(EchoLinkDirectory.login(account, busy), null);
            } catch (Exception e) {
                r = new Result(null, e.getMessage() == null ? e.toString() : e.getMessage());
            }
            Result result = r;
            Link.onEdt(() -> {
                if (result.error == null) {
                    lastLogin.put(key, System.currentTimeMillis());
                    lastError.remove(key);
                } else {
                    lastError.put(key, result.error);
                }
                done.accept(result);
            });
        });
    }

    private void login(String key) {
        EchoLinkDirectory.Account a = accounts().get(key);
        if (a == null) {
            return;
        }
        login(a, busy.contains(key), r -> {
            if (r.error != null) {
                System.err.println("EchoLink " + key + ": " + r.error);
            }
        });
    }

    private static void background(Runnable r) {
        Thread t = new Thread(r, "echolink directory");
        t.setDaemon(true);
        t.start();
    }
}
