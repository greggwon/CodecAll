"""Fits the D-STAR spectral envelope tables (src/dstar_tables.c ds_env*):
additive per-field table rows on a fixed frequency grid with prediction
from the previous frame, trained through time against the paired YSF
envelopes from build_seq.py.

    fit_env.py K lin EPOCHS NG TRAIN [final]

K = reference frame offset (0), NG = grid points (64), TRAIN = all, native,
clean (non-native origins) or m17/dmr. Without 'final' it reports explained
variance on held-out talkers; with it, it trains on everything and writes
final_g<NG>.npz for gen_dstar_tables.py.
"""
import pickle,numpy as np,torch,sys
S='/private/tmp/claude-501/-Users-gregg-Documents-vocals/5b4ef032-faae-4b58-9408-fc63c202f4c0/scratchpad'
D=pickle.load(open(S+'/dsseq2.pkl','rb'))
K=int(sys.argv[1]); MODE=sys.argv[2]   # 'lin' = additive field tables, 'pair' = + joint tables
FB=[[10,11,12,43,44],[13,14],[15,16],[17,18,45],[19],[20,46],[21],[22,23,24,25],[26,27,28,29],[30,31,32,33],[34,35,36]]
if MODE=='pair': FB+= [[10,11,12,13,14,15,16],[17,18,45,19,20,46,21],[22,23,24,25,26,27,28,29],[30,31,32,33,34,35,36]]
NG=int(sys.argv[4]) if len(sys.argv)>4 else 32; GRID=np.linspace(100,3800,NG)
def val(b,bits): 
    x=0
    for k in bits: x=x<<1|b[k]
    return x
# sequences
seqs=[];cur=[]
for i in range(len(D)-K):
    t,v,w,_,key=D[i]
    if v is None: 
        if len(cur)>=20: seqs.append(cur)
        cur=[]; continue
    if cur and (key!=cur[-1][4] or t-cur[-1][0]!=1 or len(cur)>=60):
        if len(cur)>=20: seqs.append(cur)
        cur=[]
    t1,_,w1,y,k1=D[i+K]
    ok= y is not None and y[0]==0 and k1==key and t1-t==K
    e=None
    if ok:
        lm=np.array(y[6]); e=np.interp(GRID,np.arange(1,len(lm)+1)*y[1],lm); e=e-e.mean()
    cur.append((t,[val(v,f) for f in FB],w,e,key))
T=60; N=len(seqs)
idx=np.zeros((N,T,len(FB)),dtype=np.int64); tgt=np.zeros((N,T,NG),dtype=np.float32); msk=np.zeros((N,T),dtype=np.float32); W=[]; C=[]
def cls(r,w):
    r=r[:6].strip()
    if r=='BM3104': return 'dmr'
    if r.startswith('M17LNK'): return 'm17'
    if r==w[:6].strip() or r==w: return 'native'
    return 'other'
for n,s in enumerate(seqs):
    for j,(t,f,w,e,_k) in enumerate(s):
        idx[n,j]=f
        if e is not None and j>=3: tgt[n,j]=e; msk[n,j]=1
    W.append(s[0][2]); C.append(cls(s[0][4][3],s[0][2]))
W=np.array(W); C=np.array(C); TRAIN=sys.argv[5]; import collections; print(collections.Counter(C)); idx=torch.tensor(idx); tgt=torch.tensor(tgt); msk=torch.tensor(msk)
off=np.cumsum([0]+[2**len(f) for f in FB]); offt=torch.tensor(off[:-1])
print('seqs',N,'scored frames',int(msk.sum()))
def run(tab,rho,scale,ix):
    e=torch.zeros(ix.shape[0],NG); out=[]
    for j in range(ix.shape[1]):
        d=tab[ix[:,j]+offt].sum(1)
        e=rho*(e-e.mean(1,keepdim=True))+d
        out.append(scale*(e-e.mean(1,keepdim=True)))
    return torch.stack(out,1)
res=[]
FINAL=len(sys.argv)>6 and sys.argv[6]=='final'
for held in (('__none__',) if FINAL else ('KB2WQV','KF8FW','W5GGW','K1NP','DG1SR')):
    trm=(W!=held)&((C==TRAIN) if TRAIN!='all' else True)
    if TRAIN=='clean': trm=(W!=held)&(C!='native')
    tr=torch.tensor(trm); te=torch.tensor(W==held)
    torch.manual_seed(0)
    tab=torch.zeros(off[-1],NG,requires_grad=True); r=torch.tensor(0.0,requires_grad=True); sc=torch.ones(NG,requires_grad=True)
    opt=torch.optim.Adam([tab,r,sc],3e-2)
    ixt,tt,mt=idx[tr],tgt[tr],msk[tr]
    for ep in range(int(sys.argv[3]) if len(sys.argv)>3 else 40):
        perm=torch.randperm(len(ixt))
        for b in range(0,len(ixt),256):
            q=perm[b:b+256]; opt.zero_grad()
            p=run(tab,torch.sigmoid(r)*1.0,sc,ixt[q]); l=(((p-tt[q])**2).sum(2)*mt[q]).sum()/mt[q].sum(); l.backward(); opt.step()
    with torch.no_grad():
        p=run(tab,torch.sigmoid(r),sc,idx[te]); m=msk[te].bool()
        Y=tgt[te][m]; P=p[m]; mu=tgt[tr][msk[tr].bool()].mean(0)
        ex=1-((P-Y)**2).sum()/((mu-Y)**2).sum() if len(Y) else torch.tensor(0.0)
    res.append(ex.item()); print(held,'n_train',int(trm.sum()),'explained %.3f rho %.3f'%(ex.item(),torch.sigmoid(r).item()),flush=True)
    if FINAL: np.savez(S+'/final_g%d.npz'%NG,tab=tab.detach().numpy(),rho=torch.sigmoid(r).item(),sc=sc.detach().numpy())
print('K',K,MODE,'mean explained %.3f'%np.mean(res))
