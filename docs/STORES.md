# Omnivox in Google Play and the Microsoft Store

What's prepared in the repository, and what to do in each store's console.
The account sign-ups, payments and forms are yours; everything the
consoles ask for is below, ready to paste.

## Shared pieces

| Piece | Where |
|---|---|
| Privacy policy | [docs/PRIVACY.md](PRIVACY.md); its GitHub address is the policy URL (or serve `docs/` with GitHub Pages) |
| What the app does | [docs/Omnivox.md](Omnivox.md) |
| Icons and feature graphic | `kmp/branding/store/` (made by `kmp/branding/make_store_art.py` from `icon-1024.png`) |
| Version numbers | `omnivox.version` and `omnivox.build` in `kmp/gradle.properties`; raise `omnivox.build` before every store upload |

Screenshots have to come from the devices: take them while connected to
a busy channel, with someone talking and a few Last heard chips showing.

### Store text

**Name:** Omnivox

**Short description** (Play allows 80 characters):

> Listen and talk on DMR, P25, YSF, NXDN, D-STAR and EchoLink. No radio needed.

**Full description:**

> Omnivox puts the amateur radio digital-voice networks in your pocket. Listen
> to DMR, P25, YSF, NXDN, D-STAR and EchoLink over the internet, with no radio,
> hotspot or DV dongle: Omnivox decodes the voice itself.
>
> • DMR on BrandMeister, TGIF and XLX; P25, YSF and NXDN reflectors; D-STAR
>   XRF, XLX and REF reflectors; EchoLink stations and nodes.
> • See who's talking: callsign, name and location from radioid.net and
>   QRZ.com, with their QRZ photo.
> • An AF meter and scrolling level graph while a station talks, and a level
>   chip for every station in Last heard, so you can see at a glance who's
>   quiet, who's loud and how much dynamic range their audio has.
> • Received-audio tools: volume boost, rumble and boominess cuts, a hiss
>   filter, and a compressor that evens out loud and quiet stations.
> • Licensed amateurs can transmit: hold Push to Talk. Transmitting needs a
>   callsign proven with QRZ.com, and the IDs and passwords your network
>   requires.
> • Log contacts to your QRZ logbook from a station's card.
> • Passwords stay in your device's secure store and only ever go to the
>   service they belong to. No ads, no tracking, no account with us.
>
> Omnivox is for licensed amateur radio operators and listeners. Transmitting
> on amateur networks requires an amateur radio licence.

**Category:** Communication (Play); Utilities & tools (Microsoft Store).

**Contact:** an email address of your choosing (both stores require one).

## Google Play

### Prepared

- **Target API 36** (Android 16) in `kmp/androidApp/build.gradle.kts`, and
  `compileSdk` 36 there and in `kmp/shared/build.gradle.kts`, as Play
  requires of new apps and updates.
