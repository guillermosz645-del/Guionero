package com.guillermo.calcadorar;

/**
 * Rastreo de cerca ("ratón óptico" + filtro complementario tipo PI).
 *
 * <p>Idea: cuando el celular está muy cerca de la hoja, ARCore se queda sin puntos que seguir. Pero la
 * hoja SÍ tiene textura fina (fibras del papel, trazos de lápiz), igual que la que usa un ratón
 * óptico. Este rastreador compara cada cuadro contra un cuadro de referencia ("keyframe") con
 * correlación de fase en 5 parches, ajusta la transformación de la imagen, y como conoce el plano de
 * la hoja la convierte en movimiento 3D del celular. ARCore corrige lentamente la deriva (lazo P),
 * y el giroscopio sostiene el giro cuando la imagen no da información.
 *
 * <p>Convenciones: cámara estilo visión (x derecha, y abajo, z hacia adelante). Plano = marco local
 * del ancla de ARCore (y = normal, la hoja es y = 0). La pose es T_PC: X_plano = R * X_cam + t.
 *
 * <p>Java puro, sin Android, para poder probarlo fuera del celular.
 */
public final class RastreoCercano {
  // ---------------- parámetros ----------------
  /** Lado de la imagen de trabajo (recorte cuadrado central reescalado). */
  static final int W = 256;
  /** Lado de cada parche (potencia de 2 para la FFT). */
  static final int N = 64;
  /**
   * Centros de los parches: rejilla de 3x3. Con 9 parches, aunque la mano tape un tercio de la
   * vista siempre quedan varios sobre papel libre.
   */
  static final double[][] CENTROS = {
    {64, 64}, {128, 64}, {192, 64}, {64, 128}, {128, 128}, {192, 128}, {64, 192}, {128, 192}, {192, 192}
  };
  /** Exponente de la normalización espectral (1 = fase pura). */
  public double expSpec = 0.75;
  /** Calidad mínima del pico de correlación (pico / desviación de la superficie). */
  public double minPsr = 8.0;
  /** Distancias (m) entre las que se pasa de confiar en ARCore a confiar en el ratón óptico. */
  double dLejos = 0.30;
  double dCerca = 0.15;
  /** Ganancia mínima de corrección hacia ARCore por cuadro estando cerca. */
  double alfaMin = 0.02;

  // ---------------- estado ----------------
  private final double[] R = new double[9]; // estimación: rotación T_PC
  private final double[] t = new double[3]; // estimación: traslación T_PC
  private boolean hayPose = false;

  private final double[] Rk = new double[9]; // pose del keyframe
  private final double[] tk = new double[3];
  private float[] imgKey = null;
  private final double[][] keyRe = new double[CENTROS.length][];
  private final double[][] keyIm = new double[CENTROS.length][];
  private double[] Gkey = ident3(); // homografía keyframe -> cuadro anterior (píxeles de trabajo)
  private boolean reKey = true;
  /** Parte D: velocidad (m/cuadro, marco del plano) para predecir cuando la imagen no alcanza. */
  private final double[] vel = new double[3];
  private int fallas = 0;

  private double[] Kw = new double[9]; // intrínsecos de la imagen de trabajo
  private double[] Kwi = new double[9];

  // correspondencias del último cuadro (keyframe -> actual)
  private final double[] mkx = new double[CENTROS.length];
  private final double[] mky = new double[CENTROS.length];
  private final double[] mcx = new double[CENTROS.length];
  private final double[] mcy = new double[CENTROS.length];
  private final double[] mw = new double[CENTROS.length];
  private int mn = 0;
  /** Lazo PI del rumbo: ganancias y sesgo aprendido del giroscopio (rad/cuadro, eje óptico). */
  public double kiRumbo = 0.08;
  private double sesgoZ = 0;
  private double psiAnterior = 0;
  private boolean psiValido = false;

  /** 0 sin pose, 1 siguiendo ARCore, 2 ratón óptico, 3 solo giroscopio, 4 sostenida, 5 perdido. */
  public int modo = 0;
  /** Perdido: no se debe mostrar el dibujo hasta re-engancharse (referencia anterior o ARCore). */
  public boolean perdido = false;
  static final int LIMITE_PERDIDO = 3;
  /** Error medio (m) entre el ratón óptico y ARCore cuando ambos funcionan (autoverificación). */
  public double errOptico = 0;
  public int muestrasVerif = 0;
  public int parchesBuenos = 0;
  public double psrMedio = 0;
  public double alfaUsado = 0;

  // buffers
  private final float[] img = new float[W * W];
  private final float[] tmp = new float[W * W];
  /** 1 = mano / sombra grande (no se usa para medir). Los trazos delgados de lápiz sí se usan. */
  private final byte[] masc = new byte[W * W];
  private final int[] cuenta = new int[(W + 1) * (W + 1)];
  private final boolean[] keyValido = new boolean[CENTROS.length];
  /** Ventana grande para relocalizar tras un tirón (128x128, resolución completa). */
  static final int NG = 128;
  private final double[] gRe = new double[NG * NG];
  private final double[] gIm = new double[NG * NG];
  private final double[] ventanaG = hann(NG);
  private final double[] gx = new double[NG];
  private final double[] gy = new double[NG];
  private int rechazos = 0;
  public int recuperaciones = 0;
  public double fraccionMano = 0;
  /** Diagnóstico: imagen de trabajo y máscara del último cuadro. */
  public float[] depImagen() { return img.clone(); }
  public byte[] depMascara() { return masc.clone(); }
  public final double[][] depParches = new double[CENTROS.length][4]; // dx, dy, psr, usado
  private final double[] ventana = hann(N);
  private final double[] pRe = new double[N * N];
  private final double[] pIm = new double[N * N];
  private final double[] fx = new double[N];
  private final double[] fy = new double[N];

  public void reiniciar() {
    hayPose = false;
    perdido = false;
    fallas = 0;
    imgKey = null;
    reKey = true;
    modo = 0;
  }

  /** Fija la pose desde fuera (por ejemplo al colocar el ancla). */
  public void fijarPose(double[] pose12) {
    perdido = false;
    System.arraycopy(pose12, 0, R, 0, 9);
    System.arraycopy(pose12, 9, t, 0, 3);
    hayPose = true;
    reKey = true;
  }

  public boolean tienePose() {
    return hayPose;
  }

  /** Pose estimada T_PC como R(9, por filas) + t(3). */
  public double[] pose() {
    double[] p = new double[12];
    System.arraycopy(R, 0, p, 0, 9);
    System.arraycopy(t, 0, p, 9, 3);
    return p;
  }

  /** Altura de la cámara sobre la hoja (m). */
  public double altura() {
    return Math.abs(t[1]);
  }

  /**
   * Procesa un cuadro.
   *
   * @param y luminancia (plano Y) de la imagen de CPU
   * @param rotPrevCur rotación cam_anterior <- cam_actual en convención visión (9) o null
   * @param arcore pose T_PC de ARCore en convención visión (12) o null si no está rastreando
   * @param arcoreBueno ARCore rastrea con normalidad (no limitado)
   */
  public void procesar(
      byte[] y,
      int w,
      int h,
      int stride,
      double fxI,
      double fyI,
      double cxI,
      double cyI,
      double[] rotPrevCur,
      double[] arcore,
      boolean arcoreBueno) {
    procesar(y, w, h, stride, fxI, fyI, cxI, cyI, rotPrevCur, arcore, arcoreBueno, -1);
  }

