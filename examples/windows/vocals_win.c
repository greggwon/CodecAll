/*
 * vocals_win.c - Windows example of the vocals codecs: talk into the
 * microphone and hear yourself back through any mode, or code a WAV file.
 * Uses only the public headers (voc.h, voc_codec.h) and the Win32
 * waveIn/waveOut API (winmm), so it builds with MSVC or MinGW.
 *
 *   vocals_win list
 *   vocals_win echo MODE [SECONDS] [--ber RATE]
 *   vocals_win file MODE IN.wav OUT.wav [--ber RATE]
 *
 * echo records SECONDS (default 5) from the default microphone at 8 kHz,
 * encodes every frame to MODE's bits, decodes them and plays the result.
 * file does the same from an 8 kHz mono 16-bit WAV to another.
 * --ber flips each channel bit with probability RATE, to hear what the
 * mode's FEC (imbe144, dstar, hr72) puts right and how the others fail.
 */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <mmsystem.h>

#include <voc.h>
#include <voc_codec.h>

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void usage(void)
{
    fprintf(stderr,
            "usage: vocals_win list\n"
            "       vocals_win echo MODE [SECONDS] [--ber RATE]\n"
            "       vocals_win file MODE IN.wav OUT.wav [--ber RATE]\n");
}

/* Every mode this build of the library has, with its frame size and rate. */
static void list_modes(void)
{
    int m;
    printf("%-8s %6s %8s %9s\n", "mode", "bits", "samples", "bit/s");
    for (m = 0; m < VOC_MODE_COUNT; m++) {
        voc_enc *e = voc_enc_new((voc_mode)m);
        int bits, n;
        if (!e)
            continue;
        bits = voc_enc_frame_bits(e);
        n = voc_enc_frame_samples(e);
        printf("%-8s %6d %8d %9d\n", voc_mode_name((voc_mode)m), bits, n, bits * VOC_FS / n);
        voc_enc_free(e);
    }
}

/* Encode and decode pcm[0..n) in place through mode m. Returns 0, or -1 if
 * the mode is unknown or not built. */
static int code_pcm(const char *name, int16_t *pcm, long n, double ber)
{
    int m = voc_mode_by_name(name);
    voc_enc *e = m < 0 ? NULL : voc_enc_new((voc_mode)m);
    voc_dec *d = m < 0 ? NULL : voc_dec_new((voc_mode)m);
    uint8_t bits[512];
    int16_t out[2 * VOC_FRAME];
    long pos, frames = 0, flipped = 0, corrected = 0, concealed = 0;
    int fs, nb, i;

    if (!e || !d) {
        fprintf(stderr, "mode '%s' is not in this build (try: vocals_win list)\n", name);
        voc_enc_free(e);
        voc_dec_free(d);
        return -1;
    }
    voc_codec_link(e, d); /* needed only by the "model" mode */
    fs = voc_enc_frame_samples(e);
    nb = voc_enc_frame_bits(e);
    srand(1);
    for (pos = 0; pos + fs <= n; pos += fs) {
        int r;
        voc_encode(e, pcm + pos, bits);
        for (i = 0; i < nb; i++) {
            if (ber > 0 && rand() < ber * ((double)RAND_MAX + 1)) {
                bits[i] ^= 1;
                flipped++;
            }
        }
        r = voc_decode(d, bits, out);
        if (r < 0)
            concealed++;
        else
            corrected += r;
        memcpy(pcm + pos, out, fs * sizeof(int16_t));
        frames++;
    }
    for (; pos < n; pos++)
        pcm[pos] = 0;
    printf("%s: %ld frames of %d bits (%d bit/s)", voc_mode_name((voc_mode)m), frames, nb, nb * VOC_FS / fs);
    if (ber > 0)
        printf("; %ld bits flipped, %ld corrected, %ld frames concealed", flipped, corrected, concealed);
    printf("\n");
    voc_enc_free(e);
    voc_dec_free(d);
    return 0;
}

static const WAVEFORMATEX pcm8k = {
    WAVE_FORMAT_PCM, 1, VOC_FS, VOC_FS * 2, 2, 16, 0
};

static int echo(const char *mode, int seconds, double ber)
{
    long n = (long)seconds * VOC_FS;
    int16_t *pcm = calloc(n, sizeof(int16_t));
    HWAVEIN in;
    HWAVEOUT out;
    WAVEHDR h;

    if (!pcm)
        return 1;
    if (waveInOpen(&in, WAVE_MAPPER, &pcm8k, 0, 0, CALLBACK_NULL) != MMSYSERR_NOERROR) {
        fprintf(stderr, "cannot open the microphone (Settings > Privacy > Microphone)\n");
        return 1;
    }
    memset(&h, 0, sizeof h);
    h.lpData = (LPSTR)pcm;
    h.dwBufferLength = (DWORD)(n * sizeof(int16_t));
    waveInPrepareHeader(in, &h, sizeof h);
    waveInAddBuffer(in, &h, sizeof h);
    printf("recording %d s: talk now...\n", seconds);
    waveInStart(in);
    while (!(h.dwFlags & WHDR_DONE))
        Sleep(20);
    waveInUnprepareHeader(in, &h, sizeof h);
    waveInClose(in);

    if (code_pcm(mode, pcm, n, ber) < 0)
        return 1;

    if (waveOutOpen(&out, WAVE_MAPPER, &pcm8k, 0, 0, CALLBACK_NULL) != MMSYSERR_NOERROR) {
        fprintf(stderr, "cannot open the speaker\n");
        return 1;
    }
    memset(&h, 0, sizeof h);
    h.lpData = (LPSTR)pcm;
    h.dwBufferLength = (DWORD)(n * sizeof(int16_t));
    waveOutPrepareHeader(out, &h, sizeof h);
    printf("playing back...\n");
    waveOutWrite(out, &h, sizeof h);
    while (!(h.dwFlags & WHDR_DONE))
        Sleep(20);
    waveOutUnprepareHeader(out, &h, sizeof h);
    waveOutClose(out);
    free(pcm);
    return 0;
}

