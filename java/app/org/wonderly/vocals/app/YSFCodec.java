package org.wonderly.vocals.app;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Bit-level YSF channel coding, both directions (CodecAll's YSFCodec in
 * YSFEngine.swift). Bits are one per byte, first transmitted first.
 */
final class YSFCodec {
    private YSFCodec() {}

    static final byte[] SYNC = FrameEngine.unpack(new byte[] { (byte) 0xD4, 0x71, (byte) 0xC9, 0x63, 0x4D }, 0, 5);

    /** AMBE+2 silence frame (NXDN TS 1-A 7.2.1.2), used to pad the last voice frame of a transmission. */
    static final byte[] SILENCE49 = Arrays.copyOf(FrameEngine.unpack(
            new byte[] { (byte) 0xF8, 0x01, (byte) 0xA9, (byte) 0x9F, (byte) 0x8C, (byte) 0xE0, (byte) 0x80 }, 0, 7), 49);

    /** FICH fields (Figure 4-9, Table 4-1). */
    static final class FICH {
        final long raw;

        FICH(long raw) { this.raw = raw; }

        /** 0 HC, 1 CC, 2 TC, 3 test. */
        int frameType() { return (int) (raw >>> 30); }

        /** 0 V/D1, 1 data FR, 2 V/D2, 3 voice FR. */
        int dataType() { return (int) ((raw >>> 8) & 3); }

        /** FI, CS=10 (callsigns), CM=00, BN=BT=0, FN, FT, MR=000, VoIP=1, DT=10 (V/D type 2), SQL=0, SC=0. */
        static long make(int fi, int fn, int ft) {
            return (long) fi << 30 | 2L << 28 | (long) fn << 19 | (long) ft << 16 | 1L << 10 | 2L << 8;
        }
    }

    // Primitives

    /** Text field, space padded, ASCII bits. */
    static byte[] field(String s, int n) {
        byte[] b = new byte[n];
        Arrays.fill(b, (byte) 0x20);
        byte[] c = s.toUpperCase().getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(c, 0, b, 0, Math.min(n, c.length));
        return FrameEngine.unpack(b, 0, n);
    }

    /** Dibits written row by row, width per row, depth rows; read column by column. */
    static byte[] interleave(byte[] s, int width, int depth) {
        byte[] out = new byte[s.length];
        for (int k = 0; k < width * depth; k++) {
            int src = (k % depth) * width + k / depth;
            out[2 * k] = s[2 * src];
            out[2 * k + 1] = s[2 * src + 1];
        }
        return out;
    }

    static byte[] deinterleave(byte[] raw, int width, int depth) {
        byte[] out = new byte[raw.length];
        for (int k = 0; k < width * depth; k++) {
            int dst = (k % depth) * width + k / depth;
            out[2 * dst] = raw[2 * k];
            out[2 * dst + 1] = raw[2 * k + 1];
        }
        return out;
    }

    /** CRC-16, x^16+x^12+x^5+1, registers start at 0, result inverted. */
    static int crc16(byte[] bits, int from, int to) {
        int reg = 0;
        for (int i = from; i < to; i++) {
            int fb = (reg >> 15) & 1 ^ bits[i];
            reg = (reg << 1) & 0xFFFF;
            if (fb != 0) {
                reg ^= 0x1021;
            }
        }
        return ~reg & 0xFFFF;
    }

    static byte[] bits16(int v) {
        byte[] b = new byte[16];
        for (int i = 0; i < 16; i++) b[i] = (byte) ((v >> (15 - i)) & 1);
        return b;
    }

    /** PN(9,5) whitening sequence (Figure 4-28), restarted per unit. */
    static final byte[] WHITENING = new byte[160];

    static {
        int[] r = { 1, 1, 1, 0, 0, 1, 0, 0, 1 }; // S08 ... S00
        for (int i = 0; i < 160; i++) {
            int s00 = r[8];
            WHITENING[i] = (byte) s00;
            int nb = s00 ^ r[4];
            System.arraycopy(r, 0, r, 1, 8);
            r[0] = nb;
        }
    }

