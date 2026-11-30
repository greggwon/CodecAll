package org.wonderly.vocals.app;

/**
 * Voice EQ that learns each microphone (CodecAll's MicEQ.swift): measures
 * the long-term speech spectrum in seven bands (250 Hz - 3.15 kHz) before
 * the EQ, and steers it with seven peaking filters toward VCTK studio
 * speech with the on-air voicing of the KCW P25 stations (4 dB less at
 * 250 Hz, 3 dB more at 2.5 kHz). At most maxDB either way, stepDB per band
 * each updateHops speech hops (1 s), scaled by how much speech has been
 * heard; the measurement is kept per microphone between transmissions.
 * See that file and docs/DSTAR.md D42 for the measurements.
 */
public final class MicEQ {
    public static final double[] CENTRES = { 250, 400, 630, 1000, 1600, 2500, 3150 };
    static final double[] STUDIO = { 6.2, 6.9, 5.0, 1.0, -2.6, -6.5, -9.3 };
    static final double[] ON_AIR = { -4, 0, 0, 0, 0, 3, 0 };
    static final double Q = 1.4;
    double maxDB = 8, stepDB = 1, speechDB = 12;
    int fullHops = 310, updateHops = 31, memoryHops = 940;
    /** The room's noise floor, dBFS, for the speech test. */
    volatile double noiseDBFS = -60;

    /** The microphone's spectrum from earlier transmissions, and the speech hops it was measured over. */
    double[] priorBands;
    int priorHops;

    private final int nb = CENTRES.length;
    private final double[] gains = new double[nb];
    private final double[] power = new double[nb];
    private final Biquad[] filters = new Biquad[nb];
    private int hops, sinceUpdate, fill;
    private static final int SIZE = 256;
    private final float[] buffer = new float[SIZE];
    private static final float[] WINDOW = new float[SIZE], COS = new float[SIZE], SIN = new float[SIZE];
    private static final int[][] BINS = new int[CENTRES.length][];

    static {
        for (int i = 0; i < SIZE; i++) {
            WINDOW[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / SIZE));
            COS[i] = (float) Math.cos(2 * Math.PI * i / SIZE);
            SIN[i] = (float) Math.sin(2 * Math.PI * i / SIZE);
        }
        double hz = 8000.0 / SIZE;
        double[] edges = new double[CENTRES.length + 1];
        edges[0] = CENTRES[0] / Math.pow(2, 1.0 / 3);
        for (int i = 1; i < CENTRES.length; i++) {
            edges[i] = Math.sqrt(CENTRES[i - 1] * CENTRES[i]);
        }
        edges[CENTRES.length] = 3550;
        for (int b = 0; b < CENTRES.length; b++) {
            BINS[b] = new int[] { (int) Math.ceil(edges[b] / hz), (int) Math.ceil(edges[b + 1] / hz) };
        }
    }

    public MicEQ() {
        for (int i = 0; i < nb; i++) {
            filters[i] = Biquad.peaking(CENTRES[i], 0, Q, 8000);
        }
    }

    /** Starts a transmission: filters set from the prior measurement. */
    public void begin() {
        hops = 0;
        sinceUpdate = 0;
        fill = 0;
        java.util.Arrays.fill(power, 0);
        double[] want = wanted();
        if (want != null) {
            set(solve(want));
        }
    }

    /** One sample in, equalised sample out. */
    public float process(float x) {
        buffer[fill++] = x;
        if (fill == SIZE) {
            analyse();
            fill = 0;
        }
        float y = x;
        for (Biquad f : filters) {
            y = f.process(y);
        }
        return y;
    }

    public double[] gains() { return gains.clone(); }

    public int hops() { return hops; }

    /** The spectrum heard so far, prior included, relative dB; null before any speech. */
    public double[] measured() {
        double[] now = null;
        if (hops > 0) {
            now = new double[nb];
            double mean = 0;
            for (int i = 0; i < nb; i++) {
                now[i] = 10 * Math.log10(Math.max(power[i], 1e-20));
                mean += now[i] / nb;
            }
            for (int i = 0; i < nb; i++) {
                now[i] -= mean;
            }
        }
        if (priorBands == null || priorHops <= 0) {
            return now;
        }
        if (now == null) {
            return priorBands.clone();
        }
        double wp = Math.min(priorHops, memoryHops), wn = hops;
        double[] out = new double[nb];
        for (int i = 0; i < nb; i++) {
            out[i] = (priorBands[i] * wp + now[i] * wn) / (wp + wn);
        }
        return out;
    }

    /** Speech hops to keep with measured(). */
    public int memoryHops() { return Math.min(priorHops + hops, memoryHops); }

    private void analyse() {
        double total = 0;
        for (float s : buffer) {
            total += s * s;
        }
        double level = 10 * Math.log10(total / SIZE + 1e-20);
        if (level <= noiseDBFS + speechDB) {
            return;
        }
        float[] w = new float[SIZE];
        for (int i = 0; i < SIZE; i++) {
            w[i] = buffer[i] * WINDOW[i];
        }
        for (int b = 0; b < nb; b++) {
            double sum = 0;
            for (int k = BINS[b][0]; k < BINS[b][1]; k++) {
                float re = 0, im = 0;
                int idx = 0;
                for (int i = 0; i < SIZE; i++) {
                    re += w[i] * COS[idx];
                    im -= w[i] * SIN[idx];
                    idx = (idx + k) & (SIZE - 1);
                }
                sum += re * re + im * im;
            }
            power[b] += sum;
        }
        hops++;
        sinceUpdate++;
        double[] want;
        if (sinceUpdate >= updateHops && (want = wanted()) != null) {
            sinceUpdate = 0;
            double[] to = solve(want), g = new double[nb];
            for (int i = 0; i < nb; i++) {
                g[i] = gains[i] + Math.max(-stepDB, Math.min(stepDB, to[i] - gains[i]));
            }
            set(g);
        }
    }

    private double[] wanted() {
        double[] m = measured();
        if (m == null) {
            return null;
        }
        double scale = Math.min(1, (double) Math.min(priorHops + hops, memoryHops) / fullHops);
        double[] diff = new double[nb];
        double mean = 0;
        for (int i = 0; i < nb; i++) {
            diff[i] = STUDIO[i] + ON_AIR[i] - m[i];
            mean += diff[i] / nb;
        }
        for (int i = 0; i < nb; i++) {
            diff[i] = Math.max(-maxDB, Math.min(maxDB, diff[i] - mean)) * scale;
        }
        return diff;
    }

    /** Filter gains whose summed response at the centres is want: the bands overlap, so correct by the residual. */
    private static double[] solve(double[] want) {
        double[] g = want.clone();
        for (int it = 0; it < 10; it++) {
            Biquad[] f = new Biquad[g.length];
            for (int i = 0; i < g.length; i++) {
                f[i] = Biquad.peaking(CENTRES[i], g[i], Q, 8000);
            }
            for (int k = 0; k < g.length; k++) {
                double got = 0;
                for (Biquad b : f) {
                    got += b.gainDB(CENTRES[k], 8000);
                }
                g[k] = Math.max(-12, Math.min(12, g[k] + want[k] - got));
            }
        }
        return g;
    }

    private void set(double[] g) {
        System.arraycopy(g, 0, gains, 0, nb);
        for (int i = 0; i < nb; i++) {
            filters[i].retune(Biquad.peaking(CENTRES[i], g[i], Q, 8000));
        }
    }
}
