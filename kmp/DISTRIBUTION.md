# Shipping Omnivox

`dist/` holds only the web site downloads (Android, Windows, Linux), so the
whole folder can be uploaded as it is (`mput *`). The store builds (TestFlight,
Google Play) land in `dist-store/`. Both are gitignored. Run the scripts from
the repository root.

| Platform | Command | Result | Signed with |
|---|---|---|---|
| iPhone, iPad | `tools/release-ios.sh` (`--upload` sends it to TestFlight) | `dist-store/Omnivox.ipa` | Apple Distribution (Xcode automatic signing) |
| Mac (App Store / TestFlight) | `tools/release-mac-appstore.sh` | `dist-store/Omnivox-<v>.pkg` | 3rd Party Mac Developer Application + Installer |
| Android (sideload) | `tools/release-android.sh` | `dist/Omnivox-<v>.apk` | `~/.config/omnivox/omnivox-release.jks` |
| Windows x64 | `tools/package-windows.sh` (Docker) | `dist/Omnivox-<v>-windows-x64.zip`, `…-setup.exe` | unsigned |
| Linux | `tools/package-linux.sh` (Docker) | `dist/Omnivox-<v>-<arch>.AppImage` | unsigned |

## Version numbers

`kmp/gradle.properties` holds `omnivox.version` and `omnivox.build`. Every
build uses them: desktop, Android, and iOS. `tools/release-ios.sh` passes them
to `xcodebuild` and copies them into the Xcode project.

Don't change the build number in Xcode's target editor. Xcode doesn't write
that edit to `project.pbxproj` until a build-and-run, so an archive made right
after the edit can still carry the old number.

App Store Connect refuses a second upload with the same build number.
`tools/release-ios.sh --bump --upload` raises `omnivox.build` by one and then
uploads.

## Half-rate codec

Every build includes the AMBE+2-compatible half-rate modes (DMR, YSF, NXDN)
(`vocals.hr=true` in `kmp/gradle.properties`, `HR=1` for the native libraries).
See `docs/PATENTS.md`.

## One-time setup

### App Store Connect (iOS and Mac)

1. App Store Connect → Apps → **+ New App**: name Omnivox, bundle ID
   `org.wonderly.Omnivox`, platforms **iOS and macOS** (one record; the Mac
   build is a separate binary with the same bundle ID).
2. TestFlight → add your testers (internal testers need no review).

### Mac App Store signing

The Compose packager signs with the older certificate names:

1. developer.apple.com → Certificates → **+**: **Mac App Distribution**
   (installs as "3rd Party Mac Developer Application: GREGG WONDERLY (9S2QFHB63Q)")
   and **Mac Installer Distribution** ("3rd Party Mac Developer Installer: …").
   Download both and double-click to add them to the login keychain.
2. Profiles → **+** → Distribution → **Mac App Store Connect**, App ID
   `org.wonderly.Omnivox`, the Mac App Distribution certificate. Download it as
   `kmp/desktopApp/macos/Omnivox_Mac_App_Store.provisionprofile` (gitignored).
3. `tools/release-mac-appstore.sh`, then upload `dist-store/Omnivox-<v>.pkg` with the
   **Transporter** app (or `xcrun altool --upload-app -t macos …`).

The Mac build is Apple-silicon only for now (the bundled Java runtime and Skia
are arm64). The sandbox entitlements are in `kmp/desktopApp/macos/`: network
client and server (EchoLink listens on UDP 5198/5199), microphone, keychain,
and what the Java runtime needs (JIT, unsigned executable memory, library
validation off). The codec library is a signed file inside the bundle
(`Contents/app/resources`), loaded through `java.library.path`.

### Android

`tools/android-keystore.sh` (already run once) made the release key and
`~/.config/omnivox/android-signing.properties`. **Back up both files**: an
installed APK only accepts updates signed with the same key. Testers install
the APK after allowing "Install unknown apps" for their browser or file app.

### Windows and Linux

Built entirely in Docker (Docker Desktop must be running); see
`tools/docker/`. The packaging image is published to GitHub's container
registry as `ghcr.io/greggwon/omnivox-pkg:<hash of the Dockerfile>`, and the
packagers download it when it matches the tree, otherwise build it.
After changing `tools/docker/Dockerfile`, publish it again with
`tools/docker/publish-image.sh` (its first lines say how to log in to ghcr.io
once and make the package public). Windows: the runtime is linked from the Windows JDK's modules,
the launcher and installer come from Linux tools. Unsigned builds make Windows
SmartScreen warn ("More info → Run anyway") until we sign them with a code
signing certificate.

## Icons

`kmp/branding/make_icons.py` draws the placeholder icon and writes every size
(iOS asset, `.icns`, `.ico`, `.png`, Android mipmaps). Replace
`icon-1024.png` / `icon-rounded-1024.png` with real artwork and rerun the
pieces you need.
