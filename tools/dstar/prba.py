import pickle,json,numpy as np,math
S='/private/tmp/claude-501/-Users-gregg-Documents-vocals/5b4ef032-faae-4b58-9408-fc63c202f4c0/scratchpad'
D=pickle.load(open(S+'/dsharm.pkl','rb')); BL=json.load(open(S+'/blocklen.json'))
RHO=0.65
def dctf(x):
    n=len(x); return np.array([sum(x[i]*math.cos(math.pi*k*(i+0.5)/n) for i in range(n))/n for k in range(n)])
def hr_L(f0):
    return max(9,min(56,int(0.9254*int(4000.0/f0+0.25))))
rows=[]
for i in range(1,len(D)):
    t,v,w,y=D[i]; t0,v0,w0,y0=D[i-1]
    if y is None or y0 is None or y[0]!=0 or y0[0]!=0 or abs(t-t0-0.02)>0.005: continue
    f0,L,lm=y[1],y[2],np.array(y[6]); pf0,pL,plm=y0[1],y0[2],np.array(y0[6])
    if L<9 or L>56 or pL<1: continue
    k=np.arange(1,L+1)*f0/pf0; n=np.floor(k).astype(int); d=k-n
    pl=np.concatenate([[plm[0]],plm,[plm[-1]]])          # index 0..pL+1 with clamping
    a=pl[np.clip(n,0,pL+1)]; b=pl[np.clip(n+1,0,pL+1)]
    pred=RHO*((1-d)*a+d*b); pred-=pred.mean()
    z=(lm-lm.mean())-pred
    bl=BL[L-9]; pos=0; P=[]; hoc=[]
    for J in bl:
        c=dctf(z[pos:pos+J]); pos+=J
        P+= [c[0]+math.sqrt(2)*c[1], c[0]-math.sqrt(2)*c[1]]
        hoc.append(list(c[2:6])+[0]*(4-len(c[2:6])))
    R=dctf(np.array(P))
    rows.append((v,w,R,np.array(hoc).ravel(),L))
pickle.dump(rows,open(S+'/prba_rows.pkl','wb'))
print("rows",len(rows))
