package org.wonderly.vocals.app;

import java.util.Collections;
import java.util.List;

/**
 * P25 Phase 1 frame engine for reflector traffic (CodecAll's
 * P25Engine.swift). Each voice record carries one IMBE frame: the 88
 * information bits (TIA-102.BABA), FEC already removed, in 11 bytes at a
 * fixed offset per record type.
 *
 * TX builds the same records, one per IMBE frame:
 *   0x62/0x6B  type + 02 02 0C 0B 12 64 00 00 80 (constant) + voice + 00
 *   0x63/0x6C  type + voice + 00 02
 *   0x64-0x69  type + 3 bytes + 00 + voice + 02: link control in LDU1
 *              (opcode, MFID, service options | reserved, talkgroup(16) |
 *              source(24) | RS(24,12,13) parity), encryption sync in LDU2
 *              0x6D-0x72 (MI(72) | algorithm 0x80, key ID(16) | RS(24,16,9))
 *   0x6A/0x73  type + low-speed data(2) + 02 + voice + 00
 * and a 17-byte 0x80 terminator.
 */
final class P25Engine implements FrameEngine {
    private final int talkgroup, source;
    private int rejected, txN;
    private byte[] lc;
    private static final byte[] ES = RS.encode(new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0x80, 0, 0 }, 8);

    P25Engine(int talkgroup, int source) {
        this.talkgroup = talkgroup;
        this.source = source;
    }

    @Override public String vocoder() { return "imbe"; }

    @Override public int rejected() { return rejected; }

    /** Offset of the IMBE frame in each record type (LDU1, LDU2), or -1. */
    private static int offset(int type) {
        if (type == 0x62 || type == 0x6B) return 10;
        if (type == 0x63 || type == 0x6C) return 1;
        if (type >= 0x64 && type <= 0x69 || type >= 0x6D && type <= 0x72) return 5;
        if (type == 0x6A || type == 0x73) return 4;
        return -1;
    }

    @Override
    public List<byte[]> process(byte[] frame, int info) {
        int o = offset(info);
        if (o < 0) {
            return Collections.emptyList();
        }
        if (frame.length < o + 11) {
            rejected++;
            return Collections.emptyList();
        }
        return Collections.singletonList(FrameEngine.unpack(frame, o, 11));
    }

    @Override public boolean canTransmit() { return source != 0 && talkgroup != 0; }

    @Override
    public String txNeeds() {
        return source == 0 ? "Enter your DMR ID (for TX) on the Channel tab, then reconnect."
                : talkgroup == 0 ? "Enter the reflector number, then reconnect." : null;
    }

    @Override
    public List<RadioFrame> begin(String callsign, long id) {
        txN = 0;
        int tg = talkgroup & 0xFFFF;
        lc = RS.encode(new byte[] { 0, 0, 0, 0, (byte) (tg >> 8), (byte) tg,
                (byte) (source >> 16), (byte) (source >> 8), (byte) source }, 12);
        return Collections.emptyList();
    }

    @Override
    public List<RadioFrame> encode(byte[] vocoderFrame) {
        byte[] voice = FrameEngine.pack(vocoderFrame);
        int k = txN++ % 18, type = 0x62 + k;
        byte[] rec;
        switch (k) {
        case 0: case 9:
            rec = cat(new byte[] { (byte) type, 0x02, 0x02, 0x0C, 0x0B, 0x12, 0x64, 0x00, 0x00, (byte) 0x80 }, voice, new byte[] { 0 });
            break;
        case 1: case 10:
            rec = cat(new byte[] { (byte) type }, voice, new byte[] { 0x00, 0x02 });
            break;
        case 8: case 17:
            rec = cat(new byte[] { (byte) type, 0x00, 0x00, 0x02 }, voice, new byte[] { 0 });
            break;
        default:
            byte[] words = k < 9 ? lc : ES;
            int w = (k < 9 ? k : k - 9) - 2;
            rec = cat(new byte[] { (byte) type, words[w * 3], words[w * 3 + 1], words[w * 3 + 2], 0x00 }, voice,
                    new byte[] { 0x02 });
        }
        return Collections.singletonList(new RadioFrame(rec, type));
    }

    @Override
    public List<RadioFrame> end() {
        byte[] t = new byte[17];
        t[0] = (byte) 0x80;
        return Collections.singletonList(new RadioFrame(t, 0x80 | Link.END_OF_TRANSMISSION));
    }

    private static byte[] cat(byte[]... parts) {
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
     * Systematic Reed-Solomon over GF(64) (x^6 + x + 1, generator roots
     * alpha^1..alpha^parity) on 6-bit symbols packed most significant first.
     */
    static final class RS {
        private static final int[] EXP = new int[126], LOG = new int[64];

        static {
            int x = 1;
            for (int k = 0; k < 63; k++) {
                EXP[k] = EXP[k + 63] = x;
                x <<= 1;
                if ((x & 64) != 0) x ^= 0x43;
            }
            for (int k = 0; k < 63; k++) LOG[EXP[k]] = k;
        }

        private static int mul(int a, int b) { return a == 0 || b == 0 ? 0 : EXP[LOG[a] + LOG[b]]; }

        /** data (whole bytes, a multiple of 3) followed by its n parity symbols. */
        static byte[] encode(byte[] data, int n) {
            int[] g = { 1 };
            for (int k = 1; k <= n; k++) {
                int[] ng = java.util.Arrays.copyOf(g, g.length + 1);
                for (int j = 0; j < g.length; j++) ng[j + 1] ^= mul(g[j], EXP[k]);
                g = ng;
            }
            byte[] bits = FrameEngine.unpack(data, 0, data.length);
            int[] r = new int[n];
            for (int s = 0; s < bits.length; s += 6) {
                int d = 0;
                for (int i = 0; i < 6; i++) d = d << 1 | bits[s + i];
                int fb = d ^ r[0];
                System.arraycopy(r, 1, r, 0, n - 1);
                r[n - 1] = 0;
                for (int j = 0; j < n; j++) r[j] ^= mul(fb, g[j + 1]);
            }
            byte[] pbits = new byte[n * 6];
            for (int j = 0; j < n; j++) {
                for (int i = 0; i < 6; i++) pbits[j * 6 + i] = (byte) (r[j] >> (5 - i) & 1);
            }
            return cat(data, FrameEngine.pack(pbits));
        }
    }
}
