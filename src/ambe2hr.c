/*
 * ambe2hr.c - half-rate (49 bit) MBE frame quantiser and reconstruction.
 *
 * Source: US 8,359,197 B2, column text for Equations [1]-[6], Tables 1-7,
 * Appendices A-C. Points where the patent says "typically" or refers to
 * TIA-102.BABA without giving the formula are marked INTERP: they are our
 * reading and must be confirmed against a reference bitstream before the
 * mode can be called interoperable. See docs/AMBE2HR.md.
 */
#include "ambe2hr.h"

#ifdef VOC_ENABLE_AMBE2_HR

#include <math.h>
#include <string.h>

#include "fec.h"

#ifndef HR_RHO
#define HR_RHO      0.65f   /* prediction scale, "rho = 0.65 is typical" */
#endif
#define HR_SQRT2    1.414f  /* as printed in Equation [6] */
#define HR_TWOPI    6.283185307179586f
/* INTERP: our magnitudes are sinusoid peak amplitudes in 16-bit sample
 * units; the bitstream's magnitudes are these divided by HR_MAG_SCALE. */
#ifndef HR_MAG_SCALE
#define HR_MAG_SCALE 2.0f
#endif
#define HR_MUTE_AFTER 3     /* repeated frames before muting */
#ifndef HR_GAIN_EMIX
#define HR_GAIN_EMIX 1.0f   /* 0 = log-mean gain, 1 = energy-matched gain */
#endif
#ifndef HR_FLOOR
#define HR_FLOOR    12.0f   /* encoder dynamic-range floor, log2 units */
#endif

typedef struct {
    int fund, vuv, gain, prba13, prba47, hoc[4];
} hr_index;

static const int hoc_size[4] = { 32, 16, 16, 8 };

/* Fields of a voice frame (widths 7,5,5,9,7,5,4,4,3 per Table 1/5) and the Table 6
 * transmission order as (field, bit number) pairs, MSB = width - 1. */
enum { F_FUND, F_VUV, F_GAIN, F_P13, F_P47, F_H0, F_H1, F_H2, F_H3, F_NUM };
static const struct { uint8_t f, hi, lo; } t6[] = {
    { F_FUND, 6, 3 }, { F_VUV, 4, 1 }, { F_GAIN, 4, 1 }, { F_P13, 8, 1 },
    { F_P47, 6, 3 }, { F_H0, 4, 1 }, { F_H1, 3, 1 }, { F_H2, 3, 1 },
    { F_H3, 2, 2 }, { F_VUV, 0, 0 }, { F_GAIN, 0, 0 }, { F_FUND, 2, 0 },
    { F_P13, 0, 0 }, { F_P47, 2, 0 }, { F_H0, 0, 0 }, { F_H1, 0, 0 },
    { F_H2, 0, 0 }, { F_H3, 1, 0 },
};

/* Number of LSBs dropped from each field for an nbits-bit voice frame
 * (Table 5: spectral bits = nbits - 17, missing LSBs read as zero). */
static void dropped_bits(int nbits, int drop[F_NUM])
{
    const uint8_t *r = hr_res_bits[32 - (nbits - 17)];
    int f;
    for (f = 0; f < F_NUM; f++)
        drop[f] = 0;
    drop[F_P13] = 9 - r[0];
    drop[F_P47] = 7 - r[1];
    drop[F_H0] = 5 - r[2];
    drop[F_H1] = 4 - r[3];
    drop[F_H2] = 4 - r[4];
    drop[F_H3] = 3 - r[5];
}

static int *field(hr_index *ix, int f)
{
    switch (f) {
    case F_FUND: return &ix->fund;
    case F_VUV: return &ix->vuv;
    case F_GAIN: return &ix->gain;
    case F_P13: return &ix->prba13;
    case F_P47: return &ix->prba47;
    default: return &ix->hoc[f - F_H0];
    }
}

/* INTERP: a reduced frame is the Table 6 order with the dropped LSB
 * positions removed and the remaining bits closed up. */
