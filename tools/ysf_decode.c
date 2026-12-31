/*
 * ysf_decode.c - a YSF capture (ysf_cap's .ysc) to an 8 kHz WAV, through
 * voc_ysf_decode(): the test of src/ysf.c against real reflector traffic.
 *
 *   ysf_decode IN.ysc OUT.wav     decode every voice frame
 *   ysf_decode -x IN.ysc          print each 49-bit voice frame as hex
 *
 * .ysc records: uint64 microseconds, uint16 length (little-endian), then
 * the datagram; "YSFD" packets carry the radio frame at byte 35.
 */
#include "voc_ysf.h"
#include "wav.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

int main(int argc, char **argv)
{
    int hex = argc > 1 && strcmp(argv[1], "-x") == 0;
    if (argc != 3) {
        fprintf(stderr, "usage: ysf_decode IN.ysc OUT.wav | ysf_decode -x IN.ysc\n");
        return 2;
    }
    FILE *f = fopen(argv[hex ? 2 : 1], "rb");
    if (!f) {
        perror(argv[hex ? 2 : 1]);
        return 1;
    }
    voc_dec *d = voc_dec_new(VOC_MODE_HR49);
    if (!d) {
        fprintf(stderr, "this build has no half-rate mode (build with HR=1)\n");
        return 1;
    }
    size_t cap = 1 << 20, n = 0;
    int16_t *pcm = malloc(cap * sizeof *pcm);
    long counts[8] = {0};
    unsigned char hdr[10], pkt[2048];
    while (fread(hdr, 1, 10, f) == 10) {
        unsigned len = hdr[8] | (unsigned)hdr[9] << 8;
        if (len > sizeof pkt || fread(pkt, 1, len, f) != len)
            break;
        if (len != VOC_YSF_PACKET_BYTES || memcmp(pkt, "YSFD", 4) != 0)
            continue;
        const uint8_t *frame = pkt + 35;
        if (hex) {
            uint8_t v[VOC_YSF_VOICE_FRAMES][VOC_YSF_VOICE_BITS];
            int r = voc_ysf_voice(frame, v);
            counts[r + 2]++;
            for (int u = 0; r == VOC_YSF_VOICE && u < VOC_YSF_VOICE_FRAMES; u++) {
                for (int i = 0; i < VOC_YSF_VOICE_BITS; i += 4) {
                    int x = 0;
                    for (int j = 0; j < 4; j++)
                        x = x << 1 | (i + j < VOC_YSF_VOICE_BITS ? v[u][i + j] : 0);
                    putchar("0123456789abcdef"[x]);
                }
                putchar('\n');
            }
            continue;
        }
        if (n + VOC_YSF_SAMPLES > cap)
            pcm = realloc(pcm, (cap *= 2) * sizeof *pcm);
        int r = voc_ysf_decode(d, frame, pcm + n);
        counts[(r == VOC_YSF_SAMPLES ? VOC_YSF_VOICE : r) + 2]++;
        if (r == VOC_YSF_SAMPLES)
            n += VOC_YSF_SAMPLES;
    }
    fclose(f);
    fprintf(stderr, "voice %ld, no voice %ld, bad FICH %ld, other mode %ld\n",
            counts[VOC_YSF_VOICE + 2], counts[VOC_YSF_NO_VOICE + 2],
            counts[VOC_YSF_BAD_FRAME + 2], counts[VOC_YSF_OTHER_MODE + 2]);
    if (!hex && voc_wav_write(argv[2], pcm, (int)n, 8000) != 0) {
        fprintf(stderr, "can't write %s\n", argv[2]);
        return 1;
    }
    voc_dec_free(d);
    free(pcm);
    return 0;
}
