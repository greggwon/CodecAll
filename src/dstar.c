/*
 * dstar.c - D-STAR voice decoder; see dstar.h.
 */
#include "dstar.h"
#include "fec.h"

#include <math.h>
#include <string.h>

#define DS_MUTE_AFTER 3


void voc_dstar_init(voc_dstar_state *s)
{
    memset(s, 0, sizeof(*s));
    s->prev_vuv = -1;
}

int voc_dstar_unpack(const uint8_t ch[DS_FRAME_BITS], uint8_t v[DS_VOICE_BITS])
{
    uint32_t c0 = 0, c1 = 0, p;
    int g, n0, n1, par = ch[67];

    for (g = 0; g < 12; g++)
        c0 = c0 << 1 | ch[6 * g];
    for (g = 0; g < 11; g++)
        c0 = c0 << 1 | ch[6 * g + 1];
    /* Bit 67 is c0's overall parity: with it c0 is Golay (24,12), and a
     * fourth error is detected. */
    c0 = voc_golay24r_encode(voc_golay24r_decode(c0 << 1 | par, &n0)) >> 1;
    if (n0 < 0)
        return -1;
    /* c1 descrambled with p(0) = 16 u0, p(n) = 173 p(n-1) + 13849. */
    p = 16 * (c0 >> 11);
    for (g = 0; g < 23; g++) {
        p = (173 * p + 13849) & 0xFFFF;
        c1 = c1 << 1 | (ch[g < 12 ? 6 * g + 2 : 6 * (g - 12) + 3] ^ (p >= 32768));
    }
    c1 = voc_golay23r_encode(voc_golay23r_decode(c1, &n1));
    for (g = 0; g < 12; g++) {
        v[g] = c0 >> (22 - g) & 1;
        v[12 + g] = c1 >> (22 - g) & 1;
        v[24 + g] = ch[6 * g + 4];
        v[36 + g] = ch[6 * g + 5];
    }
    return n0 + n1;
}

static int field(const uint8_t *v, const uint8_t *bits, int n)
{
    int x = 0, i;
    for (i = 0; i < n; i++)
        x = x << 1 | v[bits[i]];
    return x;
}

static const uint8_t pb[7] = { 0, 1, 2, 3, 4, 5, 47 };     /* pitch */
static const uint8_t gb[6] = { 6, 7, 8, 9, 41, 42 };      /* gain */
static const uint8_t vb[4] = { 37, 38, 39, 40 };          /* voicing */

/* Pitch index -> f0 (cycles/sample) and number of harmonics. */
static float pitch_f0(int b, int *L)
{
    /* The AMBE+2 Eq. [1] curve shifted by 3.5 steps: against the paired
     * YSF frames every index from 48 to 102 decodes 5.3% low otherwise. */
    float f0 = exp2f(-(b + 192.126f) / 45.368f);
    int n = (int)floorf(0.9254f * floorf(0.5f / f0 + 0.25f));
    *L = n < 9 ? 9 : n > 56 ? 56 : n;
    return f0;
}

/* Envelope: the previous one (prev), mean removed and leaked, plus one
 * table row per spectral field. env gets the new envelope (the next
 * frame's prev); shape gets it mean-removed and scaled. */
static void envelope(const float prev[DS_NG], const int idx[DS_NFIELDS],
                     float env[DS_NG], float shape[DS_NG])
{
    float mean = 0;
    int j, k;
    for (k = 0; k < DS_NG; k++)
        mean += prev[k];
    mean /= DS_NG;
    for (k = 0; k < DS_NG; k++)
        env[k] = ds_env_rho * (prev[k] - mean);
    for (j = 0; j < DS_NFIELDS; j++) {
        const float *t = ds_env[ds_field_off[j] + idx[j]];
        for (k = 0; k < DS_NG; k++)
            env[k] += t[k];
    }
    mean = 0;
    for (k = 0; k < DS_NG; k++)
        mean += env[k];
    mean /= DS_NG;
    for (k = 0; k < DS_NG; k++)
        shape[k] = ds_env_scale[k] * (env[k] - mean);
}

/* The shape at each harmonic (log2), held flat beyond the grid ends, mean
 * over the harmonics removed. */