  /**
   * Igual, pero con una referencia absoluta que no depende de la distancia (las orillas de la hoja):
   * si alfaExterno >= 0, se usa como ganancia de corrección hacia "arcore" en lugar de la que se
   * calcula por distancia.
   */
  public void procesar(
      byte[] y,
      int w,
      int h,
      int stride,
      double fxI,
      double fyI,
      double cxI,
      double cyI,
      double[] rotPrevCur,
      double[] arcore,
      boolean arcoreBueno,
      double alfaExterno) {
    if (!hayPose) {
      if (arcore == null) {
        modo = 0;
        return;
      }
      fijarPose(arcore);
    }

    // 1) imagen de trabajo: recorte cuadrado central -> W x W, pasa-altas
    int S = Math.min(w, h);
    int x0 = (w - S) / 2;
    int y0 = (h - S) / 2;
    double esc = (double) S / W;
    muestrear(y, w, h, stride, x0, y0, esc);
    mascaraMano();
    pasaAltas();
    for (int i = 0; i < W * W; i++) if (masc[i] != 0) img[i] = 0;
    Kw = new double[] {fxI / esc, 0, (cxI - x0) / esc - 0.5 + 0.5 / esc, 0, fyI / esc,
        (cyI - y0) / esc - 0.5 + 0.5 / esc, 0, 0, 1};
    Kwi = inv3(Kw);

    if (perdido) {
      // a) ARCore volvió a ubicarse con confianza: se re-sincroniza directo
      if (arcore != null && ((arcoreBueno && Math.abs(arcore[10]) > 0.16) || alfaExterno >= 0.3)) {
        fijarPose(arcore);
        perdido = false;
        fallas = 0;
        java.util.Arrays.fill(vel, 0);
        modo = 1;
        if (parchesConTextura() >= 3) nuevoKeyframe();
        return;
      }
      // mientras está perdido, el giro se sigue con el giroscopio
      if (rotPrevCur != null) {
        double[] rc = mul3(rotPrevCur, exp3(new double[] {0, 0, -sesgoZ}));
        double[] Rn = mul3(R, rc);
        ortonormalizar(Rn);
        System.arraycopy(Rn, 0, R, 0, 9);
      }
      // b) ¿regresó a donde estaba la última referencia buena? se busca en toda la imagen
      if (imgKey != null && relocalizar(rotPrevCur != null)) {
        perdido = false;
        fallas = 0;
        java.util.Arrays.fill(vel, 0);
        modo = 2;
        return;
      }
      modo = 5;
      return;
    }

    // 2) predicción: giro del giroscopio (corregido por el sesgo aprendido) + velocidad (parte D)
    if (rotPrevCur != null) {
      // parte I del lazo de rumbo: quita al giroscopio la deriva que se ha aprendido
      rotPrevCur = mul3(rotPrevCur, exp3(new double[] {0, 0, -sesgoZ}));
    }
    double[] Rpred = rotPrevCur != null ? mul3(R, rotPrevCur) : R.clone();
    double[] tpred = add(t, vel);

    // 3) medición óptica contra el keyframe
    boolean medido = false;
    double[] Dr = null;
    double[] Dt = null;
    if (imgKey != null && !reKey) {
      double[][] ck = relativa(Rpred, tpred);
      double[] Gp = homografia(ck[0], ck[1]);
      double[] G = medir(Gp);
      if (G == null) {
        // tirón de la mano: la predicción quedó lejos. Relocaliza con una ventana grande y reintenta.
        double[] dg = recuperar(Gp);
        if (dg != null) {
          Gp = mul3(Gp, new double[] {1, 0, dg[0], 0, 1, dg[1], 0, 0, 1});
          double[] tcorr = traslacionDesdeG(Gp, ck[0], planoKey());
          if (tcorr != null) ck[1] = tcorr;
          G = medir(Gp);
          recuperaciones++;
        }
      }
      if (G != null) {
        double[][] rt;
        if (rotPrevCur != null) {
          // con giroscopio: giro conocido, se ajustan traslación y giro en la imagen (4 incógnitas)
          rt = refinar(ck[1], ck[0]);
        } else {
          rt = descomponer(G, null);
        }
        if (rt != null) {
          Dr = trans3(rt[0]);
          Dt = neg(mulv(Dr, rt[1]));
          medido = true;
        }
      }
    }

    // 4) pose óptica, o predicción si la imagen no alcanzó (mano tapando, desenfoque)
    double[] Ro;
    double[] to;
    if (medido) {
      double[] Rm = mul3(Rk, Dr);
      double[] tm = add(mulv(Rk, Dt), tk);
      // compuerta de innovación: un salto que una mano no puede hacer es una medición mala
      double salto = len(sub(tm, tpred));
      double limite = 0.008 + 1.0 * len(vel) + 0.006 * rechazos;
      if (salto > limite && rechazos < 3) {
        medido = false;
        rechazos++;
      } else {
        rechazos = 0;
      }
      if (medido) {
        Ro = Rm;
        to = tm;
        modo = 2;
        fallas = 0;
      } else {
        Ro = Rpred;
        to = tpred;
        modo = rotPrevCur != null ? 3 : 4;
        fallas++;
      }
    } else {
      Ro = Rpred;
      to = tpred;
      modo = rotPrevCur != null ? 3 : 4;
      fallas++;
      for (int i = 0; i < 3; i++) vel[i] *= 0.85; // la predicción se va frenando
    }

    // autoverificación: a media distancia ARCore es confiable; si el óptico no cuadra, algo anda mal
    if (medido && arcore != null && arcoreBueno) {
      double d = Math.abs(arcore[10]);
      if (d > 0.18 && d < 0.45) {
        double e = Math.sqrt(sq(to[0] - arcore[9]) + sq(to[1] - arcore[10]) + sq(to[2] - arcore[11]));
        errOptico = muestrasVerif == 0 ? e : 0.95 * errOptico + 0.05 * e;
        muestrasVerif++;
      }
    }

    // 5) fusión con ARCore: filtro complementario (corrección proporcional según la distancia)
    double alfa = 0;
    if (arcore != null && alfaExterno >= 0) {
      // orillas de la hoja a la vista: valen igual de cerca que de lejos
      alfa = medido ? alfaExterno : Math.max(alfaExterno, 0.5);
    } else if (arcore != null) {
      double d = Math.abs(arcore[10]);
      double a = (d - dCerca) / (dLejos - dCerca);
      a = Math.max(0, Math.min(1, a));
      alfa = alfaMin + (1 - alfaMin) * a * a;
      if (!arcoreBueno) alfa *= 0.25;
      if (!medido) alfa = Math.max(alfa, arcoreBueno ? 0.25 : 0.06);
    }
    alfaUsado = alfa;
    if (alfa > 0) {
      double[] Ra = new double[9];
      System.arraycopy(arcore, 0, Ra, 0, 9);
      double[] ta = {arcore[9], arcore[10], arcore[11]};
      double[] w3 = log3(mul3(trans3(Ro), Ra));
      Ro = mul3(Ro, exp3(scale(w3, alfa)));
      for (int i = 0; i < 3; i++) to[i] += alfa * (ta[i] - to[i]);
      if (alfa > 0.5) modo = 1;
    }
    ortonormalizar(Ro);
    if (medido) {
      // velocidad suavizada (parte D)
      for (int i = 0; i < 3; i++) vel[i] = 0.6 * vel[i] + 0.4 * (to[i] - t[i]);
      double v = len(vel);
      if (v > 0.015) for (int i = 0; i < 3; i++) vel[i] *= 0.015 / v;
    }
    System.arraycopy(Ro, 0, R, 0, 9);
    System.arraycopy(to, 0, t, 0, 3);

    // 6) cadena coherente: el keyframe absorbe la corrección (key = est * D^-1)
    if (medido) {
      double[] DrT = trans3(Dr);
      double[] Dinv_t = neg(mulv(DrT, Dt));
      double[] nRk = mul3(R, DrT);
      double[] ntk = add(mulv(R, Dinv_t), t);
      ortonormalizar(nRk);
      System.arraycopy(nRk, 0, Rk, 0, 9);
      System.arraycopy(ntk, 0, tk, 0, 3);
      double[][] ck = relativa(R, t);
      if (necesitaNuevoKey(homografia(ck[0], ck[1]))) reKey = true;
    } else if (alfa >= 0.5) {
      // ARCore manda (lejos): no hay riesgo, solo se renueva la referencia con su pose
      fallas = 0;
      reKey = true;
    } else if (fallas >= LIMITE_PERDIDO) {
      // varios cuadros seguidos sin poder medir: mejor admitirlo que mostrar el dibujo chueco
      perdido = true;
      modo = 5;
      return;
    }
    if (reKey && parchesConTextura() >= 3 && (medido || imgKey == null || alfa >= 0.5)) nuevoKeyframe();
  }

