# vocals on Android

An echo test app for the vocals codecs. Hold the button and talk, then let
go to hear yourself back through the chosen mode. A slider adds random bit
errors (0-5%) so you can hear what the FEC modes correct. "Play original"
plays the uncoded recording. The status line shows frames, bits, bit errors
corrected, frames concealed and how long the coding took.

- The Java binding is `java/src/org/wonderly/vocals/Vocals.java`, shared
  with the desktop; Gradle adds it as a source directory.
- The native side is `java/jni/vocals_jni.c` plus the library, built by
  the NDK through the root `CMakeLists.txt` (`VOCALS_JNI`) for arm64-v8a,
  armeabi-v7a, x86 and x86_64.
- The app is plain `android.app.Activity` with no AndroidX dependencies:
  `MainActivity.java`. It records with `AudioRecord` at 8 kHz and plays
  with `AudioTrack`.

## Build

Open this directory (`examples/android`) in Android Studio, or from a
shell:

```
cd examples/android
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

The Android Gradle Plugin downloads the NDK and CMake into your SDK the
first time, if they are missing. If Gradle can't find the SDK, create
`local.properties` with `sdk.dir=/path/to/Android/sdk`.

To include the AMBE+2-compatible half-rate modes, change `-DVOCALS_HR=OFF`
to `ON` in `app/build.gradle.kts`. Read `docs/PATENTS.md` before you
distribute such a build.
