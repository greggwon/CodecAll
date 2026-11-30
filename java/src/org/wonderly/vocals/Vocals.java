package org.wonderly.vocals;

/**
 * The vocals C library (voc_codec.h) through JNI: the native declarations
 * behind {@link Vocoder}, {@link VoiceEncoder} and {@link VoiceDecoder}.
 * Use {@link #NATIVE} through those interfaces, or these classes directly.
 * Audio is 8 kHz mono 16-bit; bits are one per byte, first transmitted
 * bit first.
 *
 * <pre>
 * try (Vocals.Encoder enc = new Vocals.Encoder(mode);
 *      Vocals.Decoder dec = new Vocals.Decoder(mode)) {
 *     byte[] bits = new byte[enc.frameBits()];
 *     enc.encode(pcm, offset, bits);        // send bits
 *     dec.decode(bits, pcm, offset);        // or dec.erasure(pcm, offset)
 * }
 * </pre>
 */
public final class Vocals {
    static {
        NativeLibrary.load("vocals_jni");
    }

    /** Sample rate of every mode, Hz. */
    public static final int SAMPLE_RATE = Vocoder.SAMPLE_RATE;

    /** The library as a Vocoder. */
    public static final Vocoder NATIVE = new Vocoder() {
        @Override
        public java.util.List<String> modes() {
            java.util.List<String> names = new java.util.ArrayList<>();
            for (int m : Vocals.modes()) {
                names.add(modeName(m));
            }
            return names;
        }

        @Override
        public VoiceEncoder encoder(String mode) {
            int m = modeNumber(mode);
            return m < 0 ? null : new Encoder(m);
        }

        @Override
        public VoiceDecoder decoder(String mode) {
            int m = modeNumber(mode);
            return m < 0 ? null : new Decoder(m);
        }
    };

    private Vocals() {}

    /** The mode number (voc_mode) of a name, or -1 if this build does not have it. */
    public static int modeNumber(String name) {
        for (int m : modes()) {
            if (modeName(m).equals(name)) {
                return m;
            }
        }
        return -1;
    }

    /** Mode numbers (voc_mode) this build of the library has. */
    public static native int[] modes();

    /** Short name of a mode: "imbe", "dstar", "gsm", ... */
    public static native String modeName(int mode);

    public static final class Encoder implements VoiceEncoder {
        private long handle;
        private final int mode;

        public Encoder(int mode) {
            this.mode = mode;
            handle = encNew(mode);
            if (handle == 0) {
                throw new IllegalArgumentException("mode " + mode + " is not in this build");
            }
        }

        @Override
        public String mode() { return modeName(mode); }

        /** PCM samples per frame (160 = 20 ms). */
        @Override
        public int frameSamples() { return encFrameSamples(handle); }

        /** Bits per frame. */
        @Override
        public int frameBits() { return encFrameBits(handle); }

        /** Encodes frameSamples() samples from pcm[offset] into bits. */
        @Override
        public void encode(short[] pcm, int offset, byte[] bits) { Vocals.encode(handle, pcm, offset, bits); }

        /** The "model" mode has no bitstream: pair it with its decoder. */
        public void link(Decoder d) { Vocals.link(handle, d.handle); }

        @Override
        public void link(VoiceDecoder d) {
            if (d instanceof Decoder) {
                link((Decoder) d);
            }
        }

        @Override
        public void close() {
            if (handle != 0) {
                encFree(handle);
                handle = 0;
            }
        }
    }

    public static final class Decoder implements VoiceDecoder {
        private long handle;
        private final int mode;

        public Decoder(int mode) {
            this.mode = mode;
            handle = decNew(mode);
            if (handle == 0) {
                throw new IllegalArgumentException("mode " + mode + " is not in this build");
            }
        }

        @Override
        public String mode() { return modeName(mode); }

        @Override
        public int frameSamples() { return decFrameSamples(handle); }

        @Override
        public int frameBits() { return decFrameBits(handle); }

        /** Decodes bits into pcm[offset]: bit errors corrected, or -1 if concealed. */
        @Override
        public int decode(byte[] bits, short[] pcm, int offset) { return Vocals.decode(handle, bits, pcm, offset); }

        /** A frame the transport lost: conceal it. */
        @Override
        public void erasure(short[] pcm, int offset) { Vocals.erasure(handle, pcm, offset); }

        @Override
        public void close() {
            if (handle != 0) {
                decFree(handle);
                handle = 0;
            }
        }
    }

    private static native long encNew(int mode);
    private static native long decNew(int mode);
    private static native void encFree(long enc);
    private static native void decFree(long dec);
    private static native void link(long enc, long dec);
    private static native int encFrameSamples(long enc);
    private static native int encFrameBits(long enc);
    private static native int decFrameSamples(long dec);
    private static native int decFrameBits(long dec);
    private static native void encode(long enc, short[] pcm, int offset, byte[] bits);
    private static native int decode(long dec, byte[] bits, short[] pcm, int offset);
    private static native void erasure(long dec, short[] pcm, int offset);
}
