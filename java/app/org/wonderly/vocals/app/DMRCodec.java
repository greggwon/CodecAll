package org.wonderly.vocals.app;

/**
 * DMR burst coding (ETSI TS 102 361-1), transmit direction, as CodecAll's
 * DMRCodec (DMREngine.swift). Bits are one per byte, first transmitted
 * first.
 */
final class DMRCodec {
    private DMRCodec() {}

    static final int SLOT2 = 0x80;
    static final int COLOUR_CODE = 1;
    static final int MASK_HEADER = 0x969696;       // table B.21
    static final int MASK_TERMINATOR = 0x999999;

    /** Table 9.2, MS sourced (as hotspots send). */
    static final byte[] SYNC_MS_VOICE = bitsOf(0x7F7D5DD57DFDL, 48);
    static final byte[] SYNC_MS_DATA = bitsOf(0xD5D7F77FD757L, 48);

    /** AMBE+2 silence, 72-bit channel form (NXDN TS 1-A 7.2.1.2). */
    static final byte[] SILENCE72 = FrameEngine.unpack(new byte[] { (byte) 0xB9, (byte) 0xE8, (byte) 0x81, 0x52, 0x61,
            0x73, 0x00, 0x2A, 0x6B }, 0, 9);

    /** Parity parts of the generator matrices, one entry per data bit (tables B.11, B.12, B.14, B.15, B.16). */
    static final int[] GOLAY208 = { 0x3DA, 0xD99, 0x6CD, 0x367, 0xDC6, 0xA97, 0x93E, 0x8EB };
    static final int[] QR167 = { 0x4F, 0x11E, 0x1B7, 0x1E2, 0x1C9, 0xE5, 0x73 };
    static final int[] HAMMING139 = { 0xF, 0xE, 0x7, 0xA, 0x5, 0xB, 0xC, 0x6, 0x3 };
    static final int[] HAMMING1511 = { 0x9, 0xD, 0xF, 0xE, 0x7, 0xA, 0x5, 0xB, 0xC, 0x6, 0x3 };
    static final int[] HAMMING1611 = { 0x13, 0x1A, 0x1F, 0x1C, 0xE, 0x15, 0xB, 0x16, 0x19, 0xD, 0x7 };

