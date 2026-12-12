/*
 * analysis.c - MBE parameter estimation (pitch, V/UV, spectral magnitudes).
 *
 * Method (all standard textbook/academic techniques):
 *  1. A Hamming window of 321 samples centred on the analysis point is
 *     transformed with a 1024-point FFT.
 *  2. For each candidate fundamental the spectrum is partitioned into
 *     harmonic bands and each band is least-squares fitted with the window
 *     transform centred on the harmonic. The normalised residual over the
 *     whole 0..3.8 kHz range is the pitch error E(f0).
 *  3. Coarse log-spaced grid search, golden-section refinement of local
 *     minima, then the highest f0 whose error is within a tolerance of the
 *     global minimum is chosen (sub-multiples of the true pitch fit equally
 *     well, so preferring the highest avoids octave-down errors).
 *  4. Per band: voiced if the harmonic fit explains most of the band energy.
 *     Magnitude = equivalent sinusoid amplitude derived from band energy.
 */
#include "voc.h"
#include "fft.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#define AN_M        160
#define AN_N        (2 * AN_M + 1)
#define AN_NFFT     1024
#define AN_OS       16          /* oversampling of the window transform table */
#define AN_KSPAN    8           /* kernel half-width, FFT bins */
#ifndef AN_GRID
#define AN_GRID     1.004f      /* coarse pitch grid ratio */
#endif
#ifndef AN_MAXCAND
#define AN_MAXCAND  12
#endif
#ifndef AN_REFINE_IT
#define AN_REFINE_IT 20
#endif
#define AN_TRACK_ERR   0.35f   /* previous frame counts as voiced below this */
#define AN_TRACK_RANGE 1.2f    /* +/-20% continuation window */
#define AN_OCT_SLACK   0.5f    /* octave-up check, fraction of tol */
#define AN_VUV_TH   0.4f        /* band residual below this => voiced */
/* Noise gate: a sinusoid fitted to a band of white noise B FFT bins wide
 * explains about AN_NOISE_FIT / B of its energy (simulated for this window
 * and FFT size), so at low pitch, where bands are narrow, noise fits the
 * harmonic model surprisingly well and was being called voiced at the pitch
 * floor (~55% of noise bands). The frame's harmonic fit error divided by
 * what white noise would leave at that pitch separates the two: white noise
 * 0.67 - 0.86, voiced speech < 0.3. Frames above AN_NOISE_UV are wholly
 * unvoiced (noise, fricatives, pauses). */
#define AN_NOISE_FIT 5.3f
#define AN_NOISE_UV  0.6f
/* Level gate: tonal room noise (fans, motors) fits the harmonic model
 * like a voice and passes the noise gate above. A laptop microphone in a
 * room with fans (W5GGW 2026-11-13: tones at 340, 678, 848 Hz, floor
 * -57 dBFS) had 29% of pause frames partly voiced at a 69-85 Hz pitch,
 * switching with unvoiced frames 21 times a second: decoded, pulses
 * every 12-14 ms that came and went, heard as crackle. Frames within
 * AN_FLOOR_DB of the quietest frame of the last AN_FLOOR_N (2 s) are
 * wholly unvoiced: that close to the floor they are the room. Only when
 * the floor is room-quiet (under AN_FLOOR_MAX dBFS rms): a steady tone or
 * sustained vowel is its own floor; and only for frames the harmonic
 * model does not fit cleanly (error over AN_FLOOR_ERR: room tones ride
 * on broadband noise, a clean tone or held vowel does not). etot / wnorm is half the mean square
 * in LSB^2 (a 0 dBFS sine gives 2.7e8). */
#define AN_FLOOR_N   100
#define AN_FLOOR_DB  6.0f
#define AN_FLOOR_MAX (-45.0f)
#define AN_FLOOR_ERR 0.1f

struct voc_analyzer {
    float    hist[AN_N];
    float    win[AN_N];
    float    wtab[AN_KSPAN * AN_OS + 2];
    float    wnorm;             /* sum over all bins of |W(k)|^2 */
    float    hp_x1, hp_y1;      /* DC blocker state */
    float    prev_f0;
    int      oct_check;         /* octave-up check in tracking (D-STAR) */
    float    prev_err;          /* pitch fit error of the previous frame */
    float    ehist[AN_FLOOR_N]; /* recent frame energies, for the floor */
    int      eh_n, eh_i;
    voc_fft *fft;
    float    re[AN_NFFT], im[AN_NFFT], pw[AN_NFFT / 2 + 1];
    double   cpw[AN_NFFT / 2 + 2];  /* cpw[k] = sum of pw[0..k-1] */
};

