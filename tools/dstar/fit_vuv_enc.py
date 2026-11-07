"""Fits ds_vuv_enc (D32): for each 8-band voicing pattern (500 Hz bands,
bit 7 = lowest band), the voicing index a real D-STAR encoder sends most
often for speech with that pattern (YSF band decisions of the same frame
on build_seq.py's pairing). Patterns seen fewer than 20 times take the
index of the nearest well-seen pattern (band mismatches weighted by
band, lower bands heavier). Prints the C table.
usage: fit_vuv_enc.py dsseq2.pkl
"""
import sys,pickle,numpy as np
D=pickle.load(open(sys.argv[1],'rb'))
C=np.zeros((256,16))
for d in D:
    if d[1] is None: continue
    y=d[3]
    pat=0
    for b in (y[5] if y[0]==0 else [0]*8): pat=pat<<1|int(b)
    vi=d[1][37]<<3|d[1][38]<<2|d[1][39]<<1|d[1][40]
    C[pat,vi]+=1
n=C.sum(1); best=C.argmax(1)
good=np.where(n>=20)[0]
w=np.array([8,7,6,5,4,3,2,1],float)
bits=lambda p: np.array([(p>>(7-k))&1 for k in range(8)])
t=np.zeros(256,int)
for p in range(256):
    if n[p]>=20: t[p]=best[p]; continue
    d=[(w*(bits(p)!=bits(q))).sum()-1e-6*n[q] for q in good]
    t[p]=best[good[int(np.argmin(d))]]
print('/* Voicing pattern (bit 7 = 0-500 Hz) -> index a real encoder sends (D32). */')
print('const uint8_t ds_vuv_enc[256] = {')
for i in range(0,256,16): print('    '+', '.join('%2d'%v for v in t[i:i+16])+',')
print('};')
print('frames',int(n.sum()),'patterns seen >=20:',len(good),' share of frames where table index = real index %.3f'%(sum(C[p,t[p]] for p in range(256))/n.sum()),file=sys.stderr)
