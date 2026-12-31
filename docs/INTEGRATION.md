# Using the codecs in your own program (Linux and Windows)

The CodecAll codecs are a small C library with no dependencies. You build
it once as a shared library, and your program loads it: from Python, C#,
C, C++ or anything else that can call a C function. This page shows how,
on Linux (a PC or a Raspberry Pi) and on Windows.

If you're working with an AI assistant such as ChatGPT, give it this page,
`include/voc_codec.h` and `include/voc_ysf.h`. Those three describe
everything your program needs.

## 1. Build the library

The half-rate codec that DMR, YSF and NXDN use is left out unless you build
with `HR=1`, because of a US patent that runs until about May 2028 (read
[PATENTS.md](PATENTS.md) first). Without it those networks decode as
silence. P25, D-STAR and EchoLink work either way.

### On Linux, or a Raspberry Pi

Install a compiler and git once, then build:

```sh
sudo apt install build-essential git
git clone https://github.com/greggwon/CodecAll
cd CodecAll
make linux HR=1
```

That makes `build/linux/libvocals.so`, with the two header files beside
it. A Raspberry Pi needs the 64-bit Raspberry Pi OS. Build on the machine
you'll run on: a library built on a Pi is for the Pi, and one built on a PC
is for PCs.

### For Windows, with WSL

The Windows DLL is built in WSL, the Linux that runs inside Windows. Install
it once from an administrator PowerShell with `wsl --install`, restart, and
open **Ubuntu** from the Start menu. In Ubuntu:

```sh
sudo apt install build-essential git gcc-mingw-w64-x86-64
git clone https://github.com/greggwon/CodecAll
cd CodecAll
make windows HR=1
```

That makes `build/windows/vocals.dll` (and `vocals.lib` for C and C++
programs). Copy it to your program's folder; from Windows the WSL files are
at `\\wsl$\Ubuntu\home\YOUR-NAME\CodecAll\build\windows`. The DLL needs
nothing else installed: Windows itself has everything it uses.

`make linux HR=1` in the same Ubuntu window builds the Linux library too.

### All of them at once, with Docker

`make shared-libs` builds the Windows DLL and the Linux libraries for PCs
and for the Raspberry Pi, into `build/shared-libs/`, on any machine with
Docker (a Mac, for example).

## 2. What goes in and what comes out

- **One decoder per channel.** Make a decoder for each stream you listen to,
  and keep it for as long as the stream lasts: each one remembers the
  previous frames to make the next one sound smooth. Decoders are
  independent, so channels can run on separate threads, as long as each
  decoder is used by one thread at a time.
- **Audio** is 8000 samples per second, mono, 16-bit signed: 160 samples
  (20 ms) per voice frame.
- **Bits** go in one per byte, each byte 0 or 1, first transmitted first.

| Network | Mode (`voc_mode`) | Bits per frame | What to pass in |
|---|---|---|---|
| YSF (System Fusion DN) | `VOC_MODE_HR49` (1) | 49 | the 120-byte radio frame, with `voc_ysf_decode` (below) |
| NXDN | `VOC_MODE_HR49` (1) | 49 | the voice frame after the NXDN channel coding |
| DMR | `VOC_MODE_HR72` (2) | 72 | the 72-bit AMBE frame as it sits in the burst |
| P25 Phase 1 | `VOC_MODE_IMBE` (6) | 88 | the IMBE frame after the P25 channel coding |
| D-STAR | `VOC_MODE_DSTAR` (5) | 72 | the 72-bit AMBE frame |
| EchoLink | `VOC_MODE_GSM` (8) | 264 | the 33-byte GSM frame, as bits |

The numbers in brackets are what to pass from a language that can't read
the C header.

YSF has a ready-made helper that does the network's own unpacking for you.
For the other networks your program has to dig the voice frame out of
the network's packets first. Omnivox does this for every network, in
`kmp/shared/src/commonMain/kotlin/org/wonderly/omnivox/net/` (`P25.kt`,
`DMR.kt`, `NXDN.kt`, `DSTAR.kt`, `EchoLink.kt`), which an AI assistant can
translate.

## 3. YSF in one call

A YSF reflector sends 155-byte `YSFD` packets over UDP (port 42000). The
radio frame is the 120 bytes starting at byte 35. Give it to
`voc_ysf_decode`, and you get 100 ms of audio back:

```c
#include "voc_ysf.h"

voc_dec *dec = voc_dec_new(VOC_MODE_HR49);   /* one per channel; NULL without HR=1 */
int16_t pcm[VOC_YSF_SAMPLES];                /* 800 samples = 100 ms */

if (voc_ysf_decode(dec, packet + 35, pcm) == VOC_YSF_SAMPLES)
    play(pcm, VOC_YSF_SAMPLES);
/* otherwise: a header or terminator (no audio), or a frame it can't decode */

voc_dec_free(dec);                           /* when the channel closes */
```

To stay connected, send the reflector `"YSFP"` and your callsign
(10 characters, padded with spaces) every 5 seconds, and `"YSFU"` with
your callsign when you leave. Byte 34 of each `YSFD` packet has bit 0 set
on the last frame of a transmission, and bytes 14 to 23 hold the callsign
of the station talking.

