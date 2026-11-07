/*
 * test_hr.c - bitstream checks for the 49-bit half-rate frame:
 *   1. encoder and decoder stay in lock-step: decoding the encoder's bits
 *      (after pack/unpack) gives exactly the parameters the encoder's own
 *      reconstruction produced, frame after frame
 *   2. tone frames round-trip index and amplitude
 *   3. random 49-bit frames never crash and decode to sane parameters
 */
#include "voc.h"
#include "ambe2hr.h"
#include "tonedet.h"
#include "fft.h"

#include <math.h>
#include <stdio.h>
#include <string.h>

#ifndef VOC_ENABLE_AMBE2_HR
int main(void)
{
    printf("test_hr: skipped (build with HR=1)\n");
    return 0;
}
#else

static uint32_t rng = 1;
static uint32_t rnd(void)
{
    rng ^= rng << 13;
    rng ^= rng >> 17;
    rng ^= rng << 5;
    return rng;
}

static void random_params(voc_params *p)
{
    float f0 = 70.0f + (rnd() % 3300) / 10.0f;
    int l;
    memset(p, 0, sizeof(*p));
    p->w0 = 2.0f * (float)M_PI * f0 / VOC_FS;
    p->L = voc_num_harmonics(p->w0);
    for (l = 1; l <= p->L; l++) {
        p->amp[l] = 10.0f + (rnd() % 5000);
        p->voiced[l] = (rnd() & 3) != 0;
    }
}

static int test_lockstep(void)
{
    voc_hr_state enc, dec, shadow;
    int i, fails = 0;
    voc_hr_init(&enc);
    voc_hr_init(&dec);
    for (i = 0; i < 2000; i++) {
        voc_params in, a, b;
        uint8_t bits[VOC_HR_BITS], bytes[7], bits2[VOC_HR_BITS];
        random_params(&in);
        voc_hr_encode(&enc, &in, bits);
        /* The encoder's state after encoding == a decoder that saw the
         * same bits; check via a shadow decoder copy of the old state. */
        shadow = dec;
        voc_hr_pack(bits, bytes);
        voc_hr_unpack(bytes, bits2);
        if (memcmp(bits, bits2, VOC_HR_BITS)) {
            fails++;
            continue;
        }
        if (voc_hr_decode(&dec, bits2, &a) != VOC_HR_VOICE)
            fails++;
        voc_hr_decode(&shadow, bits, &b);
        if (memcmp(&a, &b, sizeof(a)) || memcmp(&enc, &dec, sizeof(enc)))
            fails++;
    }
    printf("lockstep: %s (%d mismatches / 2000)\n", fails ? "FAIL" : "PASS", fails);
    return fails == 0;
}

/* Reduced-rate frames 42..48 bits: lock-step, and nothing written past
 * nbits. */
static int test_reduced(void)
{
    int nb, i, fails = 0;
    for (nb = 42; nb <= 48; nb++) {
        voc_hr_state enc, dec;
        voc_hr_init(&enc);
        voc_hr_init(&dec);
        for (i = 0; i < 300; i++) {
            voc_params in, out;
            uint8_t bits[VOC_HR_BITS];
            memset(bits, 0xAA, sizeof(bits));
            random_params(&in);
            voc_hr_encode_n(&enc, &in, nb, bits);
            if (bits[nb] != 0xAA || voc_hr_decode_n(&dec, bits, nb, &out) != VOC_HR_VOICE ||
                memcmp(&enc, &dec, sizeof(enc))) {
                fails++;
                break;
            }
        }
    }
    printf("reduced-rate 42..48: %s\n", fails ? "FAIL" : "PASS");
    return fails == 0;
}

