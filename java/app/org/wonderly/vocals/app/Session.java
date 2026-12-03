package org.wonderly.vocals.app;

import java.io.File;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.sound.sampled.LineUnavailableException;
import javax.swing.SwingUtilities;

import org.wonderly.vocals.Vocals;
import org.wonderly.vocals.Vocoder;
import org.wonderly.vocals.VoiceDecoder;
import org.wonderly.vocals.VoiceEncoder;

/**
 * One channel's live state (CodecAll's SourceConnection): the network
 * connection (Link + FrameEngine -> decoder -> Player), transmit
 * (microphone -> encoder -> engine -> link) and the echo test, which
 * records the microphone through the channel's vocoder and plays it back
 * on release without sending anything. Swing thread, except the mic
 * callbacks.
 */
final class Session {
    enum Status { DISCONNECTED, CONNECTING, CONNECTED, FAILED }

    /** CodecAll's transmit time limit. */
    static final int MAX_SECONDS = 180;
    /** The codecs, through the generic interface. */
    static final Vocoder VOCODER = Vocals.NATIVE;
    final Channel channel;

    Status status = Status.DISCONNECTED;
    String statusText = "Disconnected";
    volatile boolean echoTesting, echoPlaying, transmitting;
    volatile int txFrames, decodedFrames, concealedFrames;
    int packets, radioFrames, rejectedFrames, ignoredFrames;
    /** The counters when the current talker started, so each over is logged on its own. */
    private int overDecoded, overConcealed, overIgnored, overRejected;
    /** Always HH:mm:ss; LocalTime.toString drops ":00" seconds. */
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    String talker;
    boolean talkerIgnored;
    RadioIDs.User talkerUser;
    final List<String> lastHeard = new ArrayList<>();
    volatile String txError;
    volatile MicInput mic;
    /** The last microphone's spectrum, kept after it stops. */
    volatile SpectrumAnalyzer.Snapshot lastSpectrum;
    volatile double lastLevelDBFS = -90;

    private Link link;
    private FrameEngine engine;
    private VoiceDecoder decoder;
    private VoiceEncoder txEncoder;
    private final Player player = new Player();
    private short[] echo = new short[0];
    private int echoCount;

    Session(Channel channel) { this.channel = channel; }

    boolean isActive() { return status == Status.CONNECTING || status == Status.CONNECTED; }

    boolean canTransmit() {
        return status == Status.CONNECTED && engine != null && engine.canTransmit() && !echoTesting;
    }

    /** The engine's note on voice it cannot play faithfully yet, or null. */
    String voiceNote() { return engine == null ? null : engine.note(); }

    /** What the engine still needs before it can transmit, when connected. */
    String txNeeds() { return engine == null || engine.canTransmit() ? null : engine.txNeeds(); }

    boolean canEcho() { return !echoTesting && !echoPlaying && !transmitting && VOCODER.has(channel.protocol.vocoder); }

    /** Why Connect is off, or null. */
    String cannotConnect() {
        if (channel.callsign.isEmpty()) {
            return "Enter your callsign on the Channel tab.";
        }
        if ((channel.protocol == Protocol.DMR || channel.protocol == Protocol.ECHOLINK) && channel.password.isEmpty()) {
            return "Enter the " + (channel.protocol == Protocol.DMR ? "hotspot" : "EchoLink") + " password on the Channel tab.";
        }
        if (!PORTED.contains(channel.protocol)) {
            return "The " + channel.protocol.label + " link is not ported to the Java app yet.";
        }
        return null;
    }

    /** Networks whose links are in the Java app. */
    static final java.util.Set<Protocol> PORTED =
            java.util.EnumSet.allOf(Protocol.class);

    /** Our radio ID on this network: DMR's is the channel ID, NXDN's and P25's the TX ID field. */
    long ownID() {
        if (channel.protocol == Protocol.DMR) {
            try {
                return Long.parseLong(channel.id.trim());
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        return channel.radioID;
    }

    private static int number(String s, String what) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Enter a valid " + what);
        }
    }