static void harmonics(const float shape[DS_NG], float f0, int L, float h[])
{
    float mean = 0;
    int l;
    for (l = 1; l <= L; l++) {
        float x = (l * f0 * VOC_FS - DS_GRID_LO) * (DS_NG - 1) / (DS_GRID_HI - DS_GRID_LO);
        int n = (int)floorf(x);
        if (n < 0)
            h[l] = shape[0];
        else if (n >= DS_NG - 1)
            h[l] = shape[DS_NG - 1];
        else
            h[l] = shape[n] + (x - n) * (shape[n + 1] - shape[n]);
        mean += h[l];
    }
    mean /= L;
    for (l = 1; l <= L; l++)
        h[l] -= mean;
}

/* Band voicing from this frame's voicing index and the previous frame's:
 * the pair predicts the reference a quarter better (D29). */
static const uint8_t *vuv_table(int prev, int vi)
{
    return prev < 0 ? ds_vuv[vi] : ds_vuv_prev[prev][vi];
}

/* Tilt correction. The decoded spectrum regresses toward an average
 * tilt: dark frames (nasals, back vowels) come out 4-6 dB too bright
 * above 1 kHz, bright ones about 1 dB, which turns nasals into a buzz,
 * worst on voices with many dark frames. Cut 1-3.5 kHz by an amount that
 * grows with how dark the frame is, ramped in from 700 Hz. Restores the
 * tilt slope vs the original to ~1.0 on the ARCTIC test speakers. */
static void detilt(voc_params *p, float f0)
{
    float el = 1e-9f, eh = 1e-9f, cut;
    int l;
    for (l = 1; l <= p->L; l++) {
        float hz = l * f0 * VOC_FS, e = p->amp[l] * p->amp[l];
        if (hz >= 80.0f && hz < 700.0f)
            el += e;
        else if (hz >= 1000.0f && hz < 3500.0f)
            eh += e;
    }
    cut = DS_TILT_OFFSET + DS_TILT_SLOPE * (DS_TILT_PIVOT - 10.0f * log10f(eh / el));
    if (cut <= 0.0f)
        return;
    for (l = 1; l <= p->L; l++) {
        float hz = l * f0 * VOC_FS;
        float r = hz <= 700.0f ? 0.0f : hz >= 1000.0f ? 1.0f : (hz - 700.0f) / 300.0f;
        if (r > 0.0f)
            p->amp[l] *= powf(10.0f, -cut * r / 20.0f);
    }
}

void voc_dstar_decode_voice(voc_dstar_state *s, const uint8_t v[DS_VOICE_BITS],
                            voc_params *p)
{
    float shape[DS_NG], h[VOC_MAX_HARM + 1], base, f0;
    const uint8_t *vt;
    int idx[DS_NFIELDS], b, L, l, j, vi;

    b = field(v, pb, 7);
    if (b > 119)
        b = 119;
    f0 = pitch_f0(b, &L);
    for (j = 0; j < DS_NFIELDS; j++)
        idx[j] = field(v, ds_field_bits[j], ds_field_len[j]);
    envelope(s->env, idx, s->env, shape);
    harmonics(shape, f0, L, h);

    vi = field(v, vb, 4);
    base = ds_gain[field(v, gb, 6)] - 0.5f * log2f((float)L) + 1.0f;   /* synthesis amplitude = 2 x magnitude */

    memset(p, 0, sizeof(*p));
    p->w0 = 2.0f * (float)M_PI * f0;
    p->L = L;
    vt = vuv_table(s->prev_vuv, vi);
    s->prev_vuv = vi;
    for (l = 1; l <= L; l++) {
        int band = (int)(l * f0 * VOC_FS / 500.0f);
        p->amp[l] = exp2f(h[l] + base);
        p->voiced[l] = vt[band > 7 ? 7 : band];
    }
    detilt(p, f0);
    s->last = *p;
    s->nbad = 0;
}

void voc_dstar_conceal(voc_dstar_state *s, voc_params *p)
{
    float g;
    int l;
    s->nbad++;
    s->prev_vuv = -1;
    *p = s->last;
    if (p->L < 1) {
        p->w0 = 2.0f * (float)M_PI * 100.0f / VOC_FS;
        p->L = 9;
    }
    g = s->nbad > DS_MUTE_AFTER ? 0.0f : exp2f(-0.5f * s->nbad);
    for (l = 1; l <= p->L; l++)
        p->amp[l] *= g;
}

/* ---- Encoder ---- */

void voc_dstar_enc_init(voc_dstar_enc *e)
{
    memset(e, 0, sizeof(*e));
    voc_dstar_init(&e->dec);
    e->lambda = 1.0f;
}

