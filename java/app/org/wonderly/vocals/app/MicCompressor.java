package org.wonderly.vocals.app;

/**
 * Compressor after the microphone (CodecAll's MicCompressor.swift): 3:1
 * over a 6 dB soft knee, mean-square detector with 10 ms attack and
 * 150 ms release. The threshold sits headroomDB over the loud level of
 * the speaker's normal speech; nothing is ever raised.
 */
public final class MicCompressor {
    public static final double HEADROOM_DB = 3;
    double thresholdDBFS = -17, ratio = 3, kneeDB = 6;
    private final double attack = 1 - Math.exp(-1 / (0.010 * 8000));
    private final double release = 1 - Math.exp(-1 / (0.150 * 8000));
    private double env;
    /** Deepest gain reduction in the last frame, dB (positive). */
    volatile double reductionDB;

    public void process(short[] frame) {
        double deepest = 0;
        for (int i = 0; i < frame.length; i++) {
            double x = frame[i] / 32768.0, p = x * x;
            env += (p > env ? attack : release) * (p - env);
            double over = 10 * Math.log10(env + 1e-12) - thresholdDBFS, gr = 0;
            if (over >= kneeDB / 2) {
                gr = (1 - 1 / ratio) * over;
            } else if (over > -kneeDB / 2) {
                double k = over + kneeDB / 2;
                gr = (1 - 1 / ratio) * k * k / (2 * kneeDB);
            }
            if (gr > 0) {
                frame[i] = (short) Math.max(-32768, Math.min(32767, Math.round(frame[i] * Math.pow(10, -gr / 20))));
                deepest = Math.max(deepest, gr);
            }
        }
        reductionDB = deepest;
    }
}
