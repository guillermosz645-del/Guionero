import numpy as np,struct
D=open('gf/gazefollower/res/model_weights/base.mnn','rb').read()
u=lambda p:struct.unpack_from('<I',D,p)[0]; s=lambda p:struct.unpack_from('<i',D,p)[0]; h=lambda p:struct.unpack_from('<H',D,p)[0]
def f(t,i):
    v=t-s(t); k=4+2*i
    if k>=h(v): return 0
    o=h(v+k); return t+o if o else 0
def ind(p): return p+u(p)
def vec(t,i,ty):
    p=f(t,i)
    if not p: return None
    p=ind(p); return np.frombuffer(D,ty,u(p),p+4)
def convs():
    r={}; net=ind(0)
    for i in range(12):
        p=f(net,i)
        if not p: continue
        try:
            q=ind(p); n=u(q)
            if n!=807: continue
            for k in range(n):
                op=ind(q+4+4*k); nmp=f(op,3); 
                if not nmp: continue
                a=ind(nmp); name=D[a+4:a+4+u(a)].decode(); m=f(op,2)
                if m: r[name]=ind(m)
            return r
        except Exception as e: pass