  /** Movimiento relativo cámara actual <- cámara del keyframe, dada la pose actual (R, t). */
  private double[][] relativa(double[] Rc, double[] tc) {
    double[] RcT = trans3(Rc);
    return new double[][] {mul3(RcT, Rk), mulv(RcT, sub(tk, tc))};
  }

  // ---------------- imagen ----------------

  private void muestrear(byte[] y, int w, int h, int stride, int x0, int y0, double esc) {
    // promedio de área aproximado: 4 muestras bilineales por píxel de trabajo
    for (int j = 0; j < W; j++) {
      for (int i = 0; i < W; i++) {
        double s = 0;
        for (int q = 0; q < 4; q++) {
          double sx = x0 + (i + 0.25 + 0.5 * (q & 1)) * esc - 0.5;
          double sy = y0 + (j + 0.25 + 0.5 * (q >> 1)) * esc - 0.5;
          s += bil(y, w, h, stride, sx, sy);
        }
        img[j * W + i] = (float) (s * 0.25);
      }
    }
  }

  private static double bil(byte[] y, int w, int h, int stride, double x, double yy) {
    if (x < 0) x = 0;
    if (yy < 0) yy = 0;
    if (x > w - 1.001) x = w - 1.001;
    if (yy > h - 1.001) yy = h - 1.001;
    int xi = (int) x;
    int yi = (int) yy;
    double fx = x - xi;
    double fy = yy - yi;
    int o = yi * stride + xi;
    double a = y[o] & 0xff;
    double b = y[o + 1] & 0xff;
    double c = y[o + stride] & 0xff;
    double d = y[o + stride + 1] & 0xff;
    return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy;
  }

  /**
   * Detecta la mano (o el celular haciendo sombra): zonas grandes y bastante más oscuras que el papel.
   * Un trazo de lápiz es delgado y desaparece con la erosión; la mano no. Luego se agranda la zona
   * para tapar también su orilla y su halo.
   */
  private void mascaraMano() {
    int[] hist = new int[256];
    for (int i = 0; i < W * W; i += 3) hist[Math.max(0, Math.min(255, (int) img[i]))]++;
    int total = 0;
    for (int v : hist) total += v;
    int acc = 0;
    int papel = 255;
    for (int v = 255; v >= 0; v--) {
      acc += hist[v];
      if (acc > total * 0.10) {
        papel = v;
        break;
      }
    }
    double umbral = papel * 0.78;
    // oscuro -> cuenta integral
    contar(i -> img[i] < umbral);
    // erosión 7x7: solo sobrevive lo que es oscuro en todo el cuadrito (no un trazo delgado)
    byte[] ero = new byte[W * W];
    for (int j = 0; j < W; j++)
      for (int i = 0; i < W; i++) ero[j * W + i] = (byte) (caja(i, j, 3) == caja(i, j, 3, true) ? 1 : 0);
    final byte[] e = ero;
    contar(i -> e[i] != 0);
    int marcados = 0;
    for (int j = 0; j < W; j++)
      for (int i = 0; i < W; i++) {
        boolean m = caja(i, j, 16) > 0;
        masc[j * W + i] = (byte) (m ? 1 : 0);
        if (m) marcados++;
      }
    fraccionMano = (double) marcados / (W * W);
  }

  private interface Pred {
    boolean ok(int i);
  }

  private void contar(Pred p) {
    java.util.Arrays.fill(cuenta, 0, W + 2, 0);
    for (int j = 0; j < W; j++) {
      int run = 0;
      for (int i = 0; i < W; i++) {
        if (p.ok(j * W + i)) run++;
        cuenta[(j + 1) * (W + 1) + i + 1] = cuenta[j * (W + 1) + i + 1] + run;
      }
    }
  }

  /** Cuántos marcados hay en la caja de radio r (o cuántos píxeles tiene la caja si area=true). */
  private int caja(int i, int j, int r, boolean area) {
    int xa = Math.max(0, i - r), xb = Math.min(W, i + r + 1);
    int ya = Math.max(0, j - r), yb = Math.min(W, j + r + 1);
    if (area) return (xb - xa) * (yb - ya);
    return cuenta[yb * (W + 1) + xb] - cuenta[ya * (W + 1) + xb] - cuenta[yb * (W + 1) + xa]
        + cuenta[ya * (W + 1) + xa];
  }

  private int caja(int i, int j, int r) {
    return caja(i, j, r, false);
  }

  /** Fracción de mano dentro del parche (en la imagen actual, siguiendo la predicción). */
  private double manoEnParche(double[] Gp, double px, double py) {
    int m = 0;
    int c = 0;
    for (int j = -N / 2; j < N / 2; j += 8)
      for (int i = -N / 2; i < N / 2; i += 8) {
        double[] q = Gp == null ? new double[] {px + i, py + j} : aplicar(Gp, px + i, py + j);
        int xi = (int) Math.round(q[0]);
        int yi = (int) Math.round(q[1]);
        c++;
        if (xi < 0 || yi < 0 || xi >= W || yi >= W || masc[yi * W + xi] != 0) m++;
      }
    return (double) m / c;
  }