static void put_index(hr_index ix, int nbits, uint8_t *bits)
{
    int drop[F_NUM], g, q, b = 0;
    dropped_bits(nbits, drop);
    for (g = 0; g < (int)(sizeof(t6) / sizeof(t6[0])); g++)
        for (q = t6[g].hi; q >= t6[g].lo; q--)
            if (q >= drop[t6[g].f])
                bits[b++] = (*field(&ix, t6[g].f) >> q) & 1;
}

static void get_index(const uint8_t *bits, int nbits, hr_index *ix)
{
    int drop[F_NUM], g, q, b = 0;
    memset(ix, 0, sizeof(*ix));
    dropped_bits(nbits, drop);
    for (g = 0; g < (int)(sizeof(t6) / sizeof(t6[0])); g++)
        for (q = t6[g].hi; q >= t6[g].lo; q--)
            if (q >= drop[t6[g].f])
                *field(ix, t6[g].f) |= (bits[b++] & 1) << q;
}

static const float *hoc_vec(int b, int i)
{
    switch (b) {
    case 0: return hr_hoc0_cb[i];
    case 1: return hr_hoc1_cb[i];
    case 2: return hr_hoc2_cb[i];
    default: return hr_hoc3_cb[i];
    }
}

/* ---- pitch ------------------------------------------------------------ */

/* Equation [1]; f0 in cycles per sample. */
static int quant_fund(float f0)
{
    int b;
    if (f0 > 0.0503f)
        return 0;
    if (f0 < 0.00811f)
        return 119;
    b = (int)floorf(-195.626f - 45.368f * log2f(f0));
    return b < 0 ? 0 : b > 119 ? 119 : b;
}

/* INTERP: decoder uses the centre of the Equation [1] quantisation cell. */
static float dequant_fund(int b)
{
    return exp2f(-(b + 0.5f + 195.626f) / 45.368f);
}

/* INTERP: harmonic count as in the P25 full-rate vocoder,
 * L = floor(0.9254 * floor(1 / (2 f0) + 0.25)); matches Table 4's 9..56. */
static int hr_num_harm(float f0)
{
    int L = (int)floorf(0.9254f * floorf(0.5f / f0 + 0.25f));
    return L < VOC_HR_LMIN ? VOC_HR_LMIN : L > VOC_HR_LMAX ? VOC_HR_LMAX : L;
}

/* INTERP: Equation [2] (garbled in the text extraction) read as
 * b_k = (k - 0.25) / (16 f0), i.e. harmonic l is in band k when
 * k - 0.25 < 16 l f0 <= k + 0.75. */
static int vuv_band(int l, float f0)
{
    int k = (int)ceilf(16.0f * l * f0 - 0.75f);
    return k < 0 ? 0 : k > 7 ? 7 : k;
}

/* ---- DCT pair (INTERP: P25-style normalisation) ----------------------- */

static void dct_fwd(const float *x, int n, float *c)
{
    int k, i;
    for (k = 0; k < n; k++) {
        float s = 0;
        for (i = 0; i < n; i++)
            s += x[i] * cosf((float)M_PI * k * (i + 0.5f) / n);
        c[k] = s / n;
    }
}

/* Inverse DCT using only coefficients 0..m-1 (the rest are zero). cos(k a)
 * comes from the Chebyshev recurrence, one cosf per output sample, which
 * keeps the per-frame decode cheap on CPUs without an FPU. */
static void dct_inv(const float *c, int n, int m, float *x)
{
    int k, i;
    if (m > n)
        m = n;
    for (i = 0; i < n; i++) {
        float c1 = cosf((float)M_PI * (i + 0.5f) / n);
        float ckm1 = 1.0f, ck = c1, s = c[0];
        for (k = 1; k < m; k++) {
            float t;
            s += 2.0f * c[k] * ck;
            t = 2.0f * c1 * ck - ckm1;
            ckm1 = ck;
            ck = t;
        }
        x[i] = s;
    }
}

/* ---- magnitude prediction --------------------------------------------- */

/* Predicted zero-mean log2 magnitudes for the current frame: the previous
 * frame's values resampled by the fundamental ratio, scaled by rho, mean
 * removed. */
