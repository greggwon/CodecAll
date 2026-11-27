/*
 * vocodec - command line front end.
 *
 *   vocodec in.wav out.wav      analyse + resynthesise (8 kHz mono PCM16)
 *   vocodec -t in.wav           print per-frame f0 / voicing track
 *   vocodec -m MODE in.wav out.wav through a bitstream mode:
 *       hr       49-bit half-rate voice frame (build with HR=1)
 *       hr72     72-bit half-rate channel frame (HR=1)
 *       c2-3200  Codec 2 3200 / M17 voice (C2=1, needs libcodec2)
 *       c2-1600  Codec 2 1600 / M17 voice+data (C2=1)
 *   The environment variable BER adds random bit errors (e.g. BER=0.01).
 *
 *   vocodec -e MODE in.wav out.bit     encode to a bitstream file
 *   vocodec -d MODE in.bit out.wav     decode a bitstream file
 *   vocodec -x IN OUT in.bit out.bit   transcode between modes
 *
 * Bitstream files: one frame after another, each packed MSB first into
 * ceil(bits/8) bytes (49 -> 7, 72 -> 9, 64 -> 8). hr <-> hr72 transcoding
 * only adds/strips the FEC layer; other MBE-family pairs re-quantise the
 * decoded model parameters; anything else goes through PCM. Set
 * TANDEM=1 to force the PCM path (for comparison).
 *
 * Convert other formats first, e.g.
 *   ffmpeg -i speech.flac -ar 8000 -ac 1 -sample_fmt s16 in.wav
 */
#include "voc.h"
#include "wav.h"
#include "voc_codec.h"
#include "ambe2hr.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int track(const char *path)
{
    int n, rate, i, l;
    int16_t *in = voc_wav_read(path, &n, &rate);
    voc_analyzer *an;
    voc_params p;
    if (!in || rate != VOC_FS) {
        fprintf(stderr, "cannot read %s (need 8 kHz PCM16 WAV)\n", path);
        return 1;
    }
    an = voc_analyzer_new();
    for (i = 0; i < n / VOC_FRAME; i++) {
        int nv = 0;
        double e = 0;
        voc_analyze(an, in + i * VOC_FRAME, &p);
        for (l = 1; l <= p.L; l++) {
            nv += p.voiced[l];
            e += p.amp[l] * p.amp[l];
        }
        printf("%4d %8.2f %3d %3d %6.1f\n", i, p.w0 * VOC_FS / (2 * M_PI),
               p.L, nv, 10 * log10(e + 1e-9));
    }
    voc_analyzer_free(an);
    free(in);
    return 0;
}

static void pack(const uint8_t *bits, int n, uint8_t *by)
{
    int i;
    memset(by, 0, (n + 7) / 8);
    for (i = 0; i < n; i++)
        by[i >> 3] |= (bits[i] & 1) << (7 - (i & 7));
}

static void unpack(const uint8_t *by, int n, uint8_t *bits)
{
    int i;
    for (i = 0; i < n; i++)
        bits[i] = (by[i >> 3] >> (7 - (i & 7))) & 1;
}

static int open_mode(const char *name, voc_enc **e, voc_dec **d)
{
    int m = voc_mode_by_name(name);
    if (m < 0 || m == VOC_MODE_MODEL) {
        fprintf(stderr, "need a bitstream mode (hr hr72 c2-3200 c2-1600): %s\n", name);
        return -1;
    }
    if (e && !(*e = voc_enc_new(m)))
        goto nobuild;
    if (d && !(*d = voc_dec_new(m)))
        goto nobuild;
    return m;
nobuild:
    fprintf(stderr, "mode %s not built (HR=1 for hr/hr72, C2=1 for c2-*)\n", name);
    return -1;
}

