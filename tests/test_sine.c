/*
 * test_sine.c - core spectral test: pure tones 100..3000 Hz must survive
 * analysis + synthesis with the same frequency, level and spectral purity.
 *
 * Usage: test_sine [-v] [-m hr|imbe]
 *   -m hr   route parameters through the 49-bit half-rate frame
 *   -m imbe route parameters through the 88-bit IMBE full-rate frame
 *           (needs a build with HR=1)
 */
#include "voc.h"
#include "fft.h"
#include "ambe2hr.h"
#include "imbe.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define DUR_S      1.2
#define AMP        10000.0
#define MEAS_START 2400     /* skip codec start-up */
#define MEAS_LEN   6400
#define SFFT       8192

/* Pass criteria */
#define MAX_FERR_HZ   3.0
#define MAX_FERR_REL  0.003
#define MAX_LEVEL_DB  1.5
#define MIN_PURITY_DB 20.0  /* tone energy vs everything else */

typedef struct {
    double peak_hz, level_db, purity_db;
} tone_result;

static int g_hr, g_imbe;
static voc_imbe_state g_im[2];

/* Optional quantisation stage: params -> bits -> params. */
static void quantise(void *st, voc_params *p)
{
#ifdef VOC_ENABLE_AMBE2_HR
    if (g_hr) {
        voc_hr_state *s = st;
        uint8_t bits[VOC_HR_BITS];
        voc_hr_encode(&s[0], p, bits);
        voc_hr_decode(&s[1], bits, p);
    }
#endif
    if (g_imbe) {
        uint8_t bits[VOC_IMBE_BITS];
        voc_imbe_encode(&g_im[0], p, bits);
        voc_imbe_decode(&g_im[1], bits, p);
    }
    (void)st;
    (void)p;
}

static void measure(const int16_t *x, double f, voc_fft *fft, tone_result *r)
{
    static float re[SFFT], im[SFFT];
    double etone = 0, eall = 0, pmax = -1, ein = 0;
    int k, kpk = 0, n;
    double bin = (double)VOC_FS / SFFT;

    memset(re, 0, sizeof(re));
    memset(im, 0, sizeof(im));
    for (n = 0; n < MEAS_LEN; n++) {
        double w = 0.5 - 0.5 * cos(2 * M_PI * n / MEAS_LEN);
        re[n] = (float)(x[MEAS_START + n] * w);
        ein += (double)x[MEAS_START + n] * x[MEAS_START + n];
    }
    voc_fft_run(fft, re, im, 0);
    for (k = 1; k < SFFT / 2; k++) {
        double p = (double)re[k] * re[k] + (double)im[k] * im[k];
        eall += p;
        if (fabs(k * bin - f) <= 40.0)
            etone += p;
        if (p > pmax) {
            pmax = p;
            kpk = k;
        }
    }
    /* Parabolic interpolation on log magnitude around the peak. */
    {
        double a = log(re[kpk - 1] * re[kpk - 1] + im[kpk - 1] * im[kpk - 1] + 1e-9);
        double b = log(pmax + 1e-9);
        double c = log(re[kpk + 1] * re[kpk + 1] + im[kpk + 1] * im[kpk + 1] + 1e-9);
        double d = 0.5 * (a - c) / (a - 2 * b + c);
        r->peak_hz = (kpk + d) * bin;
    }
    r->level_db = 10 * log10(ein / MEAS_LEN / (AMP * AMP / 2) + 1e-12);
    r->purity_db = 10 * log10(etone / (eall - etone + 1e-9));
}

static int run_tone(double f, voc_fft *fft, int verbose)
{
    int nsamp = (int)(DUR_S * VOC_FS), nfr = nsamp / VOC_FRAME, i, n;
    int16_t *in = malloc(sizeof(int16_t) * nsamp);
    int16_t *out = malloc(sizeof(int16_t) * nsamp);
    voc_analyzer *an = voc_analyzer_new();
    voc_synth *sy = voc_synth_new(1);
    voc_params p;
    tone_result r;
    voc_hr_state hr[2];
    double ferr, flim;
    int ok;

#ifdef VOC_ENABLE_AMBE2_HR
    voc_hr_init(&hr[0]);
    voc_hr_init(&hr[1]);
#endif
    voc_imbe_init(&g_im[0]);
    voc_imbe_init(&g_im[1]);
    for (n = 0; n < nsamp; n++)
        in[n] = (int16_t)lrint(AMP * sin(2 * M_PI * f * n / VOC_FS));
    for (i = 0; i < nfr; i++) {
        voc_analyze(an, in + i * VOC_FRAME, &p);
        quantise(hr, &p);
        voc_synthesize(sy, &p, out + i * VOC_FRAME);
        if (verbose > 1 && i == nfr - 1) {
            int l, nv = 0;
            for (l = 1; l <= p.L; l++)
                nv += p.voiced[l];
            printf("   f0=%.3f Hz L=%d voiced=%d\n",
                   p.w0 * VOC_FS / (2 * M_PI), p.L, nv);
        }
    }
    measure(out, f, fft, &r);
    ferr = fabs(r.peak_hz - f);
    flim = MAX_FERR_HZ > MAX_FERR_REL * f ? MAX_FERR_HZ : MAX_FERR_REL * f;
    /* Half-rate tone frames carry tones on a 31.25 Hz grid. */
    if (g_hr && flim < 15.7)
        flim = 15.7;
    ok = ferr <= flim && fabs(r.level_db) <= MAX_LEVEL_DB &&
         r.purity_db >= MIN_PURITY_DB;
    if (verbose || !ok)
        printf("%s %7.1f Hz: peak %8.2f Hz (err %5.2f)  level %+5.2f dB  "
               "purity %5.1f dB\n", ok ? "PASS" : "FAIL", f, r.peak_hz, ferr,
               r.level_db, r.purity_db);

    voc_analyzer_free(an);
    voc_synth_free(sy);
    free(in);
    free(out);
    return ok;
}

int main(int argc, char **argv)
{
    int verbose = 0, pass = 0, total = 0, i;
    double f;
    static const double odd[] = { 123.4, 333.3, 997.0, 1234.5, 2222.2, 2999.0 };
    voc_fft *fft = voc_fft_new(SFFT);

    for (i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "-v"))
            verbose++;
        if (!strcmp(argv[i], "-m") && i + 1 < argc && !strcmp(argv[i + 1], "hr"))
            g_hr = 1;
        if (!strcmp(argv[i], "-m") && i + 1 < argc && !strcmp(argv[i + 1], "imbe"))
            g_imbe = 1;
    }
#ifndef VOC_ENABLE_AMBE2_HR
    if (g_hr) {
        printf("test_sine: half-rate mode not built (make HR=1)\n");
        return 2;
    }
#endif

    printf("test_sine: pure tones through analysis+%ssynthesis\n",
           g_hr ? "49-bit half-rate frame+" : g_imbe ? "88-bit IMBE frame+" : "");
    for (f = 100; f <= 3000; f += 50) {
        pass += run_tone(f, fft, verbose);
        total++;
    }
    for (i = 0; i < (int)(sizeof(odd) / sizeof(odd[0])); i++) {
        pass += run_tone(odd[i], fft, verbose);
        total++;
    }
    printf("test_sine: %d/%d passed\n", pass, total);
    voc_fft_free(fft);
    return pass == total ? 0 : 1;
}