static void predict(const voc_hr_state *s, float w0, int L, float *pred)
{
    float mean = 0;
    int l;
    for (l = 1; l <= L; l++) {
        float k = l * w0 / s->w0_prev;
        int n = (int)floorf(k);
        float d = k - n, a, b;
        a = n < 1 ? s->lm_prev[1] : n > s->L_prev ? s->lm_prev[s->L_prev] : s->lm_prev[n];
        b = n + 1 > s->L_prev ? s->lm_prev[s->L_prev] : s->lm_prev[n + 1 < 1 ? 1 : n + 1];
        pred[l] = HR_RHO * ((1.0f - d) * a + d * b);
        mean += pred[l];
    }
    mean /= L;
    for (l = 1; l <= L; l++)
        pred[l] -= mean;
}

/* ---- reconstruction (shared by encoder and decoder) ------------------- */

/* Zero-mean log2 spectral shape z[1..L] from the spectral indices. */
static void recon_shape(const voc_hr_state *s, const hr_index *ix, float *z)
{
    float f0 = dequant_fund(ix->fund), w0 = HR_TWOPI * f0;
    int L = hr_num_harm(f0), l, j, n, pos;
    float R[8], P[8], pred[VOC_HR_LMAX + 1], mean = 0;
    const uint8_t *blen = hr_block_len[L - VOC_HR_LMIN];

    R[0] = 0.0f;
    for (j = 0; j < 3; j++)
        R[1 + j] = hr_prba13_cb[ix->prba13][j];
    for (j = 0; j < 4; j++)
        R[4 + j] = hr_prba47_cb[ix->prba47][j];
    dct_inv(R, 8, 8, P);

    predict(s, w0, L, pred);
    pos = 1;
    for (j = 0; j < 4; j++) {
        float c[VOC_HR_LMAX], t[VOC_HR_LMAX];
        const float *h = hoc_vec(j, ix->hoc[j]);
        int J = blen[j];
        memset(c, 0, sizeof(c));
        c[0] = 0.5f * (P[2 * j] + P[2 * j + 1]);
        c[1] = (P[2 * j] - P[2 * j + 1]) / (2.0f * HR_SQRT2);
        for (n = 2; n < J && n < 6; n++)
            c[n] = h[n - 2];
        dct_inv(c, J, 6, t);
        for (n = 0; n < J; n++, pos++)
            z[pos] = t[n] + pred[pos];
    }
    for (l = 1; l <= L; l++)
        mean += z[l];
    mean /= L;
    for (l = 1; l <= L; l++)
        z[l] -= mean;
}

static void reconstruct(voc_hr_state *s, const hr_index *ix, voc_params *p)
{
    float f0 = dequant_fund(ix->fund), w0 = HR_TWOPI * f0;
    int L = hr_num_harm(f0), l;
    float z[VOC_HR_LMAX + 1];
    float G = hr_gain_cb[ix->gain] + 0.5f * s->g_prev;
    uint8_t vmask = hr_vuv_cb[ix->vuv];

    recon_shape(s, ix, z);
    memset(p, 0, sizeof(*p));
    p->w0 = w0;
    p->L = L;
    for (l = 1; l <= L; l++) {
        p->amp[l] = HR_MAG_SCALE * exp2f(z[l] + G - 0.5f * log2f((float)L));
        p->voiced[l] = (vmask >> (7 - vuv_band(l, f0))) & 1;
    }

    z[0] = 0.0f;
    memcpy(s->lm_prev, z, sizeof(float) * (L + 1));
    s->last = *p;
    s->nbad = 0;
    s->L_prev = L;
    s->w0_prev = w0;
    s->g_prev = G;
}

void voc_hr_init(voc_hr_state *s)
{
    int l;
    memset(s, 0, sizeof(*s));
    s->L_prev = 30;
    s->w0_prev = HR_TWOPI * 0.5f / 30.0f;
    for (l = 0; l <= VOC_HR_LMAX + 1; l++)
        s->lm_prev[l] = 0.0f;
}

/* ---- encoder ---------------------------------------------------------- */

