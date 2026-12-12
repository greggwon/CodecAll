/*
 * codec.c - mode dispatch behind include/voc_codec.h.
 */
#include "voc_codec.h"
#include "voc.h"
#include "ambe2hr.h"
#include "tonedet.h"
#include "dstar.h"
#include "imbe.h"
#include "gsm610.h"

#include <stdlib.h>
#include <string.h>

#ifdef VOC_ENABLE_CODEC2
#include <codec2/codec2.h>
#endif

/* Frame error processing for the 72-bit frames (hr72, D-STAR): conceal
 * when c0 is uncorrectable or more than this many bits were corrected in
 * total. */
#define HR72_MAX_CORRECTED 5

/* IMBE frame repeat (TIA-102.BABA Section 7.7, with the error rate
 * estimate taken as zero): c0 had 2 or more errors and 10 or more bits
 * were corrected in all. */
#define IMBE_REPEAT_E0 2
#define IMBE_REPEAT_ET 10

static const char *const mode_names[VOC_MODE_COUNT] = {
    "model", "hr", "hr72", "c2-3200", "c2-1600", "dstar", "imbe", "imbe144", "gsm",
};

struct voc_enc {
    voc_mode      mode;
    voc_analyzer *an;
    voc_params    last;         /* VOC_MODE_MODEL pass-through */
    voc_dstar_enc ds;
    voc_imbe_state imbe;
    voc_gsm_enc   gsm;
#ifdef VOC_ENABLE_AMBE2_HR
    voc_hr_state  hr;
    voc_tonedet   td;
#endif
#ifdef VOC_ENABLE_CODEC2
    struct CODEC2 *c2;
#endif
};

struct voc_dec {
    voc_mode      mode;
    voc_synth    *sy;
    voc_enc      *link;
    voc_dstar_state ds;
    voc_imbe_state imbe;
    voc_gsm_dec   gsm;
    int           fec_errors;   /* corrected in the last imbe144 frame */
#ifdef VOC_ENABLE_AMBE2_HR
    voc_hr_state  hr;
#endif
#ifdef VOC_ENABLE_CODEC2
    struct CODEC2 *c2;
#endif
};

int voc_mode_by_name(const char *name)
{
    int i;
    for (i = 0; i < VOC_MODE_COUNT; i++)
        if (!strcmp(name, mode_names[i]))
            return i;
    return -1;
}

const char *voc_mode_name(voc_mode m)
{
    return (unsigned)m < VOC_MODE_COUNT ? mode_names[m] : "?";
}

static int mode_built(voc_mode m)
{
    switch (m) {
    case VOC_MODE_MODEL:
    case VOC_MODE_DSTAR:
    case VOC_MODE_IMBE:
    case VOC_MODE_IMBE144:
    case VOC_MODE_GSM:
        return 1;
    case VOC_MODE_HR49:
    case VOC_MODE_HR72:
#ifdef VOC_ENABLE_AMBE2_HR
        return 1;
#else
        return 0;
#endif
    case VOC_MODE_C2_3200:
    case VOC_MODE_C2_1600:
#ifdef VOC_ENABLE_CODEC2
        return 1;
#else
        return 0;
#endif
    default:
        return 0;
    }
}

#ifdef VOC_ENABLE_CODEC2
static struct CODEC2 *c2_open(voc_mode m)
{
    return codec2_create(m == VOC_MODE_C2_3200 ? CODEC2_MODE_3200
                                               : CODEC2_MODE_1600);
}

/* libcodec2 packs bits MSB first into bytes. */
static void c2_unpack(const unsigned char *by, int n, uint8_t *bits)
{
    int i;
    for (i = 0; i < n; i++)
        bits[i] = (by[i >> 3] >> (7 - (i & 7))) & 1;
}

static void c2_pack(const uint8_t *bits, int n, unsigned char *by)
{
    int i;
    memset(by, 0, (n + 7) / 8);
    for (i = 0; i < n; i++)
        by[i >> 3] |= (bits[i] & 1) << (7 - (i & 7));
}
#endif

