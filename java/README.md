# vocals for Java (Linux, Windows, macOS, Android)

`org.wonderly.vocals.Vocals` is a small Java binding to the vocals codecs.
It calls the C library through JNI (`jni/vocals_jni.c`, loaded as
`vocals_jni`). The same class runs on the desktop and on Android
(`examples/android` uses it).

```java
import org.wonderly.vocals.Vocals;

for (int m : Vocals.modes())                // the modes this build has
    System.out.println(Vocals.modeName(m)); // "dstar", "imbe", "gsm", ...

try (Vocals.Encoder enc = new Vocals.Encoder(mode);
     Vocals.Decoder dec = new Vocals.Decoder(mode)) {
    short[] pcm = new short[enc.frameSamples()];  // 160 = 20 ms at 8 kHz
    byte[] bits = new byte[enc.frameBits()];      // one bit per byte
    enc.encode(pcm, 0, bits);                     // send bits
    int fixed = dec.decode(bits, pcm, 0);         // bits corrected, -1 if concealed
    dec.erasure(pcm, 0);                          // a frame the network lost
}
```

## Build on Linux or macOS

You need a JDK (11 or newer) and a C compiler.

```
make jni
java -Djava.library.path=build -jar build/vocals.jar list
java -Djava.library.path=build -jar build/vocals.jar echo imbe
java -Djava.library.path=build -jar build/vocals.jar file dstar in.wav out.wav --ber 0.02
```

This builds `build/libvocals_jni.so` (`.dylib` on macOS) and
`build/vocals.jar`, which holds the binding and the `EchoTest` example
(`examples/EchoTest.java`). `echo` records from the microphone, codes the
recording and plays it back. `file` codes an 8 kHz mono 16-bit WAV. `--ber`
flips channel bits at random, to hear what each mode's FEC puts right.
On JDK 24 and newer, add `--enable-native-access=ALL-UNNAMED` to silence the
native-access warning.

`make jni HR=1` adds the AMBE+2-compatible half-rate modes (`hr`, `hr72`).
Read `docs/PATENTS.md` before you distribute a build that has them.

## One jar for every platform

The jars carry the JNI library for each platform at
`org/wonderly/vocals/native/PLATFORM/`. `Vocals` tries
`System.loadLibrary("vocals_jni")` first, which covers Android's APK and a
`-Djava.library.path` override. If that fails, it copies the matching
library out of the jar into a new directory in `java.io.tmpdir`, readable
only by you, and loads it from there (`NativeLibrary.java`). So
`java -jar` needs nothing else installed. The binding runs on Java 8 and
newer.

```
make jni HR=1        # this Mac: universal macOS library (arm64 + x86_64)
make jni-all HR=1    # + Linux x86_64 and aarch64, Windows x86_64 (Docker)
```

`make jni-all` builds the Linux `.so` files and the Windows DLL in a Debian
container (`tools/jni_cross.sh`, GCC and MinGW-w64), then rebuilds
`build/vocals.jar` and `build/codecall.jar` with all four platforms in
them:

| Platform | File | Needs |
|---|---|---|
| `macos` | `libvocals_jni.dylib` | arm64 and x86_64 in one file |
| `linux-x86_64` | `libvocals_jni.so` | glibc 2.27+ (Ubuntu 18.04, Debian 10, RHEL 8 and newer), libm |
| `linux-aarch64` | `libvocals_jni.so` | glibc 2.27+, libm |
| `windows-x86_64` | `vocals_jni.dll` | KERNEL32 and msvcrt only |

On 2026-11-29 the jar ran unchanged on macOS arm64 (JDK 24), macOS x86_64
(Corretto 8), and Linux arm64 and x86_64 (Temurin 17 in Docker). It gave
the same frame and bit-error counts on all of them. The DLL has not yet
been run on Windows.

## Build with CMake (Windows, or anywhere)

```
cmake -B build-jni -DVOCALS_JNI=ON
cmake --build build-jni --config Release
```

CMake finds the JDK through `JAVA_HOME`, so set it first. The library is
`vocals_jni.dll` on Windows. Compile the Java sources yourself:

```
javac -d classes java/src/org/wonderly/vocals/Vocals.java java/examples/EchoTest.java
java -Djava.library.path=build-jni/Release -cp classes EchoTest list
```

`Vocals` loads the library with `System.loadLibrary("vocals_jni")`, so put
the native library on `java.library.path`. Inside a jar, ship it alongside
the jar.