/* Encoder spectral correction, log2 amplitude at band centres (D36). The
 * fields chosen for a spectrum decode with a tilt of their own: +3 to
 * +6 dB at 175-400 Hz and -2 to -6 dB above 1.5 kHz against the
 * unquantised model (CMU ARCTIC corpus and recorded W5GGW
 * transmissions), heard on air as bass-heavy, muddy D-STAR. The target is
 * pre-corrected by the opposite, iterated on the same material: the
 * corpus tilt goes from +4.0 dB at 250 Hz / -2.6 dB at 3.5 kHz to about
 * +1.4 / -0.3 (LSD 5.83 -> 5.58 dB, LTAS 4.97 -> 3.99 dB). Further
 * iterations hardly moved 175-400 Hz (the fields cannot go lower there)
 * and pushed 100 Hz up, so the 137 Hz point is left at 0. */
static const float enc_corr_hz[] = {
    137, 212, 287, 362, 450, 575, 725, 900, 1125, 1375, 1750, 2250, 2750, 3250, 3700,
};
static const float enc_corr[] = {
    /*ENC_CORR*/ 0, -0.714, -0.681, -0.615, 0.033, -0.066, 0.116, 0.083, 0.017, 0.349, 0.150, 0.150, 0.183, 0.000, 0.515,
};

static float enc_corr_at(float hz)
{
    int n = (int)(sizeof(enc_corr) / sizeof(enc_corr[0])), i;
    if (hz <= enc_corr_hz[0])
        return enc_corr[0];
    for (i = 1; i < n; i++)
        if (hz < enc_corr_hz[i])
            return enc_corr[i - 1] + (hz - enc_corr_hz[i - 1]) / (enc_corr_hz[i] - enc_corr_hz[i - 1])
                * (enc_corr[i] - enc_corr[i - 1]);
    return enc_corr[n - 1];
}

/* Field-model inputs (as in tools/dstar/fit_spec_enc.py): the frame's log2
 * harmonic amplitudes on DS_ENC_NG points from 100 to 3800 Hz (linear
 * interpolation, held at the ends) less their mean, the previous frame's
 * points, the mean, the 8-band voicing pattern, and the previous frame's
 * field values one-hot (or "none"). */
static void spec_features(const voc_dstar_enc *e, const voc_params *p, int pat,
                          float shape[DS_ENC_NG], float x[DS_ENC_IN])
{
    float mean = 0, fh;
    int k, l, j, o;

    memset(x, 0, DS_ENC_IN * sizeof(float));
    if (p->L >= 1) {
        float hz = p->w0 / (2.0f * (float)M_PI) * VOC_FS;
        for (l = 1; l <= p->L; l++)
            mean += log2f(p->amp[l] + 1e-3f);
        mean /= p->L;
        for (k = 0; k < DS_ENC_NG; k++) {
            float g = 100.0f + k * (3800.0f - 100.0f) / (DS_ENC_NG - 1), a;
            l = (int)floorf(g / hz);
            if (l < 1)
                a = log2f(p->amp[1] + 1e-3f);
            else if (l >= p->L)
                a = log2f(p->amp[p->L] + 1e-3f);
            else {
                float a0 = log2f(p->amp[l] + 1e-3f), a1 = log2f(p->amp[l + 1] + 1e-3f);
                fh = g / hz - l;
                a = a0 + fh * (a1 - a0);
            }
            shape[k] = a - mean + enc_corr_at(g);
        }
    } else {
        memset(shape, 0, DS_ENC_NG * sizeof(float));
        mean = -5.0f;
    }
    for (k = 0; k < DS_ENC_NG; k++) {
        x[k] = shape[k];
        x[DS_ENC_NG + k] = e->have_prev ? e->prev_shape[k] : 0.0f;
    }
    x[2 * DS_ENC_NG] = mean;
    for (k = 0; k < 8; k++)
        x[2 * DS_ENC_NG + 1 + k] = (float)((pat >> (7 - k)) & 1);
    o = 2 * DS_ENC_NG + 9;
    if (!e->have_prev) {
        x[DS_ENC_IN - 1] = 1.0f;
    } else {
        int off = 0;
        for (j = 0; j < DS_NFIELDS; j++) {
            x[o + off + e->prev_idx[j]] = 1.0f;
            off += 1 << ds_field_len[j];
        }
    }
}

