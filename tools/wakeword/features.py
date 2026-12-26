import pickle,numpy as np,onnxruntime as o,torch,time,sys
from scipy.signal import resample_poly,fftconvolve
rng=np.random.default_rng(1)
G=pickle.load(open('g0.pkl','rb'))+pickle.load(open('g1.pkl','rb'))
HOLD=('siwis','tom')
so=o.SessionOptions();so.intra_op_num_threads=2
M=o.InferenceSession('melspectrogram.onnx',so);E=o.InferenceSession('embedding_model.onnx',so)
def feats(a):   # a: int16-scale float ; same streaming maths as the app
    n=len(a)//1280;p=np.concatenate([np.zeros(480,'f'),a[:n*1280]]).astype('f')
    X=np.stack([p[i*1280:i*1280+1760] for i in range(n)]);mel=np.concatenate([M.run(None,{'input':X[i:i+256]})[0].reshape(-1,32) for i in range(0,n,256)])/10+2
    mel=np.concatenate([np.ones((68,32),'f'),mel]);out=[]
    W=np.lib.stride_tricks.sliding_window_view(mel,76,axis=0)[::8].transpose(0,2,1)[...,None]
    for i in range(0,len(W),128): out.append(E.run(None,{'input_1':W[i:i+128].astype('f')})[0].reshape(-1,96))
    return np.concatenate(out)          # one embedding per 80 ms chunk
def aug(s):
    s=s.astype('f')
    r=rng.integers(88,113); s=resample_poly(s,100,int(r)) if rng.random()<.6 else s   # pitch
    if rng.random()<.5:                         # room
        n=int(rng.uniform(.1,.5)*16000);h=rng.normal(0,1,n)*np.exp(-np.arange(n)/(n/5));h[0]=rng.uniform(4,20);h/=np.sqrt((h**2).sum());s=fftconvolve(s,h)[:len(s)+3000]
    if rng.random()<.4:                         # small speaker / mic colouring
        k=rng.normal(0,.25,9);k[4]+=1;s=np.convolve(s,k,'same')
    return s.astype('f')
