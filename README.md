# vocals — clean-room MBE vocoder

A from-scratch C implementation of the multiband-excitation (MBE) speech
model, the family that IMBE, AMBE and AMBE+2 belong to, with the goal of
interworking with amateur digital voice (DMR, D-STAR, YSF, NXDN, P25) and
M17 (Codec 2).

Read first: [docs/CLEANROOM.md](docs/CLEANROOM.md),
[docs/PATENTS.md](docs/PATENTS.md), [docs/ROADMAP.md](docs/ROADMAP.md).

## Build and test

```sh
make            # library, tools, tests
make test       # pure-tone sweep 100–3000 Hz
./build/test_sine -v
make HR=1 install  # libvocals.a, headers, vocals.pc, vocodec (PREFIX=/usr/local)
```

Build options combine freely: `HR=1` (half-rate frame), `C2=1` (Codec 2),
`FAST=1` (2.7x faster encoder), `FIXED=1` (integer synthesiser for CPUs
without an FPU).

API reference: [docs/API.md](docs/API.md); `examples/minimal.c` is the
smallest complete program.

## Try it on speech

```sh
ffmpeg -i speech.flac -ar 8000 -ac 1 -sample_fmt s16 in.wav
./build/vocodec in.wav out.wav
```

Modes (`./build/vocodec -m MODE in.wav out.wav`):

| Mode | Build | What |
|------|-------|------|
| model | default | unquantised MBE analysis/synthesis |
| hr | `make HR=1` | AMBE+2-compatible half-rate 49-bit voice frame (US 8,359,197 in force in the US until ~2028-05-20 — see docs/PATENTS.md) |
| hr72 | `make HR=1` | 72-bit channel frame with Golay FEC (scrambler placeholder, not yet interoperable) |
| c2-3200, c2-1600 | `make C2=1` | M17 Codec 2 via libcodec2 |

`BER=0.02 ./build/vocodec -m hr72 ...` simulates channel errors.

Bitstream files and transcoding:

```sh
./build/vocodec -e hr in.wav speech.bit       # 7 bytes per 20 ms frame
./build/vocodec -d hr speech.bit out.wav
./build/vocodec -x hr hr72 speech.bit ch.bit  # add the 72-bit FEC layer
```

MBE-family transcoding re-quantises parameters directly (no decode/re-encode
tandem loss).
`MODE=hr make speech` runs the speech corpus through a mode.

## Layout

```
include/voc.h      model API (voc_params, analyzer, synthesizer)
include/voc_codec.h  bitstream API (voc_enc / voc_dec per mode)
src/codec.c        mode dispatch
src/ambe2hr*.c     half-rate frame, tables generated from the patent
src/fec.c          Golay / Hamming codes (const tables: src/fec_tables.c)
src/tonedet.c      DTMF / Knox / call-progress detector
src/analysis.c     pitch, voiced/unvoiced, spectral magnitudes
src/synthesis.c    harmonic oscillators + shaped noise
src/synthesis_fx.c the same in integer arithmetic (make FIXED=1)
src/fft.c          radix-2 FFT
src/wav.c          WAV I/O
tests/test_sine.c  tone sweep spectral test (-m hr for the 49-bit frame)
tests/test_tones.c level sweep, two-tone, chirp
tests/test_hr.c    half-rate bitstream: lockstep, DTMF, reduced rate, FEC, fuzz
tests/test_fec.c   exhaustive block-code tests
tests/run_speech.sh  CMU ARCTIC corpus spectral comparison
tools/vocodec.c    command line front end
tools/gen_*        table generators
examples/minimal.c public-API example
docs/API.md        API reference
```
