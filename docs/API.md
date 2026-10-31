# vocals C API

Two public headers, installed to `$(PREFIX)/include/vocals`:

| Header | Use it for |
|--------|------------|
| `voc_codec.h` | Normal use: PCM frames in, bits out, and back again, for every bitstream mode. |
| `voc.h` | The MBE model on its own (analysis, synthesis, `voc_params`), and parameter-domain transcoding. |

```sh
make HR=1 && sudo make HR=1 install      # PREFIX=/usr/local by default
cc app.c $(pkg-config --cflags --libs --static vocals)
```

`examples/minimal.c` is a complete program using only these headers. It is
built and run by `make test`.

## Build-time modes

What a library contains is fixed when it is built. `voc_enc_new` and
`voc_dec_new` return NULL for a mode that was not compiled in, so check
for that instead of relying on build flags.

| Mode | Name | Build | Samples/frame | Bits/frame | Rate |
|------|------|-------|---------------|------------|------|
| `VOC_MODE_MODEL` | `model` | always | 160 | 0 (no bitstream) | n/a |
| `VOC_MODE_HR49` | `hr` | `HR=1` | 160 | 49 | 2450 bps |
| `VOC_MODE_HR72` | `hr72` | `HR=1` | 160 | 72 | 3600 bps |
| `VOC_MODE_C2_3200` | `c2-3200` | `C2=1` | 160 | 64 | 3200 bps |
| `VOC_MODE_C2_1600` | `c2-1600` | `C2=1` | 320 | 64 | 1600 bps |

`hr72` is not yet over-the-air compatible; its scrambling sequence is a
placeholder (see docs/AMBE2HR.md). `HR=1` turns on the half-rate frame
from US 8,359,197, which is in force in the US until about 2028-05-20.
Read docs/PATENTS.md before shipping a build with it.

Two more build options change speed, not the bitstream:

- **`FAST=1`:** uses a coarser pitch search, which makes the encoder 2.7× faster.
- **`FIXED=1`:** builds a synthesiser that uses integer arithmetic for all per-sample and per-bin work, for CPUs without an FPU. Its output is within 7 LSB of the float build (mean SNR between the two is 69.5 dB on the speech corpus).

## Data conventions

- **Audio:** 8000 Hz, mono, signed 16-bit. Each call takes or returns exactly
  `voc_*_frame_samples()` samples.
- **Bits:** one bit per `uint8_t` (value 0 or 1), in transmission order.
  Each buffer is `voc_*_frame_bits()` long. To store them, pack MSB first
  into `ceil(bits/8)` bytes. This is the format `vocodec -e/-d` writes.
- **Delay:** decoded audio lags the input by `VOC_DELAY` (161) samples in
  the MBE modes.

## Encoder and decoder

```c
voc_enc *voc_enc_new(voc_mode m);
voc_dec *voc_dec_new(voc_mode m);
void     voc_encode(voc_enc *e, const int16_t *pcm, uint8_t *bits);
int      voc_decode(voc_dec *d, const uint8_t *bits, int16_t *pcm);
void     voc_decode_erasure(voc_dec *d, int16_t *pcm);
```

`voc_decode` returns one of:

| Return | Meaning |
|--------|---------|
| `>= 0` | Frame decoded. The value is the number of channel bit errors corrected; it is always 0 in modes without FEC. |
| `-1` | Frame unusable (bad FEC, or an invalid index pattern). The decoder concealed it: it repeated the last good frame at −3 dB per frame and muted after 3 frames. |

Call `voc_decode_erasure` when the transport lost a frame and no bits
arrived. The MBE modes conceal as above; the Codec 2 modes output silence.

In `model` mode there is no bitstream. Pair the encoder and decoder with
`voc_codec_link(e, d)`. The decoder then synthesises from the encoder's
latest parameters, and the `bits` arguments are ignored.

Tones: in the `hr` and `hr72` modes the encoder detects DTMF, Knox,
call-progress and pure single tones itself and sends them as tone frames.
The application needs to do nothing for this.

## Transcoding without a tandem

```c
int voc_decode_params(voc_dec *d, const uint8_t *bits, void *params);
int voc_encode_params(voc_enc *e, const void *params, uint8_t *bits);
```

`params` points to a `voc_params` (from `voc.h`). For the MBE-family modes
this re-quantises the model parameters directly. That avoids the roughly
1 dB loss of decoding to PCM and encoding again. Re-encoding `hr` to `hr`
is bit-exact.

`voc_decode_params` returns:

| Return | Meaning |
|--------|---------|
| 0 | Voice frame |
| 1 | Tone frame |
| −1 | Frame concealed |
| −2 | The mode has no MBE parameter layer (Codec 2) |

`voc_encode_params` returns 0, or −2 for modes without an MBE parameter
layer. See `tools/vocodec.c` (`-x`) for a complete transcoder.

## Model API (`voc.h`)

```c
voc_analyzer *voc_analyzer_new(void);
void voc_analyze(voc_analyzer *a, const int16_t in[160], voc_params *out);
voc_synth *voc_synth_new(uint32_t seed);
void voc_synthesize(voc_synth *s, const voc_params *p, int16_t out[160]);
```

`voc_params` holds:

- `w0`: the fundamental, in radians per sample.
- `L`: the number of harmonics, at most 64.
- `amp[l]`: each harmonic's amplitude, as an equivalent sinusoid amplitude in PCM units.
- `voiced[l]`: each harmonic's voiced/unvoiced decision.

Harmonics are indexed from 1 to `L`, and index 0 is unused. The `seed`
argument sets the synthesiser's unvoiced-noise generator, so output is
reproducible.

## Threads, memory, real-time use

- Every encoder, decoder, analyser and synthesiser is independent. The
  library has no mutable global state, and the FEC syndrome tables are
  `const`. You may run different instances on different threads at the
  same time. A single instance must not be used from two threads at once.
- All memory is allocated in `*_new` and released in `*_free`. Encoding
  and decoding never allocate, lock or make system calls, so they are safe
  to call from an audio callback.
- Cost on an Apple M-series CPU, using floating point:
  - Encoder: about 58× real time, or about 136× with `make FAST=1`.
  - Decoder: about 850× real time, or about 1900× with `FIXED=1`. Both were
    measured on 935 s of half-rate speech. `FIXED=1` is aimed at CPUs
    without an FPU, but it has not yet been timed on one.
