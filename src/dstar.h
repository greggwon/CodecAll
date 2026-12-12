/*
 * dstar.h - D-STAR voice (DVSI AMBE "3600x2400", 72-bit frames) decoder.
 *
 * Frame layout and parameter fields were found from our own captures
 * (docs/DSTAR.md, the step-by-step record): the 72 bits are 12 groups of 6, carrying
 * c0 (Golay(24,12), 12 voice bits), c1 (Golay(24,12) over 12 more voice
 * bits, scrambled by a PN sequence seeded from c0's data) and 24
 * unprotected bits. The 48 voice bits hold pitch (7, the AMBE+2 Eq. [1]
 * quantizer), gain (6, absolute), voicing (4) and 31 spectral bits in 11
 * fields. Each spectral field index adds a table row to a log2 envelope on
 * a fixed frequency grid, predicted from the previous frame's envelope
 * (rho about 0.8, the leakage of US 6,131,084).
 * The spectral and voicing tables are ESTIMATED from paired traffic
 * (src/dstar_tables.c), not DVSI's own.
 */
#ifndef VOC_DSTAR_H
#define VOC_DSTAR_H

#include "voc.h"
#include <stdint.h>

#define DS_FRAME_BITS   72
#define DS_VOICE_BITS   48
#define DS_NFIELDS      11
#define DS_MAXFB        5
#define DS_NG           64      /* spectral envelope grid points */
#define DS_GRID_LO      100.0f  /* Hz, first and last grid point */
#define DS_GRID_HI      3800.0f
/* Decoder clarity (2026-12, studio round trips, confirmed by ear): */
#define DS_JITTER_HZ    1500.0f /* synthesis phase jitter above this */
#define DS_TILT_PIVOT   (-5.0f) /* dB, 1-3.5 kHz vs 80-700 Hz energy */
#define DS_TILT_SLOPE   0.2f    /* dB of high-band cut per dB darker */
#define DS_TILT_OFFSET  1.0f    /* dB of high-band cut at the pivot */

typedef struct {
    float   env[DS_NG];         /* previous frame's envelope, log2 */
    voc_params last;
    int     nbad;
    int     prev_vuv;           /* previous voicing index, -1 = none */
} voc_dstar_state;

void voc_dstar_init(voc_dstar_state *s);

/* 72 channel bits (one per byte, as transmitted) -> 48 voice bits.
 * c0 and c1 are Golay-corrected. Returns the number of corrected bits
 * (0..6), or -1 if c0 is uncorrectable (4 errors, from its parity bit).
 * The end-of-stream filler frame (55 C8 7A 00...) reads as 3 + 3. */
int voc_dstar_unpack(const uint8_t ch[DS_FRAME_BITS], uint8_t v[DS_VOICE_BITS]);

/* 48 voice bits -> model parameters. */
void voc_dstar_decode_voice(voc_dstar_state *s, const uint8_t v[DS_VOICE_BITS],
                            voc_params *p);

/* Lost or corrupted frame: repeat the last one faded, then mute. */
void voc_dstar_conceal(voc_dstar_state *s, voc_params *p);

/* Encoder (D30). It keeps a copy of the decoder's state so that each
 * choice is made against what the far end will actually rebuild. */
#define DS_ENC_NG       32      /* spectrum points for the field model */
#define DS_ENC_IN       186     /* 2 x 32 points, mean, 8 voicing, 112 + 1 previous */
#define DS_ENC_HID      256
#define DS_ENC_OUT      112     /* one value per row of every spectral field */

typedef struct {
    voc_dstar_state dec;
    int     prev_idx[DS_NFIELDS];   /* spectral fields sent last frame */
    int     have_prev;
    float   prev_shape[DS_ENC_NG];
    /* Weight of the field model against our decoder's error (D33):
     * large = send what a real encoder would. */
    float   lambda;
} voc_dstar_enc;

void voc_dstar_enc_init(voc_dstar_enc *e);

/* Model parameters -> 48 voice bits, by searching the decoder's tables. */
void voc_dstar_encode(voc_dstar_enc *e, const voc_params *p,
                      uint8_t v[DS_VOICE_BITS]);

/* 48 voice bits -> 72 channel bits (one per byte): the inverse of
 * voc_dstar_unpack, with c0 and c1 each a Golay (24,12) word (c1's
 * parity is bit 69, scrambled with the 24th PN bit). */
void voc_dstar_pack(const uint8_t v[DS_VOICE_BITS], uint8_t ch[DS_FRAME_BITS]);

extern const uint8_t  ds_field_bits[DS_NFIELDS][DS_MAXFB];
extern const uint8_t  ds_field_len[DS_NFIELDS];
extern const uint16_t ds_field_off[DS_NFIELDS];
extern const float    ds_env[][DS_NG];
extern const float    ds_env_scale[DS_NG];
extern const float    ds_env_rho;
extern const float    ds_gain[64];
extern const uint8_t  ds_gain_enc[64];
extern const uint8_t  ds_vuv[16][8];
extern const uint8_t  ds_vuv_prev[16][16][8];
extern const uint8_t  ds_vuv_enc[256];
extern const float    ds_enc_w1[DS_ENC_HID][DS_ENC_IN];
extern const float    ds_enc_b1[DS_ENC_HID];
extern const float    ds_enc_w2[DS_ENC_OUT][DS_ENC_HID];
extern const float    ds_enc_b2[DS_ENC_OUT];

#endif
