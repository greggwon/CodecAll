"""Fits ds_vuv_prev (D29): per-band voicing for each (previous voicing
index, current voicing index) pair, as the YSF majority decision on
build_seq.py's paired frames. Each cell's voiced fraction is shrunk
toward the single-frame table (ds_vuv, weight 20 frames), so sparse
pairs fall back to it. Prints the C table for src/dstar_tables.c.
usage: fit_vuv_prev.py dsseq2.pkl dstar_tables.c
"""
import sys,re,pickle,numpy as np
D=pickle.load(open(sys.argv[1],'rb'))
m=re.search(r'ds_vuv\[16\]\[8\] = \{(.*?)\n\};',open(sys.argv[2]).read(),re.S)
base=np.array([[int(x) for x in r.split(",")] for r in re.findall(r'\{ ([0-9, ]+) \}',m.group(1))],float)
def fld(v,idx):
    x=0
    for k in idx: x=x<<1|v[k]
    return x
s=np.zeros((16,16,8)); c=np.zeros((16,16)); prev=None
for d in D:
    if d[1] is None: prev=None; continue
    vi=fld(d[1],[37,38,39,40])
    if prev is not None and d[3][0]==0:
        s[prev,vi]+=d[3][5]; c[prev,vi]+=1
    prev=vi
p=(s+20*base[None,:,:])/(c+20)[:,:,None]
t=(p>=0.5).astype(int)
print('/* Band voicing by previous and current voicing index (D29). */')
print('const uint8_t ds_vuv_prev[16][16][8] = {')
for a in range(16):
    print('    {')
    for b in range(16):
        print('        { '+', '.join(str(x) for x in t[a,b])+' },')
    print('    },')
print('};')
print('frames',int(c.sum()),'cells differing from ds_vuv',int((t!=base[None]).any(2).sum()),file=sys.stderr)
