/*
 * fec.c - cyclic block codes, systematic encoding by polynomial division
 * and syndrome-table decoding (textbook; e.g. Lin & Costello, "Error
 * Control Coding"). Golay (23,12) is perfect: the 2048 syndromes map
 * one-to-one onto the error patterns of weight <= 3. The syndrome tables
 * are constant (src/fec_tables.c), so decoding is thread-safe.
 *
 * Which of the two reciprocal Golay generators a given radio format uses
 * is a format detail to be confirmed per mode; the polynomial is a
 * parameter of the internal routines.
 */
#include "fec.h"

#define G23 0xAE3u      /* x^11+x^9+x^7+x^6+x^5+x+1 */
#define H15 0x13u       /* x^4+x+1 */

static uint32_t polymod(uint32_t v, int nbits, uint32_t g, int deg)
{
    int i;
    for (i = nbits - 1; i >= deg; i--)
        if (v & (1u << i))
            v ^= g << (i - deg);
    return v;
}

static int popcount(uint32_t v)
{
    int n = 0;
    while (v) {
        v &= v - 1;
        n++;
    }
    return n;
}

uint32_t voc_golay23_encode(uint32_t d)
{
    d &= 0xFFF;
    return (d << 11) | polymod(d << 11, 23, G23, 11);
}

uint32_t voc_golay23_decode(uint32_t cw, int *nerr)
{
    uint32_t e;
    cw &= 0x7FFFFF;
    e = voc_golay23_syndrome[polymod(cw, 23, G23, 11)];
    if (nerr)
        *nerr = popcount(e);
    return ((cw ^ e) >> 11) & 0xFFF;
}

uint32_t voc_golay24_encode(uint32_t d)
{
    uint32_t c = voc_golay23_encode(d);
    return (c << 1) | (popcount(c) & 1);
}

uint32_t voc_golay24_decode(uint32_t cw, int *nerr)
{
    int n;
    uint32_t d = voc_golay23_decode(cw >> 1, &n);
    /* Re-encode: if the overall parity disagrees after correcting n bits
     * of the 23, a fourth error is present (detected, not corrected). */
    uint32_t c = voc_golay24_encode(d);
    int dist = popcount((c ^ cw) & 0xFFFFFF);
    if (nerr)
        *nerr = dist <= 3 ? dist : -1;
    return d;
}

uint32_t voc_hamming15_encode(uint32_t d)
{
    d &= 0x7FF;
    return (d << 4) | polymod(d << 4, 15, H15, 4);
}

uint32_t voc_hamming15_decode(uint32_t cw, int *nerr)
{
    uint32_t e;
    cw &= 0x7FFF;
    e = voc_hamming15_syndrome[polymod(cw, 15, H15, 4)];
    if (nerr)
        *nerr = e ? 1 : 0;
    return ((cw ^ e) >> 4) & 0x7FF;
}
