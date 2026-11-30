package org.wonderly.vocals.app;

import java.util.Collections;
import java.util.List;

/**
 * A frame engine (CodecAll's FrameEngine.swift) turns one network's radio
 * frames, as a Link delivers them, into vocoder frames (one bit per byte,
 * transmission order) for the vocals decoder, and the reverse for TX.
 */
interface FrameEngine {
    /** A radio frame to send; info carries transport-specific flags. */
    final class RadioFrame {
        final byte[] bytes;
        final int info;

        RadioFrame(byte[] bytes, int info) {
            this.bytes = bytes;
            this.info = info;
        }
    }

    /** The vocals mode of the vocoder frames ("imbe", "hr", ...). */
    String vocoder();

    /** Radio frames the engine could not use. */
    int rejected();

    /** One radio frame in; zero or more vocoder frames out. */
    List<byte[]> process(byte[] frame, int info);

    default boolean canTransmit() { return false; }

    /** Why canTransmit() is false when the network can transmit (a missing setting); null if it cannot. */
    default String txNeeds() { return null; }

    /** Shown under Audio when voice cannot (yet) be played faithfully; null otherwise. */
    default String note() { return null; }

    /**
     * Frames to send when PTT is pressed (e.g. a header). callsign and id
     * (the DMR/NXDN radio ID, 0 if the network has none) say who is talking.
     */
    default List<RadioFrame> begin(String callsign, long id) { return Collections.emptyList(); }

    /** One vocoder frame in; zero or more radio frames out. */
    default List<RadioFrame> encode(byte[] vocoderFrame) { return Collections.emptyList(); }

    /** Frames to send when PTT is released. */
    default List<RadioFrame> end() { return Collections.emptyList(); }

    /** n bits, most significant first, from b[off]. */
    static byte[] unpack(byte[] b, int off, int bytes) {
        byte[] out = new byte[bytes * 8];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) (b[off + i / 8] >> (7 - i % 8) & 1);
        }
        return out;
    }

    /** One bit per byte to bytes, most significant first. */
    static byte[] pack(byte[] bits) {
        byte[] out = new byte[(bits.length + 7) / 8];
        for (int i = 0; i < bits.length; i++) {
            out[i / 8] |= (bits[i] & 1) << (7 - i % 8);
        }
        return out;
    }
}