  /** Quita iluminación, viñeteo y sombras suaves: normaliza por el promedio local (caja de 17x17). */
  private void pasaAltas() {
    final int r = 8;
    double[] I = new double[(W + 1) * (W + 1)];
    for (int j = 0; j < W; j++) {
      double run = 0;
      for (int i = 0; i < W; i++) {
        run += img[j * W + i];
        I[(j + 1) * (W + 1) + i + 1] = I[j * (W + 1) + i + 1] + run;
      }
    }
    for (int j = 0; j < W; j++) {
      int ya = Math.max(0, j - r);
      int yb = Math.min(W, j + r + 1);
      for (int i = 0; i < W; i++) {
        int xa = Math.max(0, i - r);
        int xb = Math.min(W, i + r + 1);
        double s =
            I[yb * (W + 1) + xb] - I[ya * (W + 1) + xb] - I[yb * (W + 1) + xa] + I[ya * (W + 1) + xa];
        // división en vez de resta: una sombra suave (que multiplica la luz) queda plana
        double m = s / ((xb - xa) * (yb - ya));
        tmp[j * W + i] = (float) (200.0 * (img[j * W + i] - m) / Math.max(m, 8.0));
      }
    }
    System.arraycopy(tmp, 0, img, 0, W * W);
  }

  private int parchesConTextura() {
    int n = 0;
    for (double[] c : CENTROS) {
      if (manoEnParche(null, c[0], c[1]) > 0.35) continue;
      double s = 0;
      int cnt = 0;
      int r = N / 2;
      for (int j = (int) c[1] - r; j < (int) c[1] + r; j += 2)
        for (int i = (int) c[0] - r; i < (int) c[0] + r; i += 2) {
          float v = img[j * W + i];
          s += v * v;
          cnt++;
        }
      if (Math.sqrt(s / cnt) > 0.6) n++;
    }
    return n;
  }

  private void nuevoKeyframe() {
    imgKey = img.clone();
    for (int k = 0; k < CENTROS.length; k++) {
      keyValido[k] = manoEnParche(null, CENTROS[k][0], CENTROS[k][1]) <= 0.35;
      double[] re = new double[N * N];
      double[] im = new double[N * N];
      int cx = (int) CENTROS[k][0];
      int cy = (int) CENTROS[k][1];
      for (int j = 0; j < N; j++)
        for (int i = 0; i < N; i++)
          re[j * N + i] = imgKey[(cy - N / 2 + j) * W + (cx - N / 2 + i)] * ventana[j * N + i];
      fft2(re, im, false);
      keyRe[k] = re;
      keyIm[k] = im;
    }
    System.arraycopy(R, 0, Rk, 0, 9);
    System.arraycopy(t, 0, tk, 0, 3);
    Gkey = ident3();
    reKey = false;
    psiValido = false;
  }

  private boolean necesitaNuevoKey(double[] G) {
    // centro movido más de 40 px, escala fuera de [0.85,1.18] o giro > 12°
    double[] c = aplicar(G, 128, 128);
    double dx = c[0] - 128;
    double dy = c[1] - 128;
    double a = G[0] / G[8];
    double b = G[1] / G[8];
    double cc = G[3] / G[8];
    double dd = G[4] / G[8];
    double s = Math.sqrt(Math.abs(a * dd - b * cc));
    double ang = Math.atan2(cc - b, a + dd);
    return Math.hypot(dx, dy) > 40 || s < 0.85 || s > 1.18 || Math.abs(ang) > Math.toRadians(12);
  }

  /** Mide la homografía keyframe -> cuadro actual. Devuelve null si no hay suficiente información. */
  private double[] medir(double[] Gp) {
    double[] kx = new double[CENTROS.length];
    double[] ky = new double[CENTROS.length];
    double[] cx = new double[CENTROS.length];
    double[] cy = new double[CENTROS.length];
    double[] wt = new double[CENTROS.length];
    int n = 0;
    double psrSum = 0;
    for (int k = 0; k < CENTROS.length; k++) {
      double px = CENTROS[k][0];
      double py = CENTROS[k][1];
      double[] q = aplicar(Gp, px, py);
      if (q[0] < 24 || q[1] < 24 || q[0] > W - 24 || q[1] > W - 24) continue;
      if (!keyValido[k] || manoEnParche(Gp, px, py) > 0.35) continue;
      // parche del cuadro actual, deformado con la predicción para que se parezca al del keyframe
      for (int j = 0; j < N; j++) {
        for (int i = 0; i < N; i++) {
          double[] s = aplicar(Gp, px - N / 2 + i, py - N / 2 + j);
          pRe[j * N + i] = muestraImg(s[0], s[1]) * ventana[j * N + i];
          pIm[j * N + i] = 0;
        }
      }
      fft2(pRe, pIm, false);
      // espectro cruzado  F_cur * conj(F_key), normalizado
      double[] kr = keyRe[k];
      double[] ki = keyIm[k];
      for (int i = 0; i < N * N; i++) {
        double ar = pRe[i] * kr[i] + pIm[i] * ki[i];
        double ai = pIm[i] * kr[i] - pRe[i] * ki[i];
        double m = Math.pow(ar * ar + ai * ai, 0.5 * expSpec) + 1e-9;
        pRe[i] = ar / m;
        pIm[i] = ai / m;
      }
      fft2(pRe, pIm, true);
      double[] pico = pico(pRe);
      depParches[k][0] = pico == null ? 0 : pico[0];
      depParches[k][1] = pico == null ? 0 : pico[1];
      depParches[k][2] = pico == null ? 0 : pico[2];
      if (pico == null || pico[2] < minPsr) continue;
      // el contenido del cuadro actual está desplazado +delta respecto al keyframe
      kx[n] = px - pico[0];
      ky[n] = py - pico[1];
      cx[n] = q[0];
      cy[n] = q[1];
      wt[n] = Math.min(pico[2], 40);
      mkx[n] = kx[n];
      mky[n] = ky[n];
      mcx[n] = cx[n];
      mcy[n] = cy[n];
      mw[n] = wt[n];
      psrSum += pico[2];
      n++;
    }
    parchesBuenos = n;
    mn = n;
    psrMedio = n > 0 ? psrSum / n : 0;
    if (n < 3) return null;
    // ajuste afín robusto: si un parche no cuadra (mano, sombra) se descarta
    for (int it = 0; it < 2; it++) {
      double[] A = afin(kx, ky, cx, cy, wt, n);
      if (A == null) return null;
      int peor = -1;
      double peorE = 0;
      for (int i = 0; i < n; i++) {
        if (wt[i] == 0) continue;
        double[] p = aplicar(A, kx[i], ky[i]);
        double e = Math.hypot(p[0] - cx[i], p[1] - cy[i]);
        if (e > peorE) {
          peorE = e;
          peor = i;
        }
      }
      int vivos = 0;
      for (int i = 0; i < n; i++) if (wt[i] > 0) vivos++;
      if (peorE < 1.5) return A;
      if (vivos <= 3) return peorE < 3.0 ? A : null;
      wt[peor] = 0;
    }
    double[] A = afin(kx, ky, cx, cy, wt, n);
    return A;
  }

