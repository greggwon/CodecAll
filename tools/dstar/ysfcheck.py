# Check our reading of Yaesu spec 1.01 against captured YSFD packets.
import sys, collections
def bits_of(b): return [(x >> (7-i)) & 1 for x in b for i in range(8)]

# FICH: 100 dibits, written row-wise 5 per row x 20 rows, read column-wise.
def fich_deinterleave(raw200):
    d = [raw200[2*k:2*k+2] for k in range(100)]           # received dibits
    s = [None]*100
    for k in range(100):
        s[(k % 20)*5 + k//20] = d[k]
    return [b for dib in s for b in dib]
def viterbi(code, nout):
    # K=5, G1=1+x^3+x^4, G2=1+x+x^2+x^4; state = last 4 inputs (bit0 newest)
    INF=10**9; m={0:(0,[])}
    for i in range(len(code)//2):
        r1,r2=code[2*i],code[2*i+1]; nm={}
        for st,(c,path) in m.items():
            for u in (0,1):
                reg=[u]+[(st>>j)&1 for j in range(4)]   # x^0..x^4
                g1=reg[0]^reg[3]^reg[4]; g2=reg[0]^reg[1]^reg[2]^reg[4]
                ns=((st<<1)|u)&15; nc=c+(g1!=r1)+(g2!=r2)
                if ns not in nm or nc<nm[ns][0]: nm[ns]=(nc,path+[u])
        m=nm
    c,path=m[0] if 0 in m else min(m.values()); return path[:nout], c
def crc16(bits):
    reg=0
    for b in bits:
        fb=((reg>>15)&1)^b; reg=(reg<<1)&0xFFFF
        if fb: reg^=0x1021
    return reg^0xFFFF
G=[0xC75,0x63B,0xF68,0x7B4,0x3DA,0xD99,0x6CD,0x367,0xDC6,0xA97,0x93E,0x8EB]  # Appendix A parity rows (p11..p0)
def fich_decode(raw200):
    code=fich_deinterleave(raw200); dec,cost=viterbi(code,96)
    data=[]
    for j in range(4): data+=dec[24*j:24*j+12]     # systematic: d11..d0 first
    info=data[:32]; crc=data[32:48]
    ok = crc16(info)==int(''.join(map(str,crc)),2)
    return int(''.join(map(str,info)),2), ok, cost
# Voice (V/D mode 2): 5 x [DCH 40, VCH 72, VeCH 32] after FS 40 + FICH 200
def pn95(n):
    r=[1,1,1,0,0,1,0,0,1]   # S08..S00
    out=[]
    for _ in range(n):
        s00=r[8]; s04=r[4]; out.append(s00)
        r=[s00^s04]+r[:8]
    return out
PN=pn95(104)
def vch_decode(b104):
    s=[0]*104
    for k in range(104): s[(k%4)*26 + k//4]=b104[k]
    s=[x^p for x,p in zip(s,PN)]
    agree=0; v=[]
    for i in range(27):
        t=s[3*i:3*i+3]; agree+= (t[0]==t[1]==t[2]); v.append(1 if sum(t)>=2 else 0)
    v+=s[81:103]
    return v, agree, s[103]
d=open(sys.argv[1],'rb').read(); i=0; st=collections.Counter(); ag=[]; tail=collections.Counter()
while i<len(d):
    n=d[i+8]|d[i+9]<<8; p=d[i+10:i+10+n]; i+=10+n
    if p[:4]!=b'YSFD' or n!=155: continue
    fb=bits_of(p[35:]); fich,ok,cost=fich_decode(fb[40:240])
    fi=fich>>30; dt=(fich>>8)&3; fn=(fich>>16)&7; ft=(fich>>13)&7
    st[(ok,fi,dt)]+=1
    if ok and fi==1 and dt==2:
        for sb in range(5):
            base=240+sb*144+40; v,a,t=vch_decode(fb[base:base+104]); ag.append(a); tail[t]+=1
print("FICH (crc_ok, FI, DT) counts:", dict(st))
if ag: print("DN voice subframes:",len(ag)," triplet agreement mean %.2f/27, all-27 in %.0f%%"%(sum(ag)/len(ag),100*sum(a==27 for a in ag)/len(ag)), " fixed bit:",dict(tail))

# Export DN 49-bit frames (7 bytes each, MSB first) per transmission.
if len(sys.argv) > 2:
    out=open(sys.argv[2],'wb'); i=0; nf=0
    while i<len(d):
        n=d[i+8]|d[i+9]<<8; p=d[i+10:i+10+n]; i+=10+n
        if p[:4]!=b'YSFD' or n!=155: continue
        fb=bits_of(p[35:]); fich,ok,cost=fich_decode(fb[40:240])
        if not (ok and (fich>>30)==1 and ((fich>>8)&3)==2): continue
        for sb in range(5):
            base=240+sb*144+40; v,a,t=vch_decode(fb[base:base+104])
            by=bytearray(7)
            for k,bit in enumerate(v): by[k>>3]|=bit<<(7-(k&7))
            out.write(by); nf+=1
    print("exported",nf,"frames")
