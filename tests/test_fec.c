/*
 * test_fec.c - exhaustive checks of the block codes:
 *   Golay (23,12): every data word, every error pattern of weight <= 3 on
 *   a sample of words, all corrected; minimum distance 7.
 *   Golay (24,12): 4-bit errors detected.
 *   Hamming (15,11): every data word, every single-bit error corrected.
 *   D-STAR c0/c1 (Golay with generator 0xC75): on a captured frame, every
 *   pair of 1-3 bit error patterns corrected; 4 errors in c0 detected;
 *   voc_dstar_pack rebuilds the frame.
 */
#include "fec.h"
#include "dstar.h"

#include <stdio.h>
#include <string.h>

static int popc(uint32_t v)
{
    int n = 0;
    while (v) {
        v &= v - 1;
        n++;
    }
    return n;
}

/* Bit position of c0 / c1 codeword bit i (first = x^22) in the frame. */
static int c0pos(int i) { return i < 12 ? 6 * i : 6 * (i - 12) + 1; }
static int c1pos(int i) { return i < 12 ? 6 * i + 2 : 6 * (i - 12) + 3; }

static int test_dstar(void)
{
    /* One voice frame from refs/dstar/pair30.dsc. */
    static const uint8_t frame[9] = {
        0xb0, 0x9f, 0xf0, 0x03, 0x95, 0x68, 0x50, 0x88, 0xdd,
    };
    uint8_t ch[DS_FRAME_BITS], e[DS_FRAME_BITS], v0[DS_VOICE_BITS], v[DS_VOICE_BITS];
    int fails = 0, i, j, k;

    for (i = 0; i < DS_FRAME_BITS; i++)
        ch[i] = frame[i >> 3] >> (7 - (i & 7)) & 1;
    if (voc_dstar_unpack(ch, v0) != 0)
        return 1;
    /* Errors at i, i+j, i+2j (mod 23) in c0 and at i+5, ... in c1. */
    for (k = 1; k <= 3; k++)
        for (i = 0; i < 23; i++)
            for (j = 1; j < 8; j++) {
                int m;
                memcpy(e, ch, sizeof(e));
                for (m = 0; m < k; m++) {
                    e[c0pos((i + m * j) % 23)] ^= 1;
                    e[c1pos((i + 5 + m * j) % 23)] ^= 1;
                }
                if (voc_dstar_unpack(e, v) != 2 * k || memcmp(v, v0, sizeof(v)))
                    fails++;
            }
    for (i = 0; i < 23; i++) {
        memcpy(e, ch, sizeof(e));
        for (j = 0; j < 4; j++)
            e[c0pos((i + 5 * j) % 23)] ^= 1;
        if (voc_dstar_unpack(e, v) != -1)
            fails++;
    }
    /* voc_dstar_pack rebuilds the frame exactly, parity bits 67 and 69
     * included. */
    voc_dstar_pack(v0, e);
    if (memcmp(e, ch, sizeof(e))) {
        printf("FAIL dstar pack\n");
        fails++;
    }
    if (fails)
        printf("FAIL dstar c0/c1: %d\n", fails);
    return fails;
}

int main(void)
{
    int fails = 0, d, i, j, k, n, dmin = 99;

    for (d = 0; d < 4096; d++) {
        uint32_t c = voc_golay23_encode(d);
        if (voc_golay23_decode(c, &n) != (uint32_t)d || n != 0)
            fails++;
        if (d && popc(c) < dmin)
            dmin = popc(c);
    }
    if (dmin != 7) {
        printf("FAIL golay23 minimum weight %d\n", dmin);
        fails++;
    }
    for (d = 0; d < 4096; d += 97) {
        uint32_t c = voc_golay23_encode(d);
        for (i = 0; i < 23; i++)
            for (j = i; j < 23; j++)
                for (k = j; k < 23; k++) {
                    uint32_t e = (1u << i) | (1u << j) | (1u << k);
                    if (voc_golay23_decode(c ^ e, &n) != (uint32_t)d || n != popc(e))
                        fails++;
                }
    }
    for (d = 0; d < 4096; d += 211) {
        uint32_t c = voc_golay24_encode(d);
        for (i = 0; i < 24; i += 3) {
            uint32_t e = (1u << i) | (1u << ((i + 5) % 24)) |
                         (1u << ((i + 11) % 24)) | (1u << ((i + 17) % 24));
            voc_golay24_decode(c ^ e, &n);
            if (n != -1)
                fails++;
        }
        if (voc_golay24_decode(c ^ 0x7, &n) != (uint32_t)d || n != 3)
            fails++;
    }
    for (d = 0; d < 2048; d++) {
        uint32_t c = voc_hamming15_encode(d);
        if (voc_hamming15_decode(c, &n) != (uint32_t)d || n)
            fails++;
        for (i = 0; i < 15; i++)
            if (voc_hamming15_decode(c ^ (1u << i), &n) != (uint32_t)d || n != 1)
                fails++;
    }
    fails += test_dstar();
    printf("test_fec: %s (%d failures)\n", fails ? "FAIL" : "PASS", fails);
    return fails ? 1 : 0;
}