  private double muestraImg(double x, double y) {
    if (x < 0 || y < 0 || x > W - 1.001 || y > W - 1.001) return 0;
    int xi = (int) x;
    int yi = (int) y;
    double fx = x - xi;
    double fy = y - yi;
    int o = yi * W + xi;
    return (img[o] * (1 - fx) + img[o + 1] * fx) * (1 - fy)
        + (img[o + W] * (1 - fx) + img[o + W + 1] * fx) * fy;
  }

  /** Pico de la correlación con precisión subpíxel. Devuelve {dx, dy, psr}. */
  private double[] pico(double[] c) {
    int bi = 0;
    double bv = -1e30;
    for (int i = 0; i < N * N; i++)
      if (c[i] > bv) {
        bv = c[i];
        bi = i;
      }
    int px = bi % N;
    int py = bi / N;
    // psr: pico contra la superficie lejos del pico
    double s = 0;
    double s2 = 0;
    int cnt = 0;
    for (int j = 0; j < N; j++)
      for (int i = 0; i < N; i++) {
        int ddx = Math.abs(i - px);
        int ddy = Math.abs(j - py);
        ddx = Math.min(ddx, N - ddx);
        ddy = Math.min(ddy, N - ddy);
        if (ddx <= 3 && ddy <= 3) continue;
        double v = c[j * N + i];
        s += v;
        s2 += v * v;
        cnt++;
      }
    double m = s / cnt;
    double sd = Math.sqrt(Math.max(1e-18, s2 / cnt - m * m));
    double psr = (bv - m) / sd;
    double l = c[py * N + (px + N - 1) % N];
    double r = c[py * N + (px + 1) % N];
    double u = c[((py + N - 1) % N) * N + px];
    double d = c[((py + 1) % N) * N + px];
    double ox = 0.5 * (l - r) / (l - 2 * bv + r);
    double oy = 0.5 * (u - d) / (u - 2 * bv + d);
    if (!Double.isFinite(ox) || Math.abs(ox) > 1) ox = 0;
    if (!Double.isFinite(oy) || Math.abs(oy) > 1) oy = 0;
    double dx = px + ox;
    double dy = py + oy;
    if (dx > N / 2) dx -= N;
    if (dy > N / 2) dy -= N;
    return new double[] {dx, dy, psr};
  }

  /** Ajuste afín ponderado (x,y) -> (u,v). */
  private static double[] afin(double[] x, double[] y, double[] u, double[] v, double[] w, int n) {
    double[] M = new double[9];
    double[] bu = new double[3];
    double[] bv = new double[3];
    for (int i = 0; i < n; i++) {
      if (w[i] <= 0) continue;
      double[] a = {x[i] - 128, y[i] - 128, 1};
      for (int r = 0; r < 3; r++) {
        for (int c = 0; c < 3; c++) M[r * 3 + c] += w[i] * a[r] * a[c];
        bu[r] += w[i] * a[r] * (u[i] - 128);
        bv[r] += w[i] * a[r] * (v[i] - 128);
      }
    }
    double[] Mi = inv3(M);
    if (Mi == null) return null;
    double[] pu = mulv(Mi, bu);
    double[] pv = mulv(Mi, bv);
    // en coordenadas centradas -> píxeles de trabajo
    double[] A = {pu[0], pu[1], pu[2], pv[0], pv[1], pv[2], 0, 0, 1};
    double[] T = {1, 0, 128, 0, 1, 128, 0, 0, 1};
    double[] Ti = {1, 0, -128, 0, 1, -128, 0, 0, 1};
    return mul3(mul3(T, A), Ti);
  }

  /**
   * Homografía del plano G = K (R + t n^T / d) K^-1 (keyframe -> actual). Con el plano del keyframe
   * conocido se recupera R y t de forma cerrada. Devuelve {R, t} (actual <- keyframe).
   */
  private double[][] descomponer(double[] G, double[] Rck) {
    // plano en coordenadas de la cámara del keyframe: n^T X = d
    double[] n = {-Rk[3], -Rk[4], -Rk[5]};
    double d = tk[1];
    if (d < 0) {
      n = neg(n);
      d = -d;
    }
    if (d < 0.01) return null;
    double[] M = mul3(mul3(Kwi, G), Kw);
    double[] a0 = Math.abs(n[0]) < 0.9 ? new double[] {1, 0, 0} : new double[] {0, 1, 0};
    double[] e1 = norm(cross(n, a0));
    double[] e2 = cross(n, e1);
    double[] a = mulv(M, e1);
    double[] b = mulv(M, e2);
    if (Rck != null) {
      // giro conocido: solo se despejan la escala y la traslación (4 incógnitas)
      double sc = 0.5 * (dot(a, mulv(Rck, e1)) + dot(b, mulv(Rck, e2)));
      if (sc < 1e-6) return null;
      double[] tt = scale(sub(scale(mulv(M, n), 1 / sc), mulv(Rck, n)), d);
      for (double v : tt) if (!Double.isFinite(v)) return null;
      if (len(tt) > 0.5) return null;
      return new double[][] {Rck.clone(), tt};
    }
    double s = 0.5 * (len(a) + len(b));
    if (s < 1e-6) return null;
    a = scale(a, 1 / s);
    b = scale(b, 1 / s);
    double[] Mn = scale(mulv(M, n), 1 / s);
    double[] r1 = norm(a);
    double[] r2 = norm(sub(b, scale(r1, dot(r1, b))));
    double[] r3 = cross(r1, r2);
    // R = [r1 r2 r3] [e1 e2 n]^T
    double[] Rr = new double[9];
    for (int i = 0; i < 3; i++)
      for (int j = 0; j < 3; j++) Rr[i * 3 + j] = r1[i] * e1[j] + r2[i] * e2[j] + r3[i] * n[j];
    double[] tt = scale(sub(Mn, mulv(Rr, n)), d);
    for (double v : tt) if (!Double.isFinite(v)) return null;
    if (len(tt) > 0.5) return null;
    return new double[][] {Rr, tt};
  }

  /**
   * Relocalización tras un tirón: correlación de fase en una ventana grande (128 px, resolución
   * completa para no perder la fibra del papel), donde haya menos mano. Devuelve el desplazamiento a
   * aplicar a la predicción (G = Gp o T(+delta)), o null.
   */
  private double[] recuperar(double[] Gp) {
    double[] r = recuperarCompleta(Gp);
    if (r != null) return r;
    double[][] cand = {{128, 128}, {96, 96}, {160, 96}, {96, 160}, {160, 160}};
    for (double[] c : cand) {
      if (manoEnVentana(null, c[0], c[1], NG) > 0.35 || manoEnVentana(Gp, c[0], c[1], NG) > 0.35) continue;
      double[] kr = new double[NG * NG];
      double[] ki = new double[NG * NG];
      for (int j = 0; j < NG; j++)
        for (int i = 0; i < NG; i++) {
          double px = c[0] - NG / 2 + i;
          double py = c[1] - NG / 2 + j;
          kr[j * NG + i] = muestra(imgKey, px, py) * ventanaG[j * NG + i];
          double[] q = aplicar(Gp, px, py);
          gRe[j * NG + i] = muestra(img, q[0], q[1]) * ventanaG[j * NG + i];
          gIm[j * NG + i] = 0;
        }
      fftN(kr, ki, NG, gx, gy, false);
      fftN(gRe, gIm, NG, gx, gy, false);
      for (int i = 0; i < NG * NG; i++) {
        double ar = gRe[i] * kr[i] + gIm[i] * ki[i];
        double ai = gIm[i] * kr[i] - gRe[i] * ki[i];
        double m = Math.pow(ar * ar + ai * ai, 0.5 * expSpec) + 1e-9;
        gRe[i] = ar / m;
        gIm[i] = ai / m;
      }
      fftN(gRe, gIm, NG, gx, gy, true);
      double[] pk = picoN(gRe, NG);
      if (pk[2] < 10) return null;
      // contenido actual desplazado +delta: Gp(p) = G(p - delta)  =>  G = Gp o T(+delta)
      return new double[] {pk[0], pk[1]};
    }
    return null;
  }