def noise(n):
    w=rng.normal(0,1,n//2+1)+1j*rng.normal(0,1,n//2+1);f=np.arange(n//2+1)+1.;x=np.fft.irfft(w/f**(rng.uniform(0,1.1)/1.),n)
    if rng.random()<.3:                         # music-like
        t=np.arange(n)/16000;x=x/x.std()*.3
        for _ in range(4):
            fr=rng.choice([110,147,165,196,220,262,330,392,440]);env=np.repeat(rng.random(n//4000+1),4000)[:n];x+=env*np.sin(2*np.pi*fr*t+rng.random())*.8
    return (x/x.std()).astype('f')
def track(items,held,copies=1):
    """long tracks: speech pieces back to back; returns feats + end times of positives"""
    F=[];L=[];kind=[]
    seq=[i for _ in range(copies) for i in items];rng.shuffle(seq)
    bg=[g for g in G if g[0]==0 and g[1].startswith(HOLD)==held]
    for b in range(0,len(seq),40):
        P=[np.zeros(16000,'f')];pos=16000;marks=[]
        def add(x):
            nonlocal pos;P.append(x);pos+=len(x)
        for j in seq[b:b+40]:
            lab,who,s=j;amp=np.exp(rng.uniform(np.log(.04),0))
            if lab and rng.random()<.45: add(aug(bg[rng.integers(len(bg))][2][-int(rng.uniform(.5,2)*16000):])*amp)
            add(np.zeros(int(rng.uniform(.05,.9)*16000),'f'));x=aug(s)*amp;st=pos;add(x)
            if lab: marks.append((lab,st,pos))
            if lab==1 and rng.random()<.5: add(np.zeros(int(rng.uniform(.03,.35)*16000),'f'));add(aug(bg[rng.integers(len(bg))][2][:int(rng.uniform(.6,1.5)*16000)])*amp)
            add(np.zeros(int(rng.uniform(.2,.8)*16000),'f'))
        a=np.concatenate(P);a=a+noise(len(a))*np.exp(rng.uniform(np.log(3),np.log(500)));a=np.clip(a,-32768,32767)
        f=feats(a);l=np.zeros(len(f),'i1')
        for lab,st,en in marks:
            c=en/1280
            if lab==1:
                l[max(0,int(st/1280)):int(c)+14]=-1                      # ignore around
                l[int(c):int(c)+4]=1
        F.append(f);L.append(l);kind.append(marks)
    return F,L,kind
def windows(F,L):
    X=[];Y=[]
    for f,l in zip(F,L):
        w=np.lib.stride_tricks.sliding_window_view(f,16,axis=0).transpose(0,2,1);y=l[15:];k=y>=0;X.append(w[k]);Y.append(y[k])
    return np.concatenate(X).astype('f'),np.concatenate(Y)
class Net(torch.nn.Module):
    def __init__(s):
        super().__init__();N=torch.nn;s.a=N.Sequential(N.Flatten(),N.LayerNorm(1536),N.Linear(1536,96),N.LayerNorm(96),N.ReLU(),N.Dropout(.3),N.Linear(96,48),N.LayerNorm(48),N.ReLU(),N.Linear(48,1))
    def forward(s,x):return torch.sigmoid(s.a(x))
def fit(X,Y,ep=14):
    X=torch.tensor(X);Y=torch.tensor(Y,dtype=torch.float32);net=Net();op=torch.optim.AdamW(net.parameters(),1e-3,weight_decay=.02);pi=torch.nonzero(Y==1)[:,0];ni=torch.nonzero(Y==0)[:,0]
    sch=torch.optim.lr_scheduler.CosineAnnealingLR(op,ep*400);hard=ni
    for e in range(ep):
        net.train()
        for _ in range(400):
            i=torch.cat([pi[torch.randint(len(pi),(256,))],ni[torch.randint(len(ni),(512,))],hard[torch.randint(len(hard),(256,))]])
            p=net.a(X[i])[:,0];l=torch.nn.functional.binary_cross_entropy_with_logits(p,Y[i]*.98+.01,weight=torch.where(Y[i]==1,1.,2.));op.zero_grad();l.backward();op.step();sch.step()
        net.eval()
        with torch.no_grad(): q=torch.cat([net.a(X[ni[k:k+20000]])[:,0] for k in range(0,len(ni),20000)])
        hard=ni[torch.topk(q,min(4000,len(ni))).indices]
    return net.eval()
def score(net,F,marks,name):
    for th in(.5,.7,.8,.9,.95):
        hit=tot=fa=fc=nc=0;sec=0
        for f,mk in zip(F,marks):
            w=np.lib.stride_tricks.sliding_window_view(f,16,axis=0).transpose(0,2,1)
            with torch.no_grad(): p=net(torch.tensor(w.astype('f')))[:,0].numpy()
            p=np.concatenate([np.zeros(15),p]);on=(p>th)&(np.roll(p,1)>th);sec+=len(p)*.08;ok=np.zeros(len(p),bool)
            for lab,st,en in mk:
                a,b=int(st/1280),int(en/1280)+14
                if lab==1: tot+=1;hit+=on[a:b].any();ok[a:b]=1
                else: nc+=1;fc+=on[a:b-6].any()
            r=on&~ok;last=-99
            for i in np.nonzero(r)[0]:
                if i-last>25: fa+=1
                last=i
        print(f'{name} seuil {th}: rappel {hit}/{tot}={hit/tot:.1%}  confusables {fc}/{nc}  fausses alertes {fa} en {sec/3600:.2f} h',flush=True)
if __name__=='__main__':
    t0=time.time();tr=[g for g in G if not g[1].startswith(HOLD)];te=[g for g in G if g[1].startswith(HOLD)]
    # French voices weigh more than the English ones
    fr=[g for g in tr if not g[1].startswith('lib')]
    A=track(tr+fr,False,2);print('train feats',time.time()-t0,flush=True);B=track(te,True,1);print('test feats',time.time()-t0,flush=True)
    pickle.dump((A,B),open('f.pkl','wb'))