/* An invalid frame repeats the last good one (faded), then mutes. */
static int test_conceal(void)
{
    voc_hr_state e, d;
    voc_params in, good, out;
    uint8_t bits[VOC_HR_BITS], bad[VOC_HR_BITS];
    int i, ok = 1;
    voc_hr_init(&e);
    voc_hr_init(&d);
    random_params(&in);
    voc_hr_encode(&e, &in, bits);
    voc_hr_decode(&d, bits, &good);
    memset(bad, 0, sizeof(bad));
    for (i = 0; i < 4; i++)
        bad[i] = 1;                 /* pitch MSBs 1111 ... */
    bad[4] = 0;                     /* ... but not the 0x3F tone id */
    bad[37] = bad[38] = bad[39] = 1; /* pitch index 127: reserved */
    for (i = 1; i <= 4; i++) {
        float want = i > 3 ? 0.0f : exp2f(-0.5f * i);
        if (voc_hr_decode(&d, bad, &out) != VOC_HR_INVALID ||
            fabsf(out.amp[1] - want * good.amp[1]) > 1e-3f * good.amp[1] + 1e-6f ||
            out.w0 != good.w0)
            ok = 0;
    }
    printf("conceal: %s\n", ok ? "PASS" : "FAIL");
    return ok;
}

static void hex_bits(const char *h, int n, uint8_t *b)
{
    int i;
    for (i = 0; i < n; i++) {
        int c = h[i / 4];
        int v = c <= '9' ? c - '0' : (c | 32) - 'a' + 10;
        b[i] = (v >> (3 - i % 4)) & 1;
    }
}

/* NXDN TS 1-A 7.2.1 EHR vocoder test patterns (49-bit voice data):
 *   tone: 1031 Hz single tone at -22 dBm0 (0 dBm0 = 3.14 dB below a
 *         full-scale sine, so amplitude 32768 * 10^(-25.14/20) = 1817).
 * (The silence pattern uses a pitch index of 120-127, which this decoder
 * conceals like a lost frame.) */
static int test_nxdn_vectors(void)
{
    voc_hr_state d;
    voc_params p;
    uint8_t b[VOC_HR_BITS];
    int l, lm = 1, ok = 1;
    float f0, a = 0, want = 32768.0f * powf(10.0f, -25.14f / 20.0f);

    voc_hr_init(&d);
    hex_bits("FEE212121210", VOC_HR_BITS, b);
    if (voc_hr_decode(&d, b, &p) != VOC_HR_TONE)
        ok = 0;
    f0 = p.w0 * VOC_FS / (2.0f * (float)M_PI);
    for (l = 1; l <= p.L; l++)
        if (p.amp[l] > a) {
            a = p.amp[l];
            lm = l;
        }
    if (fabsf(lm * f0 - 1031.25f) > 1.0f || fabsf(20.0f * log10f(a / want)) > 0.5f)
        ok = 0;
    printf("nxdn tone vector: %.2f Hz, %+.2f dB re -22 dBm0\n", lm * f0, 20.0f * log10f(a / want));

    printf("nxdn vectors: %s\n", ok ? "PASS" : "FAIL");
    return ok;
}

/* On-air position of bit s of c0 c1 u2 u3 (see ambe2hr.h). */
static int ch_pos(int s)
{
    return 4 * (s % 18) + s / 18;
}

/* 72-bit channel frame: the NXDN TS 1-A 7.2.1 EHR test vectors (tone and
 * silence, 49 and 72 bits) both ways; clean round trip; one error in c0
 * plus two in c1 corrected. */
static int test_fec72(void)
{
    static const char *vec[2][2] = {
        { "FEE2121212100", "CEA8FE83ACC458200A" },
        { "F801A99F8CE08", "B9E881526173002A6B" },
    };
    int i, j, fails = 0;
    for (i = 0; i < 2; i++) {
        uint8_t v[52], ch[VOC_HR_CH_BITS], want[VOC_HR_CH_BITS], out[VOC_HR_BITS];
        hex_bits(vec[i][0], 52, v);
        hex_bits(vec[i][1], 72, want);
        voc_hr_fec_encode(v, ch);
        if (memcmp(ch, want, sizeof(ch)))
            fails++;
        if (voc_hr_fec_decode(want, out) != 0 || memcmp(v, out, VOC_HR_BITS))
            fails++;
    }
    for (i = 0; i < 500; i++) {
        uint8_t v[VOC_HR_BITS], ch[VOC_HR_CH_BITS], out[VOC_HR_BITS];
        for (j = 0; j < VOC_HR_BITS; j++)
            v[j] = rnd() & 1;
        voc_hr_fec_encode(v, ch);
        if (voc_hr_fec_decode(ch, out) != 0 || memcmp(v, out, VOC_HR_BITS))
            fails++;
        ch[ch_pos(rnd() % 24)] ^= 1;
        j = rnd() % 23;
        ch[ch_pos(24 + j)] ^= 1;
        ch[ch_pos(24 + (j + 1 + rnd() % 22) % 23)] ^= 1;
        if (voc_hr_fec_decode(ch, out) < 0 || memcmp(v, out, 24))
            fails++;
    }
    printf("fec72: %s\n", fails ? "FAIL" : "PASS");
    return fails == 0;
}