    /** The engine and link for the channel's network (CodecAll's connect switch). */
    private void open() {
        Channel c = channel;
        switch (c.protocol) {
        case P25: {
            int tg = number(c.id, "reflector number");
            engine = new P25Engine(tg, (int) c.radioID);
            link = new P25Link(c.host, c.port, c.callsign);
            break;
        }
        case YSF:
            engine = new YSFEngine();
            link = new YSFLink(c.host, c.port, c.callsign);
            break;
        case NXDN: {
            int tg = number(c.id, "NXDN talkgroup (1-65535)");
            if (tg < 1 || tg > 65535) {
                throw new IllegalArgumentException("Enter a valid NXDN talkgroup (1-65535)");
            }
            engine = new NXDNEngine((int) c.radioID, tg);
            link = new NXDNLink(c.host, c.port, c.callsign, tg, (int) c.radioID);
            break;
        }
        case DMR: {
            int id = number(c.id, "DMR ID");
            if (id <= 0) {
                throw new IllegalArgumentException("Enter a valid DMR ID");
            }
            engine = new DMREngine(c.talkgroup);
            link = c.port == BMTerminalLink.PORT
                    ? new BMTerminalLink(c.host, c.port, id, c.password, c.talkgroup)
                    : new DMRLink(c.host, c.port, id, c.password, c.callsign, c.talkgroup);
            break;
        }
        case DSTAR: {
            String m = c.module.trim().toUpperCase();
            if (m.isEmpty() || m.charAt(0) < 'A' || m.charAt(0) > 'Z') {
                throw new IllegalArgumentException("Enter a module letter (A-Z)");
            }
            engine = new DSTAREngine();
            // Port 20001 is DPlus (REF), with the trust's auth step; others DExtra.
            link = new DStarLink(c.host, c.port, c.callsign, c.id.trim(), m.charAt(0));
            break;
        }
        case ECHOLINK:
            engine = new EchoLinkEngine();
            link = new EchoLinkLink(new EchoLinkDirectory.Account(c.host, c.callsign, c.password, c.location), c.id.trim());
            break;
        default:
            throw new IllegalArgumentException("The " + c.protocol.label + " link is not ported to the Java app yet.");
        }
    }

    // MARK: connection

    void connect() {
        if (isActive() || cannotConnect() != null) {
            return;
        }
        try {
            open();
        } catch (IllegalArgumentException e) {
            engine = null;
            link = null;
            fail(e.getMessage());
            return;
        }
        decoder = VOCODER.decoder(engine.vocoder());
        if (decoder == null) {
            String mode = engine.vocoder();
            link = null;
            fail("This build of the library has no \"" + mode + "\" mode" + (mode.startsWith("hr") ? " (build with HR=1)" : ""));
            return;
        }
        link.listener = new Link.Listener() {
            @Override public void linked(String what) { setStatus(Status.CONNECTED, what); }

            @Override public void progress(String what) { statusText = what; }

            @Override public void failed(String why) { fail(why); }

            @Override public void packet() { packets++; }

            @Override public void talker(String who, int dmrID) { heard(who, dmrID); }

            @Override public void frame(byte[] frame, int info) { received(frame, info); }
        };
        packets = radioFrames = rejectedFrames = ignoredFrames = 0;
        decodedFrames = concealedFrames = 0;
        overDecoded = overConcealed = overIgnored = overRejected = 0;
        talker = null;
        talkerUser = null;
        setStatus(Status.CONNECTING, "Connecting to " + channel.host + ":" + channel.port + "…");
        player.start();
        link.start();
    }

    void disconnect() {
        stopTransmit();
        if (link != null) {
            link.stop();
        }
        teardown();
        setStatus(Status.DISCONNECTED, "Disconnected");
    }

    private void fail(String why) {
        stopTransmit();
        teardown();
        setStatus(Status.FAILED, why);
    }

    private void teardown() {
        link = null;
        player.stop();
        engine = null;
        if (decoder != null) {
            decoder.close();
            decoder = null;
        }
        talker = null;
        talkerUser = null;
    }

    private void setStatus(Status s, String text) {
        status = s;
        statusText = text;
    }

    /**
     * Our own ID: its transmissions are not played unless PLAY_OWN is on.
     * A P25 reflector does not send a client's records back to it, so our
     * ID arriving means another radio of ours, which is worth hearing.
     */
    private boolean isOwn(int dmrID) {
        return dmrID != 0 && dmrID == ownID();
    }

    /** "W5GGW", "W5GGW via GATEWAY" or "W5GGW-7 /M": the base callsign is ours. */
    private boolean isOwnCall(String who) {
        String source = who.toUpperCase().split(" VIA ")[0];
        int n = 0;
        while (n < source.length() && Character.isLetterOrDigit(source.charAt(n))) n++;
        return !channel.callsign.isEmpty() && source.substring(0, n).equals(channel.callsign.toUpperCase());
    }

