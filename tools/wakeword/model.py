import numpy as np
import torch


class Net(torch.nn.Module):
    def __init__(s):
        super().__init__();N=torch.nn;s.a=N.Sequential(N.Flatten(),N.LayerNorm(1536),N.Linear(1536,96),N.LayerNorm(96),N.ReLU(),N.Dropout(.3),N.Linear(96,48),N.LayerNorm(48),N.ReLU(),N.Linear(48,1))
    def forward(s,x):return torch.sigmoid(s.a(x))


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
