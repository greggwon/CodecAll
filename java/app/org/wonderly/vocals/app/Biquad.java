package org.wonderly.vocals.app;

/** Second-order IIR section (RBJ audio-EQ cookbook), direct form I. */
public final class Biquad {
    private float b0, b1, b2, a1, a2;
    private float x1, x2, y1, y2;

    private Biquad(double b0, double b1, double b2, double a1, double a2) {
        this.b0 = (float) b0; this.b1 = (float) b1; this.b2 = (float) b2;
        this.a1 = (float) a1; this.a2 = (float) a2;
    }

    /** High-pass, -3 dB at f0 for Q = 1/sqrt 2; two sections with Q 0.5412 and 1.3066 make a 4th-order Butterworth. */
    public static Biquad highPass(double f0, double q, double fs) {
        double w = 2 * Math.PI * f0 / fs, c = Math.cos(w), alpha = Math.sin(w) / (2 * q), a0 = 1 + alpha;
        return new Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0);
    }

    /** Low-pass, the same way. */
    public static Biquad lowPass(double f0, double q, double fs) {
        double w = 2 * Math.PI * f0 / fs, c = Math.cos(w), alpha = Math.sin(w) / (2 * q), a0 = 1 + alpha;
        return new Biquad((1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0);
    }

    /** Peaking EQ: gainDB at f0, bandwidth set by q. */
    public static Biquad peaking(double f0, double gainDB, double q, double fs) {
        double a = Math.pow(10, gainDB / 40), w = 2 * Math.PI * f0 / fs;
        double c = Math.cos(w), alpha = Math.sin(w) / (2 * q), a0 = 1 + alpha / a;
        return new Biquad((1 + alpha * a) / a0, -2 * c / a0, (1 - alpha * a) / a0, -2 * c / a0, (1 - alpha / a) / a0);
    }

    /** Response in dB at f. */
    public double gainDB(double f, double fs) {
        double w = 2 * Math.PI * f / fs;
        double c1 = Math.cos(w), s1 = Math.sin(w), c2 = Math.cos(2 * w), s2 = Math.sin(2 * w);
        double nr = b0 + b1 * c1 + b2 * c2, ni = -b1 * s1 - b2 * s2;
        double dr = 1 + a1 * c1 + a2 * c2, di = -a1 * s1 - a2 * s2;
        return 10 * Math.log10((nr * nr + ni * ni) / (dr * dr + di * di));
    }

    /** Takes other's coefficients and keeps this filter's state, so a small change does not click. */
    public void retune(Biquad other) {
        b0 = other.b0; b1 = other.b1; b2 = other.b2; a1 = other.a1; a2 = other.a2;
    }

    public float process(float x) {
        float y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
        x2 = x1; x1 = x;
        y2 = y1; y1 = y;
        return y;
    }
}