    private void heard(String who, int dmrID) {
        if (talker != null) {
            System.err.printf("%s %s ended: %d decoded, %d concealed, %d ignored, %d rejected%n",
                    LocalTime.now().format(CLOCK), describe(talker, talkerUser), decodedFrames - overDecoded,
                    concealedFrames - overConcealed, ignoredFrames - overIgnored, rejectedFrames - overRejected);
        }
        if (who != null) {
            System.err.printf("%s talker: %s%n", LocalTime.now().format(CLOCK), who);
        }
        overDecoded = decodedFrames;
        overConcealed = concealedFrames;
        overIgnored = ignoredFrames;
        overRejected = rejectedFrames;
        talker = who;
        talkerIgnored = who != null && (isOwn(dmrID) || isOwnCall(who)) && !Settings.flag(Settings.PLAY_OWN, true);
        talkerUser = who == null ? null : RadioIDs.cached(dmrID);
        if (who == null) {
            return;
        }
        String at = LocalTime.now().format(CLOCK);
        int index = 0;
        lastHeard.add(index, at + "  " + describe(who, talkerUser));
        if (lastHeard.size() > 20) {
            lastHeard.remove(lastHeard.size() - 1);
        }
        if (dmrID != 0 && talkerUser == null) {
            RadioIDs.lookup(dmrID, u -> {
                if (u == null) return;
                if (who.equals(talker)) talkerUser = u;
                for (int i = 0; i < lastHeard.size(); i++) {
                    if (lastHeard.get(i).endsWith("  " + who)) {
                        lastHeard.set(i, lastHeard.get(i).replace("  " + who, "  " + describe(who, u)));
                    }
                }
            });
        }
    }

    /** "W5GGW Gregg · P25 ID 3219103 → TG 31313". */
    static String describe(String who, RadioIDs.User u) {
        return u == null ? who : u.callsign + (u.name.isEmpty() ? "" : " " + u.name) + " · " + who;
    }

    private void received(byte[] frame, int info) {
        radioFrames++;
        if (talkerIgnored) {
            ignoredFrames++;
            return;
        }
        if (engine == null || decoder == null) {
            return;
        }
        for (byte[] bits : engine.process(frame, info)) {
            short[] pcm = new short[decoder.frameSamples()];
            if (decoder.decode(bits, pcm, 0) < 0) concealedFrames++;
            decodedFrames++;
            player.play(pcm);
        }
        rejectedFrames = engine.rejected();
    }

    // MARK: transmit

    /** PTT pressed: microphone -> encoder -> engine -> link until stopTransmit(). */
    void startTransmit() {
        if (!canTransmit() || transmitting) {
            return;
        }
        VoiceEncoder enc = VOCODER.encoder(engine.vocoder());
        if (enc == null) {
            return;
        }
        MicInput mic = makeMic(enc.frameSamples(), "TX");
        byte[] bits = new byte[Math.max(enc.frameBits(), 1)];
        Link link = this.link;
        FrameEngine engine = this.engine;
        txEncoder = enc;
        txFrames = 0;
        txError = null;
        transmitting = true;
        for (FrameEngine.RadioFrame f : engine.begin(channel.callsign, ownID())) {
            link.send(f.bytes, f.info);
        }
        mic.onFrame = pcm -> {
            if (!transmitting) return;
            enc.encode(pcm, 0, bits);
            List<FrameEngine.RadioFrame> out = engine.encode(bits.clone());
            for (FrameEngine.RadioFrame f : out) {
                link.send(f.bytes, f.info);
            }
            if (++txFrames * enc.frameSamples() >= MAX_SECONDS * 8000) {
                SwingUtilities.invokeLater(this::stopTransmit);
            }
        };
        mic.onStopped = enc::close;
        this.mic = mic;
        try {
            mic.start();
        } catch (LineUnavailableException | IllegalArgumentException e) {
            txError = "Could not start the microphone: " + e.getMessage();
            transmitting = false;
            this.mic = null;
            enc.close();
        }
    }

