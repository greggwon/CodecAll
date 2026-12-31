# vocals — clean-room MBE vocoder

A from-scratch C library for the multiband-excitation (MBE) speech model,
the family IMBE, AMBE and AMBE+2 belong to, written to interwork with
amateur digital voice. It was built from patents, public specifications and
our own captures of on-air traffic only, never from other vocoder
implementations; see [docs/CLEANROOM.md](docs/CLEANROOM.md) for how.

`CodecAll/` is a macOS SwiftUI app that uses the library on the live
networks; it is the test platform.

> **Want to listen in? Omnivox needs Android and Windows testers.**
> Omnivox is this project's app for DMR, P25, YSF, NXDN, D-STAR and
> EchoLink: it runs on Android, Windows, Linux, iPhone, iPad and Mac, and
> needs no radio or hotspot. [docs/Omnivox.md](docs/Omnivox.md) describes
> what it does. Download it from **Releases** and see
> [docs/TRY-OMNIVOX.md](docs/TRY-OMNIVOX.md) for installing (sideloading on
> Android), what to try, and how to send a tester report.

## Where it is today (November 2026)

| Mode | Vocoder frame | Library mode | RX | TX | Network in CodecAll | Tested on air |
|------|---------------|--------------|----|----|---------------------|---------------|
| DMR | AMBE+2 half-rate, 72-bit with FEC | `hr72` | yes | yes | BrandMeister (Open DMR Terminal), TGIF and XLX (Homebrew) | RX and TX on TGIF; RX on BrandMeister, BrandMeister TX first trials |
| YSF (DN) | AMBE+2 half-rate | `hr` | yes | yes | YSF reflectors | RX and TX |
| NXDN | AMBE+2 half-rate | `hr` | yes | yes | NXDN reflectors | RX; TX frames match captured traffic byte for byte |
| D-STAR | AMBE 2400 bps, 72-bit with FEC | `dstar` | yes | yes | DExtra (XRF/XLX), DPlus (REF) | RX and TX, including the REF echo |
| P25 Phase 1 | IMBE full-rate, 88-bit (144-bit with FEC) | `imbe`, `imbe144` | yes | yes | P25 reflectors | RX (Kansas City Wide 31313) |
| EchoLink | GSM 06.10 full rate, 33-byte RTP frame | `gsm` | yes | yes | EchoLink directory + station RTP/RTCP | codec bit-exact with the ETSI test sequences; CodecAll link built, first live test pending |
| M17 | Codec 2 3200 / 1600 (via libcodec2) | `c2-3200`, `c2-1600` | codec only | codec only | — | — |

- **AMBE+2 half-rate** (DMR, YSF, NXDN) is written from the tables and
  equations in US 8,359,197. It passes the NXDN TS 1-A test vectors bit for
  bit and decodes live traffic from all three networks.
- **D-STAR AMBE** has no published tables. The frame layout and FEC are
  solved, but the decoder's spectral tables and the encoder's choices are
  fitted to paired captures, where the same speech arrived over D-STAR and
  YSF. They are estimates: speech is clear and other stations hear us, but
  it is not bit-identical to a DVSI chip. [docs/DSTAR.md](docs/DSTAR.md)
  records every step.
- **The encoder** handles real microphones. It has a noise gate, and a
  level gate (added 2026-11-13) that codes quiet room noise as unvoiced, so
  fan or appliance tones no longer come out as crackle between words.
- **IMBE full-rate** (P25 Phase 1) is written from TIA-102.BABA and
  decodes live P25 reflector traffic clearly. P25 TX and YSF VW are next.
- **Not yet:** an M17 network link. Transcoding between the MBE modes re-quantises the model
  parameters directly, with no decode/re-encode loss.

### Patents

The half-rate modes come from US 8,359,197, in force in the US until about
2028-05-20. They are built only with `HR=1`; without it the library has
D-STAR (whose AMBE patents have expired) and Codec 2. See
[docs/PATENTS.md](docs/PATENTS.md).

## Build

