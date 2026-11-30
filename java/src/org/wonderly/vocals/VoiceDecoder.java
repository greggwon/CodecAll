package org.wonderly.vocals;

/** Channel bits in, PCM frames out. */
public interface VoiceDecoder extends AutoCloseable {
    /** The mode's name. */
    String mode();

    /** PCM samples per frame. */
    int frameSamples();

    /** Bits per frame. */
    int frameBits();

    /** Decodes bits into pcm[offset]: the bit errors corrected, or -1 if the frame was concealed. */
    int decode(byte[] bits, short[] pcm, int offset);

    /** A frame the transport lost: conceal it into pcm[offset]. */
    void erasure(short[] pcm, int offset);

    @Override
    void close();
}
