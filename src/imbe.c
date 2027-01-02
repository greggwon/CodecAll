/*
 * imbe.c - IMBE full-rate (88 bit) frame quantiser, reconstruction and
 * channel coding.
 *
 * Source: TIA-102.BABA (2003), Sections 6 (parameter encoding and
 * decoding, Equations (45)-(80)) and 7 (bit prioritisation, error control
 * coding, bit modulation, interleaving), Tables 3 and 4, Annexes E-H and J
 * (src/imbe_tables.c). Where the standard leaves the encoder free (V/UV
 * band decisions from our per-harmonic voicing, resampling onto the
 * quantised harmonic grid) the choices are ours and marked OURS.
 */
#include "imbe.h"

#include <math.h>
#include <string.h>

#include "fec.h"

#define IM_PI        3.14159265358979f
#define IM_MAG_SCALE 2.0f   /* synthesis amplitude = 2 M (Equation (127)) */
#define IM_MUTE_AFTER 3     /* repeated frames before muting */
#define IM_FLOOR     12.0f  /* OURS: encoder dynamic-range floor, log2 units */

/* Table 3: step size per bit count, in units of sigma. */
static const float hoc_step[11] = {
    0, 1.2f, .85f, .65f, .40f, .28f, .15f, .08f, .04f, .02f, .01f
};
/* Table 4: standard deviation of C(i,k), k = 2..10. */
static const float hoc_sigma[11] = {
    0, 0, .307f, .241f, .207f, .190f, .179f, .173f, .165f, .170f, .170f
};

/* ---- pitch and harmonic counts (Equations (45)-(48), (50)) ------------ */

static float fund_w0(int b0)
{
    return 4.0f * IM_PI / (b0 + 39.5f);
}

static int num_harm(int b0)
{
    return (int)floorf(0.9254f * floorf(IM_PI / fund_w0(b0) + 0.25f));
}

static int num_bands(int L)
{
    return L <= 36 ? (L + 2) / 3 : 12;
}

static int band_of(int l)
{
    return l <= 36 ? (l + 2) / 3 : 12;
}

/* Equation (55). */
static float rho(int L)
{
    return L <= 15 ? 0.4f : L <= 24 ? 0.03f * L - 0.05f : 0.7f;
}

/* Bits of quantizer value b_m, 3 <= m <= L+1 (Annexes F and G). */
static int value_bits(int L, int m)
{
    return m <= 7 ? imbe_gain_bits[L - 9][m - 3] : imbe_hoc_bits[L - 9][m - 8];
}

/* ---- bit prioritisation (Section 7.1) --------------------------------- */

/* For each of the 88 frame bits (u0 MSB first ... u7 LSB), the quantizer
 * value m and bit of it it carries. */
typedef struct {
    uint8_t m, bit;
} bref;

static void bit_map(int L, bref map[VOC_IMBE_BITS])
{
    bref scan[VOC_IMBE_BITS];
    int K = num_bands(L), ns = 0, n = 0, i, r, m;

    /* Figure 22: rows from bit 10 down, b3..b(L+1) left to right. */
    for (r = 10; r >= 0; r--)
        for (m = 3; m <= L + 1; m++)
            if (r < value_bits(L, m)) {
                scan[ns].m = (uint8_t)m;
                scan[ns++].bit = (uint8_t)r;
            }
#define PUT(mm, bb) (map[n].m = (uint8_t)(mm), map[n++].bit = (uint8_t)(bb))
    for (i = 7; i >= 2; i--)
        PUT(0, i);                      /* u0 bits 11-6: b0 bits 7-2 */
    for (i = 5; i >= 3; i--)
        PUT(2, i);                      /* u0 bits 5-3: b2 bits 5-3 */
    for (i = 0; i < 39; i++)
        map[n++] = scan[i];             /* u0 bits 2-0, u1, u2, u3 */
    for (i = K - 1; i >= 0; i--)
        PUT(1, i);                      /* from u4 bit 10: b1 */
    PUT(2, 2);
    PUT(2, 1);
    for (i = 39; i < ns; i++)
        map[n++] = scan[i];             /* ... through u7 bit 4 */
    PUT(2, 0);                          /* u7 bits 3-0 */
    PUT(0, 1);
    PUT(0, 0);
    PUT(L + 2, 0);
#undef PUT
}

