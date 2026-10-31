/*
 * test_fec.c - exhaustive checks of the block codes:
 *   Golay (23,12): every data word, every error pattern of weight <= 3 on
 *   a sample of words, all corrected; minimum distance 7.
 *   Golay (24,12): 4-bit errors detected.
 *   Hamming (15,11): every data word, every single-bit error corrected.
 */
#include "fec.h"

#include <stdio.h>

static int popc(uint32_t v)
{
    int n = 0;
    while (v) {
        v &= v - 1;
        n++;
    }
    return n;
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
    printf("test_fec: %s (%d failures)\n", fails ? "FAIL" : "PASS", fails);
    return fails ? 1 : 0;
}
