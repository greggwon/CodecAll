/*
 * voc.h - public API for the "vocals" clean-room multiband-excitation vocoder.
 *
 * Signal model (Griffin & Lim, "Multiband Excitation Vocoder", IEEE Trans.
 * ASSP 36(8), 1988 -- public academic literature):
 *   each 20 ms frame of 8 kHz speech is described by a fundamental frequency
 *   w0, a number of harmonics L, one spectral magnitude per harmonic, and a
 *   voiced/unvoiced decision per harmonic band.
 *
 * Everything in this library is written from scratch. See docs/CLEANROOM.md.
 */
#ifndef VOC_H
#define VOC_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define VOC_FS          8000    /* sample rate, Hz */
#define VOC_FRAME       160     /* samples per 20 ms frame */
#define VOC_MAX_HARM    64      /* max harmonics per frame */

/* Pitch search range, Hz. Matches the range used by the public MBE family
 * of coders (pitch period ~19.9..123.1 samples at 8 kHz). */
#define VOC_F0_MIN      64.97f
#define VOC_F0_MAX      402.5f

/* End-to-end delay of analysis + synthesis, samples. */
#define VOC_DELAY       161

/* Highest frequency represented by harmonics, Hz. */
#define VOC_BW_MAX      3800.0f

/* Model parameters for one frame. Index 0 of amp[]/voiced[] is unused so
 * that harmonic l lives at index l (1..L). */
typedef struct {
    float   w0;                         /* fundamental, radians/sample */
    int     L;                          /* number of harmonics */
    float   amp[VOC_MAX_HARM + 1];      /* equivalent sinusoid amplitude */
    uint8_t voiced[VOC_MAX_HARM + 1];   /* 1 = voiced band, 0 = unvoiced */
} voc_params;

typedef struct voc_analyzer voc_analyzer;
typedef struct voc_synth    voc_synth;

/* Analysis: 160 new input samples in, one parameter frame out. */
voc_analyzer *voc_analyzer_new(void);
void          voc_analyzer_free(voc_analyzer *a);
void          voc_analyze(voc_analyzer *a, const int16_t in[VOC_FRAME],
                          voc_params *out);
/* Octave-up check in pitch tracking (0 = off, the default). Stops a
 * breathy onset locking the pitch an octave low; the D-STAR encoder
 * turns it on. */
void          voc_analyzer_set_octave_check(voc_analyzer *a, int on);

/* Synthesis: one parameter frame in, 160 output samples out. */
voc_synth *voc_synth_new(uint32_t seed);
void       voc_synth_free(voc_synth *s);
void       voc_synthesize(voc_synth *s, const voc_params *p,
                          int16_t out[VOC_FRAME]);
/* Randomise the starting phase of voiced harmonics above hz each frame
 * (0 = off, the default). Breaks up the rigid, buzzy harmonics a coarse
 * voicing decision leaves on hard syllables; the D-STAR decoder uses
 * 1500 Hz. */
void       voc_synth_set_jitter(voc_synth *s, float hz);

/* Number of harmonics used for a given fundamental (radians/sample). */
int voc_num_harmonics(float w0);

#ifdef __cplusplus
}
#endif

#endif /* VOC_H */