> **Using the codecs in your own program on Linux, a Raspberry Pi or
> Windows?** [docs/INTEGRATION.md](docs/INTEGRATION.md) shows how: build the
> shared library with `make linux HR=1`, or `make windows HR=1` in WSL, then
> load it from Python, C# or C. It includes a ready-made YSF decoder and
> working examples in `examples/python` and `examples/csharp`.

```sh
make HR=1          # library, tools, tests
make HR=1 test
./build/vocodec -m dstar in.wav out.wav    # 8 kHz mono WAV round trip
./build/vocodec -d hr72 in.bit out.wav     # decode a captured bitstream
make HR=1 install  # libvocals.a, headers, vocals.pc (PREFIX=/usr/local)
```

Other options: `C2=1` (Codec 2, needs `brew install codec2`), `FAST=1`
(faster encoder), `FIXED=1` (integer synthesiser for CPUs without an FPU).

The library is plain C99. `CMakeLists.txt` builds it with the same options
(`-DVOCALS_HR=ON`, `VOCALS_FIXED`, `VOCALS_FAST`) on Windows, Android and
anywhere else CMake runs. Examples for other platforms:

- `examples/windows`: a console echo test and WAV coder (MSVC or MinGW,
  Win32 audio).
- `java/`: a Java binding through JNI for Linux, Windows and macOS
  (`make jni`, or CMake with `-DVOCALS_JNI=ON`), with the `EchoTest`
  example.
- `examples/android`: an echo test app with a bit-error slider, using the
  same Java binding (`./gradlew assembleDebug`).
- `java/app`: a desktop app with CodecAll's layout (Swing, laid out with
  org.wonderly.awt.Packer): a channel list, each channel's protocol and
  configuration, the echo test and spectrum, and receive and transmit on
  P25, YSF, NXDN, DMR (BrandMeister Rewind or Homebrew), D-STAR (DExtra or
  DPlus) and EchoLink. Run it with `make run-app HR=1`.

## CodecAll

Open `CodecAll/CodecAll.xcodeproj` in Xcode; the build compiles the library
with `HR=1`. It runs on macOS 15 or later, and Release builds are universal
(Apple silicon and Intel).

To build it yourself you need only a Mac with macOS 15 or later and a
current Xcode (Xcode 26 or later). There are no packages to install:

1. Clone the whole repository. The app builds the C library from `src/`
   and `include/` with the top-level Makefile, so `CodecAll/` alone is not
   enough.
2. Open `CodecAll/CodecAll.xcodeproj`.
3. Select the CodecAll target, open Signing & Capabilities, and set Team
   to your own Apple ID (a free account works), or set Signing Certificate
   to "Sign to Run Locally".
4. Choose My Mac and press Run. The first launch asks for the microphone
   (for transmit) and macOS may ask to allow incoming connections
   (EchoLink needs UDP 5198-5199).

Add a source from the + menu, which has presets:

- **DMR:** BrandMeister TG 313136 (Kansas City Wide), TGIF, XLX458
  TG 4001. BrandMeister needs your DMR ID and SelfCare hotspot security
  password; TG 9990 makes a private call to BrandMeister's Parrot echo.
- **YSF:** US-KCWide and two Parrot reflectors.
- **D-STAR:** XRF and XLX reflectors over DExtra. A source on port 20001
  uses DPlus for REF reflectors, which needs your callsign registered with
  the US Trust (regist.dstargateway.org).
- **NXDN:** NXDN reflectors.

The app plays received voice, shows the talker, and transmits from the
microphone with push to talk. Transmit audio path:

- **Gain:** the AGC sets the Mac's own microphone input level, like a
  preamp at a sound board. It finds your level in a short sound check, then
  trims it slowly. It turns the level down at once on clipping, and reports
  audio that is too soft, too noisy or limited. It never scales samples.
- **Filters:** a 200 Hz high-pass for rumble, and a voice EQ that learns
  each microphone. It measures the long-term speech spectrum in seven bands
  (250 Hz-3.15 kHz) and steers it toward studio speech with the network's
  on-air voicing, so a laptop mic, a headset or a close dynamic mic sound
  about the same. It remembers each mic between transmissions. With the EQ
  off, a fixed 350 Hz cut is available. An optional 3:1 compressor sits a
  few dB above your normal speech, and is off by default.