    /** PTT released: the terminator. */
    void stopTransmit() {
        if (!transmitting) {
            return;
        }
        transmitting = false;
        MicInput mic = this.mic;
        if (mic != null) {
            mic.stop();
            lastSpectrum = mic.spectrum.snapshot();
            lastLevelDBFS = mic.levelDBFS;
        }
        this.mic = null;
        txEncoder = null;
        if (engine != null && link != null) {
            for (FrameEngine.RadioFrame f : engine.end()) {
                link.send(f.bytes, f.info);
            }
        }
    }

    private MicInput makeMic(int frameSamples, String label) {
        MicInput mic = new MicInput(frameSamples);
        mic.highPass = Settings.flag(Settings.TX_HIGH_PASS, true);
        mic.lowMidCut = Settings.flag(Settings.TX_LOW_MID_CUT, true);
        mic.voiceEQ = Settings.flag(Settings.TX_VOICE_EQ, true);
        mic.compress = Settings.flag(Settings.TX_COMPRESSOR, false);
        if (Settings.flag(Settings.RECORD_TX, false)) {
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HHmmss"));
            mic.recordFile = new File(System.getProperty("user.home"), label + " " + stamp + " " + channel.protocol.label + ".wav");
        }
        return mic;
    }

    // MARK: echo test

    void startEcho() {
        if (echoTesting || transmitting) {
            return;
        }
        VoiceEncoder enc = VOCODER.encoder(channel.protocol.vocoder);
        VoiceDecoder dec = VOCODER.decoder(channel.protocol.vocoder);
        if (enc == null || dec == null) {
            return;
        }
        enc.link(dec);
        int n = enc.frameSamples();
        byte[] bits = new byte[Math.max(enc.frameBits(), 1)];
        MicInput mic = makeMic(n, "ECHO");
        synchronized (this) {
            echo = new short[8000 * 10];
            echoCount = 0;
        }
        txFrames = 0;
        txError = null;
        mic.onFrame = pcm -> {
            if (!echoTesting) {
                return;
            }
            enc.encode(pcm, 0, bits);
            short[] out = new short[n];
            if (dec.decode(bits, out, 0) < 0) concealedFrames++; else decodedFrames++;
            synchronized (this) {
                if (echoCount + n > echo.length) {
                    echo = Arrays.copyOf(echo, echo.length * 2);
                }
                System.arraycopy(out, 0, echo, echoCount, n);
                echoCount += n;
            }
            if (++txFrames * n >= MAX_SECONDS * 8000) {
                SwingUtilities.invokeLater(this::stopEcho);
            }
        };
        // The coder is freed once the mic has stopped.
        mic.onStopped = () -> { enc.close(); dec.close(); };
        this.mic = mic;
        echoTesting = true;
        try {
            mic.start();
        } catch (LineUnavailableException | IllegalArgumentException e) {
            echoTesting = false;
            this.mic = null;
            txError = "Could not start the microphone: " + e.getMessage();
            enc.close();
            dec.close();
        }
    }

    /** Released: play back what was recorded. */
    void stopEcho() {
        if (!echoTesting) {
            return;
        }
        echoTesting = false;
        MicInput mic = this.mic;
        mic.stop();
        lastSpectrum = mic.spectrum.snapshot();
        lastLevelDBFS = mic.levelDBFS;
        this.mic = null;
        short[] pcm;
        synchronized (this) {
            pcm = Arrays.copyOf(echo, echoCount);
        }
        if (pcm.length == 0) {
            return;
        }
        echoPlaying = true;
        AudioOut.play(pcm, () -> echoPlaying = false);
    }

    /** A 1 kHz tone through the channel's vocoder, 2 s. */
    void playTestTone() {
        try (VoiceEncoder enc = VOCODER.encoder(channel.protocol.vocoder);
             VoiceDecoder dec = VOCODER.decoder(channel.protocol.vocoder)) {
            if (enc == null || dec == null) {
                return;
            }
            enc.link(dec);
            int n = enc.frameSamples();
            short[] pcm = new short[100 * n];
            for (int t = 0; t < pcm.length; t++) {
                pcm[t] = (short) (8000 * Math.sin(2 * Math.PI * 1000 * t / 8000.0));
            }
            byte[] bits = new byte[Math.max(enc.frameBits(), 1)];
            for (int pos = 0; pos < pcm.length; pos += n) {
                enc.encode(pcm, pos, bits);
                dec.decode(bits, pcm, pos);
            }
            AudioOut.play(pcm, null);
        }
    }
}