voc_enc *voc_enc_new(voc_mode m)
{
    voc_enc *e;
    if (!mode_built(m))
        return NULL;
    e = calloc(1, sizeof(*e));
    if (!e)
        return NULL;
    e->mode = m;
    switch (m) {
    case VOC_MODE_MODEL:
    case VOC_MODE_HR49:
    case VOC_MODE_HR72:
        e->an = voc_analyzer_new();
#ifdef VOC_ENABLE_AMBE2_HR
        voc_hr_init(&e->hr);
        voc_tonedet_init(&e->td);
#endif
        break;
    case VOC_MODE_DSTAR:
        e->an = voc_analyzer_new();
        if (e->an)
            voc_analyzer_set_octave_check(e->an, 1);
        voc_dstar_enc_init(&e->ds);
        break;
    case VOC_MODE_IMBE:
    case VOC_MODE_IMBE144:
        e->an = voc_analyzer_new();
        voc_imbe_init(&e->imbe);
        break;
    case VOC_MODE_GSM:
        voc_gsm_enc_init(&e->gsm);
        break;
    default:
#ifdef VOC_ENABLE_CODEC2
        e->c2 = c2_open(m);
#endif
        break;
    }
    return e;
}

voc_dec *voc_dec_new(voc_mode m)
{
    voc_dec *d;
    if (!mode_built(m))
        return NULL;
    d = calloc(1, sizeof(*d));
    if (!d)
        return NULL;
    d->mode = m;
    switch (m) {
    case VOC_MODE_MODEL:
    case VOC_MODE_HR49:
    case VOC_MODE_HR72:
        d->sy = voc_synth_new(1);
#ifdef VOC_ENABLE_AMBE2_HR
        voc_hr_init(&d->hr);
#endif
        break;
    case VOC_MODE_DSTAR:
        d->sy = voc_synth_new(1);
        if (d->sy)
            voc_synth_set_jitter(d->sy, DS_JITTER_HZ);
        voc_dstar_init(&d->ds);
        break;
    case VOC_MODE_IMBE:
    case VOC_MODE_IMBE144:
        d->sy = voc_synth_new(1);
        voc_imbe_init(&d->imbe);
        break;
    case VOC_MODE_GSM:
        voc_gsm_dec_init(&d->gsm);
        break;
    default:
#ifdef VOC_ENABLE_CODEC2
        d->c2 = c2_open(m);
#endif
        break;
    }
    return d;
}

void voc_enc_free(voc_enc *e)
{
    if (!e)
        return;
    voc_analyzer_free(e->an);
#ifdef VOC_ENABLE_CODEC2
    if (e->c2)
        codec2_destroy(e->c2);
#endif
    free(e);
}

void voc_dec_free(voc_dec *d)
{
    if (!d)
        return;
    voc_synth_free(d->sy);
#ifdef VOC_ENABLE_CODEC2
    if (d->c2)
        codec2_destroy(d->c2);
#endif
    free(d);
}

static int frame_samples(voc_mode m)
{
    return m == VOC_MODE_C2_1600 ? 2 * VOC_FRAME : VOC_FRAME;
}

static int frame_bits(voc_mode m)
{
    switch (m) {
    case VOC_MODE_HR49: return 49;
    case VOC_MODE_HR72: return 72;
    case VOC_MODE_C2_3200:
    case VOC_MODE_C2_1600: return 64;
    case VOC_MODE_DSTAR: return DS_FRAME_BITS;
    case VOC_MODE_IMBE: return VOC_IMBE_BITS;
    case VOC_MODE_IMBE144: return VOC_IMBE_CH_BITS;
    case VOC_MODE_GSM: return VOC_GSM_BITS;
    default: return 0;
    }
}

int voc_enc_frame_samples(const voc_enc *e) { return frame_samples(e->mode); }
int voc_enc_frame_bits(const voc_enc *e) { return frame_bits(e->mode); }
int voc_dec_frame_samples(const voc_dec *d) { return frame_samples(d->mode); }
int voc_dec_frame_bits(const voc_dec *d) { return frame_bits(d->mode); }

void voc_codec_link(voc_enc *e, voc_dec *d)
{
    d->link = e;
}