/* Nearest of every step'th codebook entry (step = 2^dropped LSBs). */
static int vq(const float *x, int dim, const float *cb, int stride, int n,
              int step)
{
    int i, d, best = 0;
    float be = 1e30f;
    for (i = 0; i < n; i += step) {
        float e = 0;
        for (d = 0; d < dim; d++) {
            float t = x[d] - cb[i * stride + d];
            e += t * t;
        }
        if (e < be) {
            be = e;
            best = i;
        }
    }
    return best;
}

/*
 * Tone detection (our own method, working on the MBE parameters already
 * estimated for the frame): a frame is a single tone when one harmonic holds
 * at least HR_TONE_DOM of the total harmonic energy and its frequency is
 * snapped to the nearest 31.25 Hz tone index (the format's resolution). Returns the tone
 * index or -1.
 */
#define HR_TONE_DOM 0.995f

static int detect_tone(const voc_params *p, float *amp)
{
    float e = 0, emax = 0, f, q;
    int l, hm = 0, idx;
    for (l = 1; l <= p->L; l++) {
        float a2 = p->amp[l] * p->amp[l];
        e += a2;
        if (a2 > emax) {
            emax = a2;
            hm = l;
        }
    }
    if (hm == 0 || emax < HR_TONE_DOM * e || !p->voiced[hm])
        return -1;
    f = hm * p->w0 * VOC_FS / HR_TWOPI;
    q = f / 31.25f;
    idx = (int)lrintf(q);
    if (idx < 5 || idx > 122)
        return -1;
    *amp = p->amp[hm];
    return idx;
}

static void encode_tone(int idx, float A, uint8_t bits[VOC_HR_BITS])
{
    int amp, i, b;
    A /= HR_MAG_SCALE;
    amp = (int)lrintf(8.467f * (log2f(A > 1e-3f ? A : 1e-3f) + 1.0f));
    amp = amp < 0 ? 0 : amp > 127 ? 127 : amp;
    memset(bits, 0, VOC_HR_BITS);
    for (i = 0; i < 6; i++)
        bits[i] = 1;
    for (i = 0; i < 6; i++)
        bits[6 + i] = (amp >> (6 - i)) & 1;
    for (i = 0; i < 4; i++)
        for (b = 0; b < 8; b++)
            bits[12 + 8 * i + b] = (idx >> (7 - b)) & 1;
    bits[44] = amp & 1;
}

#ifdef HR_STATS
/* Diagnostics for the interpretation study (docs/AMBE2HR.md): per-dimension
 * second moments of the vectors fed to each codebook vs the codebook's own,
 * and the fraction of vector energy removed by quantisation. */
#include <stdio.h>
static double st_x[6][4], st_e[6][2], st_n[6], st_jx[4][2];
static long st_gain[32], st_fund[120], st_vuv[32];
double hr_st_gerr, hr_st_gn;
static void hr_stats_add(const float *R, float hoc[4][4], const int *hl,
                         const uint8_t *blen, const hr_index *ix)
{
    int d, j;
    const float *q;
    for (d = 0; d < 3; d++)
        st_x[0][d] += R[1 + d] * R[1 + d];
    for (d = 0; d < 4; d++)
        st_x[1][d] += R[4 + d] * R[4 + d];
    q = hr_prba13_cb[ix->prba13];
    for (d = 0; d < 3; d++) {
        st_e[0][0] += R[1 + d] * R[1 + d];
        st_e[0][1] += (R[1 + d] - q[d]) * (R[1 + d] - q[d]);
    }
    q = hr_prba47_cb[ix->prba47];
    for (d = 0; d < 4; d++) {
        st_e[1][0] += R[4 + d] * R[4 + d];
        st_e[1][1] += (R[4 + d] - q[d]) * (R[4 + d] - q[d]);
    }
    st_n[0]++;
    st_n[1]++;
    st_fund[ix->fund]++;
    st_vuv[ix->vuv]++;
    for (j = 0; j < 4; j++) {
        if (hl[j] < 4)
            continue;
        q = hoc_vec(j, ix->hoc[j]);
        for (d = 0; d < 4; d++) {
            st_x[2 + j][d] += hoc[j][d] * hoc[j][d];
            st_e[2 + j][0] += hoc[j][d] * hoc[j][d];
            st_e[2 + j][1] += (hoc[j][d] - q[d]) * (hoc[j][d] - q[d]);
            st_jx[j][0] += blen[j];
        }
        st_n[2 + j]++;
    }
}

