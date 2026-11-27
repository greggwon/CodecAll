/*
 * gsm610.c - GSM 06.10 full-rate RPE-LTP codec, transcribed from the
 * fixed point description of ETSI EN 300 961 V8.1.1 clause 5. Procedure
 * numbers and variable names follow the standard (x' is xp, x'' xpp).
 * Every operation is the standard's 16/32-bit arithmetic, so the output
 * is bit-exact with the digital test sequences (tests/test_gsm.c).
 */
#include "gsm610.h"

#include <string.h>

typedef int16_t word;
typedef int32_t longword;

/* 5.1 arithmetic operations. */

static word sat(longword x)
{
    return x > 32767 ? 32767 : x < -32768 ? -32768 : (word)x;
}

static word add(word a, word b) { return sat((longword)a + b); }
static word sub(word a, word b) { return sat((longword)a - b); }

static word mult(word a, word b)
{
    if (a == -32768 && b == -32768)
        return 32767;
    return (word)(((longword)a * b) >> 15);
}

static word mult_r(word a, word b)
{
    if (a == -32768 && b == -32768)
        return 32767;
    return (word)(((longword)a * b + 16384) >> 15);
}

static word abs_s(word a)
{
    return a == -32768 ? 32767 : a < 0 ? -a : a;
}

static longword L_mult(word a, word b)
{
    return ((longword)a * b) << 1;
}

static longword L_add(longword a, longword b)
{
    int64_t s = (int64_t)a + b;
    return s > 2147483647 ? 2147483647 : s < -2147483647 - 1 ? -2147483647 - 1 : (longword)s;
}

static longword L_sub(longword a, longword b)
{
    int64_t s = (int64_t)a - b;
    return s > 2147483647 ? 2147483647 : s < -2147483647 - 1 ? -2147483647 - 1 : (longword)s;
}

/* Left shifts needed to bring L into [2^30, 2^31) or [-2^31, -2^30). */
static word norm(longword L)
{
    word n = 0;
    if (L == 0)
        return 0;
    if (L < 0) {
        if (L == -2147483647 - 1)
            return 0;
        L = ~L;
    }
    while (L < 0x40000000) {
        L <<= 1;
        n++;
    }
    return n;
}

/* 16-bit shifts; a negative count shifts the other way. */
static word shl(word a, int n)
{
    return n >= 0 ? (word)(a << n) : (word)(a >> -n);
}

static word shr(word a, int n)
{
    return n >= 0 ? (word)(a >> n) : (word)(a << -n);
}

/* 5.2.5 note: fractional division, 0 < num <= denum. */
static word div_s(word num, word denum)
{
    longword L_num = num, L_denum = denum;
    word d = 0;
    int k;
    if (num == denum)
        return 32767;
    for (k = 0; k <= 14; k++) {
        d = (word)(d << 1);
        L_num <<= 1;
        if (L_num >= L_denum) {
            L_num = L_sub(L_num, L_denum);
            d = add(d, 1);
        }
    }
    return d;
}

/* 5.4 tables, index 1..8 for the LAR tables. */
static const word A[9]     = { 0, 20480, 20480, 20480, 20480, 13964, 15360, 8534, 9036 };
static const word B[9]     = { 0, 0, 0, 2048, -2560, 94, -1792, -341, -1144 };
static const word MIC[9]   = { 0, -32, -32, -16, -16, -8, -8, -4, -4 };
static const word MAC[9]   = { 0, 31, 31, 15, 15, 7, 7, 3, 3 };
static const word INVA[9]  = { 0, 13107, 13107, 13107, 13107, 19223, 17476, 31454, 29708 };
static const word DLB[4]   = { 6554, 16384, 26214, 32767 };
static const word QLB[4]   = { 3277, 11469, 21299, 32767 };
static const word H[11]    = { -134, -374, 0, 2054, 5741, 8192, 5741, 2054, 0, -374, -134 };
static const word NRFAC[8] = { 29128, 26215, 23832, 21846, 20165, 18725, 17476, 16384 };
static const word FAC[8]   = { 18431, 20479, 22527, 24575, 26623, 28671, 30719, 32767 };

/* Bits per parameter, Table 1.1 order. */
static const uint8_t par_bits[VOC_GSM_PARAMS] = {
    6, 6, 5, 5, 4, 4, 3, 3,
    7, 2, 2, 6, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
    7, 2, 2, 6, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
    7, 2, 2, 6, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
    7, 2, 2, 6, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
};