    static byte[] whiten(byte[] bits) {
        byte[] out = new byte[bits.length];
        for (int i = 0; i < bits.length; i++) out[i] = (byte) (bits[i] ^ WHITENING[i]);
        return out;
    }

    /** Golay(24,12) parity rows of the Appendix A generator matrix, for data bits d11 ... d0. */
    private static final int[] GOLAY_ROWS = {
        0xC75, 0x63B, 0xF68, 0x7B4, 0x3DA, 0xD99, 0x6CD, 0x367, 0xDC6, 0xA97, 0x93E, 0x8EB,
    };

    static byte[] golay24(byte[] d, int off) {
        int p = 0;
        byte[] out = new byte[24];
        for (int i = 0; i < 12; i++) {
            out[i] = d[off + i];
            if (d[off + i] != 0) p ^= GOLAY_ROWS[i];
        }
        for (int i = 0; i < 12; i++) out[12 + i] = (byte) ((p >> (11 - i)) & 1);
        return out;
    }

    /** Rate 1/2, K=5 trellis encoder (Appendix B) with 4 zero tail bits. */
    static byte[] convEncode(byte[] input) {
        int st = 0; // bit j = input delayed by j+1
        byte[] out = new byte[2 * (input.length + 4)];
        for (int i = 0; i < input.length + 4; i++) {
            int u = i < input.length ? input[i] : 0;
            int x1 = st & 1, x2 = (st >> 1) & 1, x3 = (st >> 2) & 1, x4 = (st >> 3) & 1;
            out[2 * i] = (byte) (u ^ x3 ^ x4);
            out[2 * i + 1] = (byte) (u ^ x1 ^ x2 ^ x4);
            st = ((st << 1) | u) & 15;
        }
        return out;
    }

    /** Hard-decision Viterbi decoder for the trellis code above. */
    static byte[] viterbi(byte[] code, int outputBits) {
        int steps = code.length / 2;
        final int inf = Integer.MAX_VALUE / 2;
        int[] metric = new int[16];
        Arrays.fill(metric, inf);
        metric[0] = 0;
        byte[][] history = new byte[steps][16], prevState = new byte[steps][16];
        for (int i = 0; i < steps; i++) {
            int r1 = code[2 * i], r2 = code[2 * i + 1];
            int[] next = new int[16];
            Arrays.fill(next, inf);
            for (int st = 0; st < 16; st++) {
                if (metric[st] >= inf) continue;
                for (int u = 0; u < 2; u++) {
                    int x1 = st & 1, x2 = (st >> 1) & 1, x3 = (st >> 2) & 1, x4 = (st >> 3) & 1;
                    int g1 = u ^ x3 ^ x4, g2 = u ^ x1 ^ x2 ^ x4;
                    int ns = ((st << 1) | u) & 15;
                    int m = metric[st] + (g1 != r1 ? 1 : 0) + (g2 != r2 ? 1 : 0);
                    if (m < next[ns]) {
                        next[ns] = m;
                        history[i][ns] = (byte) u;
                        prevState[i][ns] = (byte) st;
                    }
                }
            }
            metric = next;
        }
        int st = 0;
        byte[] bits = new byte[steps];
        for (int i = steps - 1; i >= 0; i--) {
            bits[i] = history[i][st];
            st = prevState[i][st];
        }
        return Arrays.copyOf(bits, outputBits);
    }

    // FICH

    static byte[] encodeFICH(long info) {
        byte[] d48 = new byte[48];
        for (int i = 0; i < 32; i++) d48[i] = (byte) ((info >>> (31 - i)) & 1);
        System.arraycopy(bits16(crc16(d48, 0, 32)), 0, d48, 32, 16);
        byte[] coded = new byte[96];
        for (int j = 0; j < 4; j++) System.arraycopy(golay24(d48, 12 * j), 0, coded, 24 * j, 24);
        return interleave(convEncode(coded), 5, 20);
    }

