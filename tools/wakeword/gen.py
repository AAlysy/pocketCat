import sherpa_onnx,glob,numpy as np,sys,random,pickle,time
from scipy.signal import resample_poly
from wordfreq import top_n_list
part=int(sys.argv[1]);R=random.Random(part)
FR=['siwis-medium','tom-medium','upmc-medium','gilles-low','miro-high'];MINE=[['siwis-medium','upmc-medium','miro-high'],['tom-medium','gilles-low']][part]
fr=[w for w in top_n_list('fr',15000) if w.isalpha() and w!='pixel'];en=[w for w in top_n_list('en',8000) if w.isalpha() and w!='pixel']
P=["Hey Pixel","Hé Pixel","Hey, Pixel","Eh Pixel","Hey Pixelle","Hey Pixel !","Hé, Pixel ?"]
C=["Hé Michel","Hey Marcel","Hey Axel","Un pixel","Le pixel","Des pixels","Google Pixel","Et puis elle","Et qui c'est","Hé Picasso","Hey Pierre","Et pique celle","Épicé","Hey Siri","Hey Google","Dis Siri","Et Michelle","Hey Priscille","L'épicerie","Et puis c'est","Les piqûres","Et si elle","Hey Alexa","Et pixel","Mes pixels","Hey","Hé hé","Hey Patrick","Et Pascal","Hey Mickaël","Excel","Et Excel","Une pièce elle","Est-ce qu'elle","Hey petite","Aïe pique"]
out=[]
def tts(v,ns,nw):
    d=f'vits-piper-{v}/';return sherpa_onnx.OfflineTts(sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(vits=sherpa_onnx.OfflineTtsVitsModelConfig(model=glob.glob(d+'*.onnx')[0],tokens=d+'tokens.txt',data_dir=d+'espeak-ng-data',noise_scale=ns,noise_scale_w=nw),num_threads=1)))
def say(t,x,sid,sp):
    a=t.generate(x,sid=sid,speed=sp);s=np.array(a.samples,'f');g=np.gcd(16000,a.sample_rate);s=resample_poly(s,16000//g,a.sample_rate//g).astype('f')
    e=np.nonzero(np.abs(s)>.02*np.abs(s).max())[0];return (s[max(0,e[0]-160):e[-1]+320]*30000/np.abs(s).max()).astype('i2')
t0=time.time()
for v in MINE:
    for ns,nw in((.4,.5),(.667,.8),(.9,1.1)):
        t=tts('fr_FR-'+v,ns,nw)
        for sid in range(max(1,t.num_speakers)):
            who=v+str(sid)
            for x in P:
                for _ in range(9): out.append((1,who,say(t,x,sid,R.uniform(.75,1.35))))
            for x in C:
                for _ in range(2): out.append((2,who,say(t,x,sid,R.uniform(.75,1.35))))
            for _ in range(130 if v!='miro-high' else 50): out.append((0,who,say(t,' '.join(R.choices(fr[:400],k=5)+R.sample(fr,5)).capitalize()+'.',sid,R.uniform(.85,1.25))))
    print(v,len(out),time.time()-t0,flush=True)
t=tts('en_US-libritts_r-medium',.667,.8)
for sid in range(part,904,2):
    who='lib%d'%sid
    out.append((1,who,say(t,"Hey Pixel",sid,R.uniform(.8,1.2))));out.append((1,who,say(t,R.choice(["Hey peek sell","Eh peek sel","Hey, Pixel!","Hey peexel"]),sid,R.uniform(.8,1.2))))
    out.append((2,who,say(t,R.choice(["Hey Michelle","Hey Marcel","A pixel","The pixels","Hey Siri","Hey Google","Hey Axel","Hey pick","Epic sale","Hey Pete","Excel","Hey Rachel"]),sid,R.uniform(.8,1.2))))
    if sid%4<2: out.append((0,who,say(t,' '.join(R.choices(en[:300],k=5)+R.sample(en,5))+'.',sid,1)))
pickle.dump(out,open(f'g{part}.pkl','wb'));print('done',len(out),time.time()-t0)
