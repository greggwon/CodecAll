/*
 * voc_ysf.h - Yaesu System Fusion (YSF) voice: the radio frame a YSF
 * reflector sends, in, the AMBE+2 voice frames (or the audio) out.
 *
 * A YSF reflector (UDP port 42000) sends "YSFD" packets of 155 bytes:
 *
 *   "YSFD" + gateway(10) + source(10) + destination(10) + 1 byte
 *   (bit 0 = end of transmission) + the 120-byte radio frame
 *
 * The radio frame starts at byte 35. Pass those 120 bytes here.
 *
 * Only the DN mode (V/D mode type 2), which almost every station uses, has
 * voice these functions can decode. Voice FR (VW) mode frames return
 * VOC_YSF_OTHER_MODE.
 *
 * Needs the half-rate modes (built with HR=1, see docs/PATENTS.md).
 */
#ifndef VOC_YSF_H
#define VOC_YSF_H

#include <stdint.h>

#include "voc_codec.h"

#ifdef __cplusplus
extern "C" {
#endif

#define VOC_YSF_FRAME_BYTES   120  /* radio frame, at byte 35 of a YSFD packet */
#define VOC_YSF_PACKET_BYTES  155  /* a whole YSFD packet */
#define VOC_YSF_VOICE_FRAMES  5    /* AMBE+2 frames per radio frame (100 ms) */
#define VOC_YSF_VOICE_BITS    49   /* bits per AMBE+2 frame, VOC_MODE_HR49 */
#define VOC_YSF_SAMPLES       800  /* 5 x 160 samples at 8000 Hz = 100 ms */

/* Results */
#define VOC_YSF_VOICE          5   /* a voice frame: 5 AMBE+2 frames */
#define VOC_YSF_NO_VOICE       0   /* header or terminator: no audio in it */
#define VOC_YSF_BAD_FRAME     -1   /* the frame's control field (FICH) failed its check */
#define VOC_YSF_OTHER_MODE    -2   /* voice in a mode not decoded (Voice FR / VW, V/D type 1) */
#define VOC_YSF_NO_DECODER    -3   /* d is NULL: voc_dec_new(VOC_MODE_HR49) returns NULL
                                      when the library was built without HR=1 */

/*
 * The five 49-bit AMBE+2 voice frames in a 120-byte radio frame, one bit
 * per byte (0 or 1), first transmitted first, ready for voc_decode() with a
 * VOC_MODE_HR49 decoder. Returns one of the results above; voice[] is
 * filled only for VOC_YSF_VOICE.
 */
int voc_ysf_voice(const uint8_t frame[VOC_YSF_FRAME_BYTES],
                  uint8_t voice[VOC_YSF_VOICE_FRAMES][VOC_YSF_VOICE_BITS]);

/*
 * The whole job in one call: a 120-byte radio frame in, 100 ms of audio out
 * (800 samples, 8000 Hz, mono, signed 16-bit), decoded with d, which must
 * be voc_dec_new(VOC_MODE_HR49), one per talker stream.
 * Returns VOC_YSF_SAMPLES (800) when pcm[] holds audio, otherwise one of
 * the other results above (and pcm[] is untouched).
 */
int voc_ysf_decode(voc_dec *d, const uint8_t frame[VOC_YSF_FRAME_BYTES],
                   int16_t pcm[VOC_YSF_SAMPLES]);

#ifdef __cplusplus
}
#endif

#endif
