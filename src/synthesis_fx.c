/*
 * synthesis_fx.c - fixed-point build of the MBE synthesiser (make FIXED=1),
 * for CPUs without an FPU. Same algorithm and API as synthesis.c; see the
 * comments there for the signal model.
 *
 * Everything that runs per sample or per FFT bin is integer:
 *   phase      uint32, 2^32 = one cycle; frequency is a per-sample
 *              increment, a frequency sweep a second-order increment
 *   cosine     voc_cos_q15[] (1024 points per cycle), linear interpolation
 *   amplitude  Q12, linear ramp per sample
 *   voiced sum Q8 in int32
 *   unvoiced   512-point int32 FFT with Q15 twiddles, bins in Q4
 * Float is used only to convert the frame's parameters (a few operations
 * per harmonic per frame), which software floating point handles cheaply.
 */
#include "voc.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#define SY_N     VOC_FRAME
#define SY_NFFT  512
#define SY_LOG2  9
#define SY_TWOPI 6.283185307179586f
/* Amplitude clamp (2x full scale): keeps the Q8 voiced sum of all 64
 * harmonics at or below 2^30, so int32 accumulation cannot overflow. */
#define AMP_MAX  65536.0f

extern const int16_t voc_cos_q15[1025];

struct voc_synth {
    voc_params prev;
    uint32_t   phase[VOC_MAX_HARM + 1];
    int32_t    uv_tail[SY_N];   /* Q8 */
    int16_t    hann[2 * SY_N];  /* Q15 */
    uint32_t   rng;
    int32_t    re[SY_NFFT], im[SY_NFFT];
};

/* cos(2 pi ph / 2^32) in Q15. */
static int32_t cos_q15(uint32_t ph)
{
    uint32_t i = ph >> 22, fr = (ph >> 6) & 0xFFFF;
    int32_t a = voc_cos_q15[i], b = voc_cos_q15[i + 1];
    return a + (int32_t)(((int64_t)(b - a) * fr) >> 16);
}

static int32_t sin_q15(uint32_t ph)
{
    return cos_q15(ph - 0x40000000u);
}

static uint32_t w_to_inc(float w)
{
    return (uint32_t)lrintf(w * (4294967296.0f / SY_TWOPI) * 0.5f) * 2u;
}

static int32_t amp_q12(float a)
{
    if (a > AMP_MAX)
        a = AMP_MAX;
    return a > 0.0f ? (int32_t)lrintf(a * 4096.0f) : 0;
}

voc_synth *voc_synth_new(uint32_t seed)
{
    voc_synth *s = calloc(1, sizeof(*s));
    int n;
    if (!s)
        return NULL;
    for (n = 0; n < 2 * SY_N; n++) {
        uint32_t ph = (uint32_t)(((uint64_t)n << 32) / (2 * SY_N));
        s->hann[n] = (int16_t)((32767 - cos_q15(ph)) >> 1);
    }
    s->rng = seed ? seed : 0x12345678u;
    s->prev.w0 = SY_TWOPI * 100.0f / VOC_FS;
    s->prev.L = voc_num_harmonics(s->prev.w0);
    return s;
}

void voc_synth_free(voc_synth *s)
{
    free(s);
}

static uint32_t xorshift(voc_synth *s)
{
    uint32_t x = s->rng;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    s->rng = x;
    return x;
}

/* One sinusoid over the frame into out[] (Q8): amplitude a0->a1 (Q12),
 * frequency increment f0->f1. Returns the phase after the frame. */
static uint32_t track(int32_t *out, uint32_t ph, int32_t a0, int32_t a1,
                      uint32_t f0, uint32_t f1)
{
    int32_t d = (int32_t)(f1 - f0) / SY_N;
    int32_t da = (a1 - a0) / SY_N, a = a0;
    uint32_t f = f0 + (uint32_t)(d / 2);
    int n;
    for (n = 0; n < SY_N; n++) {
        out[n] += (int32_t)(((int64_t)a * cos_q15(ph)) >> 19);
        ph += f;
        f += (uint32_t)d;
        a += da;
    }
    return ph;
}

