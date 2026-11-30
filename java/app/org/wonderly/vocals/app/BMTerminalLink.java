package org.wonderly.vocals.app;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * BrandMeister's Open DMR Terminal interface (Rewind, UDP 54006), as
 * CodecAll's BMTerminalLink: our own DMR ID and the SelfCare hotspot
 * password, no hotspot emulation.
 *   "REWIND01" + type(2) + flags(2) + sequence(4) + length(2), little-endian.
 *   keep-alive (our DMR ID, service 0x21) every 5 s -> challenge (salt);
 *   authentication sha256(salt|password) -> empty keep-alive;
 *   subscription (7, TG) -> subscription. Voice header (LC), audio frames
 *   (three 9-byte AMBE+2 channel frames), terminator.
 * Voice arrives as triples of 9-byte channel frames ("mode 33"), not as
 * DMR bursts, so the link takes the frames out of the engine's bursts for
 * TX. Talkgroup 9990 (Parrot) is a private call: nothing to subscribe to.
 */
final class BMTerminalLink extends Link {
    private enum State { LOGIN, AUTH, SUBSCRIBE, RUNNING }

    static final int KEEP_ALIVE = 0x0000, CLOSE = 0x0001, CHALLENGE = 0x0002, AUTHENTICATION = 0x0003,
            REPORT = 0x0100, SUBSCRIPTION = 0x0901, CANCELLING = 0x0902, VOICE_HEADER = 0x0911,
            VOICE_TERMINATOR = 0x0912, AUDIO_FRAME = 0x0920, EMBEDDED_DATA = 0x0927, FAILURE_CODE = 0x0929,
            MESSAGE_TEXT = 0x0a10;
    private static final int OPEN_TERMINAL = 0x21, REAL_TIME = 0x0001;
    /** BrandMeister's Parrot: a private call, answered with a private call to our ID. */
    static final long PARROT = 9990;
    static final int PORT = 54006;

    private State state = State.LOGIN;
    private final long id;
    private final String password;
    private final long talkgroup;
    /** Sequence counters: routine, real time. */
    private final long[] seq = new long[2];
    private int challenges;
    private boolean inCall;

    BMTerminalLink(String host, int port, long id, String password, long talkgroup) {
        super(host, port);
        this.id = id;
        this.password = password;
        this.talkgroup = talkgroup;
    }

    private boolean privateCall() { return talkgroup == PARROT; }

    private static void le(byte[] p, int off, long v, int n) {
        for (int i = 0; i < n; i++) p[off + i] = (byte) (v >> (8 * i));
    }

    /** "REWIND01", type, flags, sequence, length (little-endian), data. */
    byte[] rewind(int type, byte[] data, int flags) {
        int counter = flags & REAL_TIME;
        byte[] p = new byte[18 + data.length];
        System.arraycopy("REWIND01".getBytes(StandardCharsets.US_ASCII), 0, p, 0, 8);
        le(p, 8, type, 2);
        le(p, 10, flags, 2);
        le(p, 12, seq[counter], 4);
        le(p, 16, data.length, 2);
        System.arraycopy(data, 0, p, 18, data.length);
        seq[counter] = (seq[counter] + 1) & 0xFFFFFFFFL;
        return p;
    }

    private void sendRewind(int type, byte[] data, int flags) { send(rewind(type, data, flags)); }

    private void sendRewind(int type, byte[] data) { sendRewind(type, data, 0); }

    /** Our DMR ID, the terminal service and the software name. */
    private void sendKeepAlive() {
        byte[] name = "CodecAll 1.0".getBytes(StandardCharsets.US_ASCII);
        byte[] d = new byte[5 + name.length];
        le(d, 0, id, 4);
        d[4] = OPEN_TERMINAL;
        System.arraycopy(name, 0, d, 5, name.length);
        sendRewind(KEEP_ALIVE, d);
    }

    @Override void didStart() { sendKeepAlive(); }

