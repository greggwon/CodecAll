package org.wonderly.vocals.app;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Callsign lookup for the numeric radio IDs DMR and P25 (which uses DMR
 * IDs) carry, from radioid.net's public user API
 * (https://radioid.net/api/dmr/user/?id=N), as CodecAll's RadioID.swift.
 * Answers are kept in memory for the run. Swing thread only.
 */
final class RadioIDs {
    /** radioid.net's registration for an ID. */
    static final class User {
        final String callsign, name, place;

        User(String callsign, String name, String place) {
            this.callsign = callsign;
            this.name = name;
            this.place = place;
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final Map<Integer, User> CACHE = new HashMap<>();
    private static final Map<Integer, List<Consumer<User>>> WAITING = new HashMap<>();
    private static final User NONE = new User("", "", "");

    private RadioIDs() {}

    /** The cached answer, or null if not known (yet). */
    static User cached(int id) {
        User u = CACHE.get(id);
        return u == NONE ? null : u;
    }

    /** Calls done on the Swing thread with the registration, or null if there is none. */
    static void lookup(int id, Consumer<User> done) {
        if (CACHE.containsKey(id)) {
            done.accept(cached(id));
            return;
        }
        List<Consumer<User>> w = WAITING.computeIfAbsent(id, k -> new ArrayList<>());
        w.add(done);
        if (w.size() > 1) {
            return;
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://radioid.net/api/dmr/user/?id=" + id))
                .timeout(Duration.ofSeconds(15)).build();
        HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((resp, err) -> {
            User u = err == null && resp.statusCode() == 200 ? parse(resp.body()) : null;
            Link.onEdt(() -> {
                if (err == null) {
                    CACHE.put(id, u == null ? NONE : u);
                }
                for (Consumer<User> c : WAITING.remove(id)) {
                    c.accept(u);
                }
            });
        });
    }

    /** {"count":1,"results":[{"callsign":"W5GGW","fname":"Gregg","surname":"","city":...,"state":...,"country":...}]} */
    private static User parse(String json) {
        String call = field(json, "callsign");
        if (call.isEmpty()) {
            return null;
        }
        String name = (field(json, "fname") + " " + field(json, "surname")).trim();
        List<String> place = new ArrayList<>();
        for (String k : new String[] { "city", "state", "country" }) {
            if (!field(json, k).isEmpty()) {
                place.add(field(json, k));
            }
        }
        return new User(call.toUpperCase(), name, String.join(", ", place));
    }

    private static String field(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        return m.find() ? m.group(1).replace("\\/", "/") : "";
    }
}
