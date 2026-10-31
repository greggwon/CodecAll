/* tonedet.h - dual-tone (DTMF / Knox / call progress) detector on PCM. */
#ifndef VOC_TONEDET_H
#define VOC_TONEDET_H

#include <stdint.h>

#include "voc.h"

typedef struct {
    int16_t hist[VOC_FRAME];    /* previous frame, for a 40 ms window */
} voc_tonedet;

void voc_tonedet_init(voc_tonedet *t);

/* Feeds one 20 ms frame. Returns 1 and the two frequencies (Hz) and the
 * mean sinusoid amplitude of the pair if the 40 ms window ending with this
 * frame is a clean pair of tones from the candidate list; else 0. */
int voc_tonedet_run(voc_tonedet *t, const int16_t in[VOC_FRAME],
                    int *f1, int *f2, float *amp);

#endif
