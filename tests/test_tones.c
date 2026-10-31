/*
 * test_tones.c - additional tone tests beyond the single-tone sweep:
 *   1. level sweep at 1 kHz, -50..-1 dBFS: output level tracks input
 *   2. harmonically related two-tone pairs: both tones keep frequency/level
 *   3. linear chirp 100->3000 Hz: long-term spectrum stays flat
 *   4. extreme parameters (all harmonics far above full scale, voiced,
 *      unvoiced, mixed): output saturates cleanly (run under UBSan to
 *      check the fixed-point build for integer overflow)
 *   5. white noise from -70 to -20 dBFS is analysed as unvoiced (< 5% of
 *      bands voiced), not as buzz at the pitch floor
 */
#include "voc.h"
#include "fft.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define SFFT 8192
#define FS   VOC_FS

static voc_fft *g_fft;

/* Encode + decode n samples (n a multiple of VOC_FRAME). */
static void codec(const int16_t *in, int16_t *out, int n)
{
    voc_analyzer *an = voc_analyzer_new();
    voc_synth *sy = voc_synth_new(1);
    voc_params p;
    int i;
    for (i = 0; i < n / VOC_FRAME; i++) {
        voc_analyze(an, in + i * VOC_FRAME, &p);
        voc_synthesize(sy, &p, out + i * VOC_FRAME);
    }
    voc_analyzer_free(an);
    voc_synth_free(sy);
}

/* Hann-windowed power spectrum of x[0..len), len <= SFFT; ps has SFFT/2+1. */
static void spectrum(const int16_t *x, int len, double *ps)
{
    static float re[SFFT], im[SFFT];
    double wsum = 0;
    int n;
    memset(re, 0, sizeof(re));
    memset(im, 0, sizeof(im));
    for (n = 0; n < len; n++) {
        double w = 0.5 - 0.5 * cos(2 * M_PI * n / len);
        re[n] = (float)(x[n] * w);
        wsum += w * w;
    }
    voc_fft_run(g_fft, re, im, 0);
    /* Scale so that a sinusoid of amplitude A sums to A^2/2 over its peak. */
    for (n = 0; n <= SFFT / 2; n++)
        ps[n] = 2.0 * ((double)re[n] * re[n] + (double)im[n] * im[n]) /
                (wsum * SFFT);
}

/* Power within +/- bw Hz of f, as dB relative to a full sinusoid of amp. */
static double band_db(const double *ps, double f, double bw, double amp)
{
    double s = 0, bin = (double)FS / SFFT;
    int k;
    for (k = 1; k < SFFT / 2; k++)
        if (fabs(k * bin - f) <= bw)
            s += ps[k];
    return 10 * log10(s / (amp * amp / 2) + 1e-12);
}

static int test_levels(void)
{
    static const double dbfs[] = { -50, -40, -30, -20, -10, -6, -3, -1 };
    int n = FS, i, j, fails = 0;
    int16_t *in = malloc(n * 2), *out = malloc(n * 2);
    double ps[SFFT / 2 + 1];

    for (i = 0; i < (int)(sizeof(dbfs) / sizeof(dbfs[0])); i++) {
        double a = 32767 * pow(10, dbfs[i] / 20), lv;
        for (j = 0; j < n; j++)
            in[j] = (int16_t)lrint(a * sin(2 * M_PI * 1000.0 * j / FS));
        codec(in, out, n);
        spectrum(out + 2400, 4800, ps);
        lv = band_db(ps, 1000, 40, a);
        if (fabs(lv) > 1.0) {
            printf("FAIL level %+5.1f dBFS: output %+5.2f dB\n", dbfs[i], lv);
            fails++;
        }
    }
    printf("levels: %s\n", fails ? "FAIL" : "PASS");
    free(in);
    free(out);
    return fails == 0;
}

static int test_two_tone(void)
{
    static const double pairs[][2] = {
        { 300, 900 }, { 500, 1500 }, { 250, 2000 }, { 400, 2800 }, { 200, 600 },
        { 350, 1050 },
    };
    int n = FS, i, j, fails = 0;
    int16_t *in = malloc(n * 2), *out = malloc(n * 2);
    double ps[SFFT / 2 + 1], a = 6000;

    for (i = 0; i < (int)(sizeof(pairs) / sizeof(pairs[0])); i++) {
        double l1, l2;
        for (j = 0; j < n; j++)
            in[j] = (int16_t)lrint(a * sin(2 * M_PI * pairs[i][0] * j / FS) +
                                   a * sin(2 * M_PI * pairs[i][1] * j / FS));
        codec(in, out, n);
        spectrum(out + 2400, 4800, ps);
        l1 = band_db(ps, pairs[i][0], 40, a);
        l2 = band_db(ps, pairs[i][1], 40, a);
        if (fabs(l1) > 1.5 || fabs(l2) > 1.5) {
            printf("FAIL two-tone %.0f+%.0f Hz: %+5.2f / %+5.2f dB\n",
                   pairs[i][0], pairs[i][1], l1, l2);
            fails++;
        }
    }
    printf("two-tone: %s\n", fails ? "FAIL" : "PASS");
    free(in);
    free(out);
    return fails == 0;
}

