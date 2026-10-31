/*
 * vocompare - spectral comparison of a reference and a decoded signal.
 *
 *   vocompare ref.wav dec.wav [delay]
 *
 * If delay (samples) is not given it is estimated by cross-correlation,
 * which is unreliable for phase-free codecs; pass the known codec delay.
 *
 * Prints one line:
 *   delay=<samples> level=<dB> lsd=<dB> ltas=<dB> per=<diff>
 *
 *   delay  codec delay found by cross-correlation (dec lags ref)
 *   level  active-speech level of dec relative to ref
 *   lsd    mean log-spectral distance of the smoothed spectral envelopes,
 *          100-3800 Hz, over active frames (the MBE model does not keep
 *          waveform phase, so envelopes rather than waveforms are compared)
 *   ltas   worst 1/3-octave band deviation of the long-term average
 *          spectrum, 200-3150 Hz
 */
#include "voc.h"
#include "fft.h"
#include "wav.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CF_N     256
#define CF_HOP   80
#define CF_SMOOTH 6     /* +/- bins (~94 Hz) envelope smoothing */
#define MAX_LAG  1200

static int find_delay(const int16_t *a, int na, const int16_t *b, int nb)
{
    int lag, best = 0, n, len = (na < nb ? na : nb) - MAX_LAG;
    double bestc = -1e300;
    for (lag = 0; lag <= MAX_LAG; lag++) {
        double c = 0, e = 0;
        for (n = 0; n < len; n++) {
            c += (double)a[n] * b[n + lag];
            e += (double)b[n + lag] * b[n + lag];
        }
        c = c / sqrt(e + 1.0);
        if (c > bestc) {
            bestc = c;
            best = lag;
        }
    }
    return best;
}

/* Power spectrum of frame starting at x, Hann windowed. */
static void frame_ps(voc_fft *f, const int16_t *x, double *ps)
{
    float re[CF_N], im[CF_N];
    int n;
    for (n = 0; n < CF_N; n++) {
        re[n] = (float)(x[n] * (0.5 - 0.5 * cos(2 * M_PI * n / CF_N)));
        im[n] = 0;
    }
    voc_fft_run(f, re, im, 0);
    for (n = 0; n <= CF_N / 2; n++)
        ps[n] = (double)re[n] * re[n] + (double)im[n] * im[n];
}

static double periodicity(const int16_t *x)
{
    double best = 0, e0 = 0;
    int lag, n;
    for (n = 0; n < 320; n++)
        e0 += (double)x[n] * x[n];
    for (lag = 20; lag <= 160; lag++) {
        double c = 0, e1 = 0, r;
        for (n = 0; n + lag < 320; n++) {
            c += (double)x[n] * x[n + lag];
            e1 += (double)x[n + lag] * x[n + lag];
        }
        r = c / sqrt(e0 * e1 + 1.0);
        if (r > best)
            best = r;
    }
    (void)e0;
    return best;
}

static void smooth(const double *in, double *out, int lo, int hi)
{
    int k, j;
    for (k = lo; k <= hi; k++) {
        double s = 0;
        int c = 0;
        for (j = k - CF_SMOOTH; j <= k + CF_SMOOTH; j++)
            if (j >= 0 && j <= CF_N / 2) {
                s += in[j];
                c++;
            }
        out[k] = s / c + 1e-3;
    }
}

int main(int argc, char **argv)
{
    int na, nb, ra, rb, delay, nfr, i, k, act = 0;
    int16_t *a, *b;
    voc_fft *f;
    double pa[CF_N / 2 + 1], pb[CF_N / 2 + 1], sa[CF_N / 2 + 1], sb[CF_N / 2 + 1];
    double ltas_a[CF_N / 2 + 1] = { 0 }, ltas_b[CF_N / 2 + 1] = { 0 };
    double *fe, emax = 0, lsd = 0, per = 0, pera = 0, ea = 0, eb = 0, worst = 0;
    double bin = (double)VOC_FS / CF_N;
    int klo = (int)ceil(100 / bin), khi = (int)(3800 / bin);
    static const double third[] = { 200, 250, 315, 400, 500, 630, 800, 1000,
        1250, 1600, 2000, 2500, 3150 };

    if (argc != 3 && argc != 4) {
        fprintf(stderr, "usage: %s ref.wav dec.wav [delay]\n", argv[0]);
        return 2;
    }
    a = voc_wav_read(argv[1], &na, &ra);
    b = voc_wav_read(argv[2], &nb, &rb);
    if (!a || !b || ra != VOC_FS || rb != VOC_FS) {
        fprintf(stderr, "need two 8 kHz PCM16 WAV files\n");
        return 1;
    }
    delay = argc == 4 ? atoi(argv[3]) : find_delay(a, na, b, nb);
    nfr = ((na < nb - delay ? na : nb - delay) - 320) / CF_HOP;
    if (nfr < 1) {
        fprintf(stderr, "signals too short\n");
        return 1;
    }
    f = voc_fft_new(CF_N);
    fe = malloc(sizeof(double) * nfr);
    for (i = 0; i < nfr; i++) {
        double e = 0;
        int n;
        for (n = 0; n < CF_N; n++)
            e += (double)a[i * CF_HOP + n] * a[i * CF_HOP + n];
        fe[i] = e;
        if (e > emax)
            emax = e;
    }
    for (i = 0; i < nfr; i++) {
        double d = 0;
        if (fe[i] < emax * 1e-4)        /* active: within 40 dB of peak */
            continue;
        frame_ps(f, a + i * CF_HOP, pa);
        frame_ps(f, b + delay + i * CF_HOP, pb);
        smooth(pa, sa, klo, khi);
        smooth(pb, sb, klo, khi);
        for (k = klo; k <= khi; k++) {
            double x = 10 * log10(sa[k] / sb[k]);
            d += x * x;
            ltas_a[k] += pa[k];
            ltas_b[k] += pb[k];
            ea += pa[k];
            eb += pb[k];
        }
        lsd += sqrt(d / (khi - klo + 1));
        {
            double dp = periodicity(b + delay + i * CF_HOP) -
                        periodicity(a + i * CF_HOP);
            per += dp;
            pera += fabs(dp);
        }
        act++;
    }
    for (i = 0; i < (int)(sizeof(third) / sizeof(third[0])); i++) {
        double lo = third[i] / pow(2, 1.0 / 6), hi = third[i] * pow(2, 1.0 / 6);
        double sa_ = 0, sb_ = 0, dev;
        for (k = klo; k <= khi; k++)
            if (k * bin >= lo && k * bin < hi) {
                sa_ += ltas_a[k];
                sb_ += ltas_b[k];
            }
        dev = fabs(10 * log10((sb_ + 1e-9) / (sa_ + 1e-9)) - 10 * log10(eb / ea));
        if (dev > worst)
            worst = dev;
    }
    printf("delay=%d level=%+.2f lsd=%.2f ltas=%.2f per=%+.3f pera=%.3f\n", delay,
           10 * log10(eb / ea), act ? lsd / act : 0.0, worst,
           act ? per / act : 0.0, act ? pera / act : 0.0);
    voc_fft_free(f);
    free(fe);
    free(a);
    free(b);
    return 0;
}
