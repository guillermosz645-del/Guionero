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
G=[]
for p in range(15):
    pid='p%02d'%p; L=[l.split() for l in z.read(f'{root}{pid}/{pid}.txt').decode().splitlines()]
    sm=scipy.io.loadmat(io.BytesIO(z.read(f'{root}{pid}/Calibration/screenSize.mat')))
    mm=[float(sm[k].ravel()[0]) for k in('width_pixel','height_pixel','width_mm','height_mm')]
    d=collections.defaultdict(list)
    for l in L: d[l[0].split('/')[0]].append(l)
    for day in sorted(d,key=lambda k:-len(d[k]))[:2]:
        s=d[day]; s=random.sample(s,min(200,len(s))); s.sort(key=lambda l:l[0]); X=[];V=[];Y=[]
        for l in s:
            im=cv2.imdecode(np.frombuffer(z.read(f'{root}{pid}/{l[0]}'),np.uint8),1); f=al.detect(0,im)
            if not(f.status and f.can_gaze_estimation): continue
            rgb=cv2.cvtColor(im,cv2.COLOR_BGR2RGB); c=[clip_patch(rgb,r) for r in(f.face_rect,f.left_rect,f.right_rect)]
            if any(x is None or x.size==0 for x in c): continue
            r=lambda x,n:(cv2.resize(x,(n,n)).astype(np.float32)/255); t=lambda x:x.transpose(2,0,1)[None].copy(); R=[]
            for q in(f.face_rect,f.left_rect,f.right_rect): R+=[q[2]/f.img_w,q[3]/f.img_h,q[0]/f.img_w,q[1]/f.img_h]
            X.append(S.run(None,{'face':t(r(c[0],224)),'left':t(r(c[1],112)),'right':t(r(c[2],112)[:,::-1]),'rect':np.array([R],np.float32)})[0][0])
            V.append(v1(np.asarray(f.face_landmarks,float)[:,:2],f.img_w,f.img_h)); Y.append([float(l[1])*mm[2]/mm[0]/10,float(l[2])*mm[3]/mm[1]/10])
        if len(X)>120: G.append([np.array(a,float) for a in(X,V,Y)])
print('grupos',len(G),'muestras',sum(len(g[0]) for g in G),'pantalla aprox cm',np.max([g[2].max(0) for g in G],0),flush=True)
def std(a,b): m,s=a.mean(0),a.std(0)+1e-6; return (a-m)/s,(b-m)/s
def ridge(a,y,b,l):
    a,b=std(a,b); m=y.mean(0); return b@np.linalg.solve(a.T@a+l*len(a)*np.eye(a.shape[1]),a.T@(y-m))+m
def krr(a,y,b,g,l):
    k=lambda p,q:np.exp(-g*np.maximum(0,(p**2).sum(1)[:,None]+(q**2).sum(1)-2*p@q.T)); m=y.mean(0)
    return k(b,a)@np.linalg.solve(k(a,a)+l*np.eye(len(a)),y-m)+m
def svr(a,y,b,C,g,e=.001): return np.stack([SVR(C=C,gamma=g,epsilon=e).fit(a,y[:,i]).predict(b) for i in(0,1)],1)
def aff(a,y,b): return ridge(a[:,:2],y,b[:,:2],1e-4)
M={'v1 puntos cara':lambda X,V,Y,x,v:min((ridge(V,Y,v,l) for l in(.003,.03,.1)),key=lambda _:0)}
M['promedio (no mira)']=lambda X,V,Y,x,v:np.repeat(Y.mean(0)[None],len(x),0)
M['modelo + ajuste lineal']=lambda X,V,Y,x,v:aff(X,Y,x)
for l in(.03,.1,.3,1,3): M[f'v1 ridge {l}']=lambda X,V,Y,x,v,l=l:ridge(V,Y,v,l)
for l in(.1,1,3,10,30): M[f'ridge {l}']=lambda X,V,Y,x,v,l=l:ridge(X,Y,x,l)
for C in(1,10,50): 
    for g in(.0005,.002,.005,.02): M[f'svr C{C} g{g}']=lambda X,V,Y,x,v,C=C,g=g:svr(X,Y,x,C,g)
for g in(.0005,.002,.005,.02):
    for l in(.003,.03,.1,.3): M[f'krr g{g} l{l}']=lambda X,V,Y,x,v,g=g,l=l:krr(X,Y,x,g,l)
for g in(.002,.005,.02):
    for l in(.1,.3,1): M[f'lineal+krr g{g} l{l}']=lambda X,V,Y,x,v,g=g,l=l:aff(X,Y,x)+krr(X,Y-aff(X,Y,X),x,g,l)
def mezcla(X,V,Y,x,v,w):
    return krr(np.hstack([X,w*std(V,V)[0]]),Y,np.hstack([x,w*std(V,v)[1]]),.005,.03)
for w in(.2,.5,1): M[f'krr+puntos w{w}']=lambda X,V,Y,x,v,w=w:mezcla(X,V,Y,x,v,w)
for n in(25,100):
    E=collections.defaultdict(list)
    for X,V,Y in G:
        for r in range(3):
            i=np.random.RandomState(r).permutation(len(X)); a,b=i[:n],i[100:]
            for k,f in M.items(): e=np.hypot(*(f(X[a],V[a],Y[a],X[b],V[b])-Y[b]).T); E[k].append([e.mean(),np.median(e)])
    print(f'== {n} fotos de calibracion: error medio cm, mediana cm')
    for k,e in sorted(E.items(),key=lambda q:np.mean([w[0] for w in q[1]])): print('%-24s %.2f %.2f'%((k,)+tuple(np.mean(e,0))))
