/* fft.h - small radix-2 complex FFT (written from scratch). */
#ifndef VOC_FFT_H
#define VOC_FFT_H

typedef struct voc_fft voc_fft;

/* n must be a power of two. */
voc_fft *voc_fft_new(int n);
void     voc_fft_free(voc_fft *f);
int      voc_fft_size(const voc_fft *f);

/* In-place transform of split re/im arrays.
 * inverse = 0: X[k] = sum x[n] e^{-j2pi kn/N}
 * inverse = 1: x[n] = (1/N) sum X[k] e^{+j2pi kn/N} */
void voc_fft_run(const voc_fft *f, float *re, float *im, int inverse);

#endif
