#!/usr/bin/env python3
"""NXDN reflector frame building (transmit side), from NXDN TS 1-A v2.1
(refs/nxdn): LICH even parity over the 4 MSBs (4.5.3), SACCH CRC-6
X6+X5+X2+X+1 (4.5.2.1), FACCH1 CRC-12 X12+X11+X3+X2+X+1 plus four zero
tail bits (4.5.2.2). Both CRCs preset to all ones (found on our captures).
Reflector frames carry these fields without convolutional coding or
interleaving, in the layout of CodecAll's NXDNEngine:
    [LICH 7 + parity][SACCH 32][half A 98][14 spare][half B 98][14 spare]

    nxdn_tx.py CAPTURE.nxc

re-encodes every frame in the capture from its LICH, message and voice
bits and reports how many match byte for byte.
"""
import sys

def bits(b):
    return [(x >> (7 - i)) & 1 for x in b for i in range(8)]

def bitsv(v, n):
    return [(v >> (n - 1 - i)) & 1 for i in range(n)]

def val(b):
    v = 0
    for x in b:
        v = v << 1 | x
    return v

def pack(b):
    return bytes(val(b[i:i + 8]) for i in range(0, len(b), 8))

def crc(data, poly, n, init):
    r = init
    for d in data:
        fb = (r >> (n - 1) & 1) ^ d
        r = (r << 1) & ((1 << n) - 1)
        if fb:
            r ^= poly & ((1 << n) - 1)
    return r

def lich(rf, fn, opt, direction=0):
    v = rf << 5 | fn << 3 | opt << 1 | direction
    return bitsv(v, 7) + [sum(bitsv(v, 7)[:4]) & 1]

def sacch(structure, ran, data18):
    d = bitsv(structure, 2) + bitsv(ran, 6) + data18
    return d + bitsv(crc(d, 0x67, 6, 0x3F), 6)

def facch1(msg80):
    return msg80 + bitsv(crc(msg80, 0x80F, 12, 0xFFF), 12) + [0] * 4 + [0, 0]   # 96 + 2 pad = 98

SPARE = [0] * 14

def frame(lich8, sacch32, half_a, half_b):
    return pack(lich8 + sacch32 + half_a + SPARE + half_b + SPARE)

def vcall(msgtype, src, dst):
    """VCALL (0x01) / TX_REL (0x08) as captured: options 00, call type 0x20
    (group, half duplex), source, destination, no cipher."""
    return bits(bytes([msgtype, 0x00, 0x20, src >> 8, src & 0xFF, dst >> 8, dst & 0xFF, 0, 0, 0]))

RAN = 1
IDLE_SACCH = bitsv(0x04000, 18)     # header/terminator frames, as captured

def header(src, dst, msgtype=0x01):
    f = facch1(vcall(msgtype, src, dst))
    return frame(lich(2, 0, 0), sacch(0, RAN, IDLE_SACCH), f, f)

def voice(n, src, dst, v4):
    """n: frame index within the transmission (SACCH superframe part n % 4)."""
    m = vcall(0x01, src, dst)[:72]
    part = n % 4
    s = sacch([3, 2, 1, 0][part], RAN, m[part * 18:(part + 1) * 18])
    return frame(lich(2, 2, 3), s, v4[0] + v4[1], v4[2] + v4[3])

def main():
    d = open(sys.argv[1], 'rb').read()
    i = 0
    st = {}
    n = 0
    while i + 10 <= len(d):
        L = d[i + 8] | d[i + 9] << 8
        p = d[i + 10:i + 10 + L]
        i += 10 + L
        if p[:5] != b'NXDND':
            continue
        src, dst, fl, fr = p[5] << 8 | p[6], p[7] << 8 | p[8], p[9], p[10:]
        if fl & 0x04:
            mine, k = header(src, dst, 0x01), 'header'
            n = 0
        elif fl & 0x08:
            mine, k = header(src, dst, 0x08), 'terminator'
        else:
            b = bits(fr)
            v4 = [b[o:o + 49] for o in (40, 89, 152, 201)]
            mine, k = voice(n, src, dst, v4), 'voice'
            n += 1
        st.setdefault(k, [0, 0])
        st[k][0] += 1
        st[k][1] += mine == fr
    for k, (a, b) in st.items():
        print('%-10s %d/%d byte-exact' % (k, b, a))

if __name__ == '__main__':
    main()
