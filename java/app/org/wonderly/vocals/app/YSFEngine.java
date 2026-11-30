package org.wonderly.vocals.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * System Fusion frame engine (CodecAll's YSFEngine.swift), from Yaesu
 * "Amateur Radio Digital Specs" rev. 1.01 (2014):
 *   frame (960 bits) = FS 40 | FICH 200 | payload 720
 *   HC/TC payload    = 5 x (DCH-1 72 | DCH-2 72)       CSD1 / CSD2 units
 *   CC payload, V/D mode type 2 ("DN")
 *                    = 5 x (DCH 40 | VCH 72 | VeCH 32)
 *   FICH (sec. 4.5(1)): 32 info bits + CRC-16 (x^16+x^12+x^5+1, init 0,
 *     inverted), 4 x Golay(24,12) (Appendix A matrix, data first), 4 tail
 *     bits, rate 1/2 K=5 trellis code (G1 = 1+x^3+x^4, G2 = 1+x+x^2+x^4,
 *     G1 first), dibits interleaved 5 wide x 20 deep.
 *   DCH (sec. 4.5(2)): unit whitened with PN(9,5), CRC-16, trellis code,
 *     interleaved 9 x 20 (HC/TC, 160-bit units) or 5 x 20 (DN, 80-bit).
 *   VCH+VeCH (sec. 4.5(3)): the 49-bit AMBE+2 voice frame; first 27 bits
 *     each sent three times, then the other 22, then one 0 bit (104);
 *     whitened with PN(9,5); interleaved 26 wide x 4 deep.
 * Verified on US-KCWide traffic: every received frame is regenerated bit
 * for bit by the encoder below from its decoded contents.
 *
 * Not handled: V/D mode type 1 and Voice FR (VW) mode; Golay correction
 * of the FICH (the trellis decoder already corrects channel errors).
 */
final class YSFEngine implements FrameEngine {
    private int rejected;
    private String note;

    @Override public String vocoder() { return "hr"; }

    @Override public int rejected() { return rejected; }

    @Override public String note() { return note; }

    @Override
    public List<byte[]> process(byte[] frame, int info) {
        if (frame.length != 120) {
            rejected++;
            return Collections.emptyList();
        }
        byte[] bits = FrameEngine.unpack(frame, 0, 120);
        YSFCodec.FICH fich = YSFCodec.decodeFICH(java.util.Arrays.copyOfRange(bits, 40, 240));
        if (fich == null) {
            rejected++;
            return Collections.emptyList();
        }
        if (fich.frameType() != 1) {
            return Collections.emptyList(); // header/terminator: no voice
        }
        if (fich.dataType() != 2) {
            rejected++;
            note = fich.dataType() == 3
                    ? "This station is sending Voice FR (VW) mode, which is not decoded yet."
                    : "This station is sending a YSF mode without DN voice; not decoded yet.";
            return Collections.emptyList();
        }
        note = null;
        List<byte[]> out = new ArrayList<>(5);
        for (int unit = 0; unit < 5; unit++) {
            out.add(YSFCodec.decodeVoice(bits, 240 + unit * 144 + 40));
        }
        return out;
    }

    // TX

    private byte[] txCSD1, txCSD2;
    private byte[][] txUnits;
    private final List<byte[]> txPending = new ArrayList<>();
    private int txFN;
    /** Frames 0...TX_FT rotate through the callsign data (Table 4-4, no data). */
    private static final int TX_FT = 5;

    @Override public boolean canTransmit() { return true; }

    @Override
    public List<RadioFrame> begin(String callsign, long id) {
        byte[] dest = YSFCodec.field("**********", 10); // all stations
        byte[] src = YSFCodec.field(callsign, 10);
        byte[] blank = YSFCodec.field("", 10);
        txCSD1 = cat(dest, src);
        txCSD2 = cat(blank, blank);
        // CC data units by frame number: Dest, Src, Down, Up, Rem1+2, Rem3+4.
        txUnits = new byte[][] { dest, src, blank, blank, blank, blank };
        txPending.clear();
        txFN = 0;
        return Collections.singletonList(new RadioFrame(YSFCodec.headerFrame(0, TX_FT, txCSD1, txCSD2), 0));
    }

    @Override
    public List<RadioFrame> encode(byte[] vocoderFrame) {
        txPending.add(vocoderFrame);
        if (txPending.size() != 5) {
            return Collections.emptyList();
        }
        byte[] frame = YSFCodec.voiceFrame(txFN, TX_FT, txUnits[txFN], txPending.toArray(new byte[0][]));
        txPending.clear();
        txFN = txFN == TX_FT ? 0 : txFN + 1;
        return Collections.singletonList(new RadioFrame(frame, 0));
    }

    @Override
    public List<RadioFrame> end() {
        List<RadioFrame> out = new ArrayList<>();
        // Complete the last voice frame with silence.
        while (!txPending.isEmpty()) {
            out.addAll(encode(YSFCodec.SILENCE49));
        }
        out.add(new RadioFrame(YSFCodec.headerFrame(2, TX_FT, txCSD1, txCSD2), Link.END_OF_TRANSMISSION));
        return out;
    }

    private static byte[] cat(byte[] a, byte[] b) {
        byte[] out = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