static uint32_t le32(const uint8_t *p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }
static uint16_t le16(const uint8_t *p) { return (uint16_t)(p[0] | p[1] << 8); }

/* 8 kHz mono 16-bit PCM WAV only; *n gets the sample count. */
static int16_t *read_wav(const char *path, long *n)
{
    FILE *f = fopen(path, "rb");
    uint8_t hdr[12], ck[8], fmt[16];
    int16_t *pcm = NULL;
    int have_fmt = 0;

    if (!f || fread(hdr, 1, 12, f) != 12 || memcmp(hdr, "RIFF", 4) || memcmp(hdr + 8, "WAVE", 4))
        goto fail;
    while (fread(ck, 1, 8, f) == 8) {
        uint32_t len = le32(ck + 4);
        if (!memcmp(ck, "fmt ", 4) && len >= 16) {
            if (fread(fmt, 1, 16, f) != 16)
                goto fail;
            fseek(f, (long)(len - 16 + (len & 1)), SEEK_CUR);
            if (le16(fmt) != 1 || le16(fmt + 2) != 1 || le32(fmt + 4) != VOC_FS || le16(fmt + 14) != 16) {
                fprintf(stderr, "%s: need 8 kHz mono 16-bit PCM\n", path);
                goto fail;
            }
            have_fmt = 1;
        } else if (!memcmp(ck, "data", 4) && have_fmt) {
            long i;
            uint8_t b[2];
            *n = len / 2;
            pcm = malloc((*n + 1) * sizeof(int16_t));
            for (i = 0; pcm && i < *n && fread(b, 1, 2, f) == 2; i++)
                pcm[i] = (int16_t)le16(b);
            *n = pcm ? i : 0;
            break;
        } else {
            fseek(f, (long)(len + (len & 1)), SEEK_CUR);
        }
    }
fail:
    if (f)
        fclose(f);
    if (!pcm)
        fprintf(stderr, "%s: not a readable WAV\n", path);
    return pcm;
}

static void put32(uint8_t *p, uint32_t v)
{
    p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)(v >> 16); p[3] = (uint8_t)(v >> 24);
}

static void put16(uint8_t *p, uint16_t v)
{
    p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8);
}

/* 8 kHz mono 16-bit PCM WAV. */
static int write_wav(const char *path, const int16_t *pcm, long n)
{
    FILE *f = fopen(path, "wb");
    uint32_t bytes = (uint32_t)(n * 2);
    uint8_t h[44];
    long i;

    if (!f)
        return -1;
    memcpy(h, "RIFF", 4);       put32(h + 4, 36 + bytes);
    memcpy(h + 8, "WAVEfmt ", 8); put32(h + 16, 16);
    put16(h + 20, 1);           put16(h + 22, 1);       /* PCM, mono */
    put32(h + 24, VOC_FS);      put32(h + 28, VOC_FS * 2);
    put16(h + 32, 2);           put16(h + 34, 16);
    memcpy(h + 36, "data", 4);  put32(h + 40, bytes);
    fwrite(h, 1, 44, f);
    for (i = 0; i < n; i++) {
        uint8_t b[2] = { (uint8_t)pcm[i], (uint8_t)((uint16_t)pcm[i] >> 8) };
        fwrite(b, 1, 2, f);
    }
    return fclose(f);
}

int main(int argc, char **argv)
{
    double ber = 0;
    int i, argn = 0;
    char *args[4];

    for (i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "--ber") && i + 1 < argc)
            ber = atof(argv[++i]);
        else if (argn < 4)
            args[argn++] = argv[i];
    }
    if (argn >= 1 && !strcmp(args[0], "list")) {
        list_modes();
        return 0;
    }
    if (argn >= 2 && !strcmp(args[0], "echo"))
        return echo(args[1], argn >= 3 ? atoi(args[2]) : 5, ber);
    if (argn == 4 && !strcmp(args[0], "file")) {
        long n;
        int16_t *pcm = read_wav(args[2], &n);
        if (!pcm || code_pcm(args[1], pcm, n, ber) < 0)
            return 1;
        if (write_wav(args[3], pcm, n) != 0) {
            fprintf(stderr, "%s: cannot write\n", args[3]);
            return 1;
        }
        free(pcm);
        return 0;
    }
    usage();
    return 2;
}
