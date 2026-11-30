# vocals on Windows

`vocals_win` is a small console program that uses the vocals codecs on
Windows. You talk into the microphone and hear yourself back through any
mode, or you code a WAV file. It uses only the public headers
(`voc.h`, `voc_codec.h`) and the Win32 `waveIn`/`waveOut` audio API.

## Build

You need CMake 3.16 or newer, plus either Visual Studio 2019 or newer (the
"Desktop development with C++" workload) or MinGW-w64.

Visual Studio, from a Developer PowerShell:

```
cd examples\windows
cmake -B build
cmake --build build --config Release
build\Release\vocals_win.exe list
```

MinGW-w64 (MSYS2 UCRT64 shell, or cross-compiling from Linux or macOS):

```
cmake -S examples/windows -B build-win -G Ninja \
      -DCMAKE_SYSTEM_NAME=Windows -DCMAKE_C_COMPILER=x86_64-w64-mingw32-gcc
cmake --build build-win
```

To include the AMBE+2-compatible half-rate modes (`hr`, `hr72`), add
`-DVOCALS_HR=ON` to the first `cmake` line. Read `docs/PATENTS.md` before
you distribute a build that has them.

## Use

```
vocals_win list                         modes in this build, bits and bit rate
vocals_win echo imbe                    record 5 s, play it back through IMBE
vocals_win echo dstar 8 --ber 0.02      8 s through D-STAR AMBE, 2% bit errors
vocals_win file gsm in.wav out.wav      code an 8 kHz mono 16-bit WAV
```

`--ber` flips each channel bit at random with that probability. With it you
can hear what the FEC modes (`imbe144`, `dstar`, `hr72`) correct, and how
the modes without FEC (`imbe`, `gsm`) fail. The program prints how many bits
were flipped and corrected, and how many frames were concealed.

## Using the library in your own program

```c
#include <voc_codec.h>

voc_enc *e = voc_enc_new(VOC_MODE_IMBE);
voc_dec *d = voc_dec_new(VOC_MODE_IMBE);
int16_t pcm[160];       /* voc_enc_frame_samples(e): 20 ms at 8 kHz */
uint8_t bits[88];       /* voc_enc_frame_bits(e), one bit per byte */

voc_encode(e, pcm, bits);   /* send bits[] */
voc_decode(d, bits, pcm);   /* or voc_decode_erasure(d, pcm) for a lost frame */
```

In CMake, `add_subdirectory(path/to/vocals)` and
`target_link_libraries(yours PRIVATE vocals)`.
