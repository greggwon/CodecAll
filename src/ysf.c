/*
 * ysf.c - Yaesu System Fusion radio frames to AMBE+2 voice frames (receive).
 * A C port of Omnivox's YSFCodec (kmp/shared/.../net/YSF.kt), from Yaesu
 * "Amateur Radio Digital Specs" rev. 1.01 (2014):
 *
 *   frame (960 bits)  = FS 40 | FICH 200 | payload 720
 *   CC payload, V/D mode type 2 ("DN") = 5 x (DCH 40 | VCH 72 | VeCH 32)
 *   FICH: 32 info bits + CRC-16 (x^16+x^12+x^5+1, init 0, inverted),
 *     4 x Golay(24,12) (data first), 4 tail bits, rate 1/2 K=5 trellis
 *     code (G1 = 1+x^3+x^4, G2 = 1+x+x^2+x^4), dibits interleaved
 *     5 wide x 20 deep.
 *   VCH+VeCH: the 49-bit AMBE+2 frame; first 27 bits sent three times,
 *     then the other 22, then a 0 bit (104); whitened with PN(9,5);
 *     interleaved 26 wide x 4 deep.
 */
#include "voc_ysf.h"

#include <string.h>

/* PN(9,5) whitening sequence (Figure 4-28; S08..S00 start 111001001), the
 * first 104 bits, restarted for each unit. */
static const uint8_t whitening[104] = {
    1, 0, 0, 1, 0, 0, 1, 1, 1, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 0, 0, 1, 0, 0,
    1, 0, 0, 0, 0, 1, 1, 0, 0, 1, 1, 1, 0, 0, 0, 0, 1, 0, 1, 1, 1, 1, 0, 1, 1, 0,
    1, 1, 0, 0, 1, 1, 0, 1, 0, 0, 0, 0, 1, 1, 1, 0, 1, 1, 1, 1, 0, 0, 0, 0, 1, 1,
    1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 1, 1, 1, 1, 0, 1, 1, 1, 1, 1, 0, 0, 0, 1,
};

static int bit_at(const uint8_t *bytes, int i)
{
    return (bytes[i >> 3] >> (7 - (i & 7))) & 1;
}

/* CRC-16, x^16+x^12+x^5+1, register starts at 0, result inverted. */
static unsigned crc16(const uint8_t *bits, int n)
{
    unsigned reg = 0;
    int i;
    for (i = 0; i < n; i++) {
        unsigned fb = ((reg >> 15) & 1) ^ bits[i];
        reg = (reg << 1) & 0xFFFF;
        if (fb)
            reg ^= 0x1021;
    }
    return ~reg & 0xFFFF;
}

/* Hard-decision Viterbi decoder of the rate 1/2, K=5 trellis code:
 * steps pairs of code bits in, steps decoded bits out. */
#define FICH_STEPS 100

static void viterbi(const uint8_t *code, int steps, uint8_t *out)
{
    enum { INF = 1 << 28 };
    int metric[16], next[16];
    uint8_t hist[FICH_STEPS][16], prev[FICH_STEPS][16];
    int i, st, u;
    for (st = 0; st < 16; st++)
        metric[st] = INF;
    metric[0] = 0;
    for (i = 0; i < steps; i++) {
        int r1 = code[2 * i], r2 = code[2 * i + 1];
        for (st = 0; st < 16; st++)
            next[st] = INF;
        for (st = 0; st < 16; st++) {
            if (metric[st] >= INF)
                continue;
            for (u = 0; u <= 1; u++) {
                int x1 = st & 1, x2 = (st >> 1) & 1, x3 = (st >> 2) & 1, x4 = (st >> 3) & 1;
                int g1 = u ^ x3 ^ x4;
                int g2 = u ^ x1 ^ x2 ^ x4;
                int ns = ((st << 1) | u) & 15;
                int m = metric[st] + (g1 != r1) + (g2 != r2);
                if (m < next[ns]) {
                    next[ns] = m;
                    hist[i][ns] = (uint8_t)u;
                    prev[i][ns] = (uint8_t)st;
                }
            }
        }
        memcpy(metric, next, sizeof metric);
    }
    st = 0;
    for (i = steps - 1; i >= 0; i--) {
        out[i] = hist[i][st];
        st = prev[i][st];
    }
}

/* The FICH's 32 information bits, or -1 if its CRC fails. */
static long decode_fich(const uint8_t *frame)
{
    uint8_t raw[200], code[200], dec[FICH_STEPS], data[48];
    int k, j;
    for (k = 0; k < 200; k++)
        raw[k] = (uint8_t)bit_at(frame, 40 + k);
    /* dibits were written 5 wide x 20 deep, read column by column */
    for (k = 0; k < 100; k++) {
        int dst = (k % 20) * 5 + k / 20;
        code[2 * dst] = raw[2 * k];
        code[2 * dst + 1] = raw[2 * k + 1];
    }
    viterbi(code, FICH_STEPS, dec);
    for (j = 0; j < 4; j++) /* Golay(24,12), systematic: data first */
        memcpy(data + 12 * j, dec + 24 * j, 12);
    unsigned long info = 0;
    unsigned crc = 0;
    for (k = 0; k < 32; k++)
        info = (info << 1) | data[k];
    for (k = 32; k < 48; k++)
        crc = (crc << 1) | data[k];
    return crc16(data, 32) == crc ? (long)info : -1;
}

/* 104 received bits from bit offset off -> one 49-bit AMBE+2 frame. */
static void decode_voice(const uint8_t *frame, int off, uint8_t *v)
{
    uint8_t s[104];
    int k, i;
    for (k = 0; k < 104; k++) {
        int j = (k % 4) * 26 + k / 4;
        s[j] = (uint8_t)(bit_at(frame, off + k) ^ whitening[j]);
    }
    for (i = 0; i < 27; i++) /* majority of the three copies */
        v[i] = (uint8_t)(s[3 * i] + s[3 * i + 1] + s[3 * i + 2] >= 2);
    memcpy(v + 27, s + 81, 22);
}

int voc_ysf_voice(const uint8_t frame[VOC_YSF_FRAME_BYTES],
                  uint8_t voice[VOC_YSF_VOICE_FRAMES][VOC_YSF_VOICE_BITS])
{
    long fich;
    int unit;
    fich = decode_fich(frame);
    if (fich < 0)
        return VOC_YSF_BAD_FRAME;
    if (((unsigned long)fich >> 30) != 1) /* frame type: not communication */
        return VOC_YSF_NO_VOICE;
    if ((((unsigned long)fich >> 8) & 3) != 2) /* data type: not V/D mode 2 */
        return VOC_YSF_OTHER_MODE;
    for (unit = 0; unit < VOC_YSF_VOICE_FRAMES; unit++)
        decode_voice(frame, 240 + unit * 144 + 40, voice[unit]);
    return VOC_YSF_VOICE;
}

int voc_ysf_decode(voc_dec *d, const uint8_t frame[VOC_YSF_FRAME_BYTES],
                   int16_t pcm[VOC_YSF_SAMPLES])
{
    uint8_t voice[VOC_YSF_VOICE_FRAMES][VOC_YSF_VOICE_BITS];
    int r, i;
    if (!d)
        return VOC_YSF_NO_DECODER;
    r = voc_ysf_voice(frame, voice);
    if (r != VOC_YSF_VOICE)
        return r;
    for (i = 0; i < VOC_YSF_VOICE_FRAMES; i++)
        voc_decode(d, voice[i], pcm + 160 * i);
    return VOC_YSF_SAMPLES;
}
