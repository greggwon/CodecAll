"""Builds the frame-exact paired D-STAR/YSF dataset (dsseq2.pkl) for
fit_env.py. D-STAR frames are ordered by DSVT sequence number within each
stream (arrival times come in bursts); each 100-frame chunk is aligned to
the YSF frame sequence by pitch agreement, and chunks that do not agree are
dropped. Each frame is tagged with its stream's RPT1 (gateway), which
shows where the transmission originated (BM3104 = DMR, M17LNK = M17).
"""
import sys,subprocess,pickle,math,numpy as np
S='/private/tmp/claude-501/-Users-gregg-Documents-vocals/5b4ef032-faae-4b58-9408-fc63c202f4c0/scratchpad'
exec(open(S+'/build3.py').read().split('def build(')[0])
def build(ysc,dsc,tag):
    # YSF: list of transmissions, each a list of (t, params)
    yt=[]; raw=bytearray()
    for t,p in recs(ysc):
        if p[:4]!=b'YSFD' or len(p)!=155: continue
        fb=bits_of(p[35:]); x,ok,_=fich_decode(fb[40:240])
        if not(ok and x>>30==1 and (x>>8)&3==2): continue
        for sb in range(5):
            base=240+sb*144+40; v,a,tb=vch_decode(fb[base:base+104])
            by=bytearray(7)
            for k,bit in enumerate(v): by[k>>3]|=bit<<(7-(k&7))
            raw+=by; yt.append(t)
    out=subprocess.run([S+'/ysfharm'],input=bytes(raw),capture_output=True).stdout.decode().split('\n')
    yp=[]
    for l in out:
        if not l: continue
        a=l.split(); L=int(a[2]); yp.append((int(a[0]),float(a[1]),L,float(a[3]),0.0,[int(x) for x in a[4:12]],[float(x) for x in a[12:12+L]]))
    import bisect
    st={}; who={}; rp={}
    for t,p in recs(dsc):
        if p[:4]!=b'DSVT': continue
        sid=p[12:14]
        if len(p)==56: who[sid]=p[42:50].decode(errors='replace').strip(); rp[sid]=p[26:34].decode(errors='replace').strip()
        elif len(p)==27: st.setdefault(sid,[]).append((t,p[14]&0x1f,bytes(p[15:24])))
    ylog=np.array([(-math.log2(p[1]/8000) if p[0]==0 else np.nan) for p in yp])
    D=[]; stats=[]
    for sid,fr in st.items():
        seqf=[fr[0]]
        for x in fr[1:]:
            gap=(x[1]-seqf[-1][1])%21 if seqf[-1][1] is not None else 1
            if gap==0: continue
            for _ in range(gap-1): seqf.append((None,None,None))
            seqf.append(x)
        for c0 in range(0,len(seqf)-50,100):
            ch=seqf[c0:c0+100]
            tt=[x[0] for x in ch if x[0] is not None]
            if len(tt)<50: continue
            dpi=[]; vv=[]
            for x in ch:
                if x[2] is None: dpi.append(np.nan); vv.append(None); continue
                v=voice48(bits72(x[2])); b=v[0]<<6|v[1]<<5|v[2]<<4|v[3]<<3|v[4]<<2|v[5]<<1|v[47]
                dpi.append(b if b<=119 else np.nan); vv.append(v)
            dpi=np.array(dpi,float)
            jn=bisect.bisect_left(yt,tt[0]-0.43)
            best=None
            for j0 in range(max(0,jn-120),min(len(yt)-len(ch),jn+120)):
                ys=ylog[j0:j0+len(ch)]; m=~np.isnan(ys)&~np.isnan(dpi)
                if m.sum()<40: continue
                r=np.mean(np.abs(dpi[m]-(45.368*ys[m]-192.126))<=2.0)
                if best is None or r>best[0]: best=(r,j0)
            if best is None or best[0]<0.6: stats.append(('skip',best)); continue
            j0=best[1]; stats.append((who.get(sid),best[0],j0-jn))
            for i,v in enumerate(vv):
                if v is None: continue
                D.append((float(c0+i),v,who.get(sid,'?'),yp[j0+i],(tag,sid,c0,rp.get(sid,'?'))))
            D.append((0.0,None,None,None,None))
    print(tag,len(st),'streams; chunks kept',sum(1 for s in stats if s[0]!='skip'), 'skipped',sum(1 for s in stats if s[0]=='skip'))
    offs=[s[2] for s in stats if s[0]!='skip']; print(' offsets', np.bincount(np.array(offs)-min(offs)) if offs else None, 'min',min(offs) if offs else None)
    return D
V='/Users/gregg/Documents/vocals/refs'
D=sum((build(V+'/ysf/%s.ysc'%n,V+'/dstar/%s.dsc'%n,n) for n in ('pair30','pair2h','qso1','now1','kcw3','kcwn1','kcwn10','kcwn11','kcwn12','kcwn13','kcwn14','kcwn15')),[])
pickle.dump(D,open(S+'/dsseq2.pkl','wb')); print('frames',sum(1 for d in D if d[1] is not None),'paired',sum(1 for d in D if d[3] is not None))
