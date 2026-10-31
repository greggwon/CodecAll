/* wav.c - minimal RIFF/WAVE PCM16 I/O. */
#include "wav.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static uint32_t rd32(const uint8_t *p)
{
    return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t)p[3] << 24);
}

static uint16_t rd16(const uint8_t *p)
{
    return (uint16_t)(p[0] | (p[1] << 8));
}

int16_t *voc_wav_read(const char *path, int *nsamples, int *rate)
{
    FILE *f = fopen(path, "rb");
    uint8_t hdr[12], ch[8];
    int channels = 0, bits = 0, i;
    int16_t *out = NULL;

    if (!f)
        return NULL;
    if (fread(hdr, 1, 12, f) != 12 || memcmp(hdr, "RIFF", 4) ||
        memcmp(hdr + 8, "WAVE", 4))
        goto fail;
    while (fread(ch, 1, 8, f) == 8) {
        uint32_t sz = rd32(ch + 4);
        if (!memcmp(ch, "fmt ", 4)) {
            uint8_t fmt[16];
            if (sz < 16 || fread(fmt, 1, 16, f) != 16)
                goto fail;
            if (rd16(fmt) != 1)
                goto fail;          /* PCM only */
            channels = rd16(fmt + 2);
            *rate = (int)rd32(fmt + 4);
            bits = rd16(fmt + 14);
            fseek(f, (long)(sz - 16 + (sz & 1)), SEEK_CUR);
        } else if (!memcmp(ch, "data", 4)) {
            int frames;
            int16_t *raw;
            if (bits != 16 || channels < 1)
                goto fail;
            frames = (int)(sz / (2 * channels));
            raw = malloc(sizeof(int16_t) * frames * channels);
            out = malloc(sizeof(int16_t) * (frames ? frames : 1));
            if (!raw || !out ||
                fread(raw, 2 * channels, frames, f) != (size_t)frames) {
                free(raw);
                goto fail;
            }
            for (i = 0; i < frames; i++) {
                int c, acc = 0;
                for (c = 0; c < channels; c++) {
                    const uint8_t *b = (const uint8_t *)&raw[i * channels + c];
                    acc += (int16_t)rd16(b);
                }
                out[i] = (int16_t)(acc / channels);
            }
            free(raw);
            *nsamples = frames;
            fclose(f);
            return out;
        } else {
            fseek(f, (long)(sz + (sz & 1)), SEEK_CUR);
        }
    }
fail:
    free(out);
    fclose(f);
    return NULL;
}

static void wr32(uint8_t *p, uint32_t v)
{
    p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24;
}

static void wr16(uint8_t *p, uint16_t v)
{
    p[0] = v; p[1] = v >> 8;
}

int voc_wav_write(const char *path, const int16_t *x, int n, int rate)
{
    FILE *f = fopen(path, "wb");
    uint8_t h[44];
    int i;

    if (!f)
        return -1;
    memcpy(h, "RIFF", 4);
    wr32(h + 4, 36 + 2 * n);
    memcpy(h + 8, "WAVEfmt ", 8);
    wr32(h + 16, 16);
    wr16(h + 20, 1);
    wr16(h + 22, 1);
    wr32(h + 24, rate);
    wr32(h + 28, rate * 2);
    wr16(h + 32, 2);
    wr16(h + 34, 16);
    memcpy(h + 36, "data", 4);
    wr32(h + 40, 2 * n);
    fwrite(h, 1, 44, f);
    for (i = 0; i < n; i++) {
        uint8_t b[2];
        wr16(b, (uint16_t)x[i]);
        fwrite(b, 1, 2, f);
    }
    return fclose(f) ? -1 : 0;
}