void voc_imbe_bit_map(int L, uint8_t m[VOC_IMBE_BITS], uint8_t bit[VOC_IMBE_BITS])
{
    bref map[VOC_IMBE_BITS];
    int i;
    bit_map(L, map);
    for (i = 0; i < VOC_IMBE_BITS; i++) {
        m[i] = map[i].m;
        bit[i] = map[i].bit;
    }
}

/* b0 from the frame alone (u0 bits 11-6, u7 bits 2-1). */
static int frame_b0(const uint8_t *bits)
{
    int b0 = 0, i;
    for (i = 0; i < 6; i++)
        b0 = b0 << 1 | (bits[i] & 1);
    return b0 << 2 | (bits[85] & 1) << 1 | (bits[86] & 1);
}

/* ---- spectral amplitudes (Sections 6.3, 6.4) -------------------------- */

static float prev_lm(const voc_imbe_state *s, int n)
{
    return n < 1 ? 0.0f : n > s->L_prev ? s->lm_prev[s->L_prev] : s->lm_prev[n];
}

/* Prediction from the previous frame, Equations (52)-(57) and (75)-(79):
 * pred[l] is everything in Equation (77) except T(l). */
static void predict(const voc_imbe_state *s, int L, float *pred)
{
    float r = rho(L), mean = 0;
    int l;
    for (l = 1; l <= L; l++) {
        float k = (float)s->L_prev / L * l;
        int kf = (int)floorf(k);
        float d = k - kf;
        pred[l] = (1.0f - d) * prev_lm(s, kf) + d * prev_lm(s, kf + 1);
        mean += pred[l];
    }
    mean /= L;
    for (l = 1; l <= L; l++)
        pred[l] = r * (pred[l] - mean);
}

/* Uniform quantizer of Equations (62)/(63) and its inverse (68)/(71). */
static int quant(float x, float step, int B)
{
    int q, h = 1 << (B - 1);
    if (B == 0)
        return 0;
    q = (int)floorf(x / step);
    return q < -h ? 0 : q >= h ? 2 * h - 1 : q + h;
}

static float dequant(int b, float step, int B)
{
    return B == 0 ? 0.0f : step * (b - (1 << (B - 1)) + 0.5f);
}

/* log2 M(l), 1..L, from the quantizer values (Equations (65)-(77)). */
static void reconstruct(const voc_imbe_state *s, int L, const int *b, float *lm)
{
    const uint8_t *J = imbe_block_len[L - 9];
    float G[7], R[7], pred[VOC_IMBE_LMAX + 1];
    int i, m, k, j, pos = 1, mm = 8;

    G[1] = imbe_gain_levels[b[2] & 63];
    for (m = 3; m <= 7; m++)
        G[m - 1] = dequant(b[m], imbe_gain_step[L - 9][m - 3], value_bits(L, m));
    for (i = 1; i <= 6; i++) {
        R[i] = 0;
        for (m = 1; m <= 6; m++)
            R[i] += (m == 1 ? 1.0f : 2.0f) * G[m] *
                    cosf(IM_PI * (m - 1) * (i - 0.5f) / 6.0f);
    }
    predict(s, L, pred);
    for (i = 1; i <= 6; i++) {
        float C[11] = {0}; /* every block has n >= 1; zeroed to keep GCC quiet */
        int n = J[i - 1];
        C[1] = R[i];
        for (k = 2; k <= n; k++, mm++) {
            int B = value_bits(L, mm);
            C[k] = dequant(b[mm], hoc_step[B] * hoc_sigma[k], B);
        }
        for (j = 1; j <= n; j++, pos++) {
            float c = 0;
            for (k = 1; k <= n; k++)
                c += (k == 1 ? 1.0f : 2.0f) * C[k] *
                     cosf(IM_PI * (k - 1) * (j - 0.5f) / n);
            lm[pos] = c + pred[pos];
        }
    }
}