- **`tools/release-play.sh`** builds the signed App Bundle,
  `dist-store/Omnivox-<version>-<build>.aab`, and checks that the 64-bit native
  libraries are aligned for 16 KB memory pages (it stops if they aren't).
- The sideload APK (`tools/release-android.sh`) is built the same way, at
  API 36.

### In the Play Console

1. **Create the developer account** (one-time fee, identity verification).
2. **Create the app:** name Omnivox, default language English, App, Free.
3. **Play App Signing:** accept Google's signing. The key in
   `~/.config/omnivox/` is then your *upload key*. (Sideloaded APKs and
   Play installs end up with different signatures, so a tester moving from
   one to the other uninstalls first.)
4. **Closed testing → create a track**, upload the `.aab`, and add your
   testers (an email list or a Google Group). New personal accounts must
   run a closed test with at least 12 opted-in testers for 14 days in a
   row before they can publish to production: this is where the Android
   hams come in.
5. **App content** (the forms):
   - **Privacy policy:** the URL of `docs/PRIVACY.md`.
   - **Ads:** no ads.
   - **App access:** all functions available without special access. Add a
     note: "Listening works without login. Transmitting requires an amateur
     radio callsign verified with QRZ.com; it can't be tested without a
     licence."
   - **Content rating:** questionnaire, category *Communication* (or
     *Utility*). It lets users talk to each other (yes: voice over amateur
     networks); no violence, sexual content, gambling or purchases. Expect
     a general/teen rating.
   - **Target audience:** 18 and over (keeps the Families policy out of it).
   - **Data safety:**
     - Data collected or shared: **Audio → Voice or sound recordings**,
       *shared*, *not collected* (it goes from the device to the amateur
       network you're on, at your direction, and isn't stored). Purpose:
       App functionality. Required only to transmit (optional).
     - **Personal info → User IDs** (callsign, DMR or NXDN ID): shared with
       the networks you connect to and with QRZ.com and radioid.net for
       lookups; purpose App functionality.
     - Encrypted in transit: **partly**. QRZ.com and radioid.net use HTTPS;
       the amateur networks' own protocols aren't encrypted (by law,
       amateur transmissions can't be).
     - Users can't request deletion because nothing is kept off the device;
       say so.
   - **Permissions:** microphone (RECORD_AUDIO) is "used only while the
     user holds Push to Talk, to transmit on amateur radio networks".
   - **Foreground service permissions:** Omnivox runs a foreground service
     while a channel is connected, so it keeps listening with the screen
     off (and a network radio's PTT button keeps working). Declare
     *Media playback* ("plays the amateur radio channel the user connected
     to, until they disconnect; a notification shows the channel and has
     Disconnect") and *Microphone* ("transmits while the user holds Push to
     Talk or the radio's PTT button, including with the screen off"). Play
     asks for a short video: connect, press Home, show the notification and
     audio continuing, hold PTT, then Disconnect from the notification.
   - **Government apps, financial features, health:** none.
6. **Store listing:** the text above, `play-icon-512.png`,
   `play-feature-1024x500.png`, and at least two phone screenshots.
7. After the 14 days, **apply for production access** and promote the
   release.

## Microsoft Store

### Prepared

- **Silent install:** the NSIS installer installs silently with **`/S`**,
  per user, with no administrator rights.
- **Code signing:** `tools/package-windows.sh` signs `Omnivox.exe`, the
  runtime's programs and libraries, the uninstaller and the installer with
  [Jsign](https://github.com/ebourg/jsign) when
  `~/.config/omnivox/windows-signing.conf` exists (see below). Without it
  the builds stay unsigned, as before. *Untested so far: run it once with
  your certificate and check the signature on a Windows machine
  (Properties → Digital Signatures).*

### Windows code signing

The Store requires an installer submission to be signed with a certificate
from a CA in Microsoft's Trusted Root Program; self-signed ones are
refused. Signing also ends SmartScreen's "Windows protected your PC"
warning for direct downloads (after the certificate builds reputation).

Make `~/.config/omnivox/windows-signing.conf` (keep it out of the
repository). It's a shell file setting `JSIGN_ARGS`; the folder is mounted
read-only in the packaging container as `/sign`.

**With Azure Artifact Signing** (formerly Trusted Signing; individuals in
the US and Canada), using a fresh access token in the environment
(`export OMNIVOX_SIGN_TOKEN=$(az account get-access-token --resource
https://codesigning.azure.net --query accessToken -o tsv)`):

```sh
JSIGN_ARGS="--storetype TRUSTEDSIGNING --keystore eus.codesigning.azure.net \
  --storepass $OMNIVOX_SIGN_TOKEN --alias <account>/<certificate-profile> \
  --tsaurl http://timestamp.acs.microsoft.com --tsmode RFC3161"
```

(Use your account's region in the endpoint.)

**With a certificate file** (an OV certificate as a `.p12`, copied into
`~/.config/omnivox/`):

```sh
JSIGN_ARGS="--keystore /sign/codesign.p12 --storepass <password> \
  --alias <alias> --tsaurl http://timestamp.sectigo.com"
```

Certificates on a hardware token or in a cloud HSM work too; see Jsign's
documentation for its `--storetype` choices.

### In Partner Center

1. **Create the developer account** (individual accounts are currently
   free) and **reserve the name** Omnivox.
2. **New product → EXE or MSI app.**
3. **Packages:** the installer's URL, which must be HTTPS, must carry the
   version, and must never change once submitted. Use the GitHub release
   asset, for example
   `https://github.com/<you>/<repo>/releases/download/v1.0.0-3/Omnivox-1.0.0-windows-x64-setup.exe`
   (a new release tag for every submission). Architecture x64, language
   English, installer parameters **`/S`**, installer type EXE.
4. **Store listing:** the text above, `ms-store-logo-1080.png` /
   `ms-store-logo-300.png`, and at least one screenshot (1366×768 or
   larger).
5. **Properties:** category Utilities & tools; privacy policy URL; it uses
   the microphone; no account needed.
6. **Age ratings:** the IARC questionnaire, answered as for Play.
7. Submit for certification.

An alternative that needs no certificate is an **MSIX** package, which the
Store signs itself. Compose doesn't make MSIX, so it means wrapping the
Windows app folder with Microsoft's `MakeAppx` on a Windows PC, and direct
downloads would still be unsigned. The signed installer covers both the
Store and GitHub, so it's the one prepared here.
