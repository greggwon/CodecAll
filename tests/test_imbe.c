/*
 * test_imbe.c - IMBE full-rate (TIA-102.BABA) frame checks:
 *   1. the Golay (23,12) code is the one of the standard's g_G matrix
 *   2. channel coding round-trips with 3 errors per Golay word and 1 per
 *      Hamming word, and counts them
 *   3. every bit map assigns each quantizer bit exactly once; for L = 16
 *      it matches the standard's example (Tables 8-10) when the local
 *      extract refs/tia/imbe_l16_map.txt is present
 *   4. encoder and decoder stay in lock-step frame after frame
 *   5. random frames never crash and decode to sane parameters
 */
#include "voc.h"
#include "imbe.h"
#include "fec.h"

#include <math.h>
#include <stdio.h>
#include <string.h>

static uint32_t rng = 1;
static uint32_t rnd(void)
{
    rng ^= rng << 13;
    rng ^= rng >> 17;
    rng ^= rng << 5;
    return rng;
}

static int fails;
#define CHECK(c, ...) do { if (!(c)) { printf("FAIL: " __VA_ARGS__); printf("\n"); fails++; } } while (0)

/* Parity columns of g_G, data MSB first (Section 7.3). */
static const uint16_t golay_rows[12] = {
    0x63A, 0x31D, 0x7B4, 0x3DA, 0x1ED, 0x6CC,
    0x366, 0x1B3, 0x6E3, 0x54B, 0x49F, 0x475
};

static void test_golay(void)
{
    int i;
    for (i = 0; i < 12; i++) {
        uint32_t d = 1u << (11 - i);
        CHECK(voc_golay23r_encode(d) == (d << 11 | golay_rows[i]), "g_G row %d", i);
    }
}

/* Channel position of bit n of code vector j. */
static int ch_pos(int j, int n)
{
    int s, h;
    for (s = 0; s < 72; s++)
        for (h = 0; h < 2; h++)
            if (imbe_interleave[s][h] == j * 32 + n)
                return 2 * s + h;
    return -1;
}

static void test_fec(void)
{
    static const int clen[8] = { 23, 23, 23, 23, 15, 15, 15, 7 };
    int t;
    for (t = 0; t < 2000; t++) {
        uint8_t u[VOC_IMBE_BITS], ch[VOC_IMBE_CH_BITS], out[VOC_IMBE_BITS];
        int i, j, e0, et, want = 0;
        for (i = 0; i < VOC_IMBE_BITS; i++)
            u[i] = rnd() & 1;
        voc_imbe_fec_encode(u, ch);
        for (j = 0; j < 7; j++) {
            int n = t % 2 ? (j < 4 ? 3 : 1) : (int)(rnd() % (j < 4 ? 4 : 2)), k;
            int used[23] = { 0 };
            for (k = 0; k < n; k++) {
                int b;
                do
                    b = rnd() % clen[j];
                while (used[b]);
                used[b] = 1;
                ch[ch_pos(j, b)] ^= 1;
            }
            want += n;
        }
        et = voc_imbe_fec_decode(ch, out, &e0);
        CHECK(!memcmp(u, out, sizeof(u)), "fec round trip %d", t);
        CHECK(et == want, "fec error count %d: %d != %d", t, et, want);
    }
}

