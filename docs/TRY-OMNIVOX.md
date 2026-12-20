# Try Omnivox on Android or Windows

Omnivox listens to (and, for licensed amateurs, talks on) the amateur
digital-voice networks from one app: **DMR** (BrandMeister, TGIF, XLX),
**P25**, **YSF**, **NXDN**, **D-STAR** and **EchoLink**. It decodes the voice
itself, with this repository's own vocoder, so it needs no radio, hotspot or
DV dongle: just the internet. [Omnivox.md](Omnivox.md) describes everything
it does.

The iPhone, iPad and Mac versions are in TestFlight. **The Android and
Windows versions work, but almost nobody has tried them yet. That's where
we need you.** If you can install an app from outside the store and spend
half an hour listening to a busy talkgroup, you can help.

## What you need

- **Android:** Android 7.0 or later, and a few minutes to allow an app
  install from outside the Play Store.
- **Windows:** Windows 10 or 11, 64-bit.
- **To listen:** nothing else. Anyone can listen.
- **To transmit:** an amateur radio licence and a QRZ.com account for your
  callsign (Omnivox checks it before it lets you key up). For DMR on
  BrandMeister, your DMR ID and your BrandMeister hotspot password.

## Download

Get the newest files from the **Releases** page of this repository (on the
right-hand side of the repository's front page on GitHub):

- Android: `Omnivox-<version>.apk`
- Windows: `Omnivox-<version>-windows-x64-setup.exe` (installer), or
  `Omnivox-<version>-windows-x64.zip` (no install: unzip and run)

## Installing on Android (sideloading)

1. On the phone, open the Releases page and tap the `.apk` to download it.
2. Open it, from the download notification or the **Files** app.
3. Android says the browser (or Files) isn't allowed to install unknown
   apps. Tap **Settings**, turn on **Allow from this source**, and go back.
4. Tap **Install**. If Play Protect warns about an unknown developer, tap
   **More details**, then **Install anyway**.
5. Open Omnivox. When you first press Push to Talk it asks for the
   microphone; listening doesn't need it.

Updates install the same way, over the top, and keep your channels and
settings.

### Network radios with a PTT button (UNIWA F400 and others)

Omnivox runs on Android network radios such as the UNIWA F400, and their
PTT button works as Push to Talk: while Omnivox is open, and with the screen
off while it's connected. On the F400 it works as soon as Omnivox is
installed; nothing needs setting up.

To check a radio without going on the air, open **Settings → Radio PTT
button** while not connected and press PTT: it shows what the radio sent,
such as "PTT pressed: com.ptt1.action.PTT.down". If nothing appears, press
**Learn** there, then the PTT button once. Please tell us your radio's model
and what Settings showed: it helps make it work out of the box for the next
owner.

## Installing on Windows

1. Download `…-setup.exe` and run it. It installs for your user only and
   doesn't need administrator rights.
2. The builds aren't code-signed yet, so Windows SmartScreen says it
   "protected your PC". Click **More info**, then **Run anyway**.
3. Start Omnivox from the Start menu.

Prefer not to install? Unzip the `.zip` anywhere and run `Omnivox.exe`.

## A first test

1. Pick a busy channel from the list, for example **DMR, BrandMeister
   TG 91** (worldwide, almost always active) or **P25 Kansas City Wide
   31313**. BrandMeister needs your own DMR ID and hotspot password even to
   listen; P25, YSF and NXDN reflectors don't.
2. Connect and listen for 15 to 30 minutes. Watch:
   - the **AF meter and scrolling graph** next to the callsign while someone
     talks;
   - the **Last heard** list, where each station gets a level chip showing
     where its audio sits on a -60 to 0 dB scale (further right is louder,
     wider is more dynamic range);
   - the **Details** tab, which counts packets and decoded and concealed
     voice frames.
3. Try another network or two (YSF, NXDN, D-STAR, EchoLink).
4. If you're licensed: key up on a talkgroup or reflector that welcomes
   tests (a parrot/echo, or TG 9990 on BrandMeister) and ask for a signal
   report.

## Tell us how it went

Open an issue with the **Tester report** template (Issues → New issue →
Tester report). Even "it installed and played audio for an hour on my
Pixel 7" is valuable: that's exactly the confirmation the Android and
Windows versions don't have yet.

The most useful reports say:

- the device and Android or Windows version;
- what you connected to and for how long;
- how the audio sounded (clear, robotic, choppy, too quiet, too loud), and
  whether other stations heard your transmissions clearly;
- the numbers from the Details tab after a while (decoded vs concealed
  frames);
- anything that crashed, froze or looked wrong, with a screenshot if you can.
