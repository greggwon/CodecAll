package org.wonderly.vocals;

import java.util.List;

/**
 * A source of voice codecs: the generic face of the vocals library.
 * {@link Vocals#NATIVE} implements it through JNI (native declarations in
 * {@link Vocals}, java/jni/vocals_jni.c); any other implementation, native
 * or pure Java, can stand in for it.
 *
 * <pre>
 * Vocoder v = Vocals.NATIVE;
 * try (VoiceEncoder enc = v.encoder("imbe"); VoiceDecoder dec = v.decoder("imbe")) {
 *     byte[] bits = new byte[enc.frameBits()];
 *     enc.encode(pcm, offset, bits);       // send bits
 *     dec.decode(bits, pcm, offset);       // or dec.erasure(pcm, offset)
 * }
 * </pre>
 * Audio is 8 kHz mono 16-bit; bits are one per byte, first transmitted bit
 * first.
 */
public interface Vocoder {
    /** Sample rate of every mode, Hz. */
    int SAMPLE_RATE = 8000;

    /** Names of the modes this implementation has: "imbe", "dstar", "gsm", ... */
    List<String> modes();

    /** An encoder for mode, or null if this implementation does not have it. */
    VoiceEncoder encoder(String mode);

    /** A decoder for mode, or null if this implementation does not have it. */
    VoiceDecoder decoder(String mode);

    default boolean has(String mode) { return modes().contains(mode); }
}