## 4. From Python

[`examples/python/ysf_listen.py`](../examples/python/ysf_listen.py) is a
complete listener that needs only Python 3 itself: no packages to install.
Put `libvocals.so` (or `vocals.dll`) next to it and run

```sh
python3 ysf_listen.py listen YOURCALL 44.12.34.56 42000
```

with your reflector's address. It prints who is talking and plays the
audio (on Linux through `aplay`; on Windows it records to a WAV file). It
only listens: it never transmits.

The part to copy into your own program is short:

```python
import ctypes, struct

lib = ctypes.CDLL("./libvocals.so")            # "vocals.dll" on Windows
lib.voc_dec_new.restype = ctypes.c_void_p
lib.voc_dec_new.argtypes = [ctypes.c_int]
lib.voc_dec_free.argtypes = [ctypes.c_void_p]
lib.voc_ysf_decode.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.POINTER(ctypes.c_int16)]

dec = lib.voc_dec_new(1)                       # VOC_MODE_HR49; one per channel
pcm = (ctypes.c_int16 * 800)()

def decode(packet):                            # a 155-byte YSFD packet
    if lib.voc_ysf_decode(dec, packet[35:155], pcm) != 800:
        return None                            # no voice in this frame
    return struct.pack("<800h", *pcm)          # 100 ms, 8000 Hz, 16-bit mono
```

The `restype` and `argtypes` lines matter: without them, Python on a 64-bit
machine cuts the decoder's address in half, and the program crashes.

## 5. From C#

[`examples/csharp/`](../examples/csharp/) is a .NET project whose
`YsfDecoder` class wraps the library; copy that class into your program.
Put `vocals.dll` in the project folder, and the build copies it next to
your program. The declarations it uses:

```csharp
[DllImport("vocals")] static extern IntPtr voc_dec_new(int mode);
[DllImport("vocals")] static extern void voc_dec_free(IntPtr d);
[DllImport("vocals")] static extern int voc_ysf_decode(IntPtr d, byte[] frame, short[] pcm);
```

The same project runs on Linux with `libvocals.so` in place of the DLL.
Build your program as 64-bit (x64): a 32-bit program can't load a 64-bit
DLL.

## 6. From C or C++

C and C++ programs can build the library straight into the program, so
there's no separate file to ship. On Linux:

```sh
make HR=1                                         # makes build/libvocals.a
cc myprog.c -Iinclude build/libvocals.a -lm -o myprog
```

On Windows, link `vocals.lib` and ship `vocals.dll` beside your program.
With CMake, `add_subdirectory(CodecAll)` and
`target_link_libraries(yours PRIVATE vocals)` builds the library into your
program instead (add `-DVOCALS_HR=ON`). [`examples/windows/`](../examples/windows/)
is a Windows console program that records, codes and plays audio.

## 7. Making it sound right

The decoder gives you clean 8 kHz speech; how it reaches the speaker
matters as much.

- **Turn it up.** The decoded speech is quiet, around -40 dBFS on average.
  Omnivox multiplies it by 8 (+18 dB), clipping at ±32767. Both examples
  do the same.
- **If it sounds bass-heavy or boomy,** cut below about 180 Hz with a
  high-pass filter, as Omnivox does by default. Radio voice has little
  useful sound down there, and removing it makes speech clearer.
- **Let the audio system convert the rate.** Sound cards usually run at
  44.1 or 48 kHz. Opening the output at 8000 Hz and letting the system
  convert works well (Python's `aplay -r 8000`, or `sounddevice` with
  `samplerate=8000`). If you convert it yourself, interpolate and filter:
  repeating each sample six times to reach 48 kHz adds a harsh buzz.
- **Play frames as they arrive,** with about 100 to 200 ms in hand. The
  network delivers them in bursts. If a frame goes missing, call
  `voc_decode_erasure` to fill the 20 ms gap smoothly instead of skipping
  it.

## 8. When something goes wrong

| What happens | Why, and what to do |
|---|---|
| DMR, YSF or NXDN are silent, or `voc_dec_new(1)` returns NULL | The library was built without `HR=1`. Build it again with it. |
| Python: `OSError: ... wrong ELF class`, `incompatible architecture` or `not a valid Win32 application` | The library and Python are for different processors: a 32-bit Python or a library built for another machine. Use 64-bit Python and build on the machine you run on. |
| Python crashes in `voc_ysf_decode` | `restype` and `argtypes` aren't set (section 4). |
| C#: `DllNotFoundException` | `vocals.dll` isn't next to your program, or your program is 32-bit. |
| `voc_ysf_decode` returns -2 | That station is sending in Voice FR (VW) mode, which isn't decoded yet. |
| Speech is choppy | Frames are being played as soon as they arrive. Keep 100 to 200 ms buffered. |

## The rest of the library

[API.md](API.md) is the full C reference, including encoding (turning your
microphone into frames to transmit), and [BUILDING.md](BUILDING.md) builds
the Omnivox app itself.