void voc_encode(voc_enc *e, const int16_t *pcm, uint8_t *bits)
{
    voc_params p;
    switch (e->mode) {
    case VOC_MODE_MODEL:
        voc_analyze(e->an, pcm, &e->last);
        break;
#ifdef VOC_ENABLE_AMBE2_HR
    case VOC_MODE_HR49:
    case VOC_MODE_HR72: {
        uint8_t v[VOC_HR_BITS];
        int f1, f2;
        float ta;
        voc_analyze(e->an, pcm, &p);
        if (!(voc_tonedet_run(&e->td, pcm, &f1, &f2, &ta) &&
              voc_hr_encode_dual(f1, f2, ta, v)))
            voc_hr_encode(&e->hr, &p, v);
        if (e->mode == VOC_MODE_HR72)
            voc_hr_fec_encode(v, bits);
        else
            memcpy(bits, v, VOC_HR_BITS);
        break;
    }
#endif
    case VOC_MODE_DSTAR: {
        uint8_t v[DS_VOICE_BITS];
        voc_analyze(e->an, pcm, &p);
        voc_dstar_encode(&e->ds, &p, v);
        voc_dstar_pack(v, bits);
        break;
    }
    case VOC_MODE_IMBE:
    case VOC_MODE_IMBE144:
        voc_analyze(e->an, pcm, &p);
        voc_encode_params(e, &p, bits);
        break;
    case VOC_MODE_GSM: {
        int16_t par[VOC_GSM_PARAMS];
        voc_gsm_encode(&e->gsm, pcm, par);
        voc_gsm_pack(par, bits);
        break;
    }
#ifdef VOC_ENABLE_CODEC2
    case VOC_MODE_C2_3200:
    case VOC_MODE_C2_1600: {
        unsigned char by[8];
        codec2_encode(e->c2, by, (short *)pcm);
        c2_unpack(by, 64, bits);
        break;
    }
#endif
    default:
        break;
    }
    (void)p;
}

int voc_decode(voc_dec *d, const uint8_t *bits, int16_t *pcm)
{
    voc_params p;
    int ret = 0;
    switch (d->mode) {
    case VOC_MODE_MODEL:
        if (d->link)
            p = d->link->last;
        else
            memset(&p, 0, sizeof(p));
        if (p.L == 0) {
            p.w0 = 0.1f;
            p.L = 1;
        }
        voc_synthesize(d->sy, &p, pcm);
        break;
#ifdef VOC_ENABLE_AMBE2_HR
    case VOC_MODE_HR49:
        if (voc_hr_decode(&d->hr, bits, &p) == VOC_HR_INVALID)
            ret = -1;
        voc_synthesize(d->sy, &p, pcm);
        break;
    case VOC_MODE_HR72: {
        uint8_t v[VOC_HR_BITS];
        int nerr = voc_hr_fec_decode(bits, v);
        if (nerr < 0 || nerr > HR72_MAX_CORRECTED) {
            voc_hr_conceal(&d->hr, &p);
            ret = -1;
        } else {
            if (voc_hr_decode(&d->hr, v, &p) == VOC_HR_INVALID)
                ret = -1;
            else
                ret = nerr;
        }
        voc_synthesize(d->sy, &p, pcm);
        break;
    }
#endif
    case VOC_MODE_DSTAR: {
        uint8_t v[DS_VOICE_BITS];
        int nerr = voc_dstar_unpack(bits, v);
        if (nerr < 0 || nerr > HR72_MAX_CORRECTED) {
            voc_dstar_conceal(&d->ds, &p);
            ret = -1;
        } else {
            voc_dstar_decode_voice(&d->ds, v, &p);
            ret = nerr;
        }
        voc_synthesize(d->sy, &p, pcm);
        break;
    }
    case VOC_MODE_IMBE:
    case VOC_MODE_IMBE144:
        ret = voc_decode_params(d, bits, &p);
        voc_synthesize(d->sy, &p, pcm);
        if (ret >= 0)
            ret = d->mode == VOC_MODE_IMBE144 ? d->fec_errors : 0;
        break;
    case VOC_MODE_GSM: {
        int16_t par[VOC_GSM_PARAMS];
        if (voc_gsm_unpack(bits, par) < 0) {
            voc_gsm_conceal(&d->gsm, pcm);
            ret = -1;
        } else
            voc_gsm_decode(&d->gsm, par, pcm);
        break;
    }
#ifdef VOC_ENABLE_CODEC2
    case VOC_MODE_C2_3200:
    case VOC_MODE_C2_1600: {
        unsigned char by[8];
        c2_pack(bits, 64, by);
        codec2_decode(d->c2, pcm, by);
        break;
    }
#endif
    default:
        memset(pcm, 0, sizeof(int16_t) * frame_samples(d->mode));
        break;
    }
    return ret;
}