void voc_hr_stats_print(void)
{
    static const char *nm[6] = { "PRBA13", "PRBA47", "HOC0", "HOC1", "HOC2", "HOC3" };
    static const int dim[6] = { 3, 4, 4, 4, 4, 4 }, sz[6] = { 512, 128, 32, 16, 16, 8 };
    int c, d, i;
    for (c = 0; c < 6; c++) {
        const float *cb = c == 0 ? hr_prba13_cb[0] : c == 1 ? hr_prba47_cb[0] : hoc_vec(c - 2, 0);
        fprintf(stderr, "%-6s n=%6.0f  input/codebook rms per dim:", nm[c], st_n[c]);
        for (d = 0; d < dim[c]; d++) {
            double cr = 0;
            for (i = 0; i < sz[c]; i++)
                cr += cb[i * dim[c] + d] * cb[i * dim[c] + d];
            cr = sqrt(cr / sz[c]);
            fprintf(stderr, " %.2f", sqrt(st_x[c][d] / (st_n[c] + 1e-9)) / cr);
        }
        fprintf(stderr, "   SNR %.2f dB\n", 10 * log10(st_e[c][0] / (st_e[c][1] + 1e-12)));
    }
    fprintf(stderr, "gain quant rms error %.4f\n", sqrt(hr_st_gerr / hr_st_gn));
    fprintf(stderr, "gain index histogram:");
    for (i = 0; i < 32; i++)
        fprintf(stderr, " %ld", st_gain[i]);
    fprintf(stderr, "\nvoicing index histogram:");
    for (i = 0; i < 32; i++)
        fprintf(stderr, " %ld", st_vuv[i]);
    fprintf(stderr, "\npitch index histogram (by 8):");
    for (i = 0; i < 120; i += 8) {
        long t = 0;
        for (d = i; d < i + 8 && d < 120; d++)
            t += st_fund[d];
        fprintf(stderr, " %ld", t);
    }
    fprintf(stderr, "\n");
}
#endif

int voc_hr_encode_dual(int f1, int f2, float amp, uint8_t bits[VOC_HR_BITS])
{
    int i;
    for (i = 0; i < 36; i++)
        if (hr_dual_tones[i].f1 == f1 && hr_dual_tones[i].f2 == f2) {
            encode_tone(128 + i, amp, bits);
            return 1;
        }
    return 0;
}

void voc_hr_encode(voc_hr_state *s, const voc_params *in,
                   uint8_t bits[VOC_HR_BITS])
{
    voc_hr_encode_n(s, in, VOC_HR_BITS, bits);
}

