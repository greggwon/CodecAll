#!/usr/bin/env python3
"""DMR transmit-side burst coding, written from ETSI TS 102 361-1 V2.7.1
(refs/dmr/ts_10236101v020701p.pdf) only, and checked against received
Homebrew traffic:

    dmr_tx.py CAPTURE.hbc

re-encodes every voice LC header, terminator and embedded-LC superframe in
the capture from its decoded LC and reports how many match bit for bit.
"""
import sys

def bits(v, n):
    return [(v >> (n - 1 - i)) & 1 for i in range(n)]

def val(b):
    v = 0
    for x in b:
        v = v << 1 | x
    return v

def gen_parity(rows, data):
    """Parity bits of a systematic code from its generator matrix rows
    (each row a string of 0/1: identity part then parity part)."""
    k = len(rows)
    p = [0] * (len(rows[0]) - k)
    for i, d in enumerate(data):
        if d:
            p = [a ^ int(c) for a, c in zip(p, rows[i][k:])]
    return p

# Table B.11 Golay (20,8)
GOLAY208 = ["10000000001111011010", "01000000110110011001", "00100000011011001101",
            "00010000001101100111", "00001000110111000110", "00000100101010010111",
            "00000010100100111110", "00000001100011101011"]
# Table B.12 QR (16,7,6)
QR167 = ["1000000001001111", "0100000100011110", "0010000110110111", "0001000111100010",
         "0000100111001001", "0000010011100101", "0000001001110011"]
# Tables B.14-B.16 Hamming
H139 = ["1000000001111", "0100000001110", "0010000000111", "0001000001010", "0000100000101",
        "0000010001011", "0000001001100", "0000000100110", "0000000010011"]
H1511 = ["100000000001001", "010000000001101", "001000000001111", "000100000001110",
         "000010000000111", "000001000001010", "000000100000101", "000000010001011",
         "000000001001100", "000000000100110", "000000000010011"]
H1611 = ["1000000000010011", "0100000000011010", "0010000000011111", "0001000000011100",
         "0000100000001110", "0000010000010101", "0000001000001011", "0000000100010110",
         "0000000010011001", "0000000001001101", "0000000000100111"]

# B.3.6 Reed-Solomon (12,9) over GF(2^8), alpha^8 = alpha^4+alpha^3+alpha^2+1
EXP = [0] * 512
LOG = [0] * 256
x = 1
for e in range(255):
    EXP[e] = x
    LOG[x] = e
    x <<= 1
    if x & 0x100:
        x ^= 0x11D
for e in range(255, 512):
    EXP[e] = EXP[e - 255]

def gmul(a, b):
    return 0 if a == 0 or b == 0 else EXP[LOG[a] + LOG[b]]

RSG = [[0x1C, 0xBC, 0xFD], [0x89, 0x31, 0x08], [0xAD, 0x41, 0x36], [0x7D, 0x71, 0x16],
       [0xF3, 0xA6, 0x3A], [0x08, 0x83, 0x7B], [0x3F, 0x6F, 0x02], [0x6C, 0x0D, 0xA7],
       [0x0E, 0x38, 0x40]]

def rs129(m):
    p = [0, 0, 0]
    for i, s in enumerate(m):
        for j in range(3):
            p[j] ^= gmul(s, RSG[i][j])
    return p

MASK_HEADER, MASK_TERM = 0x969696, 0x999999   # Table B.21

def full_lc(lc9, mask):
    p = rs129(lc9)
    return lc9 + [p[0] ^ (mask >> 16), p[1] ^ (mask >> 8 & 0xFF), p[2] ^ (mask & 0xFF)]

def bptc196(info96):
    """B.1.1: 96 bits I(95)..I(0) in transmission order -> 196 bits."""
    m = [[0] * 15 for _ in range(13)]
    data = [0, 0, 0] + info96          # R(2) R(1) R(0) then I(95)...
    for r in range(9):
        row = data[r * 11:(r + 1) * 11]
        m[r] = row + gen_parity(H1511, row)
    for c in range(15):
        col = [m[r][c] for r in range(9)]
        p = gen_parity(H139, col)
        for r in range(4):
            m[9 + r][c] = p[r]
    flat = [0] + [m[r][c] for r in range(13) for c in range(15)]   # R(3) at index 0
    out = [0] * 196
    for i, b in enumerate(flat):
        out[i * 181 % 196] = b
    return out

SYNC_BS_VOICE = bits(0x755FD7DF75F7, 48)
SYNC_BS_DATA = bits(0xDFF57D75DF5D, 48)
SYNC_MS_VOICE = bits(0x7F7D5DD57DFD, 48)
SYNC_MS_DATA = bits(0xD5D7F77FD757, 48)

