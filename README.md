# CodecAll — clean-room MBE vocoder

A from-scratch C library for the multiband-excitation (MBE) speech model,
the family IMBE, AMBE and AMBE+2 belong to, written to interwork with
amateur digital voice. It was built from patents and public specifications
only; see [docs/CLEANROOM.md](docs/CLEANROOM.md) for how.

## Supported

| Mode | Vocoder frame | Library mode | RX | TX | Network (CodecAll) |
|------|---------------|--------------|----|----|--------------------|
| DMR | AMBE+2 half-rate, 72-bit with FEC | `hr72` | yes | yes | Homebrew/MMDVM (BrandMeister, TGIF) |
| YSF (DN) | AMBE+2 half-rate | `hr` | yes | yes | YSF reflectors |
| NXDN | AMBE+2 half-rate | `hr` | yes | yes | NXDN reflectors |
| D-STAR | AMBE 2400 bps, 72-bit with FEC | `dstar` | yes | yes | DExtra (XRF/XLX) |
| M17 | Codec 2 3200 / 1600 (via libcodec2) | `c2-3200`, `c2-1600` | codec only | codec only | — |

Not yet: IMBE full-rate (P25 Phase 1, YSF VW). Transcoding between MBE
modes re-quantises parameters directly, with no decode/re-encode loss.

The half-rate modes come from US 8,359,197, in force in the US until about
2028-05-20, and are built only with `HR=1`; see
[docs/PATENTS.md](docs/PATENTS.md).

## Build

```sh
make HR=1          # library, tools, tests
make HR=1 test
./build/vocodec -m dstar in.wav out.wav    # 8 kHz mono WAV round trip
make HR=1 install  # libvocals.a, headers, vocals.pc (PREFIX=/usr/local)
```

Other options: `C2=1` (Codec 2), `FAST=1` (faster encoder), `FIXED=1`
(integer synthesiser for CPUs without an FPU).

## CodecAll

In the directory `CodecAll/` is a macOS SwiftUI app used as the test platform. It connects
to the networks above, plays received voice, and transmits from the
microphone, with a limiting AGC that reports soft, limited or noisy audio.

## More

- [docs/API.md](docs/API.md): C API; `examples/minimal.c` is the smallest program
- [docs/ROADMAP.md](docs/ROADMAP.md): status and history
- [docs/AMBE2HR.md](docs/AMBE2HR.md): AMBE+2 half-rate frame
- [docs/DSTAR.md](docs/DSTAR.md): D-STAR AMBE, and how it was worked out
- [docs/CLEANROOM.md](docs/CLEANROOM.md), [docs/PATENTS.md](docs/PATENTS.md): provenance and patents
- `tools/`: network capture tools (`hb_cap`, `ysf_cap`, `nxdn_cap`, `dstar_cap`, `rewind_cap`) and table generators
