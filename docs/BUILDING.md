# Building Omnivox yourself

Want only the codecs, for a program of your own? See
[INTEGRATION.md](INTEGRATION.md) instead.

Omnivox is one Kotlin code base (`kmp/`) with a C codec library (`src/`),
built for Android, desktop (macOS, Linux) and iPhone/iPad. You only need the
tools for the platform you want. Each build checks for what it needs: it
builds the codec library itself, leaves out platforms it has no tools
for, and stops with a message saying what to install when something is missing.

Get the code first:

```
git clone https://github.com/greggwon/CodecAll.git
cd CodecAll
```

## What to install

| Tool | Needed for | How to install |
|---|---|---|
| Java JDK 17 or newer | every build | macOS: `brew install --cask temurin`, or the installer from [adoptium.net](https://adoptium.net). Linux: `sudo apt install openjdk-17-jdk` (Debian/Ubuntu) or `sudo dnf install java-17-openjdk-devel` (Fedora). Windows: the installer from adoptium.net, with "Set JAVA_HOME" ticked. |
| Android SDK | Android | Install [Android Studio](https://developer.android.com/studio) and open it once; it installs the SDK (macOS: `~/Library/Android/sdk`, Linux: `~/Android/Sdk`, Windows: `%LOCALAPPDATA%\Android\Sdk`). Then accept the licenses once: `<sdk>/cmdline-tools/latest/bin/sdkmanager --licenses`. The build downloads the NDK and CMake it needs by itself. |
| C compiler and make | desktop | macOS: `xcode-select --install`. Linux: `sudo apt install build-essential` or `sudo dnf install gcc make`. |
| Xcode (from the App Store) | iPhone and iPad | Open it once and let it install its components. |
| Git Bash or WSL | Windows, to run the scripts in `tools/` | [git-scm.com](https://git-scm.com). Gradle itself runs in any Windows shell as `gradlew.bat`. |
| Docker Desktop | only the Windows and Linux installers made from a Mac | [docker.com](https://www.docker.com/products/docker-desktop/) |

Tell the build where the Android SDK is, in one of two ways:

- set `ANDROID_HOME` to the SDK folder;
- or put `sdk.dir=/path/to/Android/sdk` in `kmp/local.properties`. Android
  Studio writes this file if you open the `kmp` folder in it.

## Android

A build to try on your own phone or the emulator, signed with a debug key
made on your machine:

```
cd kmp
./gradlew :androidApp:assembleDebug        # Windows: gradlew.bat :androidApp:assembleDebug
```

The app is `kmp/androidApp/build/outputs/apk/debug/Omnivox-<version>-debug.apk`.
With a phone connected over USB with USB debugging on, run
`./gradlew :androidApp:installDebug` to install it.

A release for other people is signed with **your own** key. Make the key
once, then build the release:

```
tools/android-keystore.sh "Your Name or Callsign"
tools/release-android.sh                   # dist/Omnivox-<version>.apk
```

The key goes in `~/.config/omnivox/`, outside the repository. Back it up:
phones accept an update only if it is signed with the same key as the
installed copy. For the same reason, testers switching from someone else's
build to yours must uninstall theirs first.

## Desktop (macOS, Linux)

```
cd kmp
./gradlew :desktopApp:run
```

The first build compiles the codec library for your machine (`make jni-host`)
and puts it in the app. To make an installable package:
`./gradlew :desktopApp:packageDistributionForCurrentOS`.

Building the desktop app on Windows itself isn't supported yet. The Windows
app is built on a Mac or Linux machine with Docker: `tools/package-windows.sh`.
`tools/package-linux.sh` makes the Linux AppImages the same way.

Those two run in a Docker image with the packaging tools (the Windows JDK,
Launch4j, NSIS, the AppImage tools). They download it ready-made from GitHub's
container registry, `ghcr.io/greggwon/omnivox-pkg`, tagged to match
`tools/docker/Dockerfile`, so nothing has to be set up besides Docker. If that
exact image isn't published (a changed Dockerfile, or no network), they build
it locally from the Dockerfile instead, which takes several minutes once.

## iPhone and iPad (a Mac with Xcode)

1. Open `Omnivox/Omnivox.xcodeproj` in Xcode.
2. To run it on your own device, give it your Apple team and a bundle ID of
   your own. Make `Omnivox/Local.xcconfig` (git ignores it) containing:

   ```
   DEVELOPMENT_TEAM = ABCDE12345
   PRODUCT_BUNDLE_IDENTIFIER = org.yourcallsign.Omnivox
   ```

   Your team ID is in Xcode > Settings > Accounts, or at
   developer.apple.com under Membership. A free Apple account works for your
   own device. The simulator needs none of this.
3. Choose your device or a simulator, then Product > Run.

Xcode's first build step compiles the Kotlin code and the codec library, so a
change to any `.kt` file is picked up by an ordinary Xcode build. Don't run
`./gradlew :shared:embedAndSignAppleFrameworkForXcode` yourself: it is that
Xcode step and works only inside Xcode. From Terminal, `tools/release-ios.sh`
builds the whole app the same way. To only check that the Kotlin compiles,
run `cd kmp && ./gradlew :shared:compileKotlinIosArm64`.

## When the build stops

| Message | What to do |
|---|---|
| `JAVA_HOME is not set and no 'java' command could be found` | Install a JDK (above), or set `JAVA_HOME` to it. |
| `Gradle requires JVM 17 or later` | Your JDK is too old; install 17 or newer. |
| `No Android SDK found, so the Android app is left out` | Install the Android SDK and tell the build where it is (above). As a note, it only means the Android app is skipped. |
| `Licences not accepted` / `licenses for the following SDK packages have not been accepted` | Run `sdkmanager --licenses` once. |
| `…needs the codec library built from C, and make/cc isn't installed` | Install the C compiler and make (above). |
| `No signing key: run tools/android-keystore.sh` | Make your release key once (Android, above). |
| `embedAndSignAppleFrameworkForXcode only runs inside an Xcode build` | Build in Xcode, or with `tools/release-ios.sh`. |
| Xcode: "Signing for Omnivox requires a development team" | Make `Omnivox/Local.xcconfig` (iPhone and iPad, above). |
| Xcode: `Omnivox needs a Java JDK 17 or newer` | Install a JDK; Xcode finds it by itself. |