def slot_type(cc, dt):
    d = bits(cc, 4) + bits(dt, 4)
    return d + gen_parity(GOLAY208, d)

def data_burst(info196, cc, dt, sync):
    st = slot_type(cc, dt)
    return info196[:98] + st[:10] + sync + st[10:] + info196[98:]

def emb(cc, pi, lcss):
    d = bits(cc, 4) + [pi] + bits(lcss, 2)
    return d + gen_parity(QR167, d)

def embedded_lc(lc9):
    """B.2.1: 72-bit LC -> four 32-bit fragments."""
    lc = [b for byte in lc9 for b in bits(byte, 8)]      # LC(71) first
    cs = bits(sum(lc9) % 31, 5)
    rows = [lc[0:11], lc[11:22]]
    for r in range(5):
        rows.append(lc[22 + r * 10:32 + r * 10] + [cs[r]])
    m = [row + gen_parity(H1611, row) for row in rows]
    m.append([sum(m[r][c] for r in range(7)) & 1 for c in range(16)])
    t = [m[r][c] for c in range(16) for r in range(8)]
    return [t[i * 32:(i + 1) * 32] for i in range(4)]

def voice_burst(voice216, middle48):
    return voice216[:108] + middle48 + voice216[108:]

def embedded_middle(cc, lcss, frag32, pi=0):
    e = emb(cc, pi, lcss)
    return e[:8] + frag32 + e[8:]

def group_voice_lc(tg, src, fid=0, svc=0):
    """TS 102 361-2 Group Voice Channel User LC (FLCO 0)."""
    return [0x00, fid, svc, tg >> 16 & 0xFF, tg >> 8 & 0xFF, tg & 0xFF,
            src >> 16 & 0xFF, src >> 8 & 0xFF, src & 0xFF]

# ---- check against a capture -------------------------------------------

def recs(path):
    d = open(path, 'rb').read()
    i = 0
    while i + 10 <= len(d):
        L = d[i + 8] | d[i + 9] << 8
        p = d[i + 10:i + 10 + L]
        i += 10 + L
        if len(p) < L:
            break
        yield p

def bptc196_decode_info(b196):
    """Inverse interleave only (no correction); returns I(95)..I(0)."""
    flat = [b196[i * 181 % 196] for i in range(196)]
    m = flat[1:]
    info = []
    for r in range(9):
        info += m[r * 15:r * 15 + 11]
    return info[3:]

def main():
    st = {'hdr': [0, 0], 'term': [0, 0], 'emb': [0, 0], 'embsuper': [0, 0], 'sync': {}}
    lc_by_stream = {}
    frags = {}
    for p in recs(sys.argv[1]):
        if p[:4] != b'DMRD' or len(p) < 53:
            continue
        flags = p[15]
        ftype = flags >> 4 & 3
        stream = p[16:20]
        b = [x for byte in p[20:53] for x in bits(byte, 8)]
        if ftype == 2:
            dt = flags & 15
            if dt not in (1, 2):
                continue
            sync = tuple(b[108:156])
            st['sync'][val(sync)] = st['sync'].get(val(sync), 0) + 1
            info = b[:98] + b[166:]
            lc12 = [val(x) for x in zip(*[iter(bptc196_decode_info(info))] * 8)]
            lc9 = lc12[:9]
            cc = val(b[98:102])
            mask = MASK_HEADER if dt == 1 else MASK_TERM
            mine = data_burst(bptc196(sum((bits(v, 8) for v in full_lc(lc9, mask)), [])), cc, dt, list(sync))
            key = 'hdr' if dt == 1 else 'term'
            st[key][0] += 1
            st[key][1] += mine == b
            lc_by_stream[stream] = (lc9, cc)
        else:
            seq = flags & 15
            if ftype == 1:
                st['sync'][val(b[108:156])] = st['sync'].get(val(b[108:156]), 0) + 1
                frags[stream] = {}
                continue
            if stream not in lc_by_stream or stream not in frags:
                continue
            lc9, cc = lc_by_stream[stream]
            if 1 <= seq <= 4:
                want = embedded_lc(lc9)[seq - 1]
                lcss = [1, 3, 3, 2][seq - 1]
                mid = embedded_middle(cc, lcss, want)
                st['emb'][0] += 1
                st['emb'][1] += mid == b[108:156]
    for k in ('hdr', 'term', 'emb'):
        print('%-5s %d/%d bit-exact' % (k, st[k][1], st[k][0]))
    for s, n in st['sync'].items():
        print('sync %012X x%d' % (s, n))

if __name__ == '__main__':
    main()