  private double[] cRe, cIm, kRe, kIm, ventanaC, cbx, cby;

  /** Toda la imagen (256x256): alcanza desplazamientos de hasta ~60 px. La mano ya está en cero. */
  private double[] recuperarCompleta(double[] Gp) {
    if (cRe == null) {
      cRe = new double[W * W];
      cIm = new double[W * W];
      kRe = new double[W * W];
      kIm = new double[W * W];
      ventanaC = hann(W);
      cbx = new double[W];
      cby = new double[W];
    }
    for (int j = 0; j < W; j++)
      for (int i = 0; i < W; i++) {
        int o = j * W + i;
        kRe[o] = imgKey[o] * ventanaC[o];
        kIm[o] = 0;
        double[] q = aplicar(Gp, i, j);
        cRe[o] = muestra(img, q[0], q[1]) * ventanaC[o];
        cIm[o] = 0;
      }
    fftN(kRe, kIm, W, cbx, cby, false);
    fftN(cRe, cIm, W, cbx, cby, false);
    for (int i = 0; i < W * W; i++) {
      double ar = cRe[i] * kRe[i] + cIm[i] * kIm[i];
      double ai = cIm[i] * kRe[i] - cRe[i] * kIm[i];
      double m = Math.pow(ar * ar + ai * ai, 0.5 * expSpec) + 1e-9;
      cRe[i] = ar / m;
      cIm[i] = ai / m;
    }
    fftN(cRe, cIm, W, cbx, cby, true);
    double[] pk = picoN(cRe, W);
    if (pk[2] < 12 || Math.hypot(pk[0], pk[1]) > 90) return null;
    return new double[] {pk[0], pk[1]};
  }

  private double manoEnVentana(double[] Gp, double px, double py, int n) {
    int m = 0, c = 0;
    for (int j = -n / 2; j < n / 2; j += 8)
      for (int i = -n / 2; i < n / 2; i += 8) {
        double[] q = Gp == null ? new double[] {px + i, py + j} : aplicar(Gp, px + i, py + j);
        int xi = (int) Math.round(q[0]), yi = (int) Math.round(q[1]);
        c++;
        if (xi < 0 || yi < 0 || xi >= W || yi >= W || masc[yi * W + xi] != 0) m++;
      }
    return (double) m / c;
  }

  private static double muestra(float[] im, double x, double y) {
    if (x < 0 || y < 0 || x > W - 1.001 || y > W - 1.001) return 0;
    int xi = (int) x, yi = (int) y;
    double fx = x - xi, fy = y - yi;
    int o = yi * W + xi;
    return (im[o] * (1 - fx) + im[o + 1] * fx) * (1 - fy) + (im[o + W] * (1 - fx) + im[o + W + 1] * fx) * fy;
  }

  /** Traslación t (cur <- key) que mejor reproduce G dado el giro conocido. */
  private double[] traslacionDesdeG(double[] G, double[] Rck, double[] pl) {
    double[] n = {pl[0], pl[1], pl[2]};
    double d = pl[3];
    double[] M = mul3(mul3(Kwi, G), Kw);
    double[] a0 = Math.abs(n[0]) < 0.9 ? new double[] {1, 0, 0} : new double[] {0, 1, 0};
    double[] e1 = norm(cross(n, a0));
    double[] e2 = cross(n, e1);
    double sc = 0.5 * (dot(mulv(M, e1), mulv(Rck, e1)) + dot(mulv(M, e2), mulv(Rck, e2)));
    if (sc < 1e-6) return null;
    double[] tt = scale(sub(scale(mulv(M, n), 1 / sc), mulv(Rck, n)), d);
    for (double v : tt) if (!Double.isFinite(v)) return null;
    return tt;
  }

  /**
   * Re-enganche: compara la imagen actual con la última referencia buena suponiendo que el cel está
   * cerca de donde la tomó. Si los parches cuadran con buena calidad, se adopta esa posición.
   */
  private boolean relocalizar(boolean conGiro) {
    // giro actual respecto a la referencia (del giroscopio); la traslación se busca en la imagen
    double[] Rck = conGiro ? mul3(trans3(R), Rk) : ident3();
    double[] Gp = homografia(Rck, new double[] {0, 0, 0});
    double[] dg = recuperarCompleta(Gp);
    if (dg == null) return false;
    Gp = mul3(Gp, new double[] {1, 0, dg[0], 0, 1, dg[1], 0, 0, 1});
    double[] t0 = traslacionDesdeG(Gp, Rck, planoKey());
    if (t0 == null) return false;
    double[] G = medir(Gp);
    if (G == null || parchesBuenos < 5 || psrMedio < 15) return false;
    double[][] rt = conGiro ? refinar(t0, Rck) : new double[][] {Rck, t0};
    if (rt == null) return false;
    double[] Dr = trans3(rt[0]);
    double[] Dt = neg(mulv(Dr, rt[1]));
    double[] Rn = mul3(Rk, Dr);
    double[] tn = add(mulv(Rk, Dt), tk);
    ortonormalizar(Rn);
    System.arraycopy(Rn, 0, R, 0, 9);
    System.arraycopy(tn, 0, t, 0, 3);
    reKey = false;
    return true;
  }

  /** Plano del keyframe en su cámara: {n(3), d}. */
  private double[] planoKey() {
    double[] n = {-Rk[3], -Rk[4], -Rk[5]};
    double d = tk[1];
    if (d < 0) {
      n = neg(n);
      d = -d;
    }
    return new double[] {n[0], n[1], n[2], d};
  }

  /** Homografía del plano G = K (R + t n^T / d) K^-1 en píxeles de trabajo. */
  private double[] homografia(double[] Rr, double[] tt) {
    double[] pl = planoKey();
    double[] A = Rr.clone();
    for (int i = 0; i < 3; i++)
      for (int j = 0; j < 3; j++) A[i * 3 + j] += tt[i] * pl[j] / pl[3];
    double[] G = mul3(mul3(Kw, A), Kwi);
    double s = G[8];
    for (int i = 0; i < 9; i++) G[i] /= s;
    return G;
  }

