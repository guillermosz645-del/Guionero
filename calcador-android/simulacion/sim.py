"""Genera un video sintetico de una hoja (casi en blanco) vista de muy cerca, con verdad conocida."""
import numpy as np, cv2, sys, math, json
rng = np.random.default_rng(int(sys.argv[1]) if len(sys.argv) > 1 else 7)
FIBRA = float(sys.argv[2]) if len(sys.argv) > 2 else 2.5      # contraste de fibras del papel (niveles de gris)
RUIDO = float(sys.argv[3]) if len(sys.argv) > 3 else 2.5      # ruido del sensor
SAL = sys.argv[4] if len(sys.argv) > 4 else 'out'
YAWDRIFT = float(sys.argv[5]) if len(sys.argv) > 5 else 0.05  # grados por segundo
MENTIROSO = len(sys.argv) > 6 and sys.argv[6] == 'mentiroso'
MANO = len(sys.argv) > 6 and sys.argv[6] == 'mano'
VEL = float(sys.argv[7]) if len(sys.argv) > 7 else 1.0
PX = 1e-4                       # 0.1 mm por pixel de textura
NT = 4000                       # textura de 40 x 40 cm

def textura():
    t = np.zeros((NT, NT), np.float32)
    # mesa: madera, vetas + ruido
    yy, xx = np.mgrid[0:NT, 0:NT].astype(np.float32)
    low = cv2.resize(rng.normal(0, 1, (40, 40)).astype(np.float32), (NT, NT), interpolation=cv2.INTER_CUBIC)
    vetas = np.sin(xx * 0.02 + 6 * low) * 12
    fino = cv2.GaussianBlur(rng.normal(0, 10, (NT, NT)).astype(np.float32), (0, 0), 2.0)
    t[:] = 105 + 10 * low + vetas + fino
    # hoja carta centrada: 21.6 x 27.9 cm
    x0, x1 = int((0.2 - 0.108) / PX), int((0.2 + 0.108) / PX)
    z0, z1 = int((0.2 - 0.1395) / PX), int((0.2 + 0.1395) / PX)
    fib = cv2.GaussianBlur(rng.normal(0, 1, (z1 - z0, x1 - x0)).astype(np.float32), (0, 0), 1.5)
    fib *= FIBRA / fib.std()
    grad = cv2.resize(rng.normal(0, 1, (6, 6)).astype(np.float32), (x1 - x0, z1 - z0), interpolation=cv2.INTER_CUBIC) * 3
    t[z0:z1, x0:x1] = 212 + fib + grad
    # trazos de lapiz solo en la mitad de arriba (z < -1 cm); abajo queda en blanco
    hoja = np.zeros((NT, NT), np.uint8)
    for _ in range(14):
        cx, cz = rng.uniform(-0.09, 0.09), rng.uniform(-0.12, -0.02)
        pts = []
        a = rng.uniform(0, 6.28)
        for k in range(rng.integers(6, 14)):
            a += rng.normal(0, 0.5)
            cx += 0.012 * math.cos(a); cz += 0.012 * math.sin(a)
            cz = min(cz, -0.012)
            pts.append([int((cx + 0.2) / PX), int((cz + 0.2) / PX)])
        cv2.polylines(hoja, [np.array(pts, np.int32)], False, 255, int(rng.integers(3, 7)), cv2.LINE_AA)
    m = hoja.astype(np.float32) / 255
    t = t * (1 - 0.45 * m)
    return np.clip(t, 0, 255).astype(np.float32)

def rot(axis, a):
    c, s = math.cos(a), math.sin(a)
    if axis == 'x': return np.array([[1, 0, 0], [0, c, -s], [0, s, c]])
    if axis == 'y': return np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]])
    return np.array([[c, -s, 0], [s, c, 0], [0, 0, 1]])

R0 = np.array([[1, 0, 0], [0, 0, -1], [0, 1, 0]], float)  # columnas: ejes de la camara en el plano
# verificar: camara x->plano x, y(abajo en imagen)->plano z, z(adelante)->plano -y
R0 = np.column_stack([[1, 0, 0], [0, 0, 1], [0, -1, 0]]).astype(float)

def trayectoria(nf=None):
    nf = int(420 / VEL)
    """Posiciones clave (x, altura, z) y angulos; interpolacion suave + temblor."""
    keys = [  # frame, x, h, z, yaw, tiltx, tilty
        (0, 0.00, 0.40, 0.02, 0, 18, 0), (60, 0.01, 0.38, 0.00, 5, 15, 3),
        (150, 0.03, 0.075, -0.06, 10, 4, -2), (200, 0.00, 0.065, -0.03, -5, 6, 4),
        (250, -0.03, 0.08, 0.03, -12, -3, 6), (290, -0.05, 0.07, 0.06, 0, 5, -5),
        (330, -0.02, 0.09, -0.04, 12, 8, 0), (420, 0.0, 0.35, 0.0, 0, 15, 0)]
    f = np.array([k[0] for k in keys]) / VEL; V = np.array([k[1:] for k in keys], float)
    out = []
    trem = np.cumsum(rng.normal(0, 1, (nf, 6)), 0)
    trem = cv2.GaussianBlur(trem.astype(np.float32), (1, 0), sigmaX=0, sigmaY=4)
    trem -= cv2.GaussianBlur(trem, (1, 0), sigmaX=0, sigmaY=25)
    for i in range(nf):
        v = [np.interp(i, f, V[:, j]) for j in range(6)]
        # suavizar con coseno entre llaves
        v[0] += 0.0012 * trem[i, 0]; v[2] += 0.0012 * trem[i, 2]; v[1] += 0.0006 * trem[i, 1]
        yaw, tx, ty = math.radians(v[3] + 0.5 * trem[i, 3]), math.radians(v[4] + 0.4 * trem[i, 4]), math.radians(v[5] + 0.4 * trem[i, 5])
        R = rot('y', yaw) @ R0 @ rot('x', tx) @ rot('y', ty)
        # la camara apunta un poco hacia adelante: ajustar posicion para que mire al punto (x,z)
        h = v[1]
        fwd = R[:, 2]
        tcam = np.array([v[0], 0, v[2]]) - fwd * (h / -fwd[1])
        out.append((R, tcam))
    return out

