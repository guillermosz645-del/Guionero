import numpy as np, sys, math
pre = sys.argv[1]
K = np.array([[500, 0, 319.5], [0, 500, 239.5], [0, 0, 1]], float)
meta = [l.split('|') for l in open(pre + '_meta.txt').read().strip().split('\n')]
def P(s): return np.array([float(v) for v in s.split()])
# puntos del dibujo virtual: rejilla de 16x20 cm sobre la hoja
gx, gz = np.meshgrid(np.linspace(-0.08, 0.08, 17), np.linspace(-0.10, 0.10, 21))
pts = np.stack([gx.ravel(), np.zeros(gx.size), gz.ravel()], 1)
def proy(R, t, X):
    Xc = (X - t) @ R            # R^T (X - t)
    ok = Xc[:, 2] > 0.01
    u = (Xc @ K.T); u = u[:, :2] / u[:, 2:3]
    return u, ok
def a_plano(R, t, u):
    r = np.c_[u, np.ones(len(u))] @ np.linalg.inv(K).T
    d = r @ R.T                  # direccion en el plano
    s = -t[1] / d[:, 1]
    return t + d * s[:, None]
def errores(arch):
    E = []; modos = []
    for i, l in enumerate(open(arch).read().strip().split('\n')):
        v = l.split(); modos.append(int(v[0]))
        p = np.array([float(x) for x in v[4:]])
        Rt, tt = P(meta[i][4])[:9].reshape(3, 3), P(meta[i][4])[9:]
        Re, te = p[:9].reshape(3, 3), p[9:]
        ut, ok = proy(Rt, tt, pts)
        vis = ok & (ut[:, 0] > 0) & (ut[:, 0] < 640) & (ut[:, 1] > 0) & (ut[:, 1] < 480)
        if vis.sum() == 0:
            # usar el punto bajo el centro de la imagen
            c = a_plano(Rt, tt, np.array([[319.5, 239.5]]))
            X = c
        else:
            X = pts[vis]
        ue, _ = proy(Re, te, X)
        Xv = a_plano(Rt, tt, ue)   # donde aparece en el papel el punto dibujado
        E.append(np.median(np.linalg.norm(Xv - X, axis=1)) * 1000)
    return np.array(E), np.array(modos)
alt = np.array([P(m[4])[10] for m in meta])
ea, _ = errores(pre + '_base.txt'); eb, mo = errores(pre + (sys.argv[2] if len(sys.argv) > 2 else '_est.txt'))
ocultos = mo == 5
eb = np.where(ocultos, np.nan, eb)
tramos = [('lejos (>22 cm)', alt > 0.22), ('medio (13-22 cm)', (alt > 0.13) & (alt <= 0.22)), ('cerca (<13 cm)', alt <= 0.13)]
print('%-18s %22s %22s' % ('tramo', 'solo ARCore med/p95 mm', 'metodo nuevo med/p95'))
for n, m in tramos:
    print('%-18s %10.1f / %-10.1f %10.1f / %-10.1f' % (n, np.median(ea[m]), np.percentile(ea[m], 95), np.nanmedian(eb[m]), np.nanpercentile(eb[m], 95)))
print('todo               %10.1f / %-10.1f %10.1f / %-10.1f' % (np.median(ea), np.percentile(ea, 95), np.nanmedian(eb), np.nanpercentile(eb, 95)))
print('cuadros con el dibujo oculto (perdido): %d de %d' % (ocultos.sum(), len(mo)))
print('modos (0 sin,1 ARCore,2 optico,3 giro,4 sostenida,5 perdido):', np.bincount(mo, minlength=6))
np.save(pre + '_err.npy', np.stack([alt, ea, eb, mo]))