  /**
   * Ajuste fino con perspectiva exacta: con el giro del giroscopio conocido, solo quedan 4
   * incógnitas: la traslación (3) y un pequeño giro psi alrededor del eje óptico (que la imagen sí
   * mide bien). Gauss-Newton con descarte de parches que no cuadran. Parte P del lazo de rumbo:
   * psi corrige el giro de este cuadro; parte I: su cambio alimenta el sesgo aprendido.
   */
  private double[][] refinar(double[] t0, double[] Rck) {
    double[] p = {t0[0], t0[1], t0[2], 0};
    boolean[] usar = new boolean[mn];
    int vivos = 0;
    for (int i = 0; i < mn; i++) {
      usar[i] = mw[i] > 0;
      if (usar[i]) vivos++;
    }
    if (vivos < 3) return null;
    for (int ronda = 0; ronda < 3; ronda++) {
      for (int it = 0; it < 4; it++) {
        double[] JtJ = new double[16];
        double[] Jtr = new double[4];
        double[][] r0 = residuos(p, Rck);
        for (int k = 0; k < 4; k++) {
          double[] q = p.clone();
          double h = k < 3 ? 1e-5 : 1e-4;
          q[k] += h;
          double[][] r1 = residuos(q, Rck);
          for (int i = 0; i < mn; i++) {
            if (!usar[i]) continue;
            for (int c = 0; c < 2; c++) {
              double jk = (r1[i][c] - r0[i][c]) / h;
              Jtr[k] += mw[i] * jk * r0[i][c];
              // se acumula J^T J por columnas: se rellena abajo
              r1[i][c] = jk;
            }
          }
          jac[k] = r1;
        }
        for (int a = 0; a < 4; a++)
          for (int b = 0; b < 4; b++) {
            double sum = 0;
            for (int i = 0; i < mn; i++)
              if (usar[i]) sum += mw[i] * (jac[a][i][0] * jac[b][i][0] + jac[a][i][1] * jac[b][i][1]);
            JtJ[a * 4 + b] = sum + (a == b ? 1e-9 : 0);
          }
        double[] dp = resolver4(JtJ, Jtr);
        if (dp == null) return null;
        for (int k = 0; k < 4; k++) p[k] -= dp[k];
      }
      // descarta el parche que peor cuadra si se pasa de 1.2 px
      double[][] r = residuos(p, Rck);
      int peor = -1;
      double pe = 0;
      for (int i = 0; i < mn; i++) {
        if (!usar[i]) continue;
        double e = Math.hypot(r[i][0], r[i][1]);
        if (e > pe) {
          pe = e;
          peor = i;
        }
      }
      if (pe < 1.2) break;
      if (vivos <= 3) return pe < 2.5 ? resultado(p, Rck) : null;
      usar[peor] = false;
      vivos--;
    }
    return resultado(p, Rck);
  }

  private final double[][][] jac = new double[4][][];

  private double[][] resultado(double[] p, double[] Rck) {
    double psi = p[3];
    if (Math.abs(psi) > Math.toRadians(8)) return null;
    // parte I: el cambio de psi entre cuadros seguidos es deriva del giroscopio
    if (psiValido) sesgoZ += kiRumbo * (-(psi - psiAnterior));
    sesgoZ = Math.max(-0.01, Math.min(0.01, sesgoZ));
    psiAnterior = psi;
    psiValido = true;
    double[] Rm = mul3(exp3(new double[] {0, 0, psi}), Rck);
    double[] tt = {p[0], p[1], p[2]};
    if (len(tt) > 0.5) return null;
    return new double[][] {Rm, tt};
  }

  private double[][] residuos(double[] p, double[] Rck) {
    double[] Rm = mul3(exp3(new double[] {0, 0, p[3]}), Rck);
    double[] G = homografia(Rm, new double[] {p[0], p[1], p[2]});
    double[][] r = new double[mn][2];
    for (int i = 0; i < mn; i++) {
      double[] q = aplicar(G, mkx[i], mky[i]);
      r[i][0] = q[0] - mcx[i];
      r[i][1] = q[1] - mcy[i];
    }
    return r;
  }

  private static double[] resolver4(double[] A, double[] b) {
    double[][] M = new double[4][5];
    for (int i = 0; i < 4; i++) {
      for (int j = 0; j < 4; j++) M[i][j] = A[i * 4 + j];
      M[i][4] = b[i];
    }
    for (int c = 0; c < 4; c++) {
      int pv = c;
      for (int r = c + 1; r < 4; r++) if (Math.abs(M[r][c]) > Math.abs(M[pv][c])) pv = r;
      double[] tmp = M[c];
      M[c] = M[pv];
      M[pv] = tmp;
      if (Math.abs(M[c][c]) < 1e-18) return null;
      for (int r = 0; r < 4; r++) {
        if (r == c) continue;
        double f = M[r][c] / M[c][c];
        for (int k = c; k < 5; k++) M[r][k] -= f * M[c][k];
      }
    }
    return new double[] {M[0][4] / M[0][0], M[1][4] / M[1][1], M[2][4] / M[2][2], M[3][4] / M[3][3]};
  }

  // ---------------- FFT ----------------

  private static void fftN(double[] re, double[] im, int n, double[] bx, double[] by, boolean inv) {
    for (int j = 0; j < n; j++) {
      for (int i = 0; i < n; i++) {
        bx[i] = re[j * n + i];
        by[i] = im[j * n + i];
      }
      fft1(bx, by, inv);
      for (int i = 0; i < n; i++) {
        re[j * n + i] = bx[i];
        im[j * n + i] = by[i];
      }
    }
    for (int i = 0; i < n; i++) {
      for (int j = 0; j < n; j++) {
        bx[j] = re[j * n + i];
        by[j] = im[j * n + i];
      }
      fft1(bx, by, inv);
      for (int j = 0; j < n; j++) {
        re[j * n + i] = bx[j];
        im[j * n + i] = by[j];
      }
    }
  }

  /** Pico de una superficie de correlación n x n: {dx, dy, psr}. */
  private static double[] picoN(double[] c, int n) {
    int bi = 0;
    double bv = -1e30;
    for (int i = 0; i < n * n; i++)
      if (c[i] > bv) {
        bv = c[i];
        bi = i;
      }
    int px = bi % n;
    int py = bi / n;
    double s = 0, s2 = 0;
    int cnt = 0;
    for (int j = 0; j < n; j++)
      for (int i = 0; i < n; i++) {
        int ddx = Math.abs(i - px), ddy = Math.abs(j - py);
        ddx = Math.min(ddx, n - ddx);
        ddy = Math.min(ddy, n - ddy);
        if (ddx <= 3 && ddy <= 3) continue;
        double v = c[j * n + i];
        s += v;
        s2 += v * v;
        cnt++;
      }
    double m = s / cnt;
    double sd = Math.sqrt(Math.max(1e-18, s2 / cnt - m * m));
    double l = c[py * n + (px + n - 1) % n], r = c[py * n + (px + 1) % n];
    double u = c[((py + n - 1) % n) * n + px], d = c[((py + 1) % n) * n + px];
    double ox = 0.5 * (l - r) / (l - 2 * bv + r);
    double oy = 0.5 * (u - d) / (u - 2 * bv + d);
    if (!Double.isFinite(ox) || Math.abs(ox) > 1) ox = 0;
    if (!Double.isFinite(oy) || Math.abs(oy) > 1) oy = 0;
    double dx = px + ox, dy = py + oy;
    if (dx > n / 2) dx -= n;
    if (dy > n / 2) dy -= n;
    return new double[] {dx, dy, (bv - m) / sd};
  }