int voc_num_harmonics(float w0)
{
    float f0 = w0 * VOC_FS / (2.0f * (float)M_PI);
    int L = (int)(VOC_BW_MAX / f0);
    if (L < 1)
        L = 1;
    if (L > VOC_MAX_HARM)
        L = VOC_MAX_HARM;
    return L;
}

void voc_analyzer_set_octave_check(voc_analyzer *a, int on)
{
    a->oct_check = on;
}

voc_analyzer *voc_analyzer_new(void)
{
    voc_analyzer *a = calloc(1, sizeof(*a));
    voc_fft *big;
    float *br, *bi;
    int n, nbig = AN_NFFT * AN_OS;
    double e = 0;

    if (!a)
        return NULL;
    a->fft = voc_fft_new(AN_NFFT);
    big = voc_fft_new(nbig);
    br = calloc(nbig, sizeof(float));
    bi = calloc(nbig, sizeof(float));
    if (!a->fft || !big || !br || !bi) {
        voc_fft_free(big);
        free(br);
        free(bi);
        voc_analyzer_free(a);
        return NULL;
    }
    for (n = 0; n < AN_N; n++) {
        a->win[n] = (float)(0.54 - 0.46 * cos(2.0 * M_PI * n / (AN_N - 1)));
        e += a->win[n] * a->win[n];
    }
    a->wnorm = (float)(e * AN_NFFT);

    /* Window transform, window centred on time 0 so the transform is real. */
    for (n = -AN_M; n <= AN_M; n++)
        br[(n + nbig) % nbig] = a->win[n + AN_M];
    voc_fft_run(big, br, bi, 0);
    for (n = 0; n < AN_KSPAN * AN_OS + 2; n++)
        a->wtab[n] = br[n];

    voc_fft_free(big);
    free(br);
    free(bi);
    a->prev_f0 = 100.0f;
    a->prev_err = 1.0f;
    return a;
}

void voc_analyzer_free(voc_analyzer *a)
{
    if (!a)
        return;
    voc_fft_free(a->fft);
    free(a);
}

/* Window transform at an offset of d FFT bins (linear interpolation). */
static float wt(const voc_analyzer *a, float d)
{
    float x = fabsf(d) * AN_OS;
    int i = (int)x;
    float fr;
    if (i >= AN_KSPAN * AN_OS)
        return 0.0f;
    fr = x - i;
    return a->wtab[i] + fr * (a->wtab[i + 1] - a->wtab[i]);
}

/* Least-squares fit of one harmonic at bin position kc over bins
 * [klo, khi]. Returns explained energy; band energy via *eband. */
static float band_fit(const voc_analyzer *a, float kc, int klo, int khi,
                      float *eband)
{
    float sr = 0, si = 0, sw = 0;
    int k, k0, k1;
    /* Band energy from prefix sums; the kernel is zero beyond +/-KSPAN, so
     * the projection only visits bins near the harmonic. */
    *eband = (float)(a->cpw[khi + 1] - a->cpw[klo]);
    k0 = (int)ceilf(kc - AN_KSPAN);
    k1 = (int)floorf(kc + AN_KSPAN);
    if (k0 < klo)
        k0 = klo;
    if (k1 > khi)
        k1 = khi;
    for (k = k0; k <= k1; k++) {
        float w = wt(a, k - kc);
        sr += a->re[k] * w;
        si += a->im[k] * w;
        sw += w * w;
    }
    return sw > 0 ? (sr * sr + si * si) / sw : 0.0f;
}

static void band_edges(float k0, int l, int kmax, int *klo, int *khi)
{
    *klo = (int)ceilf((l - 0.5f) * k0);
    *khi = (int)ceilf((l + 0.5f) * k0) - 1;
    if (*klo < 1)
        *klo = 1;
    if (*khi > kmax)
        *khi = kmax;
}

