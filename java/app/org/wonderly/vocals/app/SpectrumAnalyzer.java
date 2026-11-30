package org.wonderly.vocals.app;

/**
 * Spectrum of the microphone audio as the encoder gets it (CodecAll's
 * SpectrumAnalyzer.swift): 512-point Hann-windowed DFT every 256 samples
 * (32 ms hop, 15.6 Hz bins, 0 Hz to the 4 kHz Nyquist), dBFS per bin.
 * live: power average over about 3 hops; speech: average of speech hops
 * only (openDB over the quietest hop of the last 2 s); noise: per-bin
 * minimum of live over the last 2 s. Nothing here changes the audio.
 */
public final class SpectrumAnalyzer {
    public static final int SIZE = 512, BINS = SIZE / 2;
    public static final double HZ_PER_BIN = 8000.0 / SIZE;
    private static final int HISTORY = 62;
    float openDB = 9;

    private final float[] live = filled(-120), speech = filled(-120), noise = filled(-120);
    private final float[] livePow = new float[BINS], speechPow = new float[BINS];
    private final float[][] history = new float[HISTORY][];
    private final float[] hopLevels = new float[HISTORY];
    private int histCount, histNext, speechHops;
    private final float[] buffer = new float[SIZE];
    private int fill;
    private final float[] window = new float[SIZE], cos = new float[SIZE], sin = new float[SIZE];

    /** A copy for painting. */
    public static final class Snapshot {
        public final float[] live, speech, noise;
        public final int speechHops;

        Snapshot(float[] live, float[] speech, float[] noise, int speechHops) {
            this.live = live; this.speech = speech; this.noise = noise; this.speechHops = speechHops;
        }
    }

    public SpectrumAnalyzer() {
        for (int i = 0; i < SIZE; i++) {
            window[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / SIZE));
            cos[i] = (float) Math.cos(2 * Math.PI * i / SIZE);
            sin[i] = (float) Math.sin(2 * Math.PI * i / SIZE);
        }
    }

    private static float[] filled(float v) {
        float[] a = new float[BINS];
        java.util.Arrays.fill(a, v);
        return a;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(live.clone(), speech.clone(), noise.clone(), speechHops);
    }

    public synchronized void add(short[] pcm) {
        for (short s : pcm) {
            buffer[fill++] = s / 32768f;
            if (fill == SIZE) {
                analyse();
                System.arraycopy(buffer, SIZE / 2, buffer, 0, SIZE / 2);
                fill = SIZE / 2;
            }
        }
    }

    private void analyse() {
        float[] w = new float[SIZE], p = new float[BINS];
        for (int i = 0; i < SIZE; i++) {
            w[i] = buffer[i] * window[i];
        }
        // Full scale sine through a Hann window: |X| = n / 4.
        float scale = 1f / (SIZE * SIZE / 16f), total = 0;
        for (int k = 0; k < BINS; k++) {
            float re = 0, im = 0;
            int idx = 0;
            for (int i = 0; i < SIZE; i++) {
                re += w[i] * cos[idx];
                im -= w[i] * sin[idx];
                idx = (idx + k) & (SIZE - 1);
            }
            p[k] = (re * re + im * im) * scale;
            total += p[k];
        }
        for (int k = 0; k < BINS; k++) {
            livePow[k] += 0.33f * (p[k] - livePow[k]);
            live[k] = (float) (10 * Math.log10(livePow[k] + 1e-14));
        }
        float level = (float) (10 * Math.log10(total + 1e-14));
        history[histNext] = live.clone();
        hopLevels[histNext] = level;
        histNext = (histNext + 1) % HISTORY;
        histCount = Math.min(histCount + 1, HISTORY);
        float quietest = Float.MAX_VALUE;
        for (int k = 0; k < BINS; k++) {
            float m = Float.MAX_VALUE;
            for (int h = 0; h < histCount; h++) {
                m = Math.min(m, history[h][k]);
            }
            noise[k] = m;
        }
        for (int h = 0; h < histCount; h++) {
            quietest = Math.min(quietest, hopLevels[h]);
        }
        if (level > quietest + openDB) {
            speechHops++;
            float a = speechHops == 1 ? 1 : 0.03f;
            for (int k = 0; k < BINS; k++) {
                speechPow[k] += a * (p[k] - speechPow[k]);
                speech[k] = (float) (10 * Math.log10(speechPow[k] + 1e-14));
            }
        }
    }

    /** Mean power level (dBFS) of a spectrum between two frequencies. */
    public static float band(float[] s, double lo, double hi) {
        int a = (int) (lo / HZ_PER_BIN), b = Math.min((int) (hi / HZ_PER_BIN), BINS - 1);
        if (b < a) {
            return -120;
        }
        double sum = 0;
        for (int k = a; k <= b; k++) {
            sum += Math.pow(10, s[k] / 10);
        }
        return (float) (10 * Math.log10(sum + 1e-14));
    }
}