- **Spectrum tab:** the microphone spectrum as the encoder gets it, from
  0 Hz to the 4 kHz Nyquist limit, with live, speech-average and
  noise-floor curves.
- **Echo test:** records through the mode's own encoder and decoder and
  plays it back. It goes nowhere on the network.
- **Recording:** optionally saves every transmission as a WAV.

Logs (MyLogger) and recordings are in the app container's Documents
folder.

## A Java app for MacOS, Windows and Linux

+ The app is in build/codecall.jar (2.0 MB). It includes the **Packer** classes and the native libraries for *macOS*, *Linux arm64* and *x86_64*, and *Windows x86_64*, so you can copy it anywhere and run:

		java -jar build/codecall.jar

+ On JDK 24 or newer, add --enable-native-access=ALL-UNNAMED (as make run-app does) so Java doesn't print a warning about the native library. It needs Java 11 or newer.                                                                                

+ The codec test program is /Users/gregg/Documents/vocals/build/vocals.jar, which runs on Java 8 or newer:

		java -jar build/vocals.jar list
		java -jar build/vocals.jar echo imbe 5

+ Neither jar needs any addional arguments such as ***-Djava.library.path***.  The build of all the details can be performed as shown below.

+ Use one of these make command lines to build the jars.

		make app 

or 

		make jni-all HR=1
		
to rebuild every platform's library too and also rebuilds codecall.jar.

## Omnivox: building releases for testers

> **Just want to build Omnivox for yourself?** [docs/BUILDING.md](docs/BUILDING.md)
> lists what to install for each platform and the one command that builds it.
> This section is for making the releases handed to testers.

Omnivox (`kmp/`, with the iOS shell in `Omnivox/`) is the cross-platform app
for iOS, macOS, Android, Windows and Linux. [docs/Omnivox.md](docs/Omnivox.md)
describes what it does: the networks, the channel screen, the AF meter,
scrolling graph and Last heard level chips, audio processing, transmitting,
QRZ.com and how passwords are kept. [docs/TRY-OMNIVOX.md](docs/TRY-OMNIVOX.md)
is the guide for testers, and [docs/STORES.md](docs/STORES.md) the checklist
for Google Play and the Microsoft Store. Run these scripts from the
repository root. Git ignores their output folders, and binaries never go
into the repository.

- **`dist/`** holds only the downloads for the web site: the Android APK, the
  Windows installer and zip, and the Linux AppImages. Nothing else goes there,
  so the whole folder can be uploaded as it is (`mput *`, or with lftp
  `mirror -R --only-newer -x '^\.stage/' dist .` to send only what changed).
- **`dist-store/`** holds what goes to Apple and Google instead: the iOS
  `.ipa`, the Mac App Store `.pkg` and the Google Play `.aab`. iPhone, iPad
  and Mac users get Omnivox through TestFlight, not as a download.

| Platform | Command | Result | Signed with |
|---|---|---|---|
| iPhone, iPad | `tools/release-ios.sh` (`--upload` also sends it to TestFlight) | `dist-store/Omnivox.ipa` | Apple Distribution (Xcode automatic signing) |
| Mac (App Store / TestFlight) | `tools/release-mac-appstore.sh` | `dist-store/Omnivox-<v>.pkg` | 3rd Party Mac Developer Application + Installer |
| Android (sideload) | `tools/release-android.sh` | `dist/Omnivox-<v>.apk` | your own key, `~/.config/omnivox/omnivox-release.jks` (make it once with `tools/android-keystore.sh`) |
| Android (Google Play) | `tools/release-play.sh` | `dist-store/Omnivox-<v>-<build>.aab` | the same key, as Play's upload key |
| Windows x64 | `tools/package-windows.sh` (Docker) | `dist/Omnivox-<v>-windows-x64.zip`, `…-setup.exe` | unsigned, or Authenticode with `~/.config/omnivox/windows-signing.conf` (docs/STORES.md) |
| Linux x86_64 / aarch64 | `tools/package-linux.sh [x86_64\|aarch64\|all]` (Docker) | `dist/Omnivox-<v>-<arch>.AppImage` | unsigned |

What you need:

