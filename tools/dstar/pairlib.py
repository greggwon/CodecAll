import pickle,math,bisect,collections
S='/private/tmp/claude-501/-Users-gregg-Documents-vocals/5b4ef032-faae-4b58-9408-fc63c202f4c0/scratchpad'
yt,yinfo,ds=pickle.load(open(S+'/pairs.pkl','rb'))
def bits72(b): return [(x>>(7-k))&1 for x in b for k in range(8)]
POS=[6*g+j for g in range(12) for j in (0,1)]
def pidx(f0):
    f=f0/8000.0
    return max(0,min(119,int(math.floor(-195.626-45.368*math.log2(f)))))
def pairs(lag, need_voice=True):
    out=[]
    for t,f in ds:
        k=bisect.bisect_left(yt,t+lag)
        best=None
        for j in (k-1,k):
            if 0<=j<len(yt) and abs(yt[j]-(t+lag))<0.0101: best=j
        if best is None: continue
        r,f0,nv,L,lev=yinfo[best]
        if need_voice and r!='0': continue
        out.append((bits72(f),float(f0),int(nv),int(L),float(lev)))
    return out
def mi(xs,ys):
    n=len(xs); cx=collections.Counter(xs); cy=collections.Counter(ys); cxy=collections.Counter(zip(xs,ys))
    return sum(c/n*math.log2(c*n/(cx[x]*cy[y])) for (x,y),c in cxy.items())

def _pn(seed,n):
    p=seed; out=[]
    for _ in range(n):
        p=(173*p+13849)%65536; out.append(1 if p>=32768 else 0)
    return out
def voice48(b):
    """72-bit D-STAR frame (bits, MSB first per byte) -> 48 voice bits:
    u0 = slot 0 of groups 0-11; u1 = slot 2, descrambled; u2 = slot 4; u3 = slot 5."""
    u0=[b[6*g] for g in range(12)]
    s=0
    for x in u0: s=s<<1|x
    m=_pn(16*s,23)
    c1=[b[6*g+2] for g in range(12)]+[b[6*g+3] for g in range(12)]
    u1=[c1[i]^m[i] for i in range(12)]
    return u0+u1+[b[6*g+4] for g in range(12)]+[b[6*g+5] for g in range(12)]
LAG=-0.43

def paired(lag=-0.43):
    """[(voice48 bits, ysf params)] for D-STAR frames with a YSF frame within 10 ms of t+lag."""
    yt2,yp=pickle.load(open(S+'/ysfp.pkl','rb'))
    out=[]
    for t,f in ds:
        k=bisect.bisect_left(yt2,t+lag); best=None
        for j in (k-1,k):
            if 0<=j<len(yt2) and abs(yt2[j]-(t+lag))<0.0101: best=j
        if best is None: continue
        out.append((voice48(bits72(f)),yp[best]))
    return out
def fld(v,idx):
    x=0
    for k in idx: x=x<<1|v[k]
    return x