static void test_bit_map(void)
{
    int L;
    for (L = VOC_IMBE_LMIN; L <= VOC_IMBE_LMAX; L++) {
        uint8_t m[VOC_IMBE_BITS], bit[VOC_IMBE_BITS];
        int seen[60][12], i;
        memset(seen, 0, sizeof(seen));
        voc_imbe_bit_map(L, m, bit);
        for (i = 0; i < VOC_IMBE_BITS; i++) {
            CHECK(m[i] <= L + 2 && bit[i] < 12, "L %d bit %d -> b%d.%d", L, i, m[i], bit[i]);
            CHECK(!seen[m[i]][bit[i]]++, "L %d: b%d bit %d twice", L, m[i], bit[i]);
        }
    }
    {
        static const int off[8] = { 0, 12, 24, 36, 48, 59, 70, 81 };
        static const int len[8] = { 12, 12, 12, 12, 11, 11, 11, 7 };
        uint8_t m[VOC_IMBE_BITS], bit[VOC_IMBE_BITS];
        FILE *f = fopen("refs/tia/imbe_l16_map.txt", "r");
        int v, ub, bm, bb, n = 0;
        if (!f) {
            printf("test_imbe: refs/tia/imbe_l16_map.txt not present, Table 8-10 check skipped\n");
            return;
        }
        voc_imbe_bit_map(16, m, bit);
        while (fscanf(f, "%d %d %d %d", &v, &ub, &bm, &bb) == 4) {
            int i = off[v] + len[v] - ub;
            /* Table 10 misprints, against Figure 22 and the 1-based
             * convention: u7 bit 6 is b16 bit 1, u7 bit 1 is b18 bit 1. */
            if (v == 7 && ub == 6 && bm == 16 && bb == 2)
                bb = 1;
            if (v == 7 && ub == 1 && bm == 18 && bb == 0)
                bb = 1;
            CHECK(m[i] == bm && bit[i] == bb - 1, "Table 8-10: u%d bit %d = b%d bit %d, have b%d bit %d",
                  v, ub, bm, bb, m[i], bit[i] + 1);
            n++;
        }
        fclose(f);
        CHECK(n == VOC_IMBE_BITS, "Table 8-10 has %d entries", n);
    }
}

static void random_params(voc_params *p)
{
    float f0 = 66.0f + (rnd() % 3300) / 10.0f;
    int l;
    memset(p, 0, sizeof(*p));
    p->w0 = 2.0f * (float)M_PI * f0 / VOC_FS;
    p->L = voc_num_harmonics(p->w0);
    for (l = 1; l <= p->L; l++) {
        p->amp[l] = 50.0f + rnd() % 3000;
        p->voiced[l] = rnd() % 4 != 0;
    }
}

static void test_lockstep(void)
{
    voc_imbe_state enc, dec, mirror;
    int t;
    voc_imbe_init(&enc);
    voc_imbe_init(&dec);
    for (t = 0; t < 500; t++) {
        voc_params in, out;
        uint8_t u[VOC_IMBE_BITS], ch[VOC_IMBE_CH_BITS], u2[VOC_IMBE_BITS];
        int e0, l;
        random_params(&in);
        voc_imbe_encode(&enc, &in, u);
        voc_imbe_fec_encode(u, ch);
        voc_imbe_fec_decode(ch, u2, &e0);
        CHECK(voc_imbe_decode(&dec, u2, &out) == 0, "decode %d", t);
        CHECK(out.L == enc.L_prev, "L %d vs %d", out.L, enc.L_prev);
        for (l = 1; l <= out.L; l++)
            CHECK(fabsf(log2f(out.amp[l] / 2.0f) - enc.lm_prev[l]) < 1e-4f,
                  "frame %d harmonic %d", t, l);
        CHECK(u2[87] == (t & 1), "sync bit frame %d", t);
        mirror = dec;
        (void)mirror;
    }
}

static void test_random(void)
{
    voc_imbe_state s;
    int t, bad = 0;
    voc_imbe_init(&s);
    for (t = 0; t < 5000; t++) {
        uint8_t u[VOC_IMBE_BITS];
        voc_params p;
        int i, l;
        for (i = 0; i < VOC_IMBE_BITS; i++)
            u[i] = rnd() & 1;
        if (voc_imbe_decode(&s, u, &p) < 0) {
            bad++;
            continue;
        }
        CHECK(p.L >= VOC_IMBE_LMIN && p.L <= VOC_IMBE_LMAX, "random L %d", p.L);
        for (l = 1; l <= p.L; l++)
            CHECK(isfinite(p.amp[l]) && p.amp[l] >= 0, "random amp");
    }
    (void)bad;
}

int main(void)
{
    test_golay();
    test_fec();
    test_bit_map();
    test_lockstep();
    test_random();
    if (fails) {
        printf("test_imbe: %d failures\n", fails);
        return 1;
    }
    printf("test_imbe: Golay matrix, channel coding, bit maps, lock-step and random frames passed\n");
    return 0;
}
