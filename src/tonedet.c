/*
 * tonedet.c - dual-tone detector (textbook Goertzel filter bank).
 *
 * Over a 40 ms Hann window, the power at each candidate frequency is
 * measured with the Goertzel algorithm. A frame is a dual tone when the two
 * strongest candidates together explain >= TD_PURITY of the window energy
 * and their levels are within TD_TWIST dB. The candidate list is the union
 * of DTMF, Knox and North American call-progress frequencies.
 */
#include "tonedet.h"

#include <math.h>
#include <string.h>

#define TD_N       (2 * VOC_FRAME)
#define TD_PURITY  0.90
#define TD_TWIST   10.0

static const int cand[] = {
    350, 440, 480, 490, 606, 630, 672, 697, 743, 770, 820, 852, 941,
    1052, 1162, 1209, 1297, 1336, 1430, 1477, 1633,
};
#define NCAND ((int)(sizeof(cand) / sizeof(cand[0])))

void voc_tonedet_init(voc_tonedet *t)
{
    memset(t, 0, sizeof(*t));
}

/* Power of x at frequency f (Hz), Hann-windowed, scaled so a sinusoid of
 * amplitude A gives about A^2/2 when f is on the tone. */
static double goertzel(const double *x, double f)
{
    double w = 2.0 * M_PI * f / VOC_FS, c = 2.0 * cos(w), s0, s1 = 0, s2 = 0;
    int n;
    for (n = 0; n < TD_N; n++) {
        s0 = x[n] + c * s1 - s2;
        s2 = s1;
        s1 = s0;
    }
    /* Hann coherent gain is N/2; |X|^2 / (N/2)^2 = A^2/4 -> *2 = A^2/2. */
    return 2.0 * (s1 * s1 + s2 * s2 - c * s1 * s2) / ((TD_N / 2.0) * (TD_N / 2.0));
}

int voc_tonedet_run(voc_tonedet *t, const int16_t in[VOC_FRAME],
                    int *f1, int *f2, float *amp)
{
    double x[TD_N], p[NCAND], etot = 0, wsum = 0;
    int n, i, a = -1, b = -1;

    for (n = 0; n < TD_N; n++) {
        double w = 0.5 - 0.5 * cos(2.0 * M_PI * n / TD_N);
        double v = n < VOC_FRAME ? t->hist[n] : in[n - VOC_FRAME];
        x[n] = v * w;
        etot += v * v * w * w;
        wsum += w * w;
    }
    memcpy(t->hist, in, sizeof(t->hist));
    etot /= wsum;                       /* mean power, window-normalised */
    if (etot < 100.0)                   /* below ~ -50 dBFS: not a tone */
        return 0;
    for (i = 0; i < NCAND; i++) {
        p[i] = goertzel(x, cand[i]);
        if (a < 0 || p[i] > p[a]) {
            b = a;
            a = i;
        } else if (b < 0 || p[i] > p[b]) {
            b = i;
        }
    }
    /* Both etot and p[] are in units of mean power (A^2/2 per sinusoid). */
    if ((p[a] + p[b]) < TD_PURITY * etot)
        return 0;
    if (10.0 * log10(p[a] / (p[b] + 1e-9)) > TD_TWIST)
        return 0;
    *f1 = cand[a] < cand[b] ? cand[a] : cand[b];
    *f2 = cand[a] < cand[b] ? cand[b] : cand[a];
    *amp = (float)(0.5 * (sqrt(2.0 * p[a]) + sqrt(2.0 * p[b])));
    return 1;
}
