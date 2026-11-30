package org.wonderly.vocals.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * DMR frame engine (CodecAll's DMREngine.swift): a 33-byte voice burst
 * (264 bits = 108 voice + 48 sync/embedded signalling + 108 voice, ETSI
 * TS 102 361-1) carries three 72-bit AMBE+2 channel frames, decoded by
 * the vocals "hr72" mode.
 *
 * TX builds the bursts an MS-sourced (hotspot) stream carries: voice LC
 * header, superframes of six voice bursts (sync, then embedded LC in B-E),
 * terminator with LC. Coding is from ETSI TS 102 361-1 V2.7.1 annex B and
 * checked bit for bit against TGIF traffic by tools/dmr/dmr_tx.py.
 * RadioFrame.info is the DMRD flags byte, slot 2 (bit 7) included.
 */
final class DMREngine implements FrameEngine {
    private final long talkgroup;
    private int rejected;
    private byte[] txLC;
    private byte[][] txEmbedded;
    private final List<byte[]> txPending = new ArrayList<>();
    private int txSeq;          // voice burst A-F

    DMREngine(long talkgroup) {
        this.talkgroup = talkgroup;
    }

    @Override public String vocoder() { return "hr72"; }

    @Override public int rejected() { return rejected; }

    /**
     * info is the DMRD flags byte: bits 5-4 frame type (0 voice, 1 voice
     * sync, 2 data sync). BrandMeister's Open DMR Terminal sends the three
     * 9-byte channel frames without the burst (27 bytes, info 0).
     */
    @Override
    public List<byte[]> process(byte[] frame, int info) {
        int frameType = info >> 4 & 3;
        if (frameType > 1) {
            return Collections.emptyList();
        }
        if (frame.length == 27) {
            List<byte[]> out = new ArrayList<>();
            for (int i = 0; i < 3; i++) out.add(FrameEngine.unpack(frame, i * 9, 9));
            return out;
        }
        if (frame.length != 33) {
            rejected++;
            return Collections.emptyList();
        }
        byte[] bits = FrameEngine.unpack(frame, 0, 33);
        return Arrays.asList(DMRCodec.slice(bits, 0, 72),
                DMRCodec.cat(DMRCodec.slice(bits, 72, 108), DMRCodec.slice(bits, 156, 192)),
                DMRCodec.slice(bits, 192, 264));
    }

    @Override public boolean canTransmit() { return true; }

    @Override
    public List<RadioFrame> begin(String callsign, long id) {
        txLC = DMRCodec.groupVoiceLC(talkgroup, id);
        txEmbedded = DMRCodec.embeddedLC(txLC);
        txPending.clear();
        txSeq = 0;
        byte[] header = DMRCodec.dataBurst(txLC, DMRCodec.MASK_HEADER, 1);
        RadioFrame f = new RadioFrame(header, DMRCodec.SLOT2 | 0x20 | 1);
        return Arrays.asList(f, f);
    }

    @Override
    public List<RadioFrame> encode(byte[] vocoderFrame) {
        txPending.add(vocoderFrame);
        if (txPending.size() < 3) {
            return Collections.emptyList();
        }
        byte[] voice = DMRCodec.cat(txPending.get(0), txPending.get(1), txPending.get(2));
        txPending.clear();
        byte[] middle;
        int info;
        if (txSeq == 0) {
            middle = DMRCodec.SYNC_MS_VOICE;
            info = DMRCodec.SLOT2 | 0x10;
        } else if (txSeq <= 4) {
            middle = DMRCodec.embeddedMiddle(new int[] { 1, 3, 3, 2 }[txSeq - 1], txEmbedded[txSeq - 1]);
            info = DMRCodec.SLOT2 | txSeq;
        } else {
            middle = DMRCodec.embeddedMiddle(0, new byte[32]);
            info = DMRCodec.SLOT2 | txSeq;
        }
        txSeq = (txSeq + 1) % 6;
        byte[] burst = FrameEngine.pack(DMRCodec.cat(DMRCodec.slice(voice, 0, 108), middle, DMRCodec.slice(voice, 108, 216)));
        return Collections.singletonList(new RadioFrame(burst, info));
    }

    @Override
    public List<RadioFrame> end() {
        List<RadioFrame> out = new ArrayList<>();
        while (!txPending.isEmpty()) {
            out.addAll(encode(DMRCodec.SILENCE72.clone()));
        }
        byte[] term = DMRCodec.dataBurst(txLC, DMRCodec.MASK_TERMINATOR, 2);
        out.add(new RadioFrame(term, DMRCodec.SLOT2 | 0x20 | 2));
        return out;
    }
}