static int test_chirp(void)
{
    int n = 3 * FS, j, b, fails = 0, seg, nseg;
    int16_t *in = malloc(n * 2), *out = malloc(n * 2);
    double *pin = calloc(SFFT / 2 + 1, sizeof(double));
    double *pout = calloc(SFFT / 2 + 1, sizeof(double));
    double ps[SFFT / 2 + 1], f0 = 100, f1 = 3000, T = (double)n / FS;
    double worst = 0;

    for (j = 0; j < n; j++) {
        double t = (double)j / FS;
        in[j] = (int16_t)lrint(8000 * sin(2 * M_PI * (f0 * t + 0.5 * (f1 - f0) / T * t * t)));
    }
    codec(in, out, n);
    /* Average spectra over 50%-overlapped 1024-sample segments. */
    nseg = (n - VOC_DELAY - 1024) / 512;
    for (seg = 0; seg < nseg; seg++) {
        int k;
        spectrum(in + seg * 512, 1024, ps);
        for (k = 0; k <= SFFT / 2; k++)
            pin[k] += ps[k];
        spectrum(out + VOC_DELAY + seg * 512, 1024, ps);
        for (k = 0; k <= SFFT / 2; k++)
            pout[k] += ps[k];
    }
    /* Compare in 100 Hz bands from 200 to 2900 Hz (ends are ramp effects). */
    for (b = 200; b < 2900; b += 100) {
        double si = 0, so = 0, bin = (double)FS / SFFT, d;
        int k;
        for (k = 0; k <= SFFT / 2; k++)
            if (k * bin >= b && k * bin < b + 100) {
                si += pin[k];
                so += pout[k];
            }
        d = 10 * log10(so / si);
        if (fabs(d) > fabs(worst))
            worst = d;
        if (fabs(d) > 2.0) {
            printf("FAIL chirp band %d-%d Hz: %+5.2f dB\n", b, b + 100, d);
            fails++;
        }
    }
    printf("chirp: %s (worst band %+.2f dB)\n", fails ? "FAIL" : "PASS", worst);
    free(in);
    free(out);
    free(pin);
    free(pout);
    return fails == 0;
}

static int test_extremes(void)
{
    voc_synth *sy = voc_synth_new(1);
    const float hz[3] = {VOC_F0_MIN, 150.0f, VOC_F0_MAX};
    voc_params p;
    int16_t out[VOC_FRAME];
    int f, l, n, mode, fails = 0;
    for (mode = 0; mode < 3; mode++)
        for (f = 0; f < 30; f++) {
            p.w0 = 2.0f * (float)M_PI * hz[f % 3] / FS;
            p.L = voc_num_harmonics(p.w0);
            for (l = 1; l <= p.L; l++) {
                p.amp[l] = 1e9f;
                p.voiced[l] = mode == 0 ? 1 : mode == 1 ? 0 : (l + f) & 1;
            }
            voc_synthesize(sy, &p, out);
            /* Huge input must give a loud (saturated) frame, not silence
             * or wrapped-around garbage. */
            for (n = 0, l = 0; n < VOC_FRAME; n++)
                l += out[n] == 32767 || out[n] == -32768;
            if (f > 1 && l < VOC_FRAME / 8)
                fails++;
        }
    voc_synth_free(sy);
    printf("extremes: %s\n", fails ? "FAIL" : "PASS");
    return fails == 0;
}

static int test_noise(void)
{
    int fails = 0, db, n, l;
    uint32_t r = 1;
    for (db = -70; db <= -20; db += 10) {
        voc_analyzer *an = voc_analyzer_new();
        double a = 32768.0 * pow(10.0, db / 20.0);
        long nv = 0, nb = 0;
        int16_t in[VOC_FRAME];
        voc_params p;
        int f;
        for (f = 0; f < 150; f++) {
            for (n = 0; n < VOC_FRAME; n++) {
                /* approximately Gaussian: sum of 4 uniforms */
                double g = -2.0;
                int k;
                for (k = 0; k < 4; k++) {
                    r = r * 1664525u + 1013904223u;
                    g += (r >> 8) / 16777216.0;
                }
                in[n] = (int16_t)lrint(a * g * 1.7320508);
            }
            voc_analyze(an, in, &p);
            if (f < 10)
                continue;
            for (l = 1; l <= p.L; l++) {
                nv += p.voiced[l];
                nb++;
            }
        }
        if (nv * 20 > nb)
            fails++;
        voc_analyzer_free(an);
    }
    printf("noise: %s\n", fails ? "FAIL" : "PASS");
    return fails == 0;
}

int main(void)
{
    int ok = 1;
    g_fft = voc_fft_new(SFFT);
    ok &= test_levels();
    ok &= test_two_tone();
    ok &= test_chirp();
    ok &= test_extremes();
    ok &= test_noise();
    voc_fft_free(g_fft);
    printf("test_tones: %s\n", ok ? "PASS" : "FAIL");
    return ok ? 0 : 1;
}
