/*
 * gsm610.h - GSM 06.10 full-rate RPE-LTP speech codec (EchoLink voice),
 * 13 kbit/s, written from ETSI EN 300 961 V8.1.1 (GSM 06.10 version
 * 8.1.1), clause 5: the bit-exact fixed point description. Checked against
 * the standard's digital test sequences (3GPP TS 46.010 disks 1-3).
 *
 * A frame is 160 samples (20 ms) and 76 coded parameters, in the order of
 * Table 1.1: LARc[1..8], then per sub-segment Nc, bc, Mc, xmaxc,
 * xMc[0..12]. On the network (RTP payload type 3, RFC 3551 4.5.8) the
 * parameters follow a 4-bit 0xD signature, MSB first: 264 bits, 33 bytes.
 */
#ifndef VOC_GSM610_H
#define VOC_GSM610_H

#include <stdint.h>

#define VOC_GSM_PARAMS    76
#define VOC_GSM_BITS      264

typedef struct {
    int16_t z1;                 /* 5.2.2 offset compensation */
    int32_t L_z2;
    int16_t mp;                 /* 5.2.3 pre-emphasis */
    int16_t LARpp_prev[9];      /* 5.2.9.1, LARpp(j-1)[1..8] */
    int16_t u[8];               /* 5.2.10 short term analysis filter */
    int16_t dp[120];            /* 5.2.18, dp[-120..-1] */
} voc_gsm_enc;

typedef struct {
    int16_t nrp;                /* 5.3.2 last valid LTP lag */
    int16_t drp[120];           /* 5.3.2, drp[-120..-1] */
    int16_t LARpp_prev[9];
    int16_t v[9];               /* 5.3.4 short term synthesis filter */
    int16_t msr;                /* 5.3.5 de-emphasis */
    int16_t last[VOC_GSM_PARAMS];   /* last good frame, for substitution */
    int     nbad;
} voc_gsm_dec;

void voc_gsm_enc_init(voc_gsm_enc *s);
void voc_gsm_dec_init(voc_gsm_dec *s);

/* 160 linear samples (the 13 most significant bits are used) in, 76
 * parameters out. */
void voc_gsm_encode(voc_gsm_enc *s, const int16_t pcm[160],
                    int16_t par[VOC_GSM_PARAMS]);
/* 76 parameters in, 160 samples out (13 bits, left justified). */
void voc_gsm_decode(voc_gsm_dec *s, const int16_t par[VOC_GSM_PARAMS],
                    int16_t pcm[160]);
/* Lost frame: repeat the last good one, then fade to silence. */
void voc_gsm_conceal(voc_gsm_dec *s, int16_t pcm[160]);

/* RFC 3551 packing, one bit per byte. unpack returns -1 without the 0xD
 * signature. */
void voc_gsm_pack(const int16_t par[VOC_GSM_PARAMS], uint8_t bits[VOC_GSM_BITS]);
int  voc_gsm_unpack(const uint8_t bits[VOC_GSM_BITS], int16_t par[VOC_GSM_PARAMS]);

#endif