/* Harmonic pairing across frames: see synthesis.c. */
static void synth_voiced(voc_synth *s, const voc_params *cur, int32_t *out)
{
    const voc_params *pv = &s->prev;
    float pw = pv->w0, cw = cur->w0, tol = 0.5f * (pw < cw ? pw : cw);
    uint32_t nph[VOC_MAX_HARM + 1];
    uint8_t used[VOC_MAX_HARM + 1];
    int l, j;

    memset(used, 0, sizeof(used));
    for (l = 1; l <= cur->L; l++)
        nph[l] = s->phase[l] + w_to_inc(l * cw) * SY_N;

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
            nph[l] = track(out, s->phase[jb], amp_q12(pv->amp[jb]),
                           amp_q12(cur->amp[l]), w_to_inc(jb * pw),
                           w_to_inc(fc));
        } else {
            uint32_t f = w_to_inc(fc);
            nph[l] = track(out, s->phase[l], 0, amp_q12(cur->amp[l]), f, f);
        }
    }
    for (j = 1; j <= pv->L; j++)
        if (pv->voiced[j] && !used[j] && j * pw < (float)M_PI) {
            uint32_t f = w_to_inc(j * pw);
            track(out, s->phase[j], amp_q12(pv->amp[j]), 0, f, f);
        }

    for (l = 1; l <= VOC_MAX_HARM; l++)
        s->phase[l] = l <= cur->L ? nph[l]
                                  : s->phase[l] + w_to_inc(l * cw) * SY_N;
}

/* In-place inverse FFT without the 1/N factor: x[n] = sum X[k] e^{+j..}. */
static void ifft_q(int32_t *re, int32_t *im)
{
    int i, len;
    for (i = 0; i < SY_NFFT; i++) {
        int r = 0, b;
        for (b = 0; b < SY_LOG2; b++)
            if (i & (1 << b))
                r |= 1 << (SY_LOG2 - 1 - b);
        if (r > i) {
            int32_t t = re[i]; re[i] = re[r]; re[r] = t;
            t = im[i]; im[i] = im[r]; im[r] = t;
        }
    }
    for (len = 2; len <= SY_NFFT; len <<= 1) {
        int half = len >> 1, s, k;
        uint32_t step = (uint32_t)(0x100000000ull / len);
        for (k = 0; k < half; k++) {
            int32_t wr = cos_q15(step * k), wi = sin_q15(step * k);
            for (s = 0; s < SY_NFFT; s += len) {
                int a = s + k, b = a + half;
                int32_t tr = (int32_t)(((int64_t)re[b] * wr - (int64_t)im[b] * wi) >> 15);
                int32_t ti = (int32_t)(((int64_t)re[b] * wi + (int64_t)im[b] * wr) >> 15);
                re[b] = re[a] - tr;
                im[b] = im[a] - ti;
                re[a] += tr;
                im[a] += ti;
            }
        }
    }
}

static void synth_unvoiced(voc_synth *s, const voc_params *cur, int32_t *out)
{
    const float comp = 1.1547005f; /* sqrt(4/3), see synthesis.c */
    float k0 = cur->w0 * SY_NFFT / SY_TWOPI;
    int any = 0, l, k, n;

    memset(s->re, 0, sizeof(s->re));
    memset(s->im, 0, sizeof(s->im));
    for (l = 1; l <= cur->L; l++) {
        int klo, khi, nb;
        int32_t g;
        float a = cur->amp[l];
        if (cur->voiced[l] || a <= 0.0f)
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
        if (a > AMP_MAX)
            a = AMP_MAX;
        /* Bin magnitude after the 1/N of the float inverse FFT, in Q4. */
        g = (int32_t)lrintf(16.0f * comp * a / (2.0f * sqrtf((float)nb)));
        for (k = klo; k <= khi; k++) {
            uint32_t ph = xorshift(s);
            s->re[k] = (int32_t)(((int64_t)g * cos_q15(ph)) >> 15);
            s->im[k] = (int32_t)(((int64_t)g * sin_q15(ph)) >> 15);
            s->re[SY_NFFT - k] = s->re[k];
            s->im[SY_NFFT - k] = -s->im[k];
        }
        any = 1;
    }
    if (any)
        ifft_q(s->re, s->im);
    for (n = 0; n < SY_N; n++) {
        /* Q4 * Q15 >> 11 -> Q8 */
        out[n] += s->uv_tail[n] +
                  (int32_t)(((int64_t)s->re[n] * s->hann[n]) >> 11);
        s->uv_tail[n] = (int32_t)(((int64_t)s->re[SY_N + n] * s->hann[SY_N + n]) >> 11);
    }
}

void voc_synthesize(voc_synth *s, const voc_params *p, int16_t out[VOC_FRAME])
{
    int32_t buf[SY_N];
    int n;

    memset(buf, 0, sizeof(buf));
    synth_voiced(s, p, buf);
    synth_unvoiced(s, p, buf);
    for (n = 0; n < SY_N; n++) {
        int32_t v = (buf[n] + 128) >> 8;
        out[n] = (int16_t)(v > 32767 ? 32767 : v < -32768 ? -32768 : v);
    }
    s->prev = *p;
}
