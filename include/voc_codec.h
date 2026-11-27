/*
 * voc_codec.h - one interface for every bitstream mode: PCM frames in,
 * bits out (encoder); bits in, PCM frames out (decoder).
 *
 * Bits are passed one per byte (0/1), first transmitted bit first.
 */
#ifndef VOC_CODEC_H
#define VOC_CODEC_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum {
    VOC_MODE_MODEL,     /* unquantised MBE parameters (no bitstream; testing) */
    VOC_MODE_HR49,      /* half-rate 49-bit voice frame, 2450 bps (HR=1) */
    VOC_MODE_HR72,      /* half-rate 72-bit channel frame, 3600 bps (HR=1) */
    VOC_MODE_C2_3200,   /* Codec 2 3200 (M17 voice), via libcodec2 (C2=1) */
    VOC_MODE_C2_1600,   /* Codec 2 1600 (M17 voice+data), via libcodec2 (C2=1) */
    VOC_MODE_DSTAR,     /* D-STAR AMBE 72-bit frame, 3600 bps (tables estimated) */
    VOC_MODE_IMBE,      /* IMBE full-rate 88-bit voice frame, 4400 bps (P25) */
    VOC_MODE_IMBE144,   /* IMBE full-rate 144-bit channel frame, 7200 bps */
    VOC_MODE_GSM,       /* GSM 06.10 full rate, 264-bit RTP frame (EchoLink) */
    VOC_MODE_COUNT
} voc_mode;

typedef struct voc_enc voc_enc;
typedef struct voc_dec voc_dec;

/* Mode lookup by name ("model", "hr", "hr72", "c2-3200", "c2-1600", "dstar",
 * "imbe", "imbe144", "gsm").
 * Returns -1 if unknown. */
int         voc_mode_by_name(const char *name);
const char *voc_mode_name(voc_mode m);

/* NULL if the mode was not compiled in. */
voc_enc *voc_enc_new(voc_mode m);
voc_dec *voc_dec_new(voc_mode m);
void     voc_enc_free(voc_enc *e);
void     voc_dec_free(voc_dec *d);

int voc_enc_frame_samples(const voc_enc *e);    /* 160 or 320 */
int voc_enc_frame_bits(const voc_enc *e);       /* 0 for VOC_MODE_MODEL */
int voc_dec_frame_samples(const voc_dec *d);
int voc_dec_frame_bits(const voc_dec *d);

/* VOC_MODE_MODEL has no bitstream: encoder and decoder must be paired with
 * voc_codec_link() so the parameters pass straight through. */
void voc_codec_link(voc_enc *e, voc_dec *d);

void voc_encode(voc_enc *e, const int16_t *pcm, uint8_t *bits);
/* Returns the number of channel bit errors corrected (0 for modes without
 * FEC), or -1 if the frame was unusable and concealed. */
int  voc_decode(voc_dec *d, const uint8_t *bits, int16_t *pcm);
/* Frame lost by the transport: conceal. */
void voc_decode_erasure(voc_dec *d, int16_t *pcm);

/*
 * Parameter-domain access for the MBE-family modes (model, hr, hr72), used
 * for transcoding without a decode-to-PCM/re-encode tandem.
 * voc_decode_params returns 0 voice, 1 tone frame, -1 concealed, -2 if the
 * mode has no MBE parameter layer. voc_encode_params returns 0, or -2.
 */
int voc_decode_params(voc_dec *d, const uint8_t *bits, void *params /* voc_params* */);
int voc_encode_params(voc_enc *e, const void *params /* voc_params* */, uint8_t *bits);

#ifdef __cplusplus
}
#endif

#endif