- JDK 17. On a Mac the scripts find it with `/usr/libexec/java_home -v 17`;
  elsewhere they use `JAVA_HOME` or the `java` on your PATH.
- Xcode, for the iOS and Mac builds.
- Docker Desktop, running, for the Windows and Linux builds. These are built
  entirely in containers from `tools/docker/`: the Windows Java runtime is
  linked from the Windows JDK's modules, and the launcher and installer are
  made with Linux tools (Launch4j, NSIS).

### The packaging image on GitHub's container registry

The Windows and Linux builds run in a Docker image holding all the packaging
tools: the Windows JDK, the Linux JDKs for both architectures, Launch4j,
NSIS, Jsign and the AppImage runtimes. It's published, for Intel and ARM, as

```
ghcr.io/greggwon/omnivox-pkg
```

and anyone can download it without a GitHub account. So to build the Windows
and Linux releases yourself you need only this repository and Docker: the
first `tools/package-windows.sh` or `tools/package-linux.sh` downloads the
image instead of spending several minutes assembling it.

Each published copy is tagged with a hash of `tools/docker/Dockerfile`
(`tools/docker/image-name.sh` prints the name), so you always get the image
that matches your checkout. If there isn't one, because you changed the
Dockerfile or have no network, the scripts build the image locally from the
Dockerfile as before. A fork can publish its own with
`OMNIVOX_IMAGE=ghcr.io/YOU/omnivox-pkg`.

After changing the Dockerfile, the maintainer publishes it again with
`tools/docker/publish-image.sh`; its first lines say how to log in to ghcr.io
once.

### Building only for Android (no Mac, no Xcode)

Linux, Windows or a Mac without Xcode is fine: the build leaves out the
iPhone and iPad parts by itself when it can't find Xcode's iPhone SDK. (On a
Mac with Xcode, `-Pomnivox.ios=false` leaves them out too.)

You need:

- JDK 17 or newer, as `JAVA_HOME` or on your PATH.
- The Android SDK (Android Studio installs it, or the command-line tools).
  Say where it is with `ANDROID_HOME`, or a `kmp/local.properties` file
  containing `sdk.dir=/path/to/Android/sdk`. Accept its licenses once with
  `sdkmanager --licenses`; the build then downloads the NDK and CMake it
  needs.
- On Windows, a Unix-style shell (Git Bash or WSL) for the scripts in
  `tools/`. Gradle itself also runs as `gradlew.bat`.

**A build to try on your own phone or emulator** needs no key; Android signs
it with a debug key made on your machine:

```
cd kmp
./gradlew :androidApp:assembleDebug
```

The APK is `kmp/androidApp/build/outputs/apk/debug/Omnivox-<v>-debug.apk`.
With a phone connected over USB (USB debugging on),
`./gradlew :androidApp:installDebug` installs it.

**A release to hand to other people** is signed with *your* key, never
someone else's. Make it once:

```
tools/android-keystore.sh "Your Name or Callsign"
```

That makes `~/.config/omnivox/omnivox-release.jks` and
`~/.config/omnivox/android-signing.properties`, outside the repository. Back
both up: phones only accept an update signed with the same key as the copy
they have installed, so a lost key means everyone has to uninstall and
install again. Then `tools/release-android.sh` builds
`dist/Omnivox-<v>.apk`, and `tools/release-play.sh` builds the Google Play
bundle in `dist-store/`. A different key file can be named with
`-Pomnivox.signing=/path/to/android-signing.properties`.

An APK you sign can't update one signed by somebody else, even for the same
version: to switch, testers uninstall the other copy first.

**Version numbers.**

- `kmp/gradle.properties` holds `omnivox.version` (for example 1.0.0) and
  `omnivox.build` (for example 1). The desktop and Android builds use them.
- `tools/release-ios.sh` passes both numbers to `xcodebuild` and copies
  them into the Xcode project. Don't edit the build number in Xcode: Xcode
  doesn't save that change to the project file until a build-and-run, so an
  archive can still go out with the old number.
- App Store Connect refuses two uploads with the same build number.
  `tools/release-ios.sh --bump --upload` raises `omnivox.build` by one and then
  uploads.

