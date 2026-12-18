# Omnivox

One reflector app for iOS, macOS, Android, Windows and Linux: Kotlin
Multiplatform with Compose Multiplatform, so the screens and the network
protocols are the same code everywhere. The vocoders are the vocals C
library (JNI on Android and desktop, cinterop on iOS).

| Module | What |
|---|---|
| `shared` | protocols (`net/`), sessions, audio processing, lookups and every screen (`ui/`); per-platform sockets, codecs, audio and settings in `jvmCommon`, `androidMain`, `desktopMain`, `iosMain` |
| `vocals` | the Java JNI binding from `../java/src` |
| `androidApp` | the Android app; builds `libvocals_jni.so` with CMake |
| `desktopApp` | macOS, Windows and Linux; carries `../build/native` (`make jni` / `make jni-all`) |
| `../Omnivox` | the iOS app: a SwiftUI shell whose build phase runs Gradle for `Shared.framework` |

    ./gradlew :desktopApp:run                       # desktop
    ./gradlew :androidApp:assembleDebug             # Android APK
    ./gradlew :desktopApp:packageDmg                # (or packageMsi, packageDeb on those systems)
    ./gradlew :desktopApp:snapshot -Psize=400x800 -Pout=/tmp/phone.png   # render offscreen
    open ../Omnivox/Omnivox.xcodeproj               # iOS

`-Pvocals.hr=true` adds the AMBE+2-compatible half-rate modes (DMR, YSF,
NXDN) to the Android and iOS builds; read `../docs/PATENTS.md` first.

Networks: DMR, P25, YSF, NXDN, D-STAR and EchoLink. What the app does is
described in [../docs/Omnivox.md](../docs/Omnivox.md).