/* Interpolation segments of 5.2.9.1. */
static const int k_start[4] = { 0, 13, 27, 40 };
static const int k_end[4]   = { 12, 26, 39, 159 };

void voc_gsm_enc_init(voc_gsm_enc *s)
{
    memset(s, 0, sizeof(*s));
}

void voc_gsm_dec_init(voc_gsm_dec *s)
{
    memset(s, 0, sizeof(*s));
    s->nrp = 40;
}

/* 5.2.8: LARpp[1..8] from LARc[1..8] (coded, MIC removed). */
static void decode_lar(const word *LARc, word *LARpp)
{
    int i;
    for (i = 1; i <= 8; i++) {
        word temp1 = (word)(add(LARc[i], MIC[i]) << 10);
        word temp2 = (word)(B[i] << 1);
        temp1 = sub(temp1, temp2);
        temp1 = mult_r(INVA[i], temp1);
        LARpp[i] = add(temp1, temp1);
    }
}

/* 5.2.9.1 and 5.2.9.2: rp[1..8] for interpolation segment seg. */
static void interpolate_rp(const word *prev, const word *cur, int seg, word *rp)
{
    int i;
    for (i = 1; i <= 8; i++) {
        word LARp, temp;
        switch (seg) {
        case 0:
            LARp = add(prev[i] >> 2, cur[i] >> 2);
            LARp = add(LARp, prev[i] >> 1);
            break;
        case 1:
            LARp = add(prev[i] >> 1, cur[i] >> 1);
            break;
        case 2:
            LARp = add(prev[i] >> 2, cur[i] >> 2);
            LARp = add(LARp, cur[i] >> 1);
            break;
        default:
            LARp = cur[i];
            break;
        }
        temp = abs_s(LARp);
        if (temp < 11059)
            temp = (word)(temp << 1);
        else if (temp < 20070)
            temp = add(temp, 11059);
        else
            temp = add(temp >> 2, 26112);
        rp[i] = LARp < 0 ? sub(0, temp) : temp;
    }
}

/* 5.2.15 (second part): exponent and mantissa of xmaxc. */
static void xmaxc_exp_mant(word xmaxc, word *exp_out, word *mant_out)
{
    word exp = 0, mant;
    if (xmaxc > 15)
        exp = sub(xmaxc >> 3, 1);
    mant = sub(xmaxc, (word)(exp << 3));
    if (mant == 0) {
        exp = -4;
        mant = 15;
    } else {
        int itest = 0, i;
        for (i = 0; i <= 2; i++) {
            if (mant > 7)
                itest = 1;
            if (itest == 0) {
                mant = add((word)(mant << 1), 1);
                exp = sub(exp, 1);
            }
        }
    }
    *mant_out = sub(mant, 8);
    *exp_out = exp;
}

/* 5.2.16 and 5.2.17: ep[0..39] from Mc, xMc[0..12], exp, mant. */
static void rpe_decode(word Mc, const word *xMc, word exp, word mant, word *ep)
{
    word temp1 = FAC[mant];
    word temp2 = sub(6, exp);
    word temp3 = shl(1, sub(temp2, 1));
    int i;
    memset(ep, 0, 40 * sizeof(word));
    for (i = 0; i <= 12; i++) {
        word temp = sub((word)(xMc[i] << 1), 7);
        temp = (word)(temp << 12);
        temp = mult_r(temp1, temp);
        temp = add(temp, temp3);
        ep[Mc + 3 * i] = shr(temp, temp2);
    }
}