void voc_hr_encode_n(voc_hr_state *s, const voc_params *in, int nbits,
                     uint8_t *bits)
{
    hr_index ix;
    int drop[F_NUM];
    voc_params rec;
    float f0in = in->w0 / HR_TWOPI, f0, w0, lm[VOC_HR_LMAX + 1];
    float vener[8] = { 0 }, vvoi[8] = { 0 }, pred[VOC_HR_LMAX + 1];
    float mean = 0, G0, T[VOC_HR_LMAX + 1], P[8], R[8], hoc[4][4];
    int hoclen[4], L, l, j, n, pos;
    const uint8_t *blen;

    {
        float A;
        int t = nbits == VOC_HR_BITS ? detect_tone(in, &A) : -1;
        if (t >= 0) {
            /* Tone frames leave the prediction memory untouched, as the
             * decoder's tone path does. */
            encode_tone(t, A, bits);
            return;
        }
    }

    /* Pitch, then resample magnitudes/voicing onto the quantised grid. */
    ix.fund = quant_fund(f0in);
    f0 = dequant_fund(ix.fund);
    w0 = HR_TWOPI * f0;
    L = hr_num_harm(f0);
    for (l = 1; l <= L; l++) {
        float x = l * w0 / in->w0, a, b, d;
        int k = (int)floorf(x), kv = (int)lrintf(x);
        d = x - k;
        a = k < 1 ? in->amp[1] : k > in->L ? 0.0f : in->amp[k];
        b = k + 1 > in->L ? 0.0f : in->amp[k + 1 < 1 ? 1 : k + 1];
        a = log2f(a > 1.0f ? a : 1.0f);
        b = log2f(b > 1.0f ? b : 1.0f);
        lm[l] = (1.0f - d) * a + d * b - log2f(HR_MAG_SCALE);
        kv = kv < 1 ? 1 : kv > in->L ? in->L : kv;
        {
            float e = exp2f(2.0f * lm[l]);
            int band = vuv_band(l, f0);
            vener[band] += e;
            if (in->voiced[kv])
                vvoi[band] += e;
        }
    }

    /* Limit the dynamic range handed to the spectral quantiser: harmonics
     * more than HR_FLOOR log2 units (6 dB each) below the strongest are
     * raised to that floor. Stops a lone strong harmonic (pure tone below
     * the tone-frame range, very peaky spectra) from being smeared away. */
    {
        float mx = -1e9f;
        for (l = 1; l <= L; l++)
            if (lm[l] > mx)
                mx = lm[l];
        for (l = 1; l <= L; l++)
            if (lm[l] < mx - HR_FLOOR)
                lm[l] = mx - HR_FLOOR;
    }

    /* Voicing: energy-weighted search over the 32 candidate vectors. */
    {
        float be = 1e30f;
        int i, k;
        ix.vuv = 0;
        for (i = 0; i < 32; i++) {
            float e = 0;
            for (k = 0; k < 8; k++) {
                float lv = vener[k] > 0 ? vvoi[k] / vener[k] : 0.0f;
                float x = (hr_vuv_cb[i] >> (7 - k)) & 1;
                e += vener[k] * (lv - x) * (lv - x);
            }
            if (e < be) {
                be = e;
                ix.vuv = i;
            }
        }
    }

    /* Gain, Equations [4] and [5]. */
    for (l = 1; l <= L; l++)
        mean += lm[l];
    mean /= L;
    G0 = mean + 0.5f * log2f((float)L);

    /* Prediction residual, blocks, DCTs, PRBA and HOC vectors. */
    predict(s, w0, L, pred);
    for (l = 1; l <= L; l++)
        T[l] = lm[l] - mean - pred[l];
    blen = hr_block_len[L - VOC_HR_LMIN];
    pos = 1;
    for (j = 0; j < 4; j++) {
        float c[VOC_HR_LMAX];
        int J = blen[j];
        dct_fwd(&T[pos], J, c);
        pos += J;
        P[2 * j] = c[0] + HR_SQRT2 * c[1];
        P[2 * j + 1] = c[0] - HR_SQRT2 * c[1];
        hoclen[j] = J - 2 < 0 ? 0 : J - 2 > 4 ? 4 : J - 2;
        for (n = 0; n < 4; n++)
            hoc[j][n] = n < hoclen[j] ? c[n + 2] : 0.0f;
    }
    dct_fwd(P, 8, R);
    dropped_bits(nbits, drop);
    ix.prba13 = vq(&R[1], 3, &hr_prba13_cb[0][0], 3, 512, 1 << drop[F_P13]);
    ix.prba47 = vq(&R[4], 4, &hr_prba47_cb[0][0], 4, 128, 1 << drop[F_P47]);
    for (j = 0; j < 4; j++)
        ix.hoc[j] = hoclen[j] ? vq(hoc[j], hoclen[j], hoc_vec(j, 0), 4,
                                   hoc_size[j], 1 << drop[F_H0 + j]) : 0;
#ifdef HR_STATS
    hr_stats_add(R, hoc, hoclen, blen, &ix);
#endif

    /* Gain (Equations [4], [5]), chosen after the spectral indices so it
     * can blend the log-mean target with an energy-matching target
     * computed on the quantised shape (encoder-side choice; the decoder
     * is unaffected). */
    {
        float z[VOC_HR_LMAX + 1], ein = 0, eq = 0, Ge, Gt, dg, be = 1e30f;
        int i;
        recon_shape(s, &ix, z);
        for (l = 1; l <= L; l++) {
            ein += exp2f(2.0f * (lm[l] - mean));
            eq += exp2f(2.0f * z[l]);
        }
        Ge = G0 + 0.5f * log2f(ein / eq);
        Gt = (1.0f - HR_GAIN_EMIX) * G0 + HR_GAIN_EMIX * Ge;
        dg = Gt - 0.5f * s->g_prev;
#ifdef HR_STATS
        {
            extern double hr_st_gerr, hr_st_gn;
            float bq = 1e30f;
            for (i = 0; i < 32; i++)
                if (fabsf(dg - hr_gain_cb[i]) < bq)
                    bq = fabsf(dg - hr_gain_cb[i]);
            hr_st_gerr += bq * bq;
            hr_st_gn += 1;
        }
#endif
        ix.gain = 0;
        for (i = 0; i < 32; i++)
            if (fabsf(dg - hr_gain_cb[i]) < be) {
                be = fabsf(dg - hr_gain_cb[i]);
                ix.gain = i;
            }
    }

    /* Keep encoder prediction memory identical to the decoder's. */
    reconstruct(s, &ix, &rec);
#ifdef HR_STATS
    st_gain[ix.gain]++;
#endif

    put_index(ix, nbits, bits);
}