**Half-rate codec.** Every release includes the AMBE+2-compatible half-rate
modes used by DMR, YSF and NXDN. Two settings turn them on, and both must stay
on:

- `vocals.hr=true` in `kmp/gradle.properties`;
- `HR=1` when building the native libraries.

If you run plain `make app` it rebuilds `build/native` *without* half-rate. Run
`make jni HR=1` (or `make jni-all HR=1`) afterwards to put it back. See
[docs/PATENTS.md](docs/PATENTS.md).

**Getting it to testers.**

- **iOS and Mac:** testers join through TestFlight. Add them in App Store
  Connect, under TestFlight.
- **Android:** send the `.apk`. Testers allow "Install unknown apps" for their
  browser or file app, then open the file.
- **Windows:** send `setup.exe`. It installs for the current user and needs no
  admin rights. The `.zip` is a portable copy: unzip it and run `Omnivox.exe`.
  Both are unsigned, so SmartScreen warns; testers click "More info", then
  "Run anyway".
- **Linux:** send the AppImage for the tester's architecture. They run
  `chmod +x Omnivox-*.AppImage` and then start it.

### One-time setup

**App Store Connect.** Under Apps, choose **+ New App**:

- name Omnivox;
- bundle ID `org.wonderly.Omnivox`;
- platforms **iOS and macOS**.

One record covers both; the Mac build is a separate binary with the same
bundle ID.

**Mac App Store signing.** The Compose packager looks for the older
certificate names.

1. At developer.apple.com, under Certificates, create two certificates and
   double-click each to add it to the login keychain:
   - **Mac App Distribution**. It installs as "3rd Party Mac Developer
     Application: GREGG WONDERLY (9S2QFHB63Q)".
   - **Mac Installer Distribution**. It installs as "3rd Party Mac Developer
     Installer: …".
2. Under Profiles, choose **+**, then Distribution, then **Mac App Store
   Connect**:
   - App ID `org.wonderly.Omnivox`;
   - the Mac App Distribution certificate;
   - save it as `kmp/desktopApp/macos/Omnivox_Mac_App_Store.provisionprofile`
     (git ignores it).
3. Run `tools/release-mac-appstore.sh`. Upload the `.pkg` with the
   **Transporter** app, or with `xcrun altool --upload-app -t macos …`.

How the Mac build is made:

- It builds in a temporary copy of `kmp/`, so it never disturbs a running
  `:desktopApp:run`.
- It is Apple-silicon only for now.
- The sandbox entitlements are in `kmp/desktopApp/macos/`.

**Android release key.** `tools/android-keystore.sh` has already been run
once. It made `~/.config/omnivox/omnivox-release.jks` and
`android-signing.properties`.

- **Back up both files.** An installed APK only accepts updates signed with the
  same key.
- Never commit either file.

**Icons.** `kmp/branding/make_icons.py` draws the placeholder icon and writes
every size: the iOS asset, `.icns`, `.ico`, `.png` and the Android mipmaps. To
use real artwork, replace `icon-1024.png` and `icon-rounded-1024.png`, then
rerun the script.

More detail is in [kmp/DISTRIBUTION.md](kmp/DISTRIBUTION.md). Day-to-day
development builds (`./gradlew :desktopApp:run` and others) are listed in
[kmp/README.md](kmp/README.md).


## More

- [docs/ROADMAP.md](docs/ROADMAP.md): history, iteration by iteration
- [docs/API.md](docs/API.md): C API; `examples/minimal.c` is the smallest program
- [docs/AMBE2HR.md](docs/AMBE2HR.md): AMBE+2 half-rate frame
- [docs/DSTAR.md](docs/DSTAR.md): D-STAR AMBE, and how it was worked out (D1–D38)
- [docs/CLEANROOM.md](docs/CLEANROOM.md), [docs/PATENTS.md](docs/PATENTS.md): provenance and patents
- `tests/`: sine, tone, FEC, half-rate vector and speech tests
- `tools/`: network capture tools (`hb_cap`, `ysf_cap`, `nxdn_cap`,
  `dstar_cap`, `rewind_cap`), the DMR and NXDN TX references, and the table
  generators