void voc_gsm_encode(voc_gsm_enc *st, const int16_t pcm[160], int16_t par[VOC_GSM_PARAMS])
{
    word so[160], s[160], d[160];
    longword L_ACF[9];
    word r[9], LAR[9], LARpp[9], rp[9];
    word *LARc = par - 1;           /* LARc[1..8] = par[0..7] */
    word smax = 0, scalauto;
    int k, i, n, seg, j;

    /* 5.2.1, 5.2.2 */
    for (k = 0; k < 160; k++) {
        word s1, msp, lsp, temp;
        longword L_s2;
        so[k] = (word)((pcm[k] >> 3) << 2);
        s1 = sub(so[k], st->z1);
        st->z1 = so[k];
        L_s2 = (longword)s1 << 15;
        msp = (word)(st->L_z2 >> 15);
        lsp = (word)L_sub(st->L_z2, (longword)msp << 15);
        temp = mult_r(lsp, 32735);
        L_s2 = L_add(L_s2, temp);
        st->L_z2 = L_add(L_mult(msp, 32735) >> 1, L_s2);
        so[k] = (word)(L_add(st->L_z2, 16384) >> 15);
    }

    /* 5.2.3 */
    for (k = 0; k < 160; k++) {
        s[k] = add(so[k], mult_r(st->mp, -28180));
        st->mp = so[k];
    }

    /* 5.2.4 */
    for (k = 0; k < 160; k++) {
        word temp = abs_s(s[k]);
        if (temp > smax)
            smax = temp;
    }
    scalauto = smax == 0 ? 0 : sub(4, norm((longword)smax << 16));
    if (scalauto > 0) {
        word temp = (word)(16384 >> sub(scalauto, 1));
        for (k = 0; k < 160; k++)
            s[k] = mult_r(s[k], temp);
    }
    for (k = 0; k <= 8; k++) {
        L_ACF[k] = 0;
        for (i = k; i < 160; i++)
            L_ACF[k] = L_add(L_ACF[k], L_mult(s[i], s[i - k]));
    }
    if (scalauto > 0)
        for (k = 0; k < 160; k++)
            s[k] = (word)(s[k] << scalauto);

    /* 5.2.5 */
    if (L_ACF[0] == 0) {
        for (i = 1; i <= 8; i++)
            r[i] = 0;
    } else {
        word ACF[9], P[9], K[9];
        word temp = norm(L_ACF[0]);
        for (k = 0; k <= 8; k++)
            ACF[k] = (word)((L_ACF[k] << temp) >> 16);
        for (i = 1; i <= 7; i++)
            K[9 - i] = ACF[i];
        for (i = 0; i <= 8; i++)
            P[i] = ACF[i];
        for (n = 1; n <= 8; n++) {
            int m;
            if (P[0] < abs_s(P[1])) {
                for (i = n; i <= 8; i++)
                    r[i] = 0;
                break;
            }
            r[n] = div_s(abs_s(P[1]), P[0]);
            if (P[1] > 0)
                r[n] = sub(0, r[n]);
            if (n == 8)
                break;
            P[0] = add(P[0], mult_r(P[1], r[n]));
            for (m = 1; m <= 8 - n; m++) {
                P[m] = add(P[m + 1], mult_r(K[9 - m], r[n]));
                K[9 - m] = add(K[9 - m], mult_r(P[m + 1], r[n]));
            }
        }
    }

    /* 5.2.6 */
    for (i = 1; i <= 8; i++) {
        word temp = abs_s(r[i]);
        if (temp < 22118)
            temp = temp >> 1;
        else if (temp < 31130)
            temp = sub(temp, 11059);
        else
            temp = (word)(sub(temp, 26112) << 2);
        LAR[i] = r[i] < 0 ? sub(0, temp) : temp;
    }

    /* 5.2.7 */
    for (i = 1; i <= 8; i++) {
        word temp = mult(A[i], LAR[i]);
        temp = add(temp, B[i]);
        temp = add(temp, 256);
        LARc[i] = temp >> 9;
        if (LARc[i] > MAC[i])
            LARc[i] = MAC[i];
        if (LARc[i] < MIC[i])
            LARc[i] = MIC[i];
        LARc[i] = sub(LARc[i], MIC[i]);
    }

    /* 5.2.8 - 5.2.10 */
    decode_lar(LARc, LARpp);
    for (seg = 0; seg < 4; seg++) {
        interpolate_rp(st->LARpp_prev, LARpp, seg, rp);
        for (k = k_start[seg]; k <= k_end[seg]; k++) {
            word di = s[k], sav = di;
            for (i = 1; i <= 8; i++) {
                word temp = add(st->u[i - 1], mult_r(rp[i], di));
                di = add(di, mult_r(rp[i], st->u[i - 1]));
                st->u[i - 1] = sav;
                sav = temp;
            }
            d[k] = di;
        }
    }
    memcpy(st->LARpp_prev, LARpp, sizeof(LARpp));

    /* 5.2.11 - 5.2.18, per sub-segment. */
    for (j = 0; j < 4; j++) {
        word *dj = d + 40 * j, *p = par + 8 + 17 * j;
        word wt[50], dpp[40], e[40], x[40], xM[13], xMc[13], ep[40];
        word dmax = 0, temp, scal, Nc, bc, Mc, xmax, xmaxc, exp, mant, itest;
        longword L_max, L_power, EM;
        int lambda, m;
        #define DP(idx) st->dp[120 + (idx)]

        /* 5.2.11 */
        for (k = 0; k < 40; k++) {
            temp = abs_s(dj[k]);
            if (temp > dmax)
                dmax = temp;
        }
        temp = 0;
        if (dmax == 0)
            scal = 0;
        else {
            temp = norm((longword)dmax << 16);
            scal = temp > 6 ? 0 : sub(6, temp);
        }
        for (k = 0; k < 40; k++)
            wt[k] = dj[k] >> scal;
        L_max = 0;
        Nc = 40;
        for (lambda = 40; lambda <= 120; lambda++) {
            longword L_result = 0;
            for (k = 0; k < 40; k++)
                L_result = L_add(L_mult(wt[k], DP(k - lambda)), L_result);
            if (L_result > L_max) {
                Nc = (word)lambda;
                L_max = L_result;
            }
        }
        L_max = L_max >> sub(6, scal);
        for (k = 0; k < 40; k++)
            wt[k] = DP(k - Nc) >> 3;
        L_power = 0;
        for (k = 0; k < 40; k++)
            L_power = L_add(L_mult(wt[k], wt[k]), L_power);
        if (L_max <= 0)
            bc = 0;
        else if (L_max >= L_power)
            bc = 3;
        else {
            word R, S;
            temp = norm(L_power);
            R = (word)((L_max << temp) >> 16);
            S = (word)((L_power << temp) >> 16);
            for (bc = 0; bc <= 2; bc++)
                if (R <= mult(S, DLB[bc]))
                    break;
        }

        /* 5.2.12 */
        for (k = 0; k < 40; k++) {
            dpp[k] = mult_r(QLB[bc], DP(k - Nc));
            e[k] = sub(dj[k], dpp[k]);
        }

        /* 5.2.13 */
        for (k = 0; k < 5; k++)
            wt[k] = 0;
        for (k = 5; k < 45; k++)
            wt[k] = e[k - 5];
        for (k = 45; k < 50; k++)
            wt[k] = 0;
        for (k = 0; k < 40; k++) {
            longword L_result = 8192;
            for (i = 0; i <= 10; i++)
                L_result = L_add(L_result, L_mult(wt[k + i], H[i]));
            L_result = L_add(L_result, L_result);
            L_result = L_add(L_result, L_result);
            x[k] = (word)(L_result >> 16);
        }

        /* 5.2.14 */
        EM = 0;
        Mc = 0;
        for (m = 0; m <= 3; m++) {
            longword L_result = 0;
            for (i = 0; i <= 12; i++) {
                word temp1 = x[m + 3 * i] >> 2;
                L_result = L_add(L_mult(temp1, temp1), L_result);
            }
            if (L_result > EM) {
                Mc = (word)m;
                EM = L_result;
            }
        }
        for (i = 0; i <= 12; i++)
            xM[i] = x[Mc + 3 * i];

        /* 5.2.15 */
        xmax = 0;
        for (i = 0; i <= 12; i++) {
            temp = abs_s(xM[i]);
            if (temp > xmax)
                xmax = temp;
        }
        exp = 0;
        temp = xmax >> 9;
        itest = 0;
        for (i = 0; i <= 5; i++) {
            if (temp <= 0)
                itest = 1;
            temp = temp >> 1;
            if (itest == 0)
                exp = add(exp, 1);
        }
        temp = add(exp, 5);
        xmaxc = add(xmax >> temp, (word)(exp << 3));
        xmaxc_exp_mant(xmaxc, &exp, &mant);
        {
            word temp1 = sub(6, exp), temp2 = NRFAC[mant];
            for (i = 0; i <= 12; i++) {
                temp = shl(xM[i], temp1);
                temp = mult(temp, temp2);
                xMc[i] = add(temp >> 12, 4);
            }
        }

        /* 5.2.16, 5.2.17 */
        rpe_decode(Mc, xMc, exp, mant, ep);

        /* 5.2.18 */
        for (k = 0; k < 80; k++)
            DP(-120 + k) = DP(-80 + k);
        for (k = 0; k < 40; k++)
            DP(-40 + k) = add(ep[k], dpp[k]);
        #undef DP

        p[0] = Nc;
        p[1] = bc;
        p[2] = Mc;
        p[3] = xmaxc;
        for (i = 0; i <= 12; i++)
            p[4 + i] = xMc[i];
    }
}

