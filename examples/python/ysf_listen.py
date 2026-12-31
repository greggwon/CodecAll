#!/usr/bin/env python3
"""
ysf_listen.py - decode YSF (System Fusion) voice with the vocals library,
from Python 3 on Linux, Windows or macOS. Only Python's standard library is
needed (ctypes, socket, wave); docs/INTEGRATION.md explains the steps.

  python3 ysf_listen.py listen CALLSIGN HOST [PORT]   listen to a YSF reflector
  python3 ysf_listen.py file CAPTURE.ysc OUT.wav      decode a ysf_cap capture

listen plays the audio (Linux: through `aplay`; elsewhere it records to
ysf_listen.wav) and prints who is talking. It is receive-only: it sends the
reflector's poll and unlink packets with your callsign, never voice.

The library (vocals.dll, libvocals.so or libvocals.dylib) must be built with
the half-rate modes (HR=1), and sit next to this file or be named by the
VOCALS_LIB environment variable.
"""
import ctypes
import os
import socket
import struct
import subprocess
import sys
import time
import wave

# ---- 1. Load the library --------------------------------------------------

def load_vocals():
    here = os.path.dirname(os.path.abspath(__file__))
    names = {"win32": "vocals.dll", "darwin": "libvocals.dylib"}
    path = os.environ.get("VOCALS_LIB") or os.path.join(here, names.get(sys.platform, "libvocals.so"))
    lib = ctypes.CDLL(path)
    lib.voc_dec_new.restype = ctypes.c_void_p
    lib.voc_dec_new.argtypes = [ctypes.c_int]
    lib.voc_dec_free.argtypes = [ctypes.c_void_p]
    lib.voc_ysf_decode.restype = ctypes.c_int
    lib.voc_ysf_decode.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.POINTER(ctypes.c_int16)]
    return lib

VOC_MODE_HR49 = 1          # from include/voc_codec.h
VOC_YSF_SAMPLES = 800      # 100 ms of audio at 8000 Hz per radio frame
VOC_YSF_NO_DECODER = -3

# ---- 2. One decoder per channel -------------------------------------------

class YsfDecoder:
    """Turns 120-byte YSF radio frames into 16-bit, 8000 Hz mono audio.
    Use one per channel (each reflector you listen to)."""

    def __init__(self, lib, gain_db=18.0):
        self.lib = lib
        self.dec = lib.voc_dec_new(VOC_MODE_HR49)
        if not self.dec:
            raise RuntimeError("this vocals library has no half-rate mode: rebuild it with HR=1")
        self.pcm = (ctypes.c_int16 * VOC_YSF_SAMPLES)()
        # The decoder's output is quiet (speech peaks around -30 dBFS), so
        # raise it, as Omnivox does (18 dB by default).
        self.gain = 10 ** (gain_db / 20)

    def decode(self, frame):
        """frame: the 120-byte radio frame (bytes 35..154 of a YSFD packet).
        Returns 1600 bytes of audio (800 samples), or None if the frame
        carries no voice (header, terminator, or a mode not decoded)."""
        r = self.lib.voc_ysf_decode(self.dec, frame, self.pcm)
        if r != VOC_YSF_SAMPLES:
            return None
        g = self.gain
        out = [max(-32768, min(32767, int(s * g))) for s in self.pcm]
        return struct.pack("<%dh" % len(out), *out)

    def close(self):
        if self.dec:
            self.lib.voc_dec_free(self.dec)
            self.dec = None

# ---- 3. Where the audio goes ----------------------------------------------

def open_player():
    """Linux: play through aplay (part of alsa-utils, on Raspberry Pi OS by
    default). Elsewhere: record to ysf_listen.wav."""
    if sys.platform.startswith("linux"):
        p = subprocess.Popen(["aplay", "-q", "-f", "S16_LE", "-r", "8000", "-c", "1"], stdin=subprocess.PIPE)
        return p.stdin.write, p.stdin.close
    w = wave.open("ysf_listen.wav", "wb")
    w.setnchannels(1)
    w.setsampwidth(2)
    w.setframerate(8000)
    print("recording to ysf_listen.wav")
    return w.writeframes, w.close

# ---- 4. Listening to a reflector ------------------------------------------

def field(s, n=10):
    return s.upper().encode("ascii")[:n].ljust(n, b" ")

def listen(lib, callsign, host, port=42000):
    dec = YsfDecoder(lib)
    write, close = open_player()
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.settimeout(1.0)
    addr = (socket.gethostbyname(host), port)
    poll = b"YSFP" + field(callsign)
    last_poll = 0
    talker = None
    print("listening to %s:%d as %s (Ctrl-C to stop)" % (host, port, callsign))
    try:
        while True:
            if time.time() - last_poll > 5:      # the reflector drops us without a poll every 5 s
                sock.sendto(poll, addr)
                last_poll = time.time()
            try:
                pkt, _ = sock.recvfrom(2048)
            except socket.timeout:
                continue
            if len(pkt) != 155 or pkt[:4] != b"YSFD":
                continue
            source = pkt[14:24].decode("ascii", "replace").strip()
            if source != talker:
                talker = source
                print("talking:", talker)
            audio = dec.decode(pkt[35:155])
            if audio:
                write(audio)
            if pkt[34] & 1:                      # end of this transmission
                talker = None
    except KeyboardInterrupt:
        pass
    finally:
        sock.sendto(b"YSFU" + field(callsign), addr)
        close()
        dec.close()

# ---- A capture file, for testing without a network -------------------------

def decode_file(lib, capture, out):
    """ysf_cap's .ysc records: uint64 microseconds, uint16 length, packet."""
    dec = YsfDecoder(lib)
    w = wave.open(out, "wb")
    w.setnchannels(1)
    w.setsampwidth(2)
    w.setframerate(8000)
    frames = 0
    with open(capture, "rb") as f:
        while True:
            head = f.read(10)
            if len(head) < 10:
                break
            n = struct.unpack("<H", head[8:10])[0]
            pkt = f.read(n)
            if len(pkt) == 155 and pkt[:4] == b"YSFD":
                audio = dec.decode(pkt[35:155])
                if audio:
                    w.writeframes(audio)
                    frames += 1
    w.close()
    dec.close()
    print("%d voice frames, %.1f s of audio, in %s" % (frames, frames * 0.1, out))

if __name__ == "__main__":
    a = sys.argv[1:]
    if len(a) >= 3 and a[0] == "listen":
        listen(load_vocals(), a[1], a[2], int(a[3]) if len(a) > 3 else 42000)
    elif len(a) == 3 and a[0] == "file":
        decode_file(load_vocals(), a[1], a[2])
    else:
        print(__doc__)
        sys.exit(2)