/* ---- decoder ---------------------------------------------------------- */

static int get(const uint8_t *bits, int pos, int n)
{
    int v = 0;
    while (n--)
        v = (v << 1) | (bits[pos++] & 1);
    return v;
}

/* Tone frame, Table 7: 0x3F id, 7-bit amplitude (6 MSBs at 6-11, LSB at
 * 44), tone index repeated at 12, 20, 28, 36. */
static void decode_tone(voc_hr_state *s, const uint8_t *bits, voc_params *p)
{
    int amp = (get(bits, 6, 6) << 1) | (bits[44] & 1), i, b, idx = 0, h;
    (void)s;
    float f, f0, A;

    /* Majority vote per bit over the four copies of the tone index. */
    for (b = 0; b < 8; b++) {
        int ones = 0;
        for (i = 0; i < 4; i++)
            ones += bits[12 + 8 * i + b] & 1;
        idx = (idx << 1) | (ones >= 2);
    }
    /* Inverse of b_TONEAMP = 8.467 (log2 A + 1). */
    A = HR_MAG_SCALE * exp2f(amp / 8.467f - 1.0f);
    memset(p, 0, sizeof(*p));
    if (idx >= 128 && idx < 164) {
        /* Appendix C dual tones: two harmonics of a listed fundamental. */
        const hr_dual_tone *d = &hr_dual_tones[idx - 128];
        f0 = d->f0 / VOC_FS;
        p->w0 = HR_TWOPI * f0;
        p->L = hr_num_harm(f0);
        p->amp[d->h1] = A;
        p->amp[d->h2] = A;
    } else if (idx >= 5 && idx <= 122) {
        /* Single tones: f = 31.25 * index, carried on the lowest harmonic
         * number that keeps the fundamental at or below 400 Hz (the rule
         * every row printed in Appendix C follows). */
        f = 31.25f * idx;
        h = (int)ceilf(f / 400.0f);
        f0 = f / h / VOC_FS;
        p->w0 = HR_TWOPI * f0;
        p->L = hr_num_harm(f0);
        p->amp[h] = A;
    } else {
        p->w0 = s->w0_prev;
        p->L = s->L_prev;
        return;
    }
    for (i = 1; i <= p->L; i++)
        p->voiced[i] = 1;
}

int voc_hr_decode(voc_hr_state *s, const uint8_t bits[VOC_HR_BITS],
                  voc_params *p)
{
    return voc_hr_decode_n(s, bits, VOC_HR_BITS, p);
}

