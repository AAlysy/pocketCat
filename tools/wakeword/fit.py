import pickle,numpy as np,torch,sys
from model import Net,score
A,B=pickle.load(open('f.pkl','rb'))
def pack(sets):
    F=[];Y=[];o=0;I=[]
    for S in sets:
        for f,l in zip(S[0],S[1]): F.append(f);k=np.arange(15,len(f));k=k[l[15:]>=0];I.append(k+o);Y.append(l[k]);o+=len(f)
    return torch.tensor(np.concatenate(F),dtype=torch.float32),torch.tensor(np.concatenate(I)),torch.tensor(np.concatenate(Y).astype('f'))
off=torch.arange(-15,1)
def fit(sets,ep=20,seed=0):
    torch.manual_seed(seed);F,I,Y=pack(sets);print('frames',len(F),len(F)*.08/3600,'h pos',int(Y.sum()),flush=True)
    g=lambda i:F[I[i][:,None]+off]
    net=Net();op=torch.optim.AdamW(net.parameters(),1e-3,weight_decay=.03);pi=torch.nonzero(Y==1)[:,0];ni=torch.nonzero(Y==0)[:,0];hard=ni
    sch=torch.optim.lr_scheduler.CosineAnnealingLR(op,ep*300);bce=torch.nn.functional.binary_cross_entropy_with_logits
    for e in range(ep):
        net.train()
        for _ in range(300):
            i=torch.cat([pi[torch.randint(len(pi),(256,))],ni[torch.randint(len(ni),(512,))],hard[torch.randint(len(hard),(256,))]])
            x=g(i);x=x+torch.randn_like(x)*.3*torch.rand(1)
            l=bce(net.a(x)[:,0],Y[i]*.98+.01,weight=torch.where(Y[i]==1,1.,2.));op.zero_grad();l.backward();op.step();sch.step()
        net.eval()
        with torch.no_grad(): q=torch.cat([net.a(g(ni[k:k+8192]))[:,0] for k in range(0,len(ni),8192)])
        hard=ni[torch.topk(q,4000).indices]
        if e%5==4: print(e,float(l),'neg>0.9:',int((q>2.2).sum()),flush=True)
    return net.eval()
if __name__=='__main__':
    net=fit([A]);score(net,B[0],B[2],'voix inconnues');torch.save(net.state_dict(),'hold.pt')