static int file_encode(const char *mode, const char *win, const char *bout)
{
    voc_enc *e = NULL;
    int n, rate, fs, nb, i;
    int16_t *in;
    uint8_t bits[512], by[64];
    FILE *f;
    if (open_mode(mode, &e, NULL) < 0)
        return 2;
    in = voc_wav_read(win, &n, &rate);
    if (!in || rate != VOC_FS || !(f = fopen(bout, "wb"))) {
        fprintf(stderr, "I/O error (input must be 8 kHz PCM16 WAV)\n");
        return 1;
    }
    fs = voc_enc_frame_samples(e);
    nb = voc_enc_frame_bits(e);
    for (i = 0; i + fs <= n; i += fs) {
        voc_encode(e, in + i, bits);
        pack(bits, nb, by);
        fwrite(by, 1, (nb + 7) / 8, f);
    }
    fclose(f);
    free(in);
    voc_enc_free(e);
    return 0;
}

static int file_decode(const char *mode, const char *bin, const char *wout)
{
    voc_dec *d = NULL;
    int fs, nb, nby, n = 0, cap = 0;
    int16_t *out = NULL;
    uint8_t bits[512], by[64];
    FILE *f;
    if (open_mode(mode, NULL, &d) < 0)
        return 2;
    if (!(f = fopen(bin, "rb"))) {
        fprintf(stderr, "cannot open %s\n", bin);
        return 1;
    }
    fs = voc_dec_frame_samples(d);
    nb = voc_dec_frame_bits(d);
    nby = (nb + 7) / 8;
    while (fread(by, 1, nby, f) == (size_t)nby) {
        if (n + fs > cap) {
            cap = cap ? 2 * cap : 8000;
            out = realloc(out, sizeof(int16_t) * cap);
        }
        unpack(by, nb, bits);
        voc_decode(d, bits, out + n);
        n += fs;
    }
    fclose(f);
    if (voc_wav_write(wout, out, n, VOC_FS)) {
        fprintf(stderr, "cannot write %s\n", wout);
        return 1;
    }
    free(out);
    voc_dec_free(d);
    return 0;
}

static int file_transcode(const char *mi, const char *mo, const char *bin,
                          const char *bout)
{
    voc_dec *d = NULL;
    voc_enc *e = NULL;
    int a = voc_mode_by_name(mi), b = voc_mode_by_name(mo);
    int nbi, nbo, fsi, fso, have = 0, tandem = getenv("TANDEM") != NULL;
    int16_t pcm[4 * VOC_FRAME];
    uint8_t bits[512], by[64];
    FILE *fi, *fo;

    if (open_mode(mi, NULL, &d) < 0 || open_mode(mo, &e, NULL) < 0)
        return 2;
    if (!(fi = fopen(bin, "rb")) || !(fo = fopen(bout, "wb"))) {
        fprintf(stderr, "I/O error\n");
        return 1;
    }
    nbi = voc_dec_frame_bits(d);
    nbo = voc_enc_frame_bits(e);
    fsi = voc_dec_frame_samples(d);
    fso = voc_enc_frame_samples(e);
    while (fread(by, 1, (nbi + 7) / 8, fi) == (size_t)(nbi + 7) / 8) {
        unpack(by, nbi, bits);
        if (tandem)
            goto pcm;
#ifdef VOC_ENABLE_AMBE2_HR
        if (a == VOC_MODE_HR49 && b == VOC_MODE_HR72) {
            uint8_t ch[VOC_HR_CH_BITS];
            voc_hr_fec_encode(bits, ch);
            pack(ch, 72, by);
            fwrite(by, 1, 9, fo);
            continue;
        }
        if (a == VOC_MODE_HR72 && b == VOC_MODE_HR49) {
            uint8_t v[VOC_HR_BITS];
            voc_hr_fec_decode(bits, v);
            pack(v, 49, by);
            fwrite(by, 1, 7, fo);
            continue;
        }
#endif
        /* MBE family to MBE family: re-quantise the decoded parameters
         * (no synthesis/analysis tandem). */
        {
            voc_params p;
            int r = voc_decode_params(d, bits, &p);
            if (r != -2 && voc_encode_params(e, &p, bits) == 0) {
                pack(bits, nbo, by);
                fwrite(by, 1, (nbo + 7) / 8, fo);
                continue;
            }
        }
        /* Generic path through PCM; frame sizes may differ (20/40 ms). */
pcm:
        voc_decode(d, bits, pcm + have);
        have += fsi;
        while (have >= fso) {
            voc_encode(e, pcm, bits);
            pack(bits, nbo, by);
            fwrite(by, 1, (nbo + 7) / 8, fo);
            memmove(pcm, pcm + fso, sizeof(int16_t) * (have - fso));
            have -= fso;
        }
    }
    (void)a;
    (void)b;
    fclose(fi);
    fclose(fo);
    voc_dec_free(d);
    voc_enc_free(e);
    return 0;
}

