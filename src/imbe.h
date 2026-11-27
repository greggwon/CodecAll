/*
 * imbe.h - IMBE full-rate voice frames (P25 Phase 1, YSF VW), 4400 bps
 * voice / 7200 bps with FEC, from TIA-102.BABA (2003), the published
 * Project 25 vocoder standard. The MBE/IMBE patents have expired
 * (docs/PATENTS.md).
 *
 * The voice frame is the 88 information bits u0..u7 (12, 12, 12, 12, 11,
 * 11, 11, 7 bits, each MSB first, in that order), one bit per byte; the
 * channel frame is the 144 interleaved bits of Annex H.
 */
#ifndef VOC_IMBE_H
#define VOC_IMBE_H

#include <stdint.h>
#include "voc.h"

#define VOC_IMBE_BITS     88
#define VOC_IMBE_CH_BITS  144
#define VOC_IMBE_LMIN     9
#define VOC_IMBE_LMAX     56

typedef struct {
    float lm_prev[VOC_IMBE_LMAX + 2];   /* log2 M(-1), 0..L(-1) */
    int   L_prev;
    int   sync;                         /* b(L+2) of the previous frame */
    voc_params last;                    /* last good voice frame */
    int   nbad;                         /* consecutive concealed frames */
} voc_imbe_state;

void voc_imbe_init(voc_imbe_state *s);

/* Model parameters in, 88-bit voice frame out. */
void voc_imbe_encode(voc_imbe_state *s, const voc_params *in,
                     uint8_t bits[VOC_IMBE_BITS]);

/* 88-bit voice frame in, model parameters out. Returns 0, or -1 for a
 * reserved pitch index (the frame is concealed instead). */
int voc_imbe_decode(voc_imbe_state *s, const uint8_t bits[VOC_IMBE_BITS],
                    voc_params *p);

/* Repeat the last frame, muting after a few (Sections 7.7, 7.8). */
void voc_imbe_conceal(voc_imbe_state *s, voc_params *p);

/* Section 7: Golay/Hamming coding, u0-keyed modulation, interleaving. */
void voc_imbe_fec_encode(const uint8_t u[VOC_IMBE_BITS],
                         uint8_t ch[VOC_IMBE_CH_BITS]);
/* Returns the total number of corrected bits (epsilon_T); *e0 gets the
 * errors corrected in c0. */
int voc_imbe_fec_decode(const uint8_t ch[VOC_IMBE_CH_BITS],
                        uint8_t u[VOC_IMBE_BITS], int *e0);

/* For tests: quantizer value m and bit carried by each frame bit, for a
 * harmonic count L (Section 7.1). */
void voc_imbe_bit_map(int L, uint8_t m[VOC_IMBE_BITS], uint8_t bit[VOC_IMBE_BITS]);

/* Annex tables, src/imbe_tables.c (generated). */
extern const float   imbe_gain_levels[64];
extern const uint8_t imbe_gain_bits[48][5];
extern const float   imbe_gain_step[48][5];
extern const uint8_t imbe_hoc_bits[48][50];
extern const uint8_t imbe_block_len[48][6];
extern const uint8_t imbe_interleave[72][2];

#endif