void voc_decode_erasure(voc_dec *d, int16_t *pcm)
{
    voc_params p;
    switch (d->mode) {
#ifdef VOC_ENABLE_AMBE2_HR
    case VOC_MODE_HR49:
    case VOC_MODE_HR72:
        voc_hr_conceal(&d->hr, &p);
        voc_synthesize(d->sy, &p, pcm);
        return;
#endif
    case VOC_MODE_DSTAR:
        voc_dstar_conceal(&d->ds, &p);
        voc_synthesize(d->sy, &p, pcm);
        return;
    case VOC_MODE_IMBE:
    case VOC_MODE_IMBE144:
        voc_imbe_conceal(&d->imbe, &p);
        voc_synthesize(d->sy, &p, pcm);
        return;
    case VOC_MODE_GSM:
        voc_gsm_conceal(&d->gsm, pcm);
        return;
    default:
        /* Modes without concealment of their own: silence. */
        memset(pcm, 0, sizeof(int16_t) * frame_samples(d->mode));
        (void)p;
        return;
    }
}

int voc_decode_params(voc_dec *d, const uint8_t *bits, void *params)
{
    voc_params *p = params;
    switch (d->mode) {
    case VOC_MODE_IMBE:
        return voc_imbe_decode(&d->imbe, bits, p);
    case VOC_MODE_IMBE144: {
        uint8_t u[VOC_IMBE_BITS];
        int e0, et = voc_imbe_fec_decode(bits, u, &e0);
        d->fec_errors = et;
        if (e0 >= IMBE_REPEAT_E0 && et >= IMBE_REPEAT_ET) {
            voc_imbe_conceal(&d->imbe, p);
            return -1;
        }
        return voc_imbe_decode(&d->imbe, u, p) < 0 ? -1 : 0;
    }
#ifdef VOC_ENABLE_AMBE2_HR
    case VOC_MODE_HR49: {
        int r = voc_hr_decode(&d->hr, bits, p);
        return r == VOC_HR_TONE ? 1 : r == VOC_HR_INVALID ? -1 : 0;
    }
    case VOC_MODE_HR72: {
        uint8_t v[VOC_HR_BITS];
        int nerr = voc_hr_fec_decode(bits, v), r;
        if (nerr < 0 || nerr > HR72_MAX_CORRECTED) {
            voc_hr_conceal(&d->hr, p);
            return -1;
        }
        r = voc_hr_decode(&d->hr, v, p);
        return r == VOC_HR_TONE ? 1 : r == VOC_HR_INVALID ? -1 : 0;
    }
#endif
    default:
        (void)p;
        (void)bits;
        return -2;
    }
}

int voc_encode_params(voc_enc *e, const void *params, uint8_t *bits)
{
    const voc_params *p = params;
    switch (e->mode) {
    case VOC_MODE_IMBE:
        voc_imbe_encode(&e->imbe, p, bits);
        return 0;
    case VOC_MODE_IMBE144: {
        uint8_t u[VOC_IMBE_BITS];
        voc_imbe_encode(&e->imbe, p, u);
        voc_imbe_fec_encode(u, bits);
        return 0;
    }
#ifdef VOC_ENABLE_AMBE2_HR
    case VOC_MODE_HR49:
        voc_hr_encode(&e->hr, p, bits);
        return 0;
    case VOC_MODE_HR72: {
        uint8_t v[VOC_HR_BITS];
        voc_hr_encode(&e->hr, p, v);
        voc_hr_fec_encode(v, bits);
        return 0;
    }
#endif
    default:
        (void)p;
        (void)bits;
        return -2;
    }
}