void voc_gsm_decode(voc_gsm_dec *st, const int16_t par[VOC_GSM_PARAMS], int16_t pcm[160])
{
    word wt[160], LARpp[9], rrp[9], LARcr[9];
    int j, k, i, seg;

    /* Only the valid bits of each parameter are used (5.1). */
    for (i = 0; i < VOC_GSM_PARAMS; i++)
        st->last[i] = par[i] & ((1 << par_bits[i]) - 1);
    st->nbad = 0;
    par = st->last;

    /* 5.3.1, 5.3.2, per sub-segment. */
    for (j = 0; j < 4; j++) {
        const word *p = par + 8 + 17 * j;
        word erp[40], exp, mant, Nr, brp;
        word *drp = wt + 40 * j;
        #define DRP(idx) ((idx) < 0 ? st->drp[120 + (idx)] : drp[idx])

        xmaxc_exp_mant(p[3], &exp, &mant);
        rpe_decode(p[2], p + 4, exp, mant, erp);

        Nr = p[0];
        if (Nr < 40 || Nr > 120)
            Nr = st->nrp;
        st->nrp = Nr;
        brp = QLB[p[1]];
        for (k = 0; k < 40; k++) {
            word drpp = mult_r(brp, DRP(k - Nr));
            drp[k] = add(erp[k], drpp);
        }
        #undef DRP
        /* drp[-120..-1] <- drp[-80..39] */
        memmove(st->drp, st->drp + 40, 80 * sizeof(word));
        memcpy(st->drp + 80, drp, 40 * sizeof(word));
    }

    /* 5.3.3, 5.3.4 */
    for (i = 1; i <= 8; i++)
        LARcr[i] = par[i - 1];
    decode_lar(LARcr, LARpp);
    for (seg = 0; seg < 4; seg++) {
        interpolate_rp(st->LARpp_prev, LARpp, seg, rrp);
        for (k = k_start[seg]; k <= k_end[seg]; k++) {
            word sri = wt[k];
            for (i = 1; i <= 8; i++) {
                sri = sub(sri, mult_r(rrp[9 - i], st->v[8 - i]));
                st->v[9 - i] = add(st->v[8 - i], mult_r(rrp[9 - i], sri));
            }
            wt[k] = sri;
            st->v[0] = sri;
        }
    }
    memcpy(st->LARpp_prev, LARpp, sizeof(LARpp));

    /* 5.3.5 - 5.3.7 */
    for (k = 0; k < 160; k++) {
        word temp = add(wt[k], mult_r(st->msr, 28180));
        st->msr = temp;
        temp = add(temp, temp);
        pcm[k] = (word)((temp >> 3) << 3);
    }
}

