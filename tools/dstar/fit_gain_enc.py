"""Fits ds_gain_enc (D31): the gain index a real D-STAR encoder sends,
given the index our encoder picks, for the same speech. Input: pairs of
frame-aligned files, real D-STAR frames (9 bytes each) and our encoding
of the same speech as decoded from YSF (frame n of ours = frame n-1 of
real). Per index: median of the real index (indices with fewer than 30
frames interpolated), made monotonic. Prints the C table.
usage: fit_gain_enc.py real1.dsbit ours1.dsbit [real2 ours2 ...]
"""
import sys,numpy as np
def pn(seed):
    p=seed; out=[]
    for _ in range(12): p=(173*p+13849)&0xFFFF; out.append(int(p>=32768))
    return out
def gain(b):
    ch=[(x>>(7-k))&1 for x in b for k in range(8)]
    g=0
    for k in (6,7,8,9):     # gain bits 6-9 are in u0 (slot 0), 41-42 in u3 (slot 5)
        pass
    u0=[ch[6*q] for q in range(12)]; u3=[ch[6*q+5] for q in range(12)]
    v=u0+[0]*24+u3
    for k in (6,7,8,9,41,42): g=g<<1|v[k]
    return g
pairs=[]
a=sys.argv[1:]
for r,o in zip(a[0::2],a[1::2]):
    R=open(r,'rb').read(); O=open(o,'rb').read()
    R=[gain(R[i:i+9]) for i in range(0,len(R),9)]; O=[gain(O[i:i+9]) for i in range(0,len(O),9)]
    pairs+=[(O[i+1],R[i]) for i in range(min(len(R),len(O)-1))]
p=np.array(pairs)
med=np.full(64,np.nan)
for g in range(64):
    m=p[:,0]==g
    if m.sum()>=30: med[g]=np.median(p[m,1])
ok=~np.isnan(med); x=np.arange(64)
med=np.interp(x,x[ok],med[ok],left=np.nan,right=np.nan)
lo=np.argmax(ok); hi=63-np.argmax(ok[::-1])
med[:lo]=np.minimum(63,x[:lo]+(med[lo]-lo)); med[hi+1:]=np.minimum(63,x[hi+1:]+(med[hi]-hi))
t=np.maximum.accumulate(np.clip(np.round(med),0,63).astype(int))
print('/* Encoder gain index -> the index a real D-STAR encoder sends (D31). */')
print('const uint8_t ds_gain_enc[64] = {')
for i in range(0,64,16): print('    '+', '.join(str(v) for v in t[i:i+16])+',')
print('};')
print('frames',len(p),'mean shift %.2f'%np.mean(t-x),file=sys.stderr)
