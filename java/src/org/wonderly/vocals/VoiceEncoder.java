package org.wonderly.vocals;

/** PCM frames in, channel bits out. */
public interface VoiceEncoder extends AutoCloseable {
    /** The mode's name. */
    String mode();

    /** PCM samples per frame (160 = 20 ms). */
    int frameSamples();

    /** Bits per frame (0 for a mode without a bitstream). */
    int frameBits();

    /** Encodes frameSamples() samples from pcm[offset] into bits, one bit per byte. */
    void encode(short[] pcm, int offset, byte[] bits);

    /** Pairs a mode that has no bitstream ("model") with its decoder; others ignore it. */
    default void link(VoiceDecoder decoder) {}

    @Override
    void close();
}
