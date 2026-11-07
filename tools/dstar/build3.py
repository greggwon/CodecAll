import sys,subprocess,pickle,bisect,math,collections
S='/private/tmp/claude-501/-Users-gregg-Documents-vocals/5b4ef032-faae-4b58-9408-fc63c202f4c0/scratchpad'
exec(open(S+'/ysfcheck.py').read().split("d=open(sys.argv[1]")[0])
sys.path.insert(0,S)
from pairlib import voice48,bits72,pidx,mi
def recs(path):
    d=open(path,'rb').read(); i=0
    while i+10<=len(d):
        t=int.from_bytes(d[i:i+8],'little')/1e6; L=d[i+8]|d[i+9]<<8; p=d[i+10:i+10+L]; i+=10+L
        if len(p)<L: break
        yield t,p
def build(ysc,dsc,tag):
    yt=[]; raw=bytearray()
    for t,p in recs(ysc):
        if p[:4]!=b'YSFD' or len(p)!=155: continue
        fb=bits_of(p[35:]); x,ok,_=fich_decode(fb[40:240])
        if not(ok and x>>30==1 and (x>>8)&3==2): continue
        for sb in range(5):
            base=240+sb*144+40; v,a,tb=vch_decode(fb[base:base+104])
            by=bytearray(7)
            for k,bit in enumerate(v): by[k>>3]|=bit<<(7-(k&7))
            raw+=by; yt.append(t-0.1+0.02*sb)
    out=subprocess.run([S+'/ysfharm'],input=bytes(raw),capture_output=True).stdout.decode().split('\n')
    yp=[]
    for l in out:
        if not l: continue
        a=l.split(); L=int(a[2]); yp.append((int(a[0]),float(a[1]),L,float(a[3]),0.0,[int(x) for x in a[4:12]],[float(x) for x in a[12:12+L]]))
    ds=[]; cur=None
    for t,p in recs(dsc):
        if p[:4]!=b'DSVT': continue
        if len(p)==56: cur=p[42:50].decode(errors='replace').strip()
        elif len(p)==27: ds.append((t,bytes(p[15:24]),cur))
    # lag by pitch MI on a sample
    def pairs(lag,step=4):
        o=[]
        for t,f,who in ds[::step]:
            k=bisect.bisect_left(yt,t+lag)
            for j in (k-1,k):
                if 0<=j<len(yt) and abs(yt[j]-(t+lag))<0.0101 and yp[j][0]==0:
                    o.append((voice48(bits72(f)),yp[j])); break
        return o
    best=None
    for l1000 in range(-800,801,20):
        P=pairs(l1000/1000)
        if len(P)<500: continue
        v=[p[0] for p in P]; pi=[pidx(p[1][1]) for p in P]
        x=[(a[0]<<5)|(a[1]<<4)|(a[2]<<3)|(a[3]<<2)|(a[4]<<1)|a[5] for a in v]
        m=mi(x,pi)
        if best is None or m>best[0]: best=(m,l1000/1000)
    lag=best[1]
    for l1000 in range(int(lag*1000)-20,int(lag*1000)+21,5):
        P=pairs(l1000/1000)
        v=[p[0] for p in P]; pi=[pidx(p[1][1]) for p in P]
        x=[(a[0]<<5)|(a[1]<<4)|(a[2]<<3)|(a[3]<<2)|(a[4]<<1)|a[5] for a in v]
        m=mi(x,pi)
        if m>best[0]: best=(m,l1000/1000)
    lag=best[1]
    D=[]
    for t,f,who in ds:
        k=bisect.bisect_left(yt,t+lag)
        hit=None
        for j in (k-1,k):
            if 0<=j<len(yt) and abs(yt[j]-(t+lag))<0.0101: hit=j
        D.append((t,voice48(bits72(f)),who,yp[hit] if hit is not None else None))
    print(tag,"lag %.3f s, D-STAR frames %d, paired %d"%(lag,len(D),sum(d[3] is not None for d in D)))
    return D
if __name__=='__main__':
    D1=build('/Users/gregg/Documents/vocals/refs/ysf/pair30.ysc','/Users/gregg/Documents/vocals/refs/dstar/pair30.dsc','30min')
    D2=build(S+'/snap2h.ysc',S+'/snap2h.dsc','2h-snapshot')
    pickle.dump(D1+D2,open(S+'/dsharm.pkl','wb'))