static float fit_error(const voc_analyzer *a, float f0, float etot, int kmax)
{
    float k0 = f0 * AN_NFFT / VOC_FS, sum = 0, eb;
    int L = voc_num_harmonics(2.0f * (float)M_PI * f0 / VOC_FS), l;
    for (l = 1; l <= L; l++) {
        int klo, khi;
        band_edges(k0, l, kmax, &klo, &khi);
        if (klo > khi)
            break;
        sum += band_fit(a, l * k0, klo, khi, &eb);
    }
    return 1.0f - sum / etot;
}

/* Golden-section minimisation of fit_error on [lo, hi]. */
static float refine(const voc_analyzer *a, float lo, float hi, float etot,
                    int kmax, float *err)
{
    const float g = 0.618034f;
    float x1 = hi - g * (hi - lo), x2 = lo + g * (hi - lo);
    float e1 = fit_error(a, x1, etot, kmax), e2 = fit_error(a, x2, etot, kmax);
    int it;
    for (it = 0; it < AN_REFINE_IT; it++) {
        if (e1 < e2) {
            hi = x2; x2 = x1; e2 = e1;
            x1 = hi - g * (hi - lo);
            e1 = fit_error(a, x1, etot, kmax);
        } else {
            lo = x1; x1 = x2; e1 = e2;
            x2 = lo + g * (hi - lo);
            e2 = fit_error(a, x2, etot, kmax);
        }
    }
    if (e1 < e2) {
        *err = e1;
        return x1;
    }
    *err = e2;
    return x2;
}

static float estimate_pitch(voc_analyzer *a, float etot, int kmax,
                            float *best_err)
{
    float cf[600], ce[600];
    float rf[AN_MAXCAND], re_[AN_MAXCAND];
    int idx[AN_MAXCAND];
    int nc = 0, nm = 0, i, j;
    float f, emin, tol, best;

    for (f = VOC_F0_MIN; f <= VOC_F0_MAX && nc < 600; f *= AN_GRID) {
        cf[nc] = f;
        ce[nc] = fit_error(a, f, etot, kmax);
        nc++;
    }
    /* Collect the AN_MAXCAND deepest local minima. */
    for (i = 0; i < nc; i++) {
        int lm = (i == 0 || ce[i] <= ce[i - 1]) &&
                 (i == nc - 1 || ce[i] <= ce[i + 1]);
        if (!lm)
            continue;
        if (nm < AN_MAXCAND) {
            idx[nm++] = i;
        } else {
            int w = 0;
            for (j = 1; j < nm; j++)
                if (ce[idx[j]] > ce[idx[w]])
                    w = j;
            if (ce[i] < ce[idx[w]])
                idx[w] = i;
        }
    }
    emin = 2.0f;
    for (j = 0; j < nm; j++) {
        int i0 = idx[j];
        float lo = i0 > 0 ? cf[i0 - 1] : cf[i0];
        float hi = i0 < nc - 1 ? cf[i0 + 1] : cf[i0];
        rf[j] = refine(a, lo, hi, etot, kmax, &re_[j]);
        if (re_[j] < emin)
            emin = re_[j];
    }
    tol = 0.05f + 0.3f * emin;
    best = 0;
    *best_err = emin;
    /* Pitch tracking: after a well-voiced frame, keep the candidate that
     * continues the previous pitch if it fits nearly as well as the best. */
    if (a->prev_err < AN_TRACK_ERR) {
        float te = 2.0f;
        for (j = 0; j < nm; j++) {
            float r = rf[j] / a->prev_f0;
            if (r > 1.0f / AN_TRACK_RANGE && r < AN_TRACK_RANGE && re_[j] < te) {
                te = re_[j];
                best = rf[j];
            }
        }
        if (best > 0 && te <= emin + tol) {
            /* Tracking must not hold a sub-multiple: if about double the
             * tracked pitch fits nearly as well, take it (the highest-f0
             * rule below). Without this a breathy onset could lock a
             * voice an octave low for a whole word (8-12% of periodic
             * frames on some ARCTIC speakers; heard as buzz). Only the
             * D-STAR encoder turns this on; other modes are unchanged. */
            for (j = 0; a->oct_check && j < nm; j++) {
                float r2 = rf[j] / best;
                if (r2 > 1.85f && r2 < 2.15f && re_[j] <= te + AN_OCT_SLACK * tol) {
                    te = re_[j];
                    best = rf[j];
                }
            }
            *best_err = te;
            return best;
        }
        best = 0;
    }
    for (j = 0; j < nm; j++) {
        if (re_[j] <= emin + tol && rf[j] > best) {
            best = rf[j];
            *best_err = re_[j];
        }
    }
    return best > 0 ? best : a->prev_f0;
}

