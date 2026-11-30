package org.wonderly.vocals.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * NXDN frame engine for reflector traffic (CodecAll's NXDNEngine.swift).
 * Each 33-byte network frame (80 ms) carries the LICH and four 49-bit
 * AMBE+2 (EHR) voice frames, unprotected, in the same bit order as YSF DN:
 *   [LICH 7 + 1][SACCH 32][49][49][14 spare][49][49][14 spare]
 * Layout found by matching simultaneous YSF traffic on the Kansas City
 * Wide bridge (all 428 NXDN frames identical to the YSF ones). LICH per
 * NXDN TS 1-A v2.1, Table 5.2-1: RF channel type (2), functional channel
 * type (2), option/steal flag (2), direction (1).
 *
 * TX: header and terminator frames carry VCALL / TX_REL in FACCH1 (both
 * halves); voice frames carry the first 72 bits of VCALL in a four-frame
 * SACCH superframe. CRCs from TS 1-A 4.5.2 (both preset to all ones);
 * tools/nxdn/nxdn_tx.py rebuilds every captured frame byte for byte.
 * RadioFrame.info is the reflector flags byte (0x04 header, 0x08
 * terminator, 0x01 voice), plus Link.END_OF_TRANSMISSION on the last.
 */
final class NXDNEngine implements FrameEngine {
    private final int source, talkgroup;
    private int rejected;
    private static final int[] OFFSETS = { 40, 89, 152, 201 };

    NXDNEngine(int source, int talkgroup) {
        this.source = source & 0xFFFF;
        this.talkgroup = talkgroup & 0xFFFF;
    }

    @Override public String vocoder() { return "hr"; }

    @Override public int rejected() { return rejected; }

    /** info is the reflector's flags byte (0x04 header, 0x08 terminator). */
    @Override
    public List<byte[]> process(byte[] frame, int info) {
        if ((info & 0x0C) != 0) {
            return Collections.emptyList();
        }
        if (frame.length != 33) {
            rejected++;
            return Collections.emptyList();
        }
        int lich = (frame[0] & 0xFF) >> 1;
        int rfChannel = lich >> 5;          // 0 RCCH (control): no voice
        int functional = (lich >> 3) & 3;   // 1 UDCH (data): no voice
        if (rfChannel == 0 || functional == 1) {
            return Collections.emptyList();
        }
        // Steal flag: 3 no steal, 2 second half is FACCH1, 1 first half is FACCH1, 0 both halves FACCH1.
        int[] voice;
        switch ((lich >> 1) & 3) {
        case 3: voice = new int[] { 0, 1, 2, 3 }; break;
        case 2: voice = new int[] { 0, 1 }; break;
        case 1: voice = new int[] { 2, 3 }; break;
        default: voice = new int[0];
        }
        byte[] bits = FrameEngine.unpack(frame, 0, 33);
        List<byte[]> out = new ArrayList<>(voice.length);
        for (int k : voice) {
            out.add(Arrays.copyOfRange(bits, OFFSETS[k], OFFSETS[k] + 49));
        }
        return out;
    }

    // TX

    private final List<byte[]> txPending = new ArrayList<>();
    private int txFN;

    @Override public boolean canTransmit() { return source != 0 && talkgroup != 0; }

    @Override
    public String txNeeds() {
        return source == 0 ? "Enter your NXDN ID (for TX) on the Channel tab, then reconnect."
                : talkgroup == 0 ? "Enter the talkgroup, then reconnect." : null;
    }

    @Override
    public List<RadioFrame> begin(String callsign, long id) {
        txPending.clear();
        txFN = 0;
        return Collections.singletonList(new RadioFrame(Codec.controlFrame(0x01, source, talkgroup), 0x05));
    }

    @Override
    public List<RadioFrame> encode(byte[] vocoderFrame) {
        txPending.add(vocoderFrame);
        if (txPending.size() != 4) {
            return Collections.emptyList();
        }
        byte[] f = Codec.voiceFrame(txFN, source, talkgroup, txPending.toArray(new byte[0][]));
        txPending.clear();
        txFN++;
        return Collections.singletonList(new RadioFrame(f, 0x01));
    }

    @Override
    public List<RadioFrame> end() {
        List<RadioFrame> out = new ArrayList<>();
        while (!txPending.isEmpty()) {
            out.addAll(encode(YSFCodec.SILENCE49));
        }
        out.add(new RadioFrame(Codec.controlFrame(0x08, source, talkgroup), 0x09 | Link.END_OF_TRANSMISSION));
        return out;
    }

    /** NXDN reflector frame building (NXDN TS 1-A v2.1), transmit direction. Bits are one per byte. */
    static final class Codec {
        static final int RAN = 1;
        private static final byte[] SPARE = new byte[14];

        static byte[] bitsOf(long v, int n) {
            byte[] b = new byte[n];
            for (int i = 0; i < n; i++) b[i] = (byte) ((v >> (n - 1 - i)) & 1);
            return b;
        }

        /** MSB-first CRC with all-ones preset. */
        static int crc(byte[] data, int poly, int n) {
            int mask = (1 << n) - 1, r = mask;
            for (byte d : data) {
                int fb = (r >> (n - 1) & 1) ^ d;
                r = (r << 1) & mask;
                if (fb != 0) r ^= poly & mask;
            }
            return r;
        }

        /** 4.5.3: 7 bits plus even parity over the 4 most significant. */
        static byte[] lich(int rf, int functional, int option) {
            byte[] b = Arrays.copyOf(bitsOf(rf << 5 | functional << 3 | option << 1, 7), 8);
            b[7] = (byte) (b[0] ^ b[1] ^ b[2] ^ b[3]);
            return b;
        }

        /** 4.5.2.1: structure, RAN, 18 data bits, CRC-6 X6+X5+X2+X+1. */
        static byte[] sacch(int structure, byte[] data) {
            byte[] d = cat(bitsOf(structure, 2), bitsOf(RAN, 6), data);
            return cat(d, bitsOf(crc(d, 0x67, 6), 6));
        }

        /** VCALL (0x01) or TX_REL (0x08): group call, no cipher (as captured). */
        static byte[] message(int type, int source, int talkgroup) {
            return FrameEngine.unpack(new byte[] { (byte) type, 0x00, 0x20, (byte) (source >> 8), (byte) source,
                    (byte) (talkgroup >> 8), (byte) talkgroup, 0, 0, 0 }, 0, 10);
        }

        /** Header (VCALL) or terminator (TX_REL): FACCH1 in both halves, 4.5.2.2 CRC-12 X12+X11+X3+X2+X+1, four tail bits, padded to 98. */
        static byte[] controlFrame(int type, int source, int talkgroup) {
            byte[] m = message(type, source, talkgroup);
            byte[] f = cat(m, bitsOf(crc(m, 0x80F, 12), 12), new byte[6]);
            byte[] s = sacch(0, bitsOf(0x04000, 18)); // as captured
            return FrameEngine.pack(cat(lich(2, 0, 0), s, f, SPARE, f, SPARE));
        }

        /** Voice frame n of the transmission: four 49-bit frames, SACCH part n % 4 of VCALL's first 72 bits. */
        static byte[] voiceFrame(int n, int source, int talkgroup, byte[][] voice) {
            byte[] m = message(0x01, source, talkgroup);
            int part = n % 4;
            byte[] s = sacch(3 - part, Arrays.copyOfRange(m, part * 18, (part + 1) * 18));
            return FrameEngine.pack(cat(lich(2, 2, 3), s, voice[0], voice[1], SPARE, voice[2], voice[3], SPARE));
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
    }
}
