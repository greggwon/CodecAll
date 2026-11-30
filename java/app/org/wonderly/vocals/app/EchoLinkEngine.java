package org.wonderly.vocals.app;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * EchoLink audio (CodecAll's EchoLinkEngine): each RTP payload is whole
 * 33-byte GSM 06.10 frames (RFC 3551 packing, first nibble 0xD), decoded by
 * the vocals "gsm" mode. TX packs four frames (80 ms) per packet; a partial
 * packet at the end is dropped.
 */
final class EchoLinkEngine implements FrameEngine {
    private int rejected;
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

    @Override public String vocoder() { return "gsm"; }

    @Override public int rejected() { return rejected; }

    @Override
    public List<byte[]> process(byte[] frame, int info) {
        if (frame.length % 33 != 0) {
            rejected++;
            return Collections.emptyList();
        }
        List<byte[]> out = new ArrayList<>();
        for (int o = 0; o < frame.length; o += 33) {
            if ((frame[o] & 0xFF) >> 4 != 0xD) {
                rejected++;
                continue;
            }
            out.add(FrameEngine.unpack(frame, o, 33));
        }
        return out;
    }

    @Override public boolean canTransmit() { return true; }

    @Override
    public List<RadioFrame> begin(String callsign, long id) {
        pending.reset();
        return Collections.emptyList();
    }

    @Override
    public List<RadioFrame> encode(byte[] vocoderFrame) {
        pending.writeBytes(FrameEngine.pack(vocoderFrame));
        if (pending.size() < 4 * 33) {
            return Collections.emptyList();
        }
        byte[] p = pending.toByteArray();
        pending.reset();
        return Collections.singletonList(new RadioFrame(p, 0));
    }

    @Override
    public List<RadioFrame> end() {
        pending.reset();
        return Collections.emptyList();
    }
}