static void remember(voc_imbe_state *s, int L, const float *lm)
{
    memcpy(&s->lm_prev[1], &lm[1], sizeof(float) * L);
    s->lm_prev[0] = 0.0f;
    s->L_prev = L;
}

void voc_imbe_init(voc_imbe_state *s)
{
    memset(s, 0, sizeof(*s));
    s->L_prev = 30;                     /* log2 M(-1) = 0, i.e. M = 1 */
    s->sync = 1;                        /* first frame sends 0 */
}

/* ---- encoder ---------------------------------------------------------- */

/* OURS: of the pitch indices next to Equation (45)'s, the one whose
 * harmonics land closest to the strong input harmonics (energy-weighted
 * distance in harmonic spacings). Equation (45)'s own index wins ties. A
 * tone then sits on a harmonic instead of between two. */
static int best_b0(const voc_params *in, int b0)
{
    float best = 1e30f;
    int pick = b0, c, l;
    for (c = b0 - 2; c <= b0 + 2; c++) {
        float w, cost = 0;
        if (c < 0 || c > 207)
            continue;
        w = fund_w0(c);
        for (l = 1; l <= in->L; l++) {
            float x = l * in->w0 / w, d = x - floorf(x + 0.5f);
            if (x > num_harm(c) + 0.5f)
                d = 0.5f;               /* above the coded band */
            cost += in->amp[l] * in->amp[l] * d * d;
        }
        if (cost < best * 0.98f || (c == b0 && cost <= best)) {
            best = cost;
            pick = c;
        }
    }
    return pick;
}

void voc_imbe_encode(voc_imbe_state *s, const voc_params *in,
                     uint8_t bits[VOC_IMBE_BITS])
{
    bref map[VOC_IMBE_BITS];
    int b[VOC_IMBE_LMAX + 3] = { 0 };
    float lm[VOC_IMBE_LMAX + 1], pred[VOC_IMBE_LMAX + 1], T[VOC_IMBE_LMAX + 1];
    float vener[13] = { 0 }, vvoi[13] = { 0 }, G[7], R[7], w0, mx = -1e9f;
    const uint8_t *J;
    int b0, L, K, l, k, i, m, pos, mm;

    /* Equation (45), then magnitudes and voicing resampled onto the
     * quantised harmonic grid (OURS). */
    b0 = (int)floorf(4.0f * IM_PI / (in->w0 > 0 ? in->w0 : 0.1f) - 39.0f);
    b0 = b0 < 0 ? 0 : b0 > 207 ? 207 : b0;
    b0 = best_b0(in, b0);
    w0 = fund_w0(b0);
    L = num_harm(b0);
    K = num_bands(L);
    for (l = 1; l <= L; l++) {
        float x = l * w0 / in->w0, a, c, d;
        int n = (int)floorf(x), nv = (int)lrintf(x);
        d = x - n;
        a = n < 1 ? in->amp[1] : n > in->L ? 0.0f : in->amp[n];
        c = n + 1 > in->L ? 0.0f : in->amp[n + 1 < 1 ? 1 : n + 1];
        a = log2f(a > 1.0f ? a : 1.0f);
        c = log2f(c > 1.0f ? c : 1.0f);
        lm[l] = (1.0f - d) * a + d * c - log2f(IM_MAG_SCALE);
        nv = nv < 1 ? 1 : nv > in->L ? in->L : nv;
        vener[band_of(l)] += exp2f(2.0f * lm[l]);
        if (in->voiced[nv])
            vvoi[band_of(l)] += exp2f(2.0f * lm[l]);
        if (lm[l] > mx)
            mx = lm[l];
    }
    for (l = 1; l <= L; l++)
        if (lm[l] < mx - IM_FLOOR)
            lm[l] = mx - IM_FLOOR;

    /* Equation (49): a band is voiced when most of its energy is (OURS). */
    b[0] = b0;
    for (k = 1; k <= K; k++)
        b[1] = b[1] << 1 | (vener[k] > 0 && 2.0f * vvoi[k] >= vener[k]);

    /* Prediction residuals, six blocks, DCTs (Equations (52)-(61)). */
    predict(s, L, pred);
    for (l = 1; l <= L; l++)
        T[l] = lm[l] - pred[l];
    J = imbe_block_len[L - 9];
    pos = 1;
    mm = 8;
    for (i = 1; i <= 6; i++) {
        float C[11] = {0}; /* every block has n >= 1; zeroed to keep GCC quiet */
        int n = J[i - 1], j;
        for (k = 1; k <= n; k++) {
            C[k] = 0;
            for (j = 1; j <= n; j++)
                C[k] += T[pos + j - 1] * cosf(IM_PI * (k - 1) * (j - 0.5f) / n);
            C[k] /= n;
        }
        pos += n;
        R[i] = C[1];
        for (k = 2; k <= n; k++, mm++) {
            int B = value_bits(L, mm);
            b[mm] = quant(C[k], hoc_step[B] * hoc_sigma[k], B);
        }
    }
    for (m = 1; m <= 6; m++) {
        G[m] = 0;
        for (i = 1; i <= 6; i++)
            G[m] += R[i] * cosf(IM_PI * (m - 1) * (i - 0.5f) / 6.0f);
        G[m] /= 6.0f;
    }
    {
        float be = 1e30f;
        for (i = 0; i < 64; i++)
            if (fabsf(G[1] - imbe_gain_levels[i]) < be) {
                be = fabsf(G[1] - imbe_gain_levels[i]);
                b[2] = i;
            }
    }
    for (m = 3; m <= 7; m++)
        b[m] = quant(G[m - 1], imbe_gain_step[L - 9][m - 3], value_bits(L, m));

    /* Equation (80). */
    b[L + 2] = !s->sync;
    s->sync = b[L + 2];

    /* Keep the encoder's prediction memory identical to the decoder's. */
    reconstruct(s, L, b, lm);
    remember(s, L, lm);

    bit_map(L, map);
    for (i = 0; i < VOC_IMBE_BITS; i++)
        bits[i] = (uint8_t)(b[map[i].m] >> map[i].bit & 1);
}