    static FICH decodeFICH(byte[] raw) {
        byte[] decoded = viterbi(deinterleave(raw, 5, 20), 96);
        byte[] data = new byte[48];
        for (int j = 0; j < 4; j++) System.arraycopy(decoded, 24 * j, data, 12 * j, 12); // systematic: data first
        long info = 0;
        for (int i = 0; i < 32; i++) info = info << 1 | data[i];
        int crc = 0;
        for (int i = 32; i < 48; i++) crc = crc << 1 | data[i];
        return crc16(data, 0, 32) == crc ? new FICH(info) : null;
    }

    // DCH

    /** unit: plain 80 or 160 bits -> 200 or 360 channel bits. */
    static byte[] encodeDCH(byte[] unit) {
        byte[] w = whiten(unit);
        byte[] in = Arrays.copyOf(w, w.length + 16);
        System.arraycopy(bits16(crc16(w, 0, w.length)), 0, in, w.length, 16);
        return interleave(convEncode(in), unit.length == 80 ? 5 : 9, 20);
    }

    /** The plain unit, or null if the CRC fails. */
    static byte[] decodeDCH(byte[] raw, int unitBits) {
        byte[] d = viterbi(deinterleave(raw, unitBits == 80 ? 5 : 9, 20), unitBits + 16);
        int crc = 0;
        for (int i = unitBits; i < unitBits + 16; i++) crc = crc << 1 | d[i];
        if (crc16(d, 0, unitBits) != crc) return null;
        return whiten(Arrays.copyOf(d, unitBits));
    }

    // Voice (VCH + VeCH)

    static byte[] encodeVoice(byte[] v) {
        byte[] s = new byte[104];
        for (int i = 0; i < 27; i++) s[3 * i] = s[3 * i + 1] = s[3 * i + 2] = v[i];
        System.arraycopy(v, 27, s, 81, 22);
        for (int i = 0; i < 104; i++) s[i] ^= WHITENING[i];
        byte[] out = new byte[104];
        for (int k = 0; k < 104; k++) out[k] = s[(k % 4) * 26 + k / 4];
        return out;
    }

    /** 104 received bits from raw[off] -> 49-bit AMBE+2 voice frame (majority vote). */
    static byte[] decodeVoice(byte[] raw, int off) {
        byte[] s = new byte[104];
        for (int k = 0; k < 104; k++) {
            int j = (k % 4) * 26 + k / 4;
            s[j] = (byte) (raw[off + k] ^ WHITENING[j]);
        }
        byte[] v = new byte[49];
        for (int i = 0; i < 27; i++) v[i] = (byte) (s[3 * i] + s[3 * i + 1] + s[3 * i + 2] >= 2 ? 1 : 0);
        System.arraycopy(s, 81, v, 27, 22);
        return v;
    }

    // Frames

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

    /** Header (fi 0) or terminator (fi 2) carrying CSD1 and CSD2. */
    static byte[] headerFrame(int fi, int ft, byte[] csd1, byte[] csd2) {
        return FrameEngine.pack(cat(SYNC, encodeFICH(FICH.make(fi, 0, ft)), headerPayload(csd1, csd2)));
    }

    static byte[] headerPayload(byte[] csd1, byte[] csd2) {
        byte[] d1 = encodeDCH(csd1), d2 = encodeDCH(csd2), p = new byte[720];
        for (int k = 0; k < 5; k++) {
            System.arraycopy(d1, 72 * k, p, 144 * k, 72);
            System.arraycopy(d2, 72 * k, p, 144 * k + 72, 72);
        }
        return p;
    }

    /** V/D mode type 2 communication frame: one 80-bit data unit and five 49-bit voice frames. */
    static byte[] voiceFrame(int fn, int ft, byte[] unit, byte[][] voice) {
        return FrameEngine.pack(cat(SYNC, encodeFICH(FICH.make(1, fn, ft)), voicePayload(unit, voice)));
    }

    static byte[] voicePayload(byte[] unit, byte[][] voice) {
        byte[] d = encodeDCH(unit), p = new byte[720];
        for (int k = 0; k < 5; k++) {
            System.arraycopy(d, 40 * k, p, 144 * k, 40);
            System.arraycopy(encodeVoice(voice[k]), 0, p, 144 * k + 40, 104);
        }
        return p;
    }
}
