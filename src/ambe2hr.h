/*
 * ambe2hr.h - half-rate (2450 bps, 49 bits / 20 ms) MBE voice frame.
 *
 * Bitstream as described in US 8,359,197 B2 ("Half-rate vocoder"). That
 * patent is in force in the US until about 2028-05-20 (docs/PATENTS.md);
 * the implementation is compiled only when VOC_ENABLE_AMBE2_HR is defined.
 */
#ifndef VOC_AMBE2HR_H
#define VOC_AMBE2HR_H

#include <stdint.h>

#include "voc.h"

#define VOC_HR_BITS     49
#define VOC_HR_LMIN     9
#define VOC_HR_LMAX     56

/* Encoder and decoder each keep one of these (prediction memory). */
typedef struct {
    float g_prev;                       /* reconstructed gain G(-1) */
    float lm_prev[VOC_HR_LMAX + 2];     /* zero-mean log2 magnitudes, 1..L */
    int   L_prev;
    float w0_prev;
    voc_params last;                    /* last good voice frame */
    int   nbad;                         /* consecutive concealed frames */
} voc_hr_state;

enum { VOC_HR_VOICE = 0, VOC_HR_TONE = 1, VOC_HR_INVALID = -1 };

#ifdef VOC_ENABLE_AMBE2_HR

void voc_hr_init(voc_hr_state *s);

/* Quantise one frame of model parameters into 49 bits (one bit per byte,
 * bits[0] is the first transmitted voice bit, Table 6 order). */
void voc_hr_encode(voc_hr_state *s, const voc_params *p,
                   uint8_t bits[VOC_HR_BITS]);

/* Reduced-rate voice frames, nbits in 42..49 (Table 5). Tone frames are
 * always 49 bits, so tone detection runs only for nbits == 49. */
void voc_hr_encode_n(voc_hr_state *s, const voc_params *p, int nbits,
                     uint8_t *bits);
int voc_hr_decode_n(voc_hr_state *s, const uint8_t *bits, int nbits,
                    voc_params *p);

/* Produce parameters for a frame that was lost or failed FEC: repeats the
 * last good frame fading 3 dB per frame, mutes after 3 frames. */
void voc_hr_conceal(voc_hr_state *s, voc_params *p);

/* Encode a dual-tone frame for the pair (f1, f2) Hz with mean sinusoid
 * amplitude amp. Returns 0 if the pair is not in Appendix C. */
int voc_hr_encode_dual(int f1, int f2, float amp, uint8_t bits[VOC_HR_BITS]);

/* Decode 49 bits into model parameters. Returns VOC_HR_VOICE, VOC_HR_TONE
 * or VOC_HR_INVALID (reserved pitch index; caller should repeat/mute). */
int voc_hr_decode(voc_hr_state *s, const uint8_t bits[VOC_HR_BITS],
                  voc_params *p);

/*
 * 72-bit channel frame (3600 bps; DMR, NXDN EHR, P25 phase 2), structure
 * from the claims of US 8,359,197: voice bits 0-11 -> extended Golay
 * (24,12) c0; voice bits 12-23 -> Golay (23,12) c1, XORed with a sequence
 * seeded from them; voice bits 24-48 unprotected. Details solved against
 * the NXDN TS 1-A test vectors and DMR traffic (docs/AMBE2HR.md): generator
 * 0xC75; c1 sequence p(0) = 16 u0, p(n) = 173 p(n-1) + 13849 mod 2^16, bit
 * = p >= 32768; the 72 bits c0 c1 u2 u3 are written down 4 columns of 18
 * and sent row by row (bit s on air at 4 (s mod 18) + s / 18).
 */
#define VOC_HR_CH_BITS 72

void voc_hr_fec_encode(const uint8_t voice[VOC_HR_BITS],
                       uint8_t ch[VOC_HR_CH_BITS]);
/* Returns the total number of bit errors corrected, or -1 if c0 had an
 * uncorrectable (detected) error. */
int voc_hr_fec_decode(const uint8_t ch[VOC_HR_CH_BITS],
                      uint8_t voice[VOC_HR_BITS]);

/* Pack/unpack 49 bits <-> 7 bytes, MSB first, last 7 bits zero. */
void voc_hr_pack(const uint8_t bits[VOC_HR_BITS], uint8_t bytes[7]);
void voc_hr_unpack(const uint8_t bytes[7], uint8_t bits[VOC_HR_BITS]);

typedef struct {
    short f1, f2;       /* tone frequencies, Hz */
    float f0;           /* MBE fundamental used to carry them, Hz */
    uint8_t h1, h2;     /* harmonic numbers of the two tones */
} hr_dual_tone;

/* Tables (ambe2hr_tables.c, generated from the patent text). */
extern const uint8_t hr_vuv_cb[32];
extern const float   hr_gain_cb[32];
extern const uint8_t hr_block_len[48][4];
extern const uint8_t hr_res_bits[8][6];
extern const float   hr_prba13_cb[512][3];
extern const float   hr_prba47_cb[128][4];
extern const float   hr_hoc0_cb[32][4];
extern const float   hr_hoc1_cb[16][4];
extern const float   hr_hoc2_cb[16][4];
extern const float   hr_hoc3_cb[8][4];
extern const hr_dual_tone hr_dual_tones[36];

#endif /* VOC_ENABLE_AMBE2_HR */

#endif
