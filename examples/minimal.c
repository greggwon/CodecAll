/*
 * minimal.c - smallest program using only the installed public headers:
 * encodes one second of a 1 kHz tone, decodes it, and prints the output
 * level. Build against an installed library with
 *   cc minimal.c $(pkg-config --cflags --libs vocals)
 */
#include <voc.h>
#include <voc_codec.h>

#include <math.h>
#include <stdio.h>

int main(int argc, char **argv)
{
    const char *name = argc > 1 ? argv[1] : "model";
    int m = voc_mode_by_name(name);
    voc_enc *e = m < 0 ? NULL : voc_enc_new((voc_mode)m);
    voc_dec *d = m < 0 ? NULL : voc_dec_new((voc_mode)m);
    int16_t in[2 * VOC_FRAME], out[2 * VOC_FRAME];
    uint8_t bits[128];
    double ein = 0, eout = 0;
    int n, i, f, t = 0;

    if (!e || !d) {
        fprintf(stderr, "mode '%s' not built\n", name);
        return 1;
    }
    voc_codec_link(e, d);
    n = voc_enc_frame_samples(e);
    for (f = 0; f < VOC_FS / n; f++) {
        for (i = 0; i < n; i++, t++)
            in[i] = (int16_t)(8000.0 * sin(2 * M_PI * 1000.0 * t / VOC_FS));
        voc_encode(e, in, bits);
        voc_decode(d, bits, out);
        for (i = 0; i < n; i++) {
            ein += (double)in[i] * in[i];
            eout += (double)out[i] * out[i];
        }
    }
    printf("%s: %d bits/frame, level in %.1f dB, out %.1f dB\n",
           voc_mode_name((voc_mode)m), voc_enc_frame_bits(e),
           10 * log10(ein / t), 10 * log10(eout / t));
    voc_enc_free(e);
    voc_dec_free(d);
    return 0;
}