K = np.array([[500, 0, 319.5], [0, 500, 239.5], [0, 0, 1]], float)

def render(pyr, R, t):
    P = np.array([[PX, 0, -0.2 - t[0]], [0, 0, -t[1]], [0, PX, -0.2 - t[2]]])
    H = K @ R.T @ P
    h = t[1]
    s = h / 500 / PX / max(0.3, -R[1, 2])
    L = int(max(0, min(len(pyr) - 1, math.floor(math.log2(max(1, s))))))
    HL = H @ np.diag([2 ** L, 2 ** L, 1.0])
    im = cv2.warpPerspective(pyr[L], HL, (640, 480), flags=cv2.INTER_LINEAR | cv2.WARP_INVERSE_MAP * 0, borderValue=60)
    return im

def main():
    tex = textura()
    pyr = [tex]
    for _ in range(6): pyr.append(cv2.pyrDown(pyr[-1]))
    tr = trayectoria()
    fr = open(SAL + '_frames.bin', 'wb'); meta = open(SAL + '_meta.txt', 'w')
    bias_t = np.zeros(3); bias_w = np.zeros(3); estaba_pausado = False
    gb = rng.normal(0, 1, 3); gb *= math.radians(0.01) / np.linalg.norm(gb)
    prevR = None; yaw_drift = 0.0
    for i, (R, t) in enumerate(tr):
        im = render(pyr, R, t)
        if MANO and 170 / VEL <= i <= 320 / VEL:
            # mano + lapiz que se mueven por su cuenta y tapan parte de la vista
            ph = (i - 170 / VEL) / (150.0 / VEL)
            cx, cy = int(520 - 260 * ph + 30 * math.sin(i * 0.3)), int(330 + 40 * math.sin(i * 0.17))
            m = np.zeros_like(im)
            cv2.ellipse(m, (cx + 120, cy + 140), (230, 170), -30, 0, 360, 1, -1)
            cv2.line(m, (cx, cy), (cx + 120, cy + 120), 1, 14)
            piel = 150 + 15 * cv2.GaussianBlur(rng.normal(0, 1, im.shape).astype(np.float32), (0, 0), 6) * 4
            im = np.where(m > 0, piel * (0.85 + 0.15 * (i % 7) / 7), im * np.where(cv2.GaussianBlur(m.astype(np.float32), (0, 0), 25) > 0.05, 0.8, 1.0))
        im = cv2.GaussianBlur(im, (0, 0), 0.7) + rng.normal(0, RUIDO, im.shape)
        im = np.clip(np.round(im), 0, 255).astype(np.uint8)
        fr.write(im.tobytes())
        h = t[1]
        # ARCore simulado
        if h > 0.22:
            bias_t *= 0.94; bias_w *= 0.94; est = 'bueno'
        elif h > 0.13 or MENTIROSO:
            bias_t += rng.normal(0, 0.0004, 3); bias_w += rng.normal(0, math.radians(0.05), 3); est = 'limitado'
        else:
            est = 'pausado'
        if est != 'pausado' and estaba_pausado:
            bias_t += rng.normal(0, 0.004, 3)
        estaba_pausado = est == 'pausado'
        if est == 'pausado':
            ar = 'none'
        else:
            Ra = R @ cv2.Rodrigues(bias_w + rng.normal(0, math.radians(0.08), 3))[0]
            ta = t + bias_t + rng.normal(0, 0.0005, 3)
            ar = ' '.join('%.9f' % v for v in list(Ra.flatten()) + list(ta))
        # orientacion absoluta tipo GAME_ROTATION_VECTOR: inclinacion anclada a la gravedad,
        # rumbo (giro alrededor de la vertical) con deriva lenta + temblor de medicion
        yaw_drift = yaw_drift + math.radians(YAWDRIFT) / 30 + rng.normal(0, math.radians(0.01)) if i else 0.0
        Rm = rot('y', yaw_drift) @ R @ cv2.Rodrigues(rng.normal(0, math.radians(0.03), 3))[0]
        if prevR is None: gr = 'none'
        else:
            d = prevR.T @ Rm  # prev <- cur
            gr = ' '.join('%.9f' % v for v in d.flatten())
        prevR = Rm
        truth = ' '.join('%.9f' % v for v in list(R.flatten()) + list(t))
        meta.write(f"{K[0,0]} {K[1,1]} {K[0,2]} {K[1,2]}|{gr}|{ar}|{1 if est=='bueno' else 0}|{truth}\n")
        if i in (0, 150, 200, 250, 300):
            cv2.imwrite(f'{SAL}_f{i}.png', im)
    fr.close(); meta.close()
    print('ok', len(tr))
main()