/* Parameter-domain transcoding: re-quantising decoded parameters should
 * reproduce the same bits (idempotent quantiser), so hr -> params -> hr
 * adds no loss. Require >= 95% identical frames. */
static int test_requant(void)
{
    voc_hr_state e1, d1, e2;
    int i, same = 0, n = 1000;
    voc_hr_init(&e1);
    voc_hr_init(&d1);
    voc_hr_init(&e2);
    for (i = 0; i < n; i++) {
        voc_params in, mid;
        uint8_t b1[VOC_HR_BITS], b2[VOC_HR_BITS];
        random_params(&in);
        voc_hr_encode(&e1, &in, b1);
        voc_hr_decode(&d1, b1, &mid);
        voc_hr_encode(&e2, &mid, b2);
        same += !memcmp(b1, b2, VOC_HR_BITS);
    }
    printf("requantise: %s (%d/%d frames identical)\n", same >= 0.95 * n ? "PASS" : "FAIL", same, n);
    return same >= 0.95 * n;
}

static int test_tones(void)
{
    static const float freqs[] = { 156.25f, 406.25f, 1000.0f, 2031.25f, 3593.75f };
    int i, fails = 0;
    for (i = 0; i < 5; i++) {
        voc_hr_state e, d;
        voc_params in, out;
        uint8_t bits[VOC_HR_BITS];
        float f0 = freqs[i] / ceilf(freqs[i] / 400.0f), fo;
        int h = (int)lrintf(freqs[i] / f0), l, hm = 0;
        voc_hr_init(&e);
        voc_hr_init(&d);
        memset(&in, 0, sizeof(in));
        in.w0 = 2.0f * (float)M_PI * f0 / VOC_FS;
        in.L = voc_num_harmonics(in.w0);
        in.amp[h] = 5000.0f;
        for (l = 1; l <= in.L; l++)
            in.voiced[l] = 1;
        voc_hr_encode(&e, &in, bits);
        if (voc_hr_decode(&d, bits, &out) != VOC_HR_TONE) {
            printf("FAIL tone %.2f Hz: not sent as tone frame\n", freqs[i]);
            fails++;
            continue;
        }
        for (l = 1; l <= out.L; l++)
            if (out.amp[l] > out.amp[hm])
                hm = l;
        fo = hm * out.w0 * VOC_FS / (2.0f * (float)M_PI);
        if (fabsf(fo - freqs[i]) > 0.5f || fabsf(20 * log10f(out.amp[hm] / 5000.0f)) > 0.5f) {
            printf("FAIL tone %.2f Hz: got %.2f Hz amp %.0f\n", freqs[i], fo, out.amp[hm]);
            fails++;
        }
    }
    printf("tone frames: %s\n", fails ? "FAIL" : "PASS");
    return fails == 0;
}

static int test_fuzz(void)
{
    voc_hr_state d;
    int i, l, bad = 0, counts[3] = { 0 };
    voc_hr_init(&d);
    for (i = 0; i < 20000; i++) {
        uint8_t bits[VOC_HR_BITS];
        voc_params p;
        int r;
        for (l = 0; l < VOC_HR_BITS; l++)
            bits[l] = rnd() & 1;
        r = voc_hr_decode(&d, bits, &p);
        counts[r + 1]++;
        if (r == VOC_HR_INVALID)
            continue;
        if (!(p.w0 > 0 && p.L >= 1 && p.L <= VOC_MAX_HARM))
            bad++;
        for (l = 1; l <= p.L; l++)
            if (!(p.amp[l] >= 0 && p.amp[l] < 1e7f))
                bad++;
    }
    printf("fuzz: %s (voice %d, tone %d, invalid %d, bad %d)\n", bad ? "FAIL" : "PASS",
           counts[1], counts[2], counts[0], bad);
    return bad == 0;
}