    @Override void tick() { sendKeepAlive(); }

    @Override void willStop() { sendRewind(CLOSE, new byte[0]); }

    @Override
    void received(byte[] b) {
        if (b.length < 18 || !Arrays.equals(Arrays.copyOf(b, 8), "REWIND01".getBytes(StandardCharsets.US_ASCII))) {
            return;
        }
        int type = (b[8] & 0xFF) | (b[9] & 0xFF) << 8;
        int length = (b[16] & 0xFF) | (b[17] & 0xFF) << 8;
        byte[] data = Arrays.copyOfRange(b, 18, Math.min(b.length, 18 + length));
        switch (type) {
        case CHALLENGE:
            challenges++;
            // A wrong password gets no reply, just a new challenge on the next keep-alive.
            if (challenges > 3) {
                fail("BrandMeister did not accept the password (use the SelfCare hotspot security password)");
                return;
            }
            sendRewind(AUTHENTICATION, DMRLink.digest(data, password));
            state = State.AUTH;
            break;
        case KEEP_ALIVE:
            if (state == State.AUTH && privateCall()) {
                state = State.RUNNING;
                listener.linked("Logged in to BrandMeister; push to talk for a private call to Parrot (" + talkgroup + ")");
            } else if (state == State.AUTH) {
                state = State.SUBSCRIBE;
                byte[] d = new byte[8];
                le(d, 0, 7, 4);
                le(d, 4, talkgroup, 4);
                sendRewind(SUBSCRIPTION, d);
            }
            break;
        case SUBSCRIPTION:
            if (state == State.SUBSCRIBE) {
                state = State.RUNNING;
                listener.linked("Logged in to BrandMeister, listening to TG " + talkgroup);
            }
            break;
        case VOICE_HEADER:
            // LC: FLCO, FID, options, destination(3), source(3), CRC(3); repeated 2-3 times per call.
            if (data.length < 9 || inCall) return;
            inCall = true;
            int dst = (data[3] & 0xFF) << 16 | (data[4] & 0xFF) << 8 | (data[5] & 0xFF);
            int src = (data[6] & 0xFF) << 16 | (data[7] & 0xFF) << 8 | (data[8] & 0xFF);
            boolean group = (data[0] & 0x3F) == 0;
            listener.talker("ID " + src + " → " + (group ? "TG " : "") + dst, src);
            break;
        case VOICE_TERMINATOR:
            if (inCall) {
                inCall = false;
                listener.talker(null, 0);
            }
            break;
        case AUDIO_FRAME:
            if (data.length == 27) listener.frame(data, 0);
            break;
        default:
            // Cancelling, report, failure code, embedded data, text: nothing to do.
            break;
        }
    }

    /**
     * The engine's DMR bursts (DMRD flags in info): the voice LC header and
     * terminator become the terminal's header and terminator, voice bursts
     * give up their three 72-bit frames.
     */
    @Override
    void send(byte[] frame, int info) {
        if (state != State.RUNNING || frame.length != 33) return;
        if ((info >> 4 & 3) == 2) {
            switch (info & 15) {
            case 1:
                byte[] lc = DMRCodec.groupVoiceLC(talkgroup, id);
                if (privateCall()) lc[0] = 3;               // FLCO: unit to unit voice
                sendRewind(VOICE_HEADER, DMRCodec.cat(lc, new byte[3]), REAL_TIME);
                break;
            case 2:
                sendRewind(VOICE_TERMINATOR, new byte[0], REAL_TIME);
                break;
            default:
                break;
            }
            return;
        }
        byte[] bits = FrameEngine.unpack(frame, 0, 33);
        byte[] voice = DMRCodec.cat(DMRCodec.slice(bits, 0, 108), DMRCodec.slice(bits, 156, 264));
        sendRewind(AUDIO_FRAME, FrameEngine.pack(voice), REAL_TIME);
    }
}
