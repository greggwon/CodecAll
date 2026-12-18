# Omnivox

Omnivox is one app for listening to, and talking on, the amateur
digital-voice networks over the internet: **DMR, P25, YSF, NXDN, D-STAR and
EchoLink**. It needs no radio, hotspot or DV dongle. It decodes and encodes
the voice itself, with this repository's clean-room vocoder library.

It runs on **iPhone, iPad, Mac, Android, Windows and Linux**, with the same
screens and the same network code everywhere (Kotlin Multiplatform and
Compose Multiplatform; the iOS app is a small SwiftUI shell in `Omnivox/`).
To install it and help test, see [TRY-OMNIVOX.md](TRY-OMNIVOX.md). To build
releases, see "Omnivox: building releases for testers" in the
[README](../README.md).

## Networks

| Network | Connects to | Channel's ID | Voice |
|---|---|---|---|
| DMR | BrandMeister (Open DMR Terminal, UDP 54006), or Homebrew/MMDVM masters such as TGIF and XLX (UDP 62031) | Talkgroup | AMBE+2 half-rate |
| P25 Phase 1 | MMDVM P25 reflectors (UDP 41000); the host is looked up from the reflector number | Reflector | IMBE full-rate |
| YSF | YSF reflectors (UDP 42000) | Reflector | AMBE+2 half-rate (DN) |
| NXDN | NXDN reflectors (UDP 41400) | Talkgroup | AMBE+2 half-rate |
| D-STAR | DExtra (XRF/XLX, UDP 30001) and DPlus (REF, UDP 20001) | Reflector and module | AMBE 3600 bit/s |
| EchoLink | The EchoLink directory, then the station or node directly (UDP 5198/5199) | Station or node | GSM 06.10 |

Each channel's **Details** tab describes the protocol: air interface,
network transport, framing and voice coding.

## Channels

The channel list holds the channels you've set up, each with its network
badge. When a channel is connected, the list shows who's talking on it. Add
a channel from a template, or pick a network and enter the talkgroup or
reflector, host and port. Edit or delete it with the pencil on its screen.

## The channel screen

From the top:

- **Connection bar.** Status (connecting, linked, the reason it failed) and
  Connect / Disconnect.
- **Now talking.** The station on the air: callsign, name and location (from
  radioid.net and QRZ.com), the network's ID line, a running timer, and the
  station's QRZ photo. After a transmission ends, the last station stays up,
  marked "ended" with its length. Click it for the station card.
- **AF meter and scrolling graph**, on the callsign's row (see below).
- **Push to Talk.** Hold the button, or the space bar on a computer. It
  turns red and shows the time and your microphone level while you
  transmit. A transmission stops after 3 minutes.
- **Two tabs**, which scroll on their own while everything above stays put:
  - **Last heard:** the last 25 transmissions, newest first, each with the
    time, station, length and a **level chip** (see below). Click a row for
    the station card.
  - **Details:** the protocol description and, while connected, live
    counts of packets and of voice frames decoded and concealed (frames
    lost or damaged in transit and filled in).

## Audio levels

All three level displays use one scale and one set of colours, from -60
dBFS (bottom or left) to 0 dBFS (top or right). The colours blend
smoothly, one every 5 dB: **white** at -45 dBFS and below, then **blue**
(-40), **green** (-35), **yellow** (-30), **orange** (-25), and **red** at
-20 dBFS and above.

All three show the received signal as decoded, before your volume, filters
and mute. So they show how loud the station really is, not how loud you've
set your speaker.

### AF meter

A vertical bar showing the level of the audio you're hearing right now. It
rises instantly and falls back at 40 dB per second, like a peak meter.
Received voice plays after a short jitter buffer (0.3 to 1 second), and the
meter follows each 20 ms frame when you hear it, not when it arrives.

### Scrolling graph

To the left of the meter: the meter's reading every 20 ms for the last 3
seconds, scrolling left, with the newest reading next to the meter. Each
syllable shows as a quick rise and a fall; pauses show as straight slopes
down to the floor. Louder readings are taller, reach hotter colours and are
drawn more solidly. On a narrow screen the graph takes whatever room the
callsign leaves, and is left out if there's almost none.

### Level chips in Last heard

Each transmission gets a bar showing the whole -60 to 0 dBFS scale (ticks
every 10 dB) and where that station's audio sat on it. The method comes
from MSeven's station audio levels:

- Every decoded 20 ms frame gives one reading: its RMS level.
- The **noise floor** is the 10th percentile (P10) of all the readings: the
  gaps between words. A faint chip runs from the left edge up to it.
- Readings at least 10 dB above the floor count as **voice**. The solid
  chip runs from the voice's P10 to its P90, trimming the quietest and
  loudest 10%. It's filled with the scale's colours for where it sits.
- The **white line** in the chip, and the number to its left, is the mean
  of the voice readings between P10 and P90: the station's working level.

Every row draws the same scale at the same width, so the chips line up down
the list and you can compare stations at a glance: **further right is
louder, wider is more dynamic range**. A chip updates about twice a second
while the station talks, and is final when it stops.

## Received audio processing

Set in **Settings → Received audio**, and applied after the level displays
take their readings:

- **Volume boost**, 0 to 30 dB (default 18), and **Mute**.
- **Cut rumble:** 180 Hz high-pass (on by default).
- **Reduce boominess:** -4 dB at 250 Hz.
- **Soften hiss:** 3 kHz low-pass.
- **Even out loud and quiet:** a 3:1 compressor over -24 dBFS with 8 dB of
  make-up, so quiet talkers come up against loud ones (on by default).
- A peak limiter always keeps the output under -1 dBFS.

Playback starts after a 0.3 s lead, since internet voice arrives unevenly.
If it runs dry in the middle of a transmission, the lead grows by 0.2 s at
a time, up to 1 s.

## Transmitting

- Transmitting needs a **licensed callsign proven with QRZ.com**: sign in
  in Settings with your QRZ username and password, or a QRZ Logbook API
  key, for the callsign set as your station.
- DMR needs your DMR ID, and BrandMeister your hotspot password. NXDN uses
  your NXDN ID. EchoLink needs your validated EchoLink account and password.
- **Settings → Transmit audio:** 200 Hz high-pass and a 350 Hz cut (both on
  by default), and an optional compressor (3:1 over -17 dBFS).

## QRZ.com and station cards

With a QRZ.com sign-in, each heard station is looked up once per run, and
the station card shows its name, location, grid square and the photos from
its QRZ page (cached on disk). **Open QRZ.com page** opens it in your
browser. With a QRZ Logbook API key, **Log this contact** writes the
contact, with your comment, to your QRZ logbook.

## Passwords

Hotspot, EchoLink and QRZ passwords and the QRZ API key are kept in the
system's secure store: the Keychain on Apple devices, Credential Manager on
Windows, Secret Service on Linux, the Android Keystore on Android. Each
password is stored for its own network host and port, and is only ever sent
to that host. None of them are kept in ordinary settings files.

## Platforms

| Platform | How it's built | How testers get it |
|---|---|---|
| iPhone, iPad | iOS app (iOS 26 or later) | TestFlight |
| Mac | The iPad app on Apple-silicon Macs, or the desktop app | TestFlight |
| Android | Android 7.0 or later | Sideloaded APK from Releases |
| Windows | Desktop app with its own Java runtime, x64 | Installer or zip from Releases |
| Linux | Desktop app with its own Java runtime, x86_64 and aarch64 | AppImage from Releases |

The half-rate (AMBE+2-compatible) modes used by DMR, YSF and NXDN are in
every build; see [PATENTS.md](PATENTS.md).
