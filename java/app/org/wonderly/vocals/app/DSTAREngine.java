package org.wonderly.vocals.app;

import java.util.Collections;
import java.util.List;

/**
 * D-STAR frame engine (CodecAll's DSTAREngine.swift). Each 20 ms voice
 * frame is DVSI's 72-bit AMBE (2400 bps voice + FEC) frame, laid out
 * (found from our captures; see docs/ROADMAP.md section 19) as 12 groups
 * of 6 bits, slot s of group g at bit 6g+s:
 *   s0  c0 data  (u0, 12 bits, group 0 first)   Golay(23,12), gen 0xC75
 *   s1  c0 parity (+ bit 67)
 *   s2  c1 data  (u1), XORed with a PN sequence seeded 16*u0
 *   s3  c1 parity (+ bit 69)
 *   s4  u2, s5  u3: unprotected
 * The 48 voice bits are u0 + u1 + u2 + u3. The vocals library's "dstar"
 * mode decodes them (pitch, gain, voicing and spectral tables estimated
 * from paired Kansas City Wide traffic; see src/dstar.c) and encodes them
 * by searching the same tables (docs/DSTAR.md D30).
 *
 * TX: each radio frame is the 9-byte voice frame + 3 bytes of slow data,
 * info = the DSVT sequence byte (0-20, 0x40 on the last frame). Slow data
 * (as in our captures): 55 2D 16 sync on frame 0 of every 21, the idle
 * filler 16 29 F5 otherwise; the last frame is the end pattern
 * 55 C8 7A 00.. with 25 1A C6.
 */
final class DSTAREngine implements FrameEngine {
    static final int LAST_FRAME = 0x40;
    private static final byte[] SYNC = { 0x55, 0x2D, 0x16 };
    private static final byte[] IDLE = { 0x16, 0x29, (byte) 0xF5 };
    private static final byte[] END_VOICE = { 0x55, (byte) 0xC8, 0x7A, 0, 0, 0, 0, 0, 0 };
    private static final byte[] END_DATA = { 0x25, 0x1A, (byte) 0xC6 };
    private int rejected, txSeq;

    @Override public String vocoder() { return "dstar"; }

    @Override public int rejected() { return rejected; }

    @Override
    public String note() {
        return "D-STAR decoding is experimental: its codebooks are estimated from captured traffic.";
    }

    @Override public boolean canTransmit() { return true; }

    @Override
    public List<RadioFrame> begin(String callsign, long id) {
        txSeq = 0;
        return Collections.emptyList();
    }

    /** One 72-bit frame from the "dstar" encoder, already packed with FEC. */
    @Override
    public List<RadioFrame> encode(byte[] vocoderFrame) {
        byte[] f = new byte[12];
        System.arraycopy(FrameEngine.pack(vocoderFrame), 0, f, 0, 9);
        System.arraycopy(txSeq == 0 ? SYNC : IDLE, 0, f, 9, 3);
        RadioFrame r = new RadioFrame(f, txSeq);
        txSeq = (txSeq + 1) % 21;
        return Collections.singletonList(r);
    }

    @Override
    public List<RadioFrame> end() {
        byte[] f = new byte[12];
        System.arraycopy(END_VOICE, 0, f, 0, 9);
        System.arraycopy(END_DATA, 0, f, 9, 3);
        RadioFrame r = new RadioFrame(f, txSeq | LAST_FRAME);
        txSeq = 0;
        return Collections.singletonList(r);
    }

    @Override
    public List<byte[]> process(byte[] frame, int info) {
        if (frame.length != 9) {
            rejected++;
            return Collections.emptyList();
        }
        byte[] b = FrameEngine.unpack(frame, 0, 9);
        // c0: data slots then parity slots form a Golay(23,12) codeword. A
        // corrupted c0 is counted here; the decoder conceals the frame.
        int v = 0;
        for (int i = 0; i < 12; i++) v = v << 1 | b[6 * i];
        for (int i = 0; i < 11; i++) v = v << 1 | b[6 * i + 1];
        if (golaySyndrome(v) != 0) {
            rejected++;
        }
        return Collections.singletonList(b);
    }

    /** Remainder of the 23-bit word (first bit = x^22) modulo 0xC75. */
    static int golaySyndrome(int v) {
        for (int i = 22; i >= 11; i--) {
            if ((v >> i & 1) != 0) {
                v ^= 0xC75 << (i - 11);
            }
        }
        return v;
    }
}