/* ---- decoder ---------------------------------------------------------- */

int voc_imbe_decode(voc_imbe_state *s, const uint8_t bits[VOC_IMBE_BITS],
                    voc_params *p)
{
    bref map[VOC_IMBE_BITS];
    int b[VOC_IMBE_LMAX + 3] = { 0 };
    float lm[VOC_IMBE_LMAX + 1];
    int b0 = frame_b0(bits), L, K, l, i;

    if (b0 > 207) {                     /* reserved (Section 6.1) */
        voc_imbe_conceal(s, p);
        return -1;
    }
    L = num_harm(b0);
    K = num_bands(L);
    bit_map(L, map);
    for (i = 0; i < VOC_IMBE_BITS; i++)
        b[map[i].m] |= (bits[i] & 1) << map[i].bit;

    reconstruct(s, L, b, lm);
    remember(s, L, lm);
    s->sync = b[L + 2];

    memset(p, 0, sizeof(*p));
    p->w0 = fund_w0(b0);
    p->L = L;
    for (l = 1; l <= L; l++) {
        p->amp[l] = IM_MAG_SCALE * exp2f(lm[l]);
        p->voiced[l] = (uint8_t)(b[1] >> (K - band_of(l)) & 1);
    }
    s->last = *p;
    s->nbad = 0;
    return 0;
}

/* Frame repeat with fade, then mute. */
void voc_imbe_conceal(voc_imbe_state *s, voc_params *p)
{
    float g;
    int l;
    s->nbad++;
    *p = s->last;
    g = s->nbad > IM_MUTE_AFTER ? 0.0f : exp2f(-0.5f * s->nbad);
    for (l = 1; l <= p->L; l++)
        p->amp[l] *= g;
}

/* ---- channel frame (Sections 7.3-7.5) --------------------------------- */

