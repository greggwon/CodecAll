/* fft.c - iterative radix-2 decimation-in-time FFT. */
#include "fft.h"

#include <math.h>
#include <stdlib.h>

struct voc_fft {
    int    n;
    int   *rev;     /* bit-reversal permutation */
    float *cs;      /* cos(2 pi k / n), k < n/2 */
    float *sn;      /* sin(2 pi k / n), k < n/2 */
};

voc_fft *voc_fft_new(int n)
{
    voc_fft *f;
    int bits = 0, i;

    if (n < 2 || (n & (n - 1)))
        return NULL;
    while ((1 << bits) < n)
        bits++;

    f = calloc(1, sizeof(*f));
    if (!f)
        return NULL;
    f->n = n;
    f->rev = malloc(sizeof(int) * n);
    f->cs = malloc(sizeof(float) * (n / 2));
    f->sn = malloc(sizeof(float) * (n / 2));
    if (!f->rev || !f->cs || !f->sn) {
        voc_fft_free(f);
        return NULL;
    }
    for (i = 0; i < n; i++) {
        int r = 0, b;
        for (b = 0; b < bits; b++)
            if (i & (1 << b))
                r |= 1 << (bits - 1 - b);
        f->rev[i] = r;
    }
    for (i = 0; i < n / 2; i++) {
        double a = 2.0 * M_PI * i / n;
        f->cs[i] = (float)cos(a);
        f->sn[i] = (float)sin(a);
    }
    return f;
}

void voc_fft_free(voc_fft *f)
{
    if (!f)
        return;
    free(f->rev);
    free(f->cs);
    free(f->sn);
    free(f);
}

int voc_fft_size(const voc_fft *f)
{
    return f->n;
}

void voc_fft_run(const voc_fft *f, float *re, float *im, int inverse)
{
    int n = f->n, i, len;
    float sgn = inverse ? 1.0f : -1.0f;

    for (i = 0; i < n; i++) {
        int r = f->rev[i];
        if (r > i) {
            float t = re[i]; re[i] = re[r]; re[r] = t;
            t = im[i]; im[i] = im[r]; im[r] = t;
        }
    }
    for (len = 2; len <= n; len <<= 1) {
        int half = len >> 1, step = n / len, s, k;
        for (s = 0; s < n; s += len) {
            for (k = 0; k < half; k++) {
                float wr = f->cs[k * step], wi = sgn * f->sn[k * step];
                int a = s + k, b = a + half;
                float tr = re[b] * wr - im[b] * wi;
                float ti = re[b] * wi + im[b] * wr;
                re[b] = re[a] - tr;
                im[b] = im[a] - ti;
                re[a] += tr;
                im[a] += ti;
            }
        }
    }
    if (inverse) {
        float sc = 1.0f / n;
        for (i = 0; i < n; i++) {
            re[i] *= sc;
            im[i] *= sc;
        }
    }
}