  private void fft2(double[] re, double[] im, boolean inversa) {
    for (int j = 0; j < N; j++) {
      for (int i = 0; i < N; i++) {
        fx[i] = re[j * N + i];
        fy[i] = im[j * N + i];
      }
      fft1(fx, fy, inversa);
      for (int i = 0; i < N; i++) {
        re[j * N + i] = fx[i];
        im[j * N + i] = fy[i];
      }
    }
    for (int i = 0; i < N; i++) {
      for (int j = 0; j < N; j++) {
        fx[j] = re[j * N + i];
        fy[j] = im[j * N + i];
      }
      fft1(fx, fy, inversa);
      for (int j = 0; j < N; j++) {
        re[j * N + i] = fx[j];
        im[j * N + i] = fy[j];
      }
    }
  }

  private static void fft1(double[] re, double[] im, boolean inversa) {
    int n = re.length;
    for (int i = 1, j = 0; i < n; i++) {
      int bit = n >> 1;
      for (; (j & bit) != 0; bit >>= 1) j ^= bit;
      j ^= bit;
      if (i < j) {
        double tr = re[i];
        re[i] = re[j];
        re[j] = tr;
        double ti = im[i];
        im[i] = im[j];
        im[j] = ti;
      }
    }
    for (int len = 2; len <= n; len <<= 1) {
      double ang = 2 * Math.PI / len * (inversa ? 1 : -1);
      double wr = Math.cos(ang);
      double wi = Math.sin(ang);
      for (int i = 0; i < n; i += len) {
        double cr = 1;
        double ci = 0;
        for (int k = 0; k < len / 2; k++) {
          int a = i + k;
          int b = i + k + len / 2;
          double xr = re[b] * cr - im[b] * ci;
          double xi = re[b] * ci + im[b] * cr;
          re[b] = re[a] - xr;
          im[b] = im[a] - xi;
          re[a] += xr;
          im[a] += xi;
          double nr = cr * wr - ci * wi;
          ci = cr * wi + ci * wr;
          cr = nr;
        }
      }
    }
  }

  private static double[] hann(int n) {
    double[] w = new double[n * n];
    for (int j = 0; j < n; j++)
      for (int i = 0; i < n; i++)
        w[j * n + i] =
            (0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / n))
                * (0.5 - 0.5 * Math.cos(2 * Math.PI * (j + 0.5) / n));
    return w;
  }

  // ---------------- álgebra 3x3 ----------------

  static double[] ident3() {
    return new double[] {1, 0, 0, 0, 1, 0, 0, 0, 1};
  }

  static double[] mul3(double[] a, double[] b) {
    double[] c = new double[9];
    for (int i = 0; i < 3; i++)
      for (int j = 0; j < 3; j++)
        c[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j];
    return c;
  }

  static double[] mulv(double[] a, double[] v) {
    return new double[] {
      a[0] * v[0] + a[1] * v[1] + a[2] * v[2],
      a[3] * v[0] + a[4] * v[1] + a[5] * v[2],
      a[6] * v[0] + a[7] * v[1] + a[8] * v[2]
    };
  }

  static double[] trans3(double[] a) {
    return new double[] {a[0], a[3], a[6], a[1], a[4], a[7], a[2], a[5], a[8]};
  }

  static double[] inv3(double[] m) {
    double a = m[0], b = m[1], c = m[2], d = m[3], e = m[4], f = m[5], g = m[6], h = m[7], i = m[8];
    double A = e * i - f * h, B = f * g - d * i, C = d * h - e * g;
    double det = a * A + b * B + c * C;
    if (Math.abs(det) < 1e-15) return null;
    return new double[] {
      A / det, (c * h - b * i) / det, (b * f - c * e) / det,
      B / det, (a * i - c * g) / det, (c * d - a * f) / det,
      C / det, (b * g - a * h) / det, (a * e - b * d) / det
    };
  }

  static double[] aplicar(double[] H, double x, double y) {
    double w = H[6] * x + H[7] * y + H[8];
    return new double[] {(H[0] * x + H[1] * y + H[2]) / w, (H[3] * x + H[4] * y + H[5]) / w};
  }

  static double[] add(double[] a, double[] b) {
    return new double[] {a[0] + b[0], a[1] + b[1], a[2] + b[2]};
  }

  static double[] sub(double[] a, double[] b) {
    return new double[] {a[0] - b[0], a[1] - b[1], a[2] - b[2]};
  }

  static double[] neg(double[] a) {
    return new double[] {-a[0], -a[1], -a[2]};
  }

  static double[] scale(double[] a, double s) {
    return new double[] {a[0] * s, a[1] * s, a[2] * s};
  }

  static double sq(double v) {
    return v * v;
  }

  /** Falso si la autoverificación detectó que el ratón óptico no cuadra con ARCore. */
  public boolean confiable() {
    return muestrasVerif < 20 || errOptico < 0.015;
  }

  static double dot(double[] a, double[] b) {
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  }

  static double len(double[] a) {
    return Math.sqrt(dot(a, a));
  }

  static double[] norm(double[] a) {
    return scale(a, 1 / len(a));
  }

  static double[] cross(double[] a, double[] b) {
    return new double[] {
      a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]
    };
  }

  /** Logaritmo de una rotación: vector eje*ángulo. */
  static double[] log3(double[] r) {
    double c = Math.max(-1, Math.min(1, (r[0] + r[4] + r[8] - 1) / 2));
    double th = Math.acos(c);
    double[] v = {r[7] - r[5], r[2] - r[6], r[3] - r[1]};
    if (th < 1e-6) return scale(v, 0.5);
    double s = Math.sin(th);
    if (s < 1e-6) return new double[] {0, 0, 0};
    return scale(v, th / (2 * s));
  }

  /** Exponencial: vector eje*ángulo -> rotación (Rodrigues). */
  static double[] exp3(double[] w) {
    double th = len(w);
    if (th < 1e-9) return ident3();
    double[] k = scale(w, 1 / th);
    double c = Math.cos(th);
    double s = Math.sin(th);
    double v = 1 - c;
    return new double[] {
      c + k[0] * k[0] * v, k[0] * k[1] * v - k[2] * s, k[0] * k[2] * v + k[1] * s,
      k[1] * k[0] * v + k[2] * s, c + k[1] * k[1] * v, k[1] * k[2] * v - k[0] * s,
      k[2] * k[0] * v - k[1] * s, k[2] * k[1] * v + k[0] * s, c + k[2] * k[2] * v
    };
  }

  static void ortonormalizar(double[] r) {
    double[] x = norm(new double[] {r[0], r[3], r[6]});
    double[] y = new double[] {r[1], r[4], r[7]};
    y = norm(sub(y, scale(x, dot(x, y))));
    double[] z = cross(x, y);
    r[0] = x[0]; r[3] = x[1]; r[6] = x[2];
    r[1] = y[0]; r[4] = y[1]; r[7] = y[2];
    r[2] = z[0]; r[5] = z[1]; r[8] = z[2];
  }
}
