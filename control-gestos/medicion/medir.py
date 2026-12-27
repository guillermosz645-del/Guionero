# Compara metodos con MPIIFaceGaze (uso no comercial). Solo imprime promedios: no guarda imagenes ni datos de personas.
import sys,unittest.mock
sys.modules["MNN"]=unittest.mock.MagicMock()
import zipfile,io,collections,random,numpy as np,cv2,onnxruntime as ort,mediapipe as mp,scipy.io
from gazefollower.face_alignment import MediaPipeFaceAlignment
from gazefollower.misc import clip_patch
from sklearn.svm import SVR
z=zipfile.ZipFile('d.zip'); N=z.namelist(); S=ort.InferenceSession(sys.argv[1]); al=MediaPipeFaceAlignment(enable_filter=False)
root=[n for n in N if n.endswith('p00/p00.txt')][0][:-len('p00/p00.txt')]; random.seed(0)
def v1(l,w,h):
    l=l.copy(); l[:,0]=w-l[:,0]
    def eye(a,b,u,d,i):
        v=l[b]-l[a]; W=np.hypot(*v); v=v/W; c=l[i]-(l[a]+l[b])/2
        return np.array([c@v/W,(-c[0]*v[1]+c[1]*v[0])/W,np.hypot(*(l[u]-l[d]))/W])
    A=eye(133,33,159,145,468);B=eye(263,362,386,374,473); a,b=l[263],l[33]; v=b-a; s=np.hypot(*v); v=v/s; m=(a+b)/2; n=l[1]-m; ix,iy=(A[0]+B[0])/2,(A[1]+B[1])/2
    return np.array([ix,iy,A[0]-B[0],(A[2]+B[2])/2,n@v/s,(-n[0]*v[1]+n[1]*v[0])/s,v[1],m[0]/w,m[1]/h,s/w,ix*ix,iy*iy,ix*iy])
EL=[33,246,161,160,159,158,157,173,133,155,154,153,145,144,163,7]; ER=[263,466,388,387,386,385,384,398,362,382,381,380,374,373,390,249]
IR=[468,469,470,471,472,473,474,475,476,477]; FA=[1,4,152,10,234,454,61,291,168,199]
def forma(l,w,h):
    a,b=l[33],l[263]; v=b-a; s=np.hypot(*v); v=v/s; m=(a+b)/2; R=np.array([v,[-v[1],v[0]]])
    P=((l-m)@R.T)/s
    def ojo(c,ix):
        A,B=l[c[0]],l[c[8]]; u=B-A; W=np.hypot(*u); u=u/W; Q=((l-(A+B)/2)@np.array([u,[-u[1],u[0]]]).T)/W; return Q[ix].ravel()
    return [np.r_[ojo(EL,IR[:5]+EL),ojo(ER,IR[5:]+ER)],np.r_[P[FA].ravel(),v[1],m[0]/w,m[1]/h,s/w]]
G=[]
for p in range(15):
    pid='p%02d'%p; L=[l.split() for l in z.read(f'{root}{pid}/{pid}.txt').decode().splitlines()]
    sm=scipy.io.loadmat(io.BytesIO(z.read(f'{root}{pid}/Calibration/screenSize.mat')))
    mm=[float(sm[k].ravel()[0]) for k in('width_pixel','height_pixel','width_mm','height_mm')]
    d=collections.defaultdict(list)
    for l in L: d[l[0].split('/')[0]].append(l)
    for day in sorted(d,key=lambda k:-len(d[k]))[:2]:
        s=d[day]; s=random.sample(s,min(200,len(s))); s.sort(key=lambda l:l[0]); X=[];V=[];Y=[];O=[];C=[]
        for l in s:
            im=cv2.imdecode(np.frombuffer(z.read(f'{root}{pid}/{l[0]}'),np.uint8),1); f=al.detect(0,im)
            if not(f.status and f.can_gaze_estimation): continue
            rgb=cv2.cvtColor(im,cv2.COLOR_BGR2RGB); c=[clip_patch(rgb,r) for r in(f.face_rect,f.left_rect,f.right_rect)]
            if any(x is None or x.size==0 for x in c): continue
            r=lambda x,n:(cv2.resize(x,(n,n)).astype(np.float32)/255); t=lambda x:x.transpose(2,0,1)[None].copy(); R=[]
            for q in(f.face_rect,f.left_rect,f.right_rect): R+=[q[2]/f.img_w,q[3]/f.img_h,q[0]/f.img_w,q[1]/f.img_h]
            X.append(S.run(None,{'face':t(r(c[0],224)),'left':t(r(c[1],112)),'right':t(r(c[2],112)[:,::-1]),'rect':np.array([R],np.float32)})[0][0])
            fo=forma(np.asarray(f.face_landmarks,float)[:,:2],f.img_w,f.img_h); O.append(fo[0]); C.append(fo[1])
            V.append(v1(np.asarray(f.face_landmarks,float)[:,:2],f.img_w,f.img_h)); Y.append([float(l[1])*mm[2]/mm[0]/10,float(l[2])*mm[3]/mm[1]/10])
        if len(X)>120: G.append([np.array(a,float) for a in(X,V,Y,O,C)])