static const int u_len[8] = { 12, 12, 12, 12, 11, 11, 11, 7 };
static const int c_len[8] = { 23, 23, 23, 23, 15, 15, 15, 7 };

/* g_H: parity of each data bit, data MSB first. */
static const uint8_t ham_parity[11] = {
    0xF, 0xE, 0xD, 0xC, 0xB, 0xA, 0x9, 0x7, 0x6, 0x5, 0x3
};

static uint32_t ham_encode(uint32_t d)
{
    uint32_t p = 0;
    int i;
    for (i = 0; i < 11; i++)
        if (d >> (10 - i) & 1)
            p ^= ham_parity[i];
    return d << 4 | p;
}

static uint32_t ham_decode(uint32_t cw, int *nerr)
{
    uint32_t d = cw >> 4, syn = (ham_encode(d) ^ cw) & 0xF;
    int i;
    *nerr = syn != 0;
    for (i = 0; i < 11; i++)
        if (syn == ham_parity[i])
            return d ^ 1u << (10 - i);
    return d;                           /* clean, or a parity bit was hit */
}

/* Equations (84)-(93): m1..m6 from u0, MSB first. */
static void modulation(uint32_t u0, uint32_t m[8])
{
    uint32_t pr = 16u * u0;
    int j, i;
    m[0] = m[7] = 0;
    for (j = 1; j <= 6; j++) {
        m[j] = 0;
        for (i = 0; i < c_len[j]; i++) {
            pr = (173u * pr + 13849u) & 0xFFFF;
            m[j] = m[j] << 1 | pr >> 15;
        }
    }
}

static uint32_t take(const uint8_t *bits, int pos, int n)
{
    uint32_t v = 0;
    while (n--)
        v = v << 1 | (bits[pos++] & 1);
    return v;
}

void voc_imbe_fec_encode(const uint8_t u[VOC_IMBE_BITS],
                         uint8_t ch[VOC_IMBE_CH_BITS])
{
    uint32_t uv[8], c[8], m[8];
    int j, pos = 0, s;
    for (j = 0; j < 8; j++) {
        uv[j] = take(u, pos, u_len[j]);
        pos += u_len[j];
    }
    modulation(uv[0], m);
    for (j = 0; j < 8; j++) {
        uint32_t v = j < 4 ? voc_golay23r_encode(uv[j]) : j < 7 ? ham_encode(uv[j]) : uv[j];
        c[j] = v ^ m[j];
    }
    for (s = 0; s < 72; s++) {
        int a = imbe_interleave[s][0], b = imbe_interleave[s][1];
        ch[2 * s] = (uint8_t)(c[a >> 5] >> (a & 31) & 1);
        ch[2 * s + 1] = (uint8_t)(c[b >> 5] >> (b & 31) & 1);
    }
}

int voc_imbe_fec_decode(const uint8_t ch[VOC_IMBE_CH_BITS],
                        uint8_t u[VOC_IMBE_BITS], int *e0)
{
    uint32_t c[8] = { 0 }, m[8], uv[8];
    int j, s, e, total = 0, pos = 0, i;
    for (s = 0; s < 72; s++) {
        int a = imbe_interleave[s][0], b = imbe_interleave[s][1];
        c[a >> 5] |= (uint32_t)(ch[2 * s] & 1) << (a & 31);
        c[b >> 5] |= (uint32_t)(ch[2 * s + 1] & 1) << (b & 31);
    }
    uv[0] = voc_golay23r_decode(c[0], &e);
    *e0 = e;
    total += e;
    modulation(uv[0], m);
    for (j = 1; j < 8; j++) {
        uint32_t v = c[j] ^ m[j];
        if (j < 4)
            uv[j] = voc_golay23r_decode(v, &e);
        else if (j < 7)
            uv[j] = ham_decode(v, &e);
        else
            uv[j] = v, e = 0;
        total += e;
    }
    for (j = 0; j < 8; j++)
        for (i = u_len[j] - 1; i >= 0; i--)
            u[pos++] = (uint8_t)(uv[j] >> i & 1);
    return total;
}
