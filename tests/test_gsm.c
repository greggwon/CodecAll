/*
 * test_gsm.c - GSM 06.10 full-rate checks:
 *   1. bit-exact against the standard's digital test sequences (ETSI EN
 *      300 961 clause 6, 3GPP TS 46.010 disk 1: SEQ01-05, without homing):
 *      encoder *.INP -> *.COD and decoder *.COD -> *.OUT, every word.
 *      The sequences are a local extract in refs/etsi/gsm (not in git);
 *      the check is skipped without them.
 *   2. RFC 3551 packing round-trips and carries the 0xD signature.
 *   3. the codec mode round-trips speech-like input through voc_codec.h.
 */
#include "gsm610.h"
#include "voc_codec.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int fails;
#define CHECK(c, ...) do { if (!(c)) { printf("FAIL: " __VA_ARGS__); printf("\n"); fails++; } } while (0)

/* Little-endian 16-bit words. */
static int16_t *load(const char *path, long *n)
{
    FILE *f = fopen(path, "rb");
    unsigned char *b;
    int16_t *w;
    long len, i;
    if (!f)
        return NULL;
    fseek(f, 0, SEEK_END);
    len = ftell(f);
    rewind(f);
    b = malloc(len);
    w = malloc(len);
    if (fread(b, 1, len, f) != (size_t)len)
        len = 0;
    fclose(f);
    for (i = 0; i < len / 2; i++)
        w[i] = (int16_t)(b[2 * i] | b[2 * i + 1] << 8);
    free(b);
    *n = len / 2;
    return w;
}

/* Returns 0 if the sequence is missing. */
static int test_sequence(const char *name)
{
    char path[256];
    long ni = 0, nc = 0, no = 0, f, i;
    int16_t *inp, *cod, *out;
    snprintf(path, sizeof(path), "refs/etsi/gsm/%s.cod", name);
    if (!(cod = load(path, &nc)))
        return 0;
    snprintf(path, sizeof(path), "refs/etsi/gsm/%s.inp", name);
    inp = load(path, &ni);
    snprintf(path, sizeof(path), "refs/etsi/gsm/%s.out", name);
    out = load(path, &no);

    if (inp) {
        voc_gsm_enc e;
        long bad = 0;
        voc_gsm_enc_init(&e);
        CHECK(ni / 160 == nc / 76, "%s: %ld input frames, %ld coded", name, ni / 160, nc / 76);
        for (f = 0; f < ni / 160 && f < nc / 76; f++) {
            int16_t par[VOC_GSM_PARAMS];
            voc_gsm_encode(&e, inp + 160 * f, par);
            for (i = 0; i < VOC_GSM_PARAMS; i++)
                if (par[i] != cod[76 * f + i]) {
                    if (!bad++)
                        printf("%s: encoder frame %ld parameter %ld: %d, want %d\n",
                               name, f, i, par[i], cod[76 * f + i]);
                }
        }
        CHECK(bad == 0, "%s: %ld encoder parameters differ", name, bad);
    }
    if (out) {
        voc_gsm_dec d;
        long bad = 0;
        voc_gsm_dec_init(&d);
        for (f = 0; f < nc / 76 && f < no / 160; f++) {
            int16_t pcm[160];
            voc_gsm_decode(&d, cod + 76 * f, pcm);
            for (i = 0; i < 160; i++)
                if (pcm[i] != out[160 * f + i]) {
                    if (!bad++)
                        printf("%s: decoder frame %ld sample %ld: %d, want %d\n",
                               name, f, i, pcm[i], out[160 * f + i]);
                }
        }
        CHECK(bad == 0, "%s: %ld decoder samples differ", name, bad);
    }
    printf("test_gsm: %s: %ld frames%s%s\n", name, nc / 76, inp ? ", encoder" : "", out ? ", decoder" : "");
    free(inp);
    free(cod);
    free(out);
    return 1;
}

static void test_pack(void)
{
    int16_t par[VOC_GSM_PARAMS], back[VOC_GSM_PARAMS];
    uint8_t bits[VOC_GSM_BITS];
    static const uint8_t nb[17] = { 7, 2, 2, 6, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3 };
    static const uint8_t lb[8] = { 6, 6, 5, 5, 4, 4, 3, 3 };
    int t, i;
    srand(7);
    for (t = 0; t < 1000; t++) {
        for (i = 0; i < VOC_GSM_PARAMS; i++)
            par[i] = (int16_t)(rand() % (1 << (i < 8 ? lb[i] : nb[(i - 8) % 17])));
        voc_gsm_pack(par, bits);
        CHECK(voc_gsm_unpack(bits, back) == 0, "signature");
        CHECK(!memcmp(par, back, sizeof(par)), "pack round trip %d", t);
    }
    bits[0] = 0;
    CHECK(voc_gsm_unpack(bits, back) < 0, "missing signature accepted");
}

static void test_mode(void)
{
    voc_enc *e = voc_enc_new((voc_mode)voc_mode_by_name("gsm"));
    voc_dec *d = voc_dec_new((voc_mode)voc_mode_by_name("gsm"));
    double sig = 0, err = 0;
    int f, i;
    CHECK(e && d, "gsm mode not built");
    if (!e || !d)
        return;
    CHECK(voc_enc_frame_bits(e) == VOC_GSM_BITS, "frame bits");
    for (f = 0; f < 100; f++) {
        int16_t in[160], out[160];
        uint8_t bits[VOC_GSM_BITS];
        for (i = 0; i < 160; i++) {
            double t = (f * 160 + i) / 8000.0;
            in[i] = (int16_t)(6000 * sin(2 * M_PI * 220 * t) + 3000 * sin(2 * M_PI * 660 * t));
        }
        voc_encode(e, in, bits);
        CHECK(bits[0] == 1 && bits[1] == 1 && bits[2] == 0 && bits[3] == 1, "signature bits");
        voc_decode(d, bits, out);
        if (f >= 10)
            for (i = 0; i < 160; i++) {
                sig += (double)in[i] * in[i];
                err += ((double)out[i] - in[i]) * ((double)out[i] - in[i]);
            }
    }
    /* The codec is delay-free apart from its filters: expect a clear SNR. */
    printf("test_gsm: tone pair SNR %.1f dB\n", 10 * log10(sig / err));
    CHECK(10 * log10(sig / err) > 8, "round trip SNR");
    voc_enc_free(e);
    voc_dec_free(d);
}

int main(void)
{
    static const char *const seq[] = { "Seq01", "Seq02", "Seq03", "Seq04", "Seq05" };
    int i, found = 0;
    for (i = 0; i < 5; i++)
        found += test_sequence(seq[i]);
    if (!found)
        printf("test_gsm: refs/etsi/gsm not present, test sequence check skipped\n");
    test_pack();
    test_mode();
    if (fails) {
        printf("test_gsm: %d failures\n", fails);
        return 1;
    }
    printf("test_gsm: test sequences, packing and round trip passed\n");
    return 0;
}
