/*
 * synthesis.c - MBE speech synthesis from model parameters.
 *
 * Voiced part: one sinusoidal oscillator per voiced harmonic. Between two
 * frames the amplitude is interpolated linearly; when the fundamental is
 * stable the frequency is interpolated linearly as well (phase stays
 * continuous), otherwise the old component fades out while the new one
 * fades in.
 *
 * Unvoiced part: random-phase spectrum shaped per unvoiced harmonic band,
 * inverse FFT, Hann window, 50% overlap-add. Each segment is centred on
 * the frame boundary its parameters belong to, which lines it up in time
 * with the voiced interpolation.
 *
 * Output frame k spans the interval from parameter frame k-1 to frame k.
 */
#include "voc.h"
#include "fft.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#define SY_N     VOC_FRAME
#define SY_NFFT  512
#define SY_TWOPI 6.283185307179586f

struct voc_synth {
    voc_params prev;
    float      phase[VOC_MAX_HARM + 1];
    float      uv_tail[SY_N];
    float      hann[2 * SY_N];
    uint32_t   rng;
    voc_fft   *fft;
    float      re[SY_NFFT], im[SY_NFFT];
};

voc_synth *voc_synth_new(uint32_t seed)
{
    voc_synth *s = calloc(1, sizeof(*s));
    int n;
    if (!s)
        return NULL;
    s->fft = voc_fft_new(SY_NFFT);
    if (!s->fft) {
        free(s);
        return NULL;
    }
    for (n = 0; n < 2 * SY_N; n++)
        s->hann[n] = 0.5f - 0.5f * cosf(SY_TWOPI * n / (2 * SY_N));
    s->rng = seed ? seed : 0x12345678u;
    s->prev.w0 = SY_TWOPI * 100.0f / VOC_FS;
    s->prev.L = voc_num_harmonics(s->prev.w0);
    return s;
}

void voc_synth_free(voc_synth *s)
{
    if (!s)
        return;
    voc_fft_free(s->fft);
    free(s);
}

static float rnd01(voc_synth *s)
{
    /* xorshift32 */
    uint32_t x = s->rng;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    s->rng = x;
    return (x >> 8) * (1.0f / 16777216.0f);
}

static float wrap(float ph)
{
    ph = fmodf(ph, SY_TWOPI);
    return ph < 0 ? ph + SY_TWOPI : ph;
}

/* One sinusoid over the frame: amplitude a0->a1, frequency w0->w1 (linear),
 * starting phase ph. Returns the phase at the end of the frame. */
static float track(float *out, float ph, float a0, float a1, float w0, float w1)
{
    float dw = (w1 - w0) / SY_N;
    int n;
    for (n = 0; n < SY_N; n++) {
        float t = (float)n / SY_N;
        out[n] += (a0 + (a1 - a0) * t) * cosf(ph + w0 * n + 0.5f * dw * n * n);
    }
    return wrap(ph + w0 * SY_N + 0.5f * dw * SY_N * SY_N);
}

/*
 * Harmonics of the previous and current frame are paired by frequency, not
 * by harmonic index, so a pitch change that renumbers the harmonics (e.g. a
 * tone moving from harmonic 8 of 375 Hz to harmonic 9 of 333 Hz) keeps one
 * phase-continuous track instead of two partially cancelling ones.
 * Unpaired previous components fade out, unpaired current ones fade in.
 */
static void synth_voiced(voc_synth *s, const voc_params *cur, float *out)
{
    const voc_params *pv = &s->prev;
    float pw = pv->w0, cw = cur->w0, tol = 0.5f * (pw < cw ? pw : cw);
    float nph[VOC_MAX_HARM + 1];
    uint8_t used[VOC_MAX_HARM + 1];
    int l, j;

    memset(used, 0, sizeof(used));
    for (l = 1; l <= cur->L; l++)
        nph[l] = wrap(s->phase[l] + l * cw * SY_N);

    for (l = 1; l <= cur->L; l++) {
        float fc = l * cw, best = tol;
        int jb = 0, jc = (int)lrintf(fc / pw);
        if (!cur->voiced[l] || fc >= (float)M_PI)
            continue;
        for (j = jc - 1; j <= jc + 1; j++) {
            if (j < 1 || j > pv->L || used[j] || !pv->voiced[j])
                continue;
            if (fabsf(j * pw - fc) < best) {
                best = fabsf(j * pw - fc);
                jb = j;
            }
        }
        if (jb) {
            used[jb] = 1;
            nph[l] = track(out, s->phase[jb], pv->amp[jb], cur->amp[l],
                           jb * pw, fc);
        } else {
            nph[l] = track(out, s->phase[l], 0.0f, cur->amp[l], fc, fc);
        }
    }
    for (j = 1; j <= pv->L; j++)
        if (pv->voiced[j] && !used[j] && j * pw < (float)M_PI)
            track(out, s->phase[j], pv->amp[j], 0.0f, j * pw, j * pw);

    for (l = 1; l <= VOC_MAX_HARM; l++)
        s->phase[l] = l <= cur->L ? nph[l] : wrap(s->phase[l] + l * cw * SY_N);
}

static void synth_unvoiced(voc_synth *s, const voc_params *cur, float *out)
{
    /* Hann OLA of independent segments loses 3/4 of the power on average. */
    const float comp = 1.1547005f; /* sqrt(4/3) */
    float k0 = cur->w0 * SY_NFFT / SY_TWOPI;
    int any = 0, l, k, n;

    memset(s->re, 0, sizeof(s->re));
    memset(s->im, 0, sizeof(s->im));
    for (l = 1; l <= cur->L; l++) {
        int klo, khi, nb;
        float g;
        if (cur->voiced[l] || cur->amp[l] <= 0.0f)
            continue;
        klo = (int)ceilf((l - 0.5f) * k0);
        khi = (int)ceilf((l + 0.5f) * k0) - 1;
        if (klo < 1)
            klo = 1;
        if (khi > SY_NFFT / 2 - 1)
            khi = SY_NFFT / 2 - 1;
        nb = khi - klo + 1;
        if (nb <= 0)
            continue;
        /* Band power M^2/2 spread over nb bins (both spectrum halves). */
        g = comp * cur->amp[l] * SY_NFFT / (2.0f * sqrtf((float)nb));
        for (k = klo; k <= khi; k++) {
            float ph = SY_TWOPI * rnd01(s);
            s->re[k] = g * cosf(ph);
            s->im[k] = g * sinf(ph);
            s->re[SY_NFFT - k] = s->re[k];
            s->im[SY_NFFT - k] = -s->im[k];
        }
        any = 1;
    }
    if (any)
        voc_fft_run(s->fft, s->re, s->im, 1);
    for (n = 0; n < SY_N; n++) {
        out[n] += s->uv_tail[n] + s->re[n] * s->hann[n];
        s->uv_tail[n] = s->re[SY_N + n] * s->hann[SY_N + n];
    }
}

void voc_synthesize(voc_synth *s, const voc_params *p, int16_t out[VOC_FRAME])
{
    float buf[SY_N];
    int n;

    memset(buf, 0, sizeof(buf));
    synth_voiced(s, p, buf);
    synth_unvoiced(s, p, buf);
    for (n = 0; n < SY_N; n++) {
        float v = buf[n];
        if (v > 32767.0f)
            v = 32767.0f;
        if (v < -32768.0f)
            v = -32768.0f;
        out[n] = (int16_t)lrintf(v);
    }
    s->prev = *p;
}