void voc_gsm_conceal(voc_gsm_dec *st, int16_t pcm[160])
{
    int16_t par[VOC_GSM_PARAMS];
    int j, nbad = st->nbad + 1;
    memcpy(par, st->last, sizeof(par));
    /* Repeat twice, then lower each block amplitude by one octave (8
     * xmaxc steps) per frame. */
    if (nbad > 2)
        for (j = 0; j < 4; j++) {
            int x = par[8 + 17 * j + 3] - 8;
            par[8 + 17 * j + 3] = (int16_t)(x < 0 ? 0 : x);
        }
    voc_gsm_decode(st, par, pcm);
    memcpy(st->last, par, sizeof(par));
    st->nbad = nbad;
}

void voc_gsm_pack(const int16_t par[VOC_GSM_PARAMS], uint8_t bits[VOC_GSM_BITS])
{
    int i, b, n = 0;
    bits[n++] = 1;
    bits[n++] = 1;
    bits[n++] = 0;
    bits[n++] = 1;
    for (i = 0; i < VOC_GSM_PARAMS; i++)
        for (b = par_bits[i] - 1; b >= 0; b--)
            bits[n++] = (par[i] >> b) & 1;
}

int voc_gsm_unpack(const uint8_t bits[VOC_GSM_BITS], int16_t par[VOC_GSM_PARAMS])
{
    int i, b, n = 4;
    for (i = 0; i < VOC_GSM_PARAMS; i++) {
        int v = 0;
        for (b = 0; b < par_bits[i]; b++)
            v = v << 1 | (bits[n++] & 1);
        par[i] = (int16_t)v;
    }
    return bits[0] == 1 && bits[1] == 1 && bits[2] == 0 && bits[3] == 1 ? 0 : -1;
}
