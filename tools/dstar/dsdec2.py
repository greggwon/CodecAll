import pickle,json,numpy as np,math,subprocess,collections
S='/private/tmp/claude-501/-Users-gregg-Documents-vocals/5b4ef032-faae-4b58-9408-fc63c202f4c0/scratchpad'
BL=json.load(open(S+'/blocklen.json')); RHO=0.65
names=['u0.%d'%i for i in range(12)]+['u1.%d'%i for i in range(12)]+['u2.%d'%i for i in range(12)]+['u3.%d'%i for i in range(12)]
ix={n:i for i,n in enumerate(names)}
G=[['u0.10','u0.11','u1.0','u3.7','u3.8'],['u1.1','u1.2'],['u1.3','u1.4'],['u1.5','u1.6','u3.9'],['u1.7'],['u1.8','u3.10'],['u1.9'],
   ['u1.10','u1.11','u2.0','u2.1'],['u2.2','u2.3','u2.4','u2.5'],['u2.6','u2.7','u2.8','u2.9'],['u2.10','u2.11','u3.0']]
PI=['u0.0','u0.1','u0.2','u0.3','u0.4','u0.5','u3.11']; GI=['u0.6','u0.7','u0.8','u0.9','u3.5','u3.6']; VI=['u3.1','u3.2','u3.3','u3.4']
def val(v,f):
    x=0
    for n in f: x=x*2+v[ix[n]]
    return x
def dctf(x):
    n=len(x); return np.array([sum(x[i]*math.cos(math.pi*k*(i+0.5)/n) for i in range(n))/n for k in range(n)])
def dcti(c,n):
    m=len(c); return np.array([c[0]+sum(2*c[k]*math.cos(math.pi*k*(i+0.5)/n) for k in range(1,min(m,n))) for i in range(n)])
def hr_L(f0): return max(9,min(56,int(0.9254*int(4000.0/f0+0.25))))
def fit_tables(rows,shrink=2.0,iters=8):
    """rows: (v48, target23) ; additive per-field tables over the 23-dim (R1..R7, HOC16) target"""
    X=np.array([r[0] for r in rows]); Yt=np.array([r[1] for r in rows]); N=len(X)
    V=[np.array([val(x,f) for x in X]) for f in G]
    mu=Yt.mean(0); R=Yt-mu; T=[np.zeros((2**len(f),Yt.shape[1])) for f in G]
    for it in range(iters):
        for k in range(len(G)):
            v=V[k]; R+=T[k][v]; s=np.zeros_like(T[k]); np.add.at(s,v,R); c=np.bincount(v,minlength=len(T[k]))[:,None]
            T[k]=s/(c+shrink); R-=T[k][v]
    return T,mu
def recon(Rv,H,L):
    """R1..R7 and HOC (4x4) -> zero-mean residual shape over L harmonics, as AMBE+2 recon_shape."""
    P=dcti(np.concatenate([[0.0],Rv]),8); z=[]
    for j,J in enumerate(BL[L-9]):
        c=np.zeros(J); c[0]=0.5*(P[2*j]+P[2*j+1])
        if J>1: c[1]=(P[2*j]-P[2*j+1])/(2*math.sqrt(2))
        for m in range(2,min(J,6)): c[m]=H[j*4+m-2]
        z+=list(dcti(c,J))
    return np.array(z)
class Decoder:
    def __init__(s,T,mu,glev,VC):
        s.T,s.mu,s.glev,s.VC=T,mu,glev,VC; s.plm=None; s.pf0=None
    def frame(s,v):
        b=val(v,PI); f0=8000*2**(-(b+195.626)/45.368); L=hr_L(f0)
        y=s.mu+sum(s.T[k][val(v,G[k])] for k in range(len(G)))
        z=recon(y[:7],y[7:],L)
        if s.plm is not None:
            k=np.arange(1,L+1)*f0/s.pf0; n=np.floor(k).astype(int); d=k-n; pL=len(s.plm)
            pl=np.concatenate([[s.plm[0]],s.plm,[s.plm[-1]]])
            pred=RHO*((1-d)*pl[np.clip(n,0,pL+1)]+d*pl[np.clip(n+1,0,pL+1)]); pred-=pred.mean()
        else: pred=np.zeros(L)
        shape=z+pred; shape-=shape.mean()
        g=s.glev[val(v,GI)]                      # absolute gain G = mean(log2 M) + 0.5 log2 L
        base=g-0.5*math.log2(L)+1.0              # +1: synthesis amplitude = 2 x bitstream magnitude
        s.plm=shape+base; s.pf0=f0               # prediction state: unscaled
        return f0,L,s.VC[val(v,VI)],2**(getattr(s,"alpha",1.0)*shape+base)