    static byte[] bitsOf(long v, int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) {
            b[i] = (byte) (v >> (n - 1 - i) & 1);
        }
        return b;
    }

    static byte[] parity(int[] rows, int bits, byte[] data) {
        int p = 0;
        for (int i = 0; i < data.length; i++) {
            if (data[i] != 0) p ^= rows[i];
        }
        return bitsOf(p, bits);
    }

    static byte[] cat(byte[]... parts) {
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

    static byte[] slice(byte[] b, int from, int to) { return java.util.Arrays.copyOfRange(b, from, to); }

    /** TS 102 361-2 Group Voice Channel User LC (FLCO 0, FID 0). */
    static byte[] groupVoiceLC(long talkgroup, long source) {
        return new byte[] { 0, 0, 0, (byte) (talkgroup >> 16), (byte) (talkgroup >> 8), (byte) talkgroup,
                (byte) (source >> 16), (byte) (source >> 8), (byte) source };
    }

    // B.3.6 Reed-Solomon (12,9) over GF(2^8), alpha^8 = alpha^4 + alpha^3 + alpha^2 + 1.
    private static final int[] EXP = new int[510], LOG = new int[256];
    private static final int[][] RS_G = { { 0x1C, 0xBC, 0xFD }, { 0x89, 0x31, 0x08 }, { 0xAD, 0x41, 0x36 },
            { 0x7D, 0x71, 0x16 }, { 0xF3, 0xA6, 0x3A }, { 0x08, 0x83, 0x7B }, { 0x3F, 0x6F, 0x02 },
            { 0x6C, 0x0D, 0xA7 }, { 0x0E, 0x38, 0x40 } };

    static {
        int x = 1;
        for (int e = 0; e < 255; e++) {
            EXP[e] = EXP[e + 255] = x;
            LOG[x] = e;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11D;
        }
    }

    static byte[] rs129(byte[] m) {
        int[] p = new int[3];
        for (int i = 0; i < m.length; i++) {
            int s = m[i] & 0xFF;
            if (s == 0) continue;
            for (int j = 0; j < 3; j++) p[j] ^= EXP[LOG[s] + LOG[RS_G[i][j]]];
        }
        return new byte[] { (byte) p[0], (byte) p[1], (byte) p[2] };
    }

    /** B.1.1 BPTC (196,96): 96 information bits -> 196 transmitted bits. */
    static byte[] bptc196(byte[] info) {
        byte[] data = cat(new byte[3], info);                 // R(2) R(1) R(0), I(95)...
        byte[][] m = new byte[13][15];
        for (int r = 0; r < 9; r++) {
            byte[] row = slice(data, r * 11, (r + 1) * 11);
            m[r] = cat(row, parity(HAMMING1511, 4, row));
        }
        for (int c = 0; c < 15; c++) {
            byte[] col = new byte[9];
            for (int r = 0; r < 9; r++) col[r] = m[r][c];
            byte[] p = parity(HAMMING139, 4, col);
            for (int r = 0; r < 4; r++) m[9 + r][c] = p[r];
        }
        byte[] flat = new byte[196];                          // R(3) at index 0
        for (int r = 0; r < 13; r++) System.arraycopy(m[r], 0, flat, 1 + r * 15, 15);
        byte[] out = new byte[196];
        for (int i = 0; i < 196; i++) out[i * 181 % 196] = flat[i];
        return out;
    }

    /** Voice LC header or terminator: LC + masked RS parity, BPTC, slot type around the data sync. 33 bytes. */
    static byte[] dataBurst(byte[] lc, int mask, int dataType) {
        byte[] p = rs129(lc);
        byte[] full = cat(lc, new byte[] { (byte) (p[0] ^ mask >> 16), (byte) (p[1] ^ mask >> 8), (byte) (p[2] ^ mask) });
        byte[] info = bptc196(FrameEngine.unpack(full, 0, full.length));
        byte[] st = cat(bitsOf(COLOUR_CODE, 4), bitsOf(dataType, 4));
        byte[] slot = cat(st, parity(GOLAY208, 12, st));
        return FrameEngine.pack(cat(slice(info, 0, 98), slice(slot, 0, 10), SYNC_MS_DATA, slice(slot, 10, 20),
                slice(info, 98, 196)));
    }

    /** B.2.1: 72-bit LC -> the four 32-bit fragments for bursts B-E. */
    static byte[][] embeddedLC(byte[] lc) {
        byte[] b = FrameEngine.unpack(lc, 0, lc.length);
        int sum = 0;
        for (byte x : lc) sum += x & 0xFF;
        byte[] cs = bitsOf(sum % 31, 5);
        byte[][] rows = new byte[7][];
        rows[0] = slice(b, 0, 11);
        rows[1] = slice(b, 11, 22);
        for (int r = 0; r < 5; r++) rows[2 + r] = cat(slice(b, 22 + r * 10, 32 + r * 10), new byte[] { cs[r] });
        byte[][] m = new byte[8][];
        for (int r = 0; r < 7; r++) m[r] = cat(rows[r], parity(HAMMING1611, 5, rows[r]));
        m[7] = new byte[16];
        for (int c = 0; c < 16; c++) {
            int x = 0;
            for (int r = 0; r < 7; r++) x ^= m[r][c];
            m[7][c] = (byte) x;
        }
        byte[] t = new byte[128];
        for (int c = 0; c < 16; c++) for (int r = 0; r < 8; r++) t[c * 8 + r] = m[r][c];
        byte[][] out = new byte[4][];
        for (int i = 0; i < 4; i++) out[i] = slice(t, i * 32, (i + 1) * 32);
        return out;
    }

    /** EMB (CC, PI = 0, LCSS, QR parity) split around a 32-bit fragment. */
    static byte[] embeddedMiddle(int lcss, byte[] fragment) {
        byte[] d = cat(bitsOf(COLOUR_CODE, 4), new byte[] { 0 }, bitsOf(lcss, 2));
        byte[] e = cat(d, parity(QR167, 9, d));
        return cat(slice(e, 0, 8), fragment, slice(e, 8, 16));
    }
}