print('grupos',len(G),'muestras',sum(len(g[0]) for g in G),'pantalla aprox cm',np.max([g[2].max(0) for g in G],0),flush=True)
def std(a,b): m,s=a.mean(0),a.std(0)+1e-6; return (a-m)/s,(b-m)/s
def ridge(a,y,b,l):
    a,b=std(a,b); m=y.mean(0); return b@np.linalg.solve(a.T@a+l*len(a)*np.eye(a.shape[1]),a.T@(y-m))+m
def krr(a,y,b,g,l):
    k=lambda p,q:np.exp(-g*np.maximum(0,(p**2).sum(1)[:,None]+(q**2).sum(1)-2*p@q.T)); m=y.mean(0)
    return k(b,a)@np.linalg.solve(k(a,a)+l*np.eye(len(a)),y-m)+m
def svr(a,y,b,C,g,e=.001): return np.stack([SVR(C=C,gamma=g,epsilon=e).fit(a,y[:,i]).predict(b) for i in(0,1)],1)
def aff(a,y,b): return ridge(a[:,:2],y,b[:,:2],1e-4)
K=lambda p,q,g:np.exp(-g*np.maximum(0,(p**2).sum(1)[:,None]+(q**2).sum(1)-2*p@q.T)/p.shape[1])
M={}
def reg(name,f): M[name]=f
def solve(Kaa,Kba,Y,l): m=Y.mean(0); return Kba@np.linalg.solve(Kaa+l*np.eye(len(Y)),Y-m)+m
B=dict(X=0,V=1,O=3,C=4)
def kern(d,spec,ty):
    Kaa=0;Kba=0
    for (b,kind,g,w) in spec:
        a=np.hstack([std(d[B[c]][0],d[B[c]][0])[0]/np.sqrt(d[B[c]][0].shape[1]) for c in b]); t=np.hstack([std(d[B[c]][0],d[B[c]][1])[1]/np.sqrt(d[B[c]][0].shape[1]) for c in b]); 
        if kind=='l': Kaa=Kaa+w*a@a.T; Kba=Kba+w*t@a.T
        else: q=np.sqrt(a.shape[1]); Kaa=Kaa+w*K(a*q,a*q,g); Kba=Kba+w*K(t*q,a*q,g)
    return Kaa,Kba
def add(n,spec,l): reg(n+f' l{l}',lambda d,Y:solve(*kern(d,spec,0),Y,l))
for l in(.003,.01,.03):
    add('X lin',[('X','l',0,1)],l); add('V lin',[('V','l',0,1)],l); add('O+C lin',[('OC','l',0,1)],l); add('X+V lin',[('XV','l',0,1)],l); add('X+O+C lin',[('XOC','l',0,1)],l); add('X+V+O+C lin',[('XVOC','l',0,1)],l)
    for g in(.1,.3,1):
        add(f'XV rbf{g}',[('XV','r',g,1)],l); add(f'XVOC rbf{g}',[('XVOC','r',g,1)],l); add(f'XOC rbf{g}',[('XOC','r',g,1)],l); add(f'OC rbf{g}',[('OC','r',g,1)],l)
        add(f'XVOC lin+rbf{g}',[('XVOC','l',0,1),('XVOC','r',g,1)],l); add(f'XV lin+rbf{g}',[('XV','l',0,1),('XV','r',g,1)],l)
reg('v1 ridge',lambda d,Y:ridge(d[1][0],Y,d[1][1],.003)); 
reg('promedio de 2',lambda d,Y:(M['X+V+O+C lin l0.003'](d,Y)+M['XVOC rbf0.3 l0.01'](d,Y))/2)
for n in(25,100):
    E=collections.defaultdict(list)
    for g in G:
        Y=g[2]
        for r in range(3):
            i=np.random.RandomState(r).permutation(len(Y)); a,b=i[:n],i[100:]; d=[(q[a],q[b]) for q in g]
            for k,f in M.items(): e=np.hypot(*(f(d,Y[a])-Y[b]).T); E[k].append([e.mean(),np.median(e)])
    print(f'== {n} fotos de calibracion: error medio cm, mediana cm')
    for k,e in sorted(E.items(),key=lambda q:np.mean([w[0] for w in q[1]])): print('%-24s %.2f %.2f'%((k,)+tuple(np.mean(e,0))))
