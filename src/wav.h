/* wav.h - minimal 16-bit PCM mono WAV reader/writer. */
#ifndef VOC_WAV_H
#define VOC_WAV_H

#include <stdint.h>

/* Reads a 16-bit PCM WAV file. Multi-channel input is downmixed to mono.
 * Returns a malloc'd buffer (caller frees) or NULL on error. */
int16_t *voc_wav_read(const char *path, int *nsamples, int *rate);

/* Writes 16-bit mono PCM. Returns 0 on success. */
int voc_wav_write(const char *path, const int16_t *x, int nsamples, int rate);

#endif