/* Field model: log probability of every row of every spectral field. */
static void spec_logp(const float x[DS_ENC_IN], float lp[DS_ENC_OUT])
{
    float h[DS_ENC_HID];
    int i, k, j, off = 0;

    for (i = 0; i < DS_ENC_HID; i++) {
        float a = ds_enc_b1[i];
        for (k = 0; k < DS_ENC_IN; k++)
            a += ds_enc_w1[i][k] * x[k];
        h[i] = a > 0 ? a : 0;
    }
    for (i = 0; i < DS_ENC_OUT; i++) {
        float a = ds_enc_b2[i];
        for (k = 0; k < DS_ENC_HID; k++)
            a += ds_enc_w2[i][k] * h[k];
        lp[i] = a;
    }
    for (j = 0; j < DS_NFIELDS; j++) {
        int n = 1 << ds_field_len[j];
        float mx = lp[off], z = 0;
        for (i = 1; i < n; i++)
            mx = lp[off + i] > mx ? lp[off + i] : mx;
        for (i = 0; i < n; i++)
            z += expf(lp[off + i] - mx);
        z = mx + logf(z);
        for (i = 0; i < n; i++)
            lp[off + i] -= z;
        off += n;
    }
}

static void put(uint8_t *v, const uint8_t *bits, int n, int x)
{
    int i;
    for (i = 0; i < n; i++)
        v[bits[i]] = (x >> (n - 1 - i)) & 1;
}

/* log2 amplitude of the analysis frame at frequency f (cycles/sample),
 * interpolated between its harmonics. */
static float target_at(const voc_params *p, float f)
{
    float k = f * 2.0f * (float)M_PI / p->w0;
    int n = (int)floorf(k);
    float a, b;
    if (n < 1)
        return log2f(p->amp[1] + 1e-3f);
    if (n >= p->L)
        return log2f(p->amp[p->L] + 1e-3f);
    a = log2f(p->amp[n] + 1e-3f);
    b = log2f(p->amp[n + 1] + 1e-3f);
    return a + (k - n) * (b - a);
}