/* Full pipeline on the 16 DTMF digits: both tones come out within the
 * DTMF frequency tolerance (1.5%; Appendix C carries e.g. 1633 Hz as
 * 7 x 234.26 = 1639.8 Hz) at the right level (within 2 dB). */
static double tone_db(const int16_t *x, int len, double f, double a)
{
    int n;
    {
        double best = 0, df;
        for (df = -0.015 * f; df <= 0.015 * f; df += 0.25) {
            double r = 0, i2 = 0, g = 2 * M_PI * (f + df) / VOC_FS, pw;
            for (n = 0; n < len; n++) {
                double w = 0.5 - 0.5 * cos(2 * M_PI * n / len);
                r += x[n] * w * cos(g * n);
                i2 += x[n] * w * sin(g * n);
            }
            pw = (r * r + i2 * i2);
            if (pw > best)
                best = pw;
        }
        /* coherent gain of Hann = len/2; amplitude = 2|X|/(len/2) */
        return 20 * log10(2 * sqrt(best) / (len / 2.0) / a);
    }
}

static int test_dtmf(void)
{
    static const int lo[4] = { 697, 770, 852, 941 }, hi[4] = { 1209, 1336, 1477, 1633 };
    int r, c, fails = 0, n, i, N = 25 * VOC_FRAME;
    for (r = 0; r < 4; r++)
        for (c = 0; c < 4; c++) {
            int16_t in[25 * VOC_FRAME], out[25 * VOC_FRAME];
            voc_analyzer *an = voc_analyzer_new();
            voc_synth *sy = voc_synth_new(1);
            voc_tonedet td;
            voc_hr_state e, d;
            double l1, l2, a = 6000;
            int ntone = 0;
            voc_tonedet_init(&td);
            voc_hr_init(&e);
            voc_hr_init(&d);
            for (n = 0; n < N; n++)
                in[n] = (int16_t)lrint(a * sin(2 * M_PI * lo[r] * n / VOC_FS) +
                                       a * sin(2 * M_PI * hi[c] * n / VOC_FS));
            for (i = 0; i < 25; i++) {
                voc_params p;
                uint8_t bits[VOC_HR_BITS];
                int f1, f2;
                float ta;
                voc_analyze(an, in + i * VOC_FRAME, &p);
                if (!(voc_tonedet_run(&td, in + i * VOC_FRAME, &f1, &f2, &ta) &&
                      voc_hr_encode_dual(f1, f2, ta, bits)))
                    voc_hr_encode(&e, &p, bits);
                ntone += voc_hr_decode(&d, bits, &p) == VOC_HR_TONE;
                voc_synthesize(sy, &p, out + i * VOC_FRAME);
            }
            l1 = tone_db(out + 8 * VOC_FRAME, 12 * VOC_FRAME, lo[r], a);
            l2 = tone_db(out + 8 * VOC_FRAME, 12 * VOC_FRAME, hi[c], a);
            if (ntone < 22 || fabs(l1) > 2 || fabs(l2) > 2) {
                printf("FAIL DTMF %d+%d: tone frames %d/25, levels %+.2f %+.2f dB\n",
                       lo[r], hi[c], ntone, l1, l2);
                fails++;
            }
            voc_analyzer_free(an);
            voc_synth_free(sy);
        }
    printf("dtmf: %s\n", fails ? "FAIL" : "PASS");
    return fails == 0;
}

int main(void)
{
    int ok = test_lockstep();
    ok &= test_dtmf();
    ok &= test_reduced();
    ok &= test_conceal();
    ok &= test_nxdn_vectors();
    ok &= test_fec72();
    ok &= test_requant();
    ok &= test_tones();
    ok &= test_fuzz();
    printf("test_hr: %s\n", ok ? "PASS" : "FAIL");
    return ok ? 0 : 1;
}
#endif