int voc_hr_decode_n(voc_hr_state *s, const uint8_t *bits, int nbits,
                    voc_params *p)
{
    hr_index ix;

    if (nbits == VOC_HR_BITS && get(bits, 0, 6) == 0x3F) {
        decode_tone(s, bits, p);
        s->nbad = 0;
        return VOC_HR_TONE;
    }
    get_index(bits, nbits, &ix);
    if (ix.fund > 119) {
        voc_hr_conceal(s, p);
        return VOC_HR_INVALID;
    }
    reconstruct(s, &ix, p);
    return VOC_HR_VOICE;
}

/* Frame repeat with fade, then mute (our own simple scheme). */
void voc_hr_conceal(voc_hr_state *s, voc_params *p)
{
    float g;
    int l;
    s->nbad++;
    *p = s->last;
    g = s->nbad > HR_MUTE_AFTER ? 0.0f : exp2f(-0.5f * s->nbad); /* -3 dB/frame */
    for (l = 1; l <= p->L; l++)
        p->amp[l] *= g;
}

/* ---- 72-bit channel frame -------------------------------------------- */

/* c1 sequence from c0's data, as in TIA-102.BABA's IMBE modulation. */
static uint32_t hr_scramble_seq(uint32_t key12)
{
    uint32_t x = 16u * key12, seq = 0;
    int i;
    for (i = 0; i < 23; i++) {
        x = (173u * x + 13849u) & 0xFFFF;
        seq = (seq << 1) | (x >> 15);
    }
    return seq;
}

/* On-air position of bit s of c0 c1 u2 u3. */
static int hr_ch_pos(int s)
{
    return 4 * (s % 18) + s / 18;
}

void voc_hr_fec_encode(const uint8_t voice[VOC_HR_BITS],
                       uint8_t ch[VOC_HR_CH_BITS])
{
    uint32_t u0 = 0, u1 = 0, c0, c1;
    int s;
    for (s = 0; s < 12; s++) {
        u0 = u0 << 1 | (voice[s] & 1);
        u1 = u1 << 1 | (voice[12 + s] & 1);
    }
    c0 = voc_golay24r_encode(u0);
    c1 = voc_golay23r_encode(u1) ^ hr_scramble_seq(u0);
    for (s = 0; s < 24; s++)
        ch[hr_ch_pos(s)] = c0 >> (23 - s) & 1;
    for (s = 0; s < 23; s++)
        ch[hr_ch_pos(24 + s)] = c1 >> (22 - s) & 1;
    for (s = 47; s < 72; s++)
        ch[hr_ch_pos(s)] = voice[s - 23] & 1;
}

int voc_hr_fec_decode(const uint8_t ch[VOC_HR_CH_BITS],
                      uint8_t voice[VOC_HR_BITS])
{
    uint32_t c0 = 0, c1 = 0, u0, u1;
    int s, e0, e1;
    for (s = 0; s < 24; s++)
        c0 = c0 << 1 | (ch[hr_ch_pos(s)] & 1);
    for (s = 24; s < 47; s++)
        c1 = c1 << 1 | (ch[hr_ch_pos(s)] & 1);
    u0 = voc_golay24r_decode(c0, &e0);
    u1 = voc_golay23r_decode(c1 ^ hr_scramble_seq(u0), &e1);
    for (s = 0; s < 12; s++) {
        voice[s] = u0 >> (11 - s) & 1;
        voice[12 + s] = u1 >> (11 - s) & 1;
    }
    for (s = 47; s < 72; s++)
        voice[s - 23] = ch[hr_ch_pos(s)] & 1;
    return e0 < 0 ? -1 : e0 + e1;
}

void voc_hr_pack(const uint8_t bits[VOC_HR_BITS], uint8_t bytes[7])
{
    int i;
    memset(bytes, 0, 7);
    for (i = 0; i < VOC_HR_BITS; i++)
        bytes[i >> 3] |= (bits[i] & 1) << (7 - (i & 7));
}

void voc_hr_unpack(const uint8_t bytes[7], uint8_t bits[VOC_HR_BITS])
{
    int i;
    for (i = 0; i < VOC_HR_BITS; i++)
        bits[i] = (bytes[i >> 3] >> (7 - (i & 7))) & 1;
}

#endif /* VOC_ENABLE_AMBE2_HR */