void voc_dstar_encode(voc_dstar_enc *e, const voc_params *p, uint8_t v[DS_VOICE_BITS])
{
    float t[VOC_MAX_HARM + 1], h[VOC_MAX_HARM + 1], env[DS_NG], shape[DS_NG];
    float f0, mean = 0, tmean = 0, G, best, x[DS_ENC_IN], lp[DS_ENC_OUT], cur[DS_ENC_NG];
    int pat = 0, off[DS_NFIELDS];
    int idx[DS_NFIELDS], b, L, l, j, k, n, pass, nv = 0, vi = 0, gi = 0;
    voc_params out;

    for (l = 1; l <= p->L; l++)
        nv += p->voiced[l];
    /* Pitch: the decoder's curve inverted. Frames with nothing voiced use
     * index 34, D-STAR's "no pitch" value (D19). */
    if (nv == 0 || p->L < 1) {
        b = 34;
    } else {
        b = (int)lrintf(-45.368f * log2f(p->w0 / (2.0f * (float)M_PI)) - 192.126f);
        b = b < 0 ? 0 : b > 119 ? 119 : b;
    }
    f0 = pitch_f0(b, &L);

    /* Target log2 amplitudes at the decoder's harmonics. */
    for (l = 1; l <= L; l++) {
        float f = l * f0;
        if (p->L < 1) {
            t[l] = -10.0f;
            continue;
        }
        t[l] = target_at(p, f);
        mean += t[l];
        t[l] += enc_corr_at(f * VOC_FS);
        tmean += t[l];
    }
    mean /= L;
    tmean /= L;
    for (l = 1; l <= L; l++)
        t[l] -= tmean;

    /* Voicing: the analysis decisions per 500 Hz band (majority of the
     * harmonics), then the index a real encoder sends for that pattern.
     * Matching our decoder's estimated band patterns instead picked
     * indices real encoders hardly use, which a real decoder plays as
     * noise in the upper bands ("muffled", D32). */
    {
        int vb8[8] = { 0 }, nb8[8] = { 0 };
        for (k = 1; k <= p->L; k++) {
            int band = (int)(k * p->w0 / (2.0f * (float)M_PI) * VOC_FS / 500.0f);
            band = band > 7 ? 7 : band;
            vb8[band] += p->voiced[k];
            nb8[band]++;
        }
        for (j = 0; j < 8; j++)
            pat = pat << 1 | (nb8[j] && 2 * vb8[j] >= nb8[j] && nv);
        vi = ds_vuv_enc[pat];
        /* The table sends "only the lowest band voiced" as fully
         * unvoiced, which played 14-27% of clearly periodic frames as a
         * noise puff. Send index 8 (lowest two bands voiced), one real
         * encoders use often, instead. */
        if (vi == 0 && (pat & 0x80))
            vi = 8;
    }

    /* Gain: the decoder sets the mean log2 amplitude to
     * G - log2(L)/2 + 1; the nearest index, mapped to the one a real
     * encoder sends for the same speech (about 4 steps higher, D31). */
    G = mean + 0.5f * log2f((float)L) - 1.0f;
    best = 1e9f;
    for (j = 0; j < 64; j++) {
        float d = fabsf(ds_gain[j] - G);
        if (d < best) {
            best = d;
            gi = j;
        }
    }

    /* Spectral fields. A model fitted to real encoders gives the log
     * probability of each value of each field for this spectrum (D33);
     * matching our decoder alone agreed with real encoders little better
     * than always sending the commonest value, and a real decoder heard
     * that as muffled. Start from the model's choice, then coordinate
     * descent on our decoder's squared log2 error at the harmonics less
     * lambda x log probability (lambda large: the model decides). */
    spec_features(e, p, pat, cur, x);
    spec_logp(x, lp);
    for (j = 0, k = 0; j < DS_NFIELDS; j++) {
        int n_rows = 1 << ds_field_len[j];
        off[j] = k;
        idx[j] = 0;
        for (n = 1; n < n_rows; n++)
            if (lp[k + n] > lp[k + idx[j]])
                idx[j] = n;
        k += n_rows;
    }
    for (pass = 0; pass < 3 && e->lambda < 1e5f; pass++) {
        int changed = 0;
        for (j = 0; j < DS_NFIELDS; j++) {
            int n_rows = 1 << ds_field_len[j], keep = idx[j];
            best = 1e30f;
            for (n = 0; n < n_rows; n++) {
                float err = -e->lambda * lp[off[j] + n];
                idx[j] = n;
                envelope(e->dec.env, idx, env, shape);
                harmonics(shape, f0, L, h);
                for (l = 1; l <= L; l++)
                    err += (h[l] - t[l]) * (h[l] - t[l]);
                if (err < best) {
                    best = err;
                    keep = n;
                }
            }
            changed |= keep != idx[j];
            idx[j] = keep;
        }
        if (!changed && pass > 0)
            break;
    }

    memset(v, 0, DS_VOICE_BITS);
    put(v, pb, 7, b);
    put(v, gb, 6, ds_gain_enc[gi]);
    put(v, vb, 4, vi);
    for (j = 0; j < DS_NFIELDS; j++) {
        put(v, ds_field_bits[j], ds_field_len[j], idx[j]);
        e->prev_idx[j] = idx[j];
    }
    memcpy(e->prev_shape, cur, sizeof(cur));
    e->have_prev = 1;
    /* Run the decoder so its state (envelope, previous voicing) follows. */
    voc_dstar_decode_voice(&e->dec, v, &out);
}

void voc_dstar_pack(const uint8_t v[DS_VOICE_BITS], uint8_t ch[DS_FRAME_BITS])
{
    uint32_t u0 = 0, u1 = 0, c0, c1, p;
    int g, par1 = 0;

    for (g = 0; g < 12; g++) {
        u0 = u0 << 1 | v[g];
        u1 = u1 << 1 | v[12 + g];
    }
    c0 = voc_golay24r_encode(u0);           /* 23 bits + parity */
    c1 = voc_golay23r_encode(u1);
    for (g = 0; g < 23; g++)
        par1 ^= (c1 >> g) & 1;
    memset(ch, 0, DS_FRAME_BITS);
    for (g = 0; g < 12; g++)
        ch[6 * g] = (c0 >> (23 - g)) & 1;
    for (g = 0; g < 11; g++)
        ch[6 * g + 1] = (c0 >> (11 - g)) & 1;
    ch[67] = c0 & 1;
    p = 16 * u0;
    for (g = 0; g < 24; g++) {
        int bit = g < 23 ? (int)((c1 >> (22 - g)) & 1) : par1;
        p = (173 * p + 13849) & 0xFFFF;
        bit ^= p >= 32768;
        if (g < 12)
            ch[6 * g + 2] = (uint8_t)bit;
        else if (g < 23)
            ch[6 * (g - 12) + 3] = (uint8_t)bit;
        else
            ch[69] = (uint8_t)bit;
    }
    for (g = 0; g < 12; g++) {
        ch[6 * g + 4] = v[24 + g];
        ch[6 * g + 5] = v[36 + g];
    }
}