void voc_analyze(voc_analyzer *a, const int16_t in[VOC_FRAME], voc_params *p)
{
    int n, k, l, kmax = (int)(VOC_BW_MAX * AN_NFFT / VOC_FS);
    float etot = 0, f0, err, k0, mu, efloor;
    int noise;

    /* Shift history and append DC-blocked input. */
    memmove(a->hist, a->hist + VOC_FRAME, sizeof(float) * (AN_N - VOC_FRAME));
    for (n = 0; n < VOC_FRAME; n++) {
        float x = in[n];
        float y = x - a->hp_x1 + 0.995f * a->hp_y1;
        a->hp_x1 = x;
        a->hp_y1 = y;
        a->hist[AN_N - VOC_FRAME + n] = y;
    }

    memset(a->re, 0, sizeof(a->re));
    memset(a->im, 0, sizeof(a->im));
    for (n = -AN_M; n <= AN_M; n++)
        a->re[(n + AN_NFFT) % AN_NFFT] = a->hist[n + AN_M] * a->win[n + AN_M];
    voc_fft_run(a->fft, a->re, a->im, 0);
    a->cpw[0] = 0.0;
    for (k = 0; k <= AN_NFFT / 2; k++) {
        a->pw[k] = a->re[k] * a->re[k] + a->im[k] * a->im[k];
        a->cpw[k + 1] = a->cpw[k] + a->pw[k];
    }
    for (k = 1; k <= kmax; k++)
        etot += a->pw[k];

    memset(p, 0, sizeof(*p));
    if (etot < a->wnorm * 1e-2f) {
        /* Digital silence (rms well under 1 LSB): keep pitch, no energy. */
        p->w0 = 2.0f * (float)M_PI * a->prev_f0 / VOC_FS;
        p->L = voc_num_harmonics(p->w0);
        a->prev_err = 1.0f;
        return;
    }

    a->ehist[a->eh_i] = etot;
    a->eh_i = (a->eh_i + 1) % AN_FLOOR_N;
    if (a->eh_n < AN_FLOOR_N)
        a->eh_n++;
    efloor = etot;
    for (n = 0; n < a->eh_n; n++)
        if (a->ehist[n] < efloor)
            efloor = a->ehist[n];

    f0 = estimate_pitch(a, etot, kmax, &err);
    a->prev_f0 = f0;
    a->prev_err = err;
    p->w0 = 2.0f * (float)M_PI * f0 / VOC_FS;
    p->L = voc_num_harmonics(p->w0);
    k0 = f0 * AN_NFFT / VOC_FS;
    mu = AN_NOISE_FIT / k0;
    noise = err / (1.0f - (mu > 0.85f ? 0.85f : mu)) > AN_NOISE_UV
        || (a->eh_n >= AN_FLOOR_N / 4 && err > AN_FLOOR_ERR && etot < efloor * powf(10.0f, AN_FLOOR_DB / 10.0f)
            && efloor < a->wnorm * 0.5f * 32768.0f * 32768.0f * powf(10.0f, AN_FLOOR_MAX / 10.0f));

    for (l = 1; l <= p->L; l++) {
        int klo, khi;
        float eb, fit;
        band_edges(k0, l, kmax, &klo, &khi);
        if (klo > khi)
            break;
        fit = band_fit(a, l * k0, klo, khi, &eb);
        p->amp[l] = 2.0f * sqrtf(eb / a->wnorm);
        if (eb < etot * 1e-5f)
            p->voiced[l] = err < 0.3f;   /* negligible band: follow frame */
        else
            p->voiced[l] = (1.0f - fit / eb) < AN_VUV_TH;
        if (noise)
            p->voiced[l] = 0;
    }
}
