package org.wonderly.vocals.app;

import java.util.ArrayList;
import java.util.List;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/**
 * One network target, as CodecAll's CodecSource: the protocol, its ID
 * (reflector, talkgroup, station), host and port, and the fields that
 * belong to one network each. Kept in java.util.prefs; no passwords are
 * stored.
 */
public final class Channel {
    public Protocol protocol;
    public String id = "";
    public String host = "";
    public int port;
    /** DMR: the talkgroup. */
    public long talkgroup;
    /** NXDN: our NXDN ID; P25: our DMR ID (for TX). */
    public long radioID;
    /** D-STAR: the reflector module. */
    public String module = "A";
    /** EchoLink: our location in the station list. */
    public String location = "";
    public String callsign = "";
    /** DMR hotspot password or EchoLink password: kept for this run only, never saved. */
    public transient String password = "";

    public Channel(Protocol p, String id) {
        protocol = p;
        this.id = id;
        host = p.defaultHost;
        port = p.defaultPort;
    }

    /** Shown in the channel list. */
    public String name() {
        switch (protocol) {
        case DMR: return "DMR " + talkgroup;
        case DSTAR: return id + " " + module;
        default: return protocol.label + " " + id;
        }
    }

    @Override
    public String toString() { return name(); }

    /** The Add menu: CodecAll's presets. */
    public static List<Preset> presets() {
        List<Preset> p = new ArrayList<>();
        p.add(new Preset("DMR", "BrandMeister TG 313136 (Kansas City Wide)",
                dmr("3104.master.brandmeister.network", 54006, 313136)));
        p.add(new Preset("DMR", "TGIF (talkgroup set in TGIF Self Care)", dmr("tgif.network", 62031, 0)));
        p.add(new Preset("DMR", "XLX458 (Kansas City Wide, TG 4001)", dmr("136.35.141.187", 62030, 4001)));
        p.add(new Preset("YSF", "US-KCWide (Kansas City Wide)", at(new Channel(Protocol.YSF, "32453"), "76.196.111.155", 42000)));
        p.add(new Preset("YSF", "DE-Parrot (echo test)", at(new Channel(Protocol.YSF, "99999"), "207.180.235.10", 42020)));
        p.add(new Preset("YSF", "US-PA Parrot (echo test)", at(new Channel(Protocol.YSF, "22022"), "24.229.253.31", 42101)));
        p.add(new Preset(null, "NXDN 31313 (Kansas City Wide)", new Channel(Protocol.NXDN, "31313")));
        p.add(new Preset(null, "P25 31313 (Kansas City Wide)", new Channel(Protocol.P25, "31313")));
        p.add(new Preset("EchoLink", "*ECHOTEST* (node 9999, echoes you back)", new Channel(Protocol.ECHOLINK, "*ECHOTEST*")));
        p.add(new Preset("EchoLink", "W0FH-L", new Channel(Protocol.ECHOLINK, "W0FH-L")));
        p.add(new Preset("D-STAR", "XRF458 A (Kansas City Wide)", dstar("XRF458", "A", "136.35.141.187")));
        p.add(new Preset("D-STAR", "XLX245 Z (Japan)", dstar("XLX245", "Z", "153.171.107.170")));
        p.add(new Preset("D-STAR", "XLX296 Z (Japan, linked to XLX245)", dstar("XLX296", "Z", "153.127.50.48")));
        p.add(new Preset("D-STAR", "XLX301 C (Canberra, Australia)", dstar("XLX301", "C", "44.32.9.156")));
        p.add(new Preset("D-STAR", "XLX033 E (France, linked to XLX933)", dstar("XLX033", "E", "164.132.230.151")));
        return p;
    }

    /** One Add menu entry; group names a submenu, or null for the top level. */
    public static final class Preset {
        public final String group;
        public final String title;
        private final Channel template;

        Preset(String group, String title, Channel template) {
            this.group = group;
            this.title = title;
            this.template = template;
        }

        public Channel make() { return template.copy(); }
    }

    private static Channel dmr(String host, int port, long tg) {
        Channel c = at(new Channel(Protocol.DMR, "0"), host, port);
        c.talkgroup = tg;
        return c;
    }

    private static Channel dstar(String reflector, String module, String host) {
        Channel c = at(new Channel(Protocol.DSTAR, reflector), host, 30001);
        c.module = module;
        return c;
    }

    private static Channel at(Channel c, String host, int port) {
        c.host = host;
        c.port = port;
        return c;
    }

    Channel copy() {
        Channel c = new Channel(protocol, id);
        c.host = host; c.port = port; c.talkgroup = talkgroup; c.radioID = radioID;
        c.module = module; c.location = location; c.callsign = callsign;
        return c;
    }

    private static Preferences node() {
        return Preferences.userRoot().node("org/wonderly/vocals/app/channels");
    }

    public static List<Channel> load() {
        List<Channel> out = new ArrayList<>();
        Preferences n = node();
        int count = n.getInt("count", 0);
        for (int i = 0; i < count; i++) {
            Preferences c = n.node(Integer.toString(i));
            Protocol p;
            try {
                p = Protocol.valueOf(c.get("protocol", ""));
            } catch (IllegalArgumentException e) {
                continue;
            }
            Channel ch = new Channel(p, c.get("id", ""));
            ch.host = c.get("host", p.defaultHost);
            ch.port = c.getInt("port", p.defaultPort);
            ch.talkgroup = c.getLong("talkgroup", 0);
            ch.radioID = c.getLong("radioID", 0);
            ch.module = c.get("module", "A");
            ch.location = c.get("location", "");
            ch.callsign = c.get("callsign", "");
            out.add(ch);
        }
        return out;
    }

    public static void save(List<Channel> channels) {
        Preferences n = node();
        try {
            for (String child : n.childrenNames()) {
                n.node(child).removeNode();
            }
            n.putInt("count", channels.size());
            for (int i = 0; i < channels.size(); i++) {
                Channel ch = channels.get(i);
                Preferences c = n.node(Integer.toString(i));
                c.put("protocol", ch.protocol.name());
                c.put("id", ch.id);
                c.put("host", ch.host);
                c.putInt("port", ch.port);
                c.putLong("talkgroup", ch.talkgroup);
                c.putLong("radioID", ch.radioID);
                c.put("module", ch.module);
                c.put("location", ch.location);
                c.put("callsign", ch.callsign);
            }
            n.flush();
        } catch (BackingStoreException e) {
            System.err.println("channels not saved: " + e);
        }
    }
}