int main(int argc, char **argv)
{
    int n, rate, nfr, i, k, fs, nb, mode = VOC_MODE_MODEL, nconc = 0;
    int16_t *in, *out;
    double ber = getenv("BER") ? atof(getenv("BER")) : 0.0;
    uint32_t rng = 1;
    uint8_t bits[512];
    voc_enc *enc;
    voc_dec *dec;

    if (argc == 3 && !strcmp(argv[1], "-t"))
        return track(argv[2]);
    if (argc == 5 && !strcmp(argv[1], "-e"))
        return file_encode(argv[2], argv[3], argv[4]);
    if (argc == 5 && !strcmp(argv[1], "-d"))
        return file_decode(argv[2], argv[3], argv[4]);
    if (argc == 6 && !strcmp(argv[1], "-x"))
        return file_transcode(argv[2], argv[3], argv[4], argv[5]);
    if (argc == 5 && !strcmp(argv[1], "-m")) {
        mode = voc_mode_by_name(argv[2]);
        if (mode < 0) {
            fprintf(stderr, "unknown mode %s\n", argv[2]);
            return 2;
        }
        argv += 2;
        argc -= 2;
    }
    if (argc != 3) {
        fprintf(stderr, "usage: %s [-m mode] in.wav out.wav | -t in.wav\n"
                "       %s -e mode in.wav out.bit | -d mode in.bit out.wav\n"
                "       %s -x inmode outmode in.bit out.bit\n"
                "modes: model hr hr72 c2-3200 c2-1600 dstar imbe imbe144 gsm\n", argv[0], argv[0], argv[0]);
        return 2;
    }
    enc = voc_enc_new(mode);
    dec = voc_dec_new(mode);
    if (!enc || !dec) {
        fprintf(stderr, "mode %s not built (HR=1 for hr/hr72, C2=1 for c2-*)\n",
                voc_mode_name(mode));
        return 2;
    }
    voc_codec_link(enc, dec);
    in = voc_wav_read(argv[1], &n, &rate);
    if (!in) {
        fprintf(stderr, "cannot read %s (need PCM16 WAV)\n", argv[1]);
        return 1;
    }
    if (rate != VOC_FS) {
        fprintf(stderr, "%s: sample rate %d, need %d\n", argv[1], rate, VOC_FS);
        return 1;
    }
    fs = voc_enc_frame_samples(enc);
    nb = voc_enc_frame_bits(enc);
    nfr = n / fs;
    out = calloc(n ? n : 1, sizeof(int16_t));
    for (i = 0; i < nfr; i++) {
        voc_encode(enc, in + i * fs, bits);
        /* Optional random channel errors (BER environment variable). */
        for (k = 0; k < nb; k++) {
            rng = rng * 1103515245u + 12345u;
            if ((rng >> 8) * (1.0 / 16777216.0) < ber)
                bits[k] ^= 1;
        }
        nconc += voc_decode(dec, bits, out + i * fs) < 0;
    }
#ifdef HR_STATS
    {
        void voc_hr_stats_print(void);
        voc_hr_stats_print();
    }
#endif
    if (ber > 0)
        fprintf(stderr, "%s: %d/%d frames concealed\n", voc_mode_name(mode), nconc, nfr);
    if (voc_wav_write(argv[2], out, nfr * fs, VOC_FS)) {
        fprintf(stderr, "cannot write %s\n", argv[2]);
        return 1;
    }
    voc_enc_free(enc);
    voc_dec_free(dec);
    free(in);
    free(out);
    return 0;
}
