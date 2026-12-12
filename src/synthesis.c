/*
 * synthesis.c - MBE speech synthesis from model parameters.
 *
 * Voiced part (US 5,701,390, expired): one sinusoid per voiced harmonic,
 * harmonic l of the previous frame paired with harmonic l of the current
 * one. Each harmonic's phase at a frame boundary is l times the running
 * phase of the fundamental plus a phase regenerated from the shape of the
 * spectral envelope around it (an edge-detection kernel over the log2
 * magnitudes). Without it all harmonics peak together once per pitch
 * period, which sounds buzzy. A harmonic voiced in both frames is one
 * continuous sinusoid when l < 8 and the fundamental changes by less than
 * 10%; otherwise the previous and current components are cross-faded.
 *
 * Before synthesis the spectral amplitudes are sharpened (US 5,247,579,
 * expired): a first-order all-pole fit gives a smoothed envelope, and
 * amplitudes above it (formants) are raised, those below it lowered. The
 * frame's energy is then restored, so the level does not change.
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
#define SY_BETA  50      /* cross-fade length, samples */
#define SY_D     19      /* phase regeneration kernel half-length */
#define SY_LAMBDA 0.44f  /* kernel scale */
#define SY_GAMMA 0.72f   /* log2 roll-off per harmonic beyond L */

struct voc_synth {
    voc_params prev;
    float      psi;                     /* phase of the fundamental */
    float      phi[VOC_MAX_HARM + 1];   /* regenerated phases of prev */
    float      ws[SY_N + 1];            /* cross-fade window, ws[i] = w(i) */
    float      uv_tail[SY_N];
    float      hann[2 * SY_N];
    uint32_t   rng;
    float      jit_hz;                  /* phase jitter above this, 0 = off */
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
    /* Trapezoid: 1 for |n| <= (N-B)/2, linear to 0 at (N+B)/2; w(n) +
     * w(n-N) = 1 over the frame. */
    for (n = 0; n <= SY_N; n++) {
        float w = (SY_N + SY_BETA - 2.0f * n) / (2.0f * SY_BETA);
        s->ws[n] = w > 1.0f ? 1.0f : w < 0.0f ? 0.0f : w;
    }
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

void voc_synth_set_jitter(voc_synth *s, float hz)
{
    s->jit_hz = hz;
}

static float wrap(float ph)
{
    ph = fmodf(ph, SY_TWOPI);
    return ph < 0 ? ph + SY_TWOPI : ph;
}

/*
 * Regenerated phase: phi[l] = sum over odd m, |m| <= D, of (lambda/m) *
 * B[l+m], where B is the log2 magnitude, 0 at l = 0, mirrored for l < 0
 * and extrapolated with a falling slope above L. The kernel sums to zero,
 * so the overall level does not matter.
 */
static void regen_phase(const voc_params *p, float *phi)
{
    float B[VOC_MAX_HARM + SY_D + 1];
    int L = p->L, l, m;

    B[0] = 0.0f;
    for (l = 1; l <= L; l++)
        B[l] = log2f(p->amp[l] > 1.0f ? p->amp[l] : 1.0f);
    for (l = L + 1; l <= L + SY_D; l++)
        B[l] = B[L] - SY_GAMMA * (l - L);
    for (l = 1; l <= L; l++) {
        float sum = 0.0f;
        for (m = 1; m <= SY_D; m += 2)
            sum += (B[l + m] - B[abs(l - m)]) / m;
        phi[l] = SY_LAMBDA * sum;
    }
}

static void synth_voiced(voc_synth *s, const voc_params *cur, float *out)
{
    const voc_params *pv = &s->prev;
    float pw = pv->w0, cw = cur->w0;
    float psi1 = wrap(s->psi + 0.5f * SY_N * (pw + cw));
    float phi[VOC_MAX_HARM + 1];
    int smooth = fabsf(cw - pw) < 0.1f * cw;
    int L = pv->L > cur->L ? pv->L : cur->L, l, i;

    regen_phase(cur, phi);
    for (l = 1; l <= L; l++) {
        int vp = l <= pv->L && pv->voiced[l] && l * pw < (float)M_PI;
        int vc = l <= cur->L && cur->voiced[l] && l * cw < (float)M_PI;
        float th0 = vp ? wrap(l * s->psi + s->phi[l]) : 0.0f;
        float th1 = vc ? wrap(l * psi1 + phi[l]) : 0.0f;
        if (vc && s->jit_hz > 0.0f && l * cw * VOC_FS / SY_TWOPI > s->jit_hz)
            th1 = wrap(th1 + (float)M_PI * (2.0f * rnd01(s) - 1.0f));
        if (vp && vc && smooth && l < 8) {
            /* Phase polynomial from th0 at the start to th1 at the end,
             * with frequency l*pw at the start, about l*cw at the end. */
            float d = th1 - th0 - l * 0.5f * SY_N * (pw + cw);
            float dw = (d - SY_TWOPI * floorf((d + (float)M_PI) / SY_TWOPI)) / SY_N;
            float a = l * (cw - pw) / (2.0f * SY_N);
            for (i = 0; i < SY_N; i++) {
                float amp = s->ws[i] * pv->amp[l] + s->ws[SY_N - i] * cur->amp[l];
                out[i] += amp * cosf(th0 + (l * pw + dw) * i + a * i * i);
            }
            continue;
        }
        if (vp)
            for (i = 0; i < SY_N; i++)
                if (s->ws[i] > 0.0f)
                    out[i] += s->ws[i] * pv->amp[l] * cosf(th0 + l * pw * i);
        if (vc)
            for (i = 0; i < SY_N; i++)
                if (s->ws[SY_N - i] > 0.0f)
                    out[i] += s->ws[SY_N - i] * cur->amp[l] *
                              cosf(th1 - l * cw * (SY_N - i));
    }
    s->psi = psi1;
    memcpy(s->phi, phi, sizeof(phi));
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

/* Formant enhancement, US 5,247,579 Eq. (3)-(6). */
static void enhance(const voc_params *in, voc_params *p)
{
    float R0 = 0.0f, R1 = 0.0f, e = 0.0f, mx = 0.0f, k, g;
    int l;

    *p = *in;
    /* The weights do not depend on the level: work on amplitudes scaled
     * to a peak of 1 so R0^3 cannot overflow. */
    for (l = 1; l <= p->L; l++)
        if (in->amp[l] > mx)
            mx = in->amp[l];
    if (mx <= 0.0f)
        return;
    for (l = 1; l <= p->L; l++) {
        float m = in->amp[l] / mx;
        R0 += m * m;
        R1 += m * m * cosf(in->w0 * l);
    }
    if (R0 * R0 - R1 * R1 <= 0.0f)
        return;
    k = 0.96f * (float)M_PI / (in->w0 * R0 * (R0 * R0 - R1 * R1));
    for (l = 1; l <= p->L; l++) {
        float m = in->amp[l] / mx;
        float w = sqrtf(m) *
                  powf(k * (R0 * R0 + R1 * R1 - 2.0f * R0 * R1 * cosf(in->w0 * l)), 0.25f);
        p->amp[l] = (w > 1.2f ? 1.2f : w) * m;
        e += p->amp[l] * p->amp[l];
    }
    g = mx * sqrtf(R0 / e);
    for (l = 1; l <= p->L; l++)
        p->amp[l] *= g;
}

void voc_synthesize(voc_synth *s, const voc_params *in, int16_t out[VOC_FRAME])
{
    voc_params ep, *p = &ep;
    float buf[SY_N];
    int n;

    enhance(in, &ep);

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
