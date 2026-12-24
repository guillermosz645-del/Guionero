package com.guillermo.calcadorar;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Rastreo por marcas sobre la hoja (cruces de lápiz, puntos, pedazos de tape, los propios trazos).
 *
 * <p>Idea (como PTAM/ORB-SLAM, pero sabiendo que todo está en un plano):
 *
 * <ol>
 *   <li>Mapa: cada marca es un punto (x, z) del plano de la hoja con un parche de cómo se ve "desde
 *       arriba" (rectificado), en metros sobre el papel, no en píxeles.
 *   <li>Cada cuadro se predice la pose; con ella se "aplana" la imagen alrededor de cada marca (se
 *       muestrea en coordenadas del papel) y se busca el parche por correlación normalizada. Como la
 *       comparación es en el papel y no en la imagen, sirve igual mirando de frente que muy inclinado,
 *       girado o de cerca.
 *   <li>Con las marcas encontradas se calcula la pose de 6 grados de libertad (mínimos cuadrados
 *       robustos), con un empuje suave hacia la predicción (giroscopio/ARCore).
 *   <li>Cuando la pose es confiable se agregan marcas nuevas (esquinas fuertes dentro de la hoja).
 *       Entran "a prueba": solo cuentan cuando se confirmaron en varios cuadros (así no se cuelan la
 *       mano o el lápiz, que no están en el plano).
 * </ol>
 *
 * Java puro (sin Android) para probarlo fuera del celular. Convenciones de Geo: T_PC = cámara (visión)
 * en el marco de la hoja (plano y = 0).
 */
public final class RastreoMarcas {
  /** Lado del parche (muestras). */
  static final int PS = 16;
  static final int MAXM = 160;
  /** Confirmaciones para que una marca a prueba cuente en la pose. */
  static final int CONFIRMAR = 3;
  /** Marcas que se buscan como máximo por cuadro (tiempo). */
  static int MAX_INTENTOS = Integer.getInteger("calc.intentos", 28);
  /** Reparte las marcas buscadas por toda la imagen (rejilla) en vez de tomarlas en orden del mapa. */
  static boolean REPARTIR = !Boolean.getBoolean("calc.sinrepartir");
  static final int RX = 4, RY = 3;

  static final class Marca {
    double x;
    double z;
    /** Metros del papel por muestra del parche. */
    double s;
    final float[] parche = new float[PS * PS];
    int vistas;
    int fallas;
    int intentos;
    boolean fija;
    /** Posición de la cámara (marco de la hoja) cuando se creó: para exigir paralaje al confirmar. */
    double c0x;
    double c0y;
    double c0z;
    /** Cuántas veces se ha afinado su posición. */
    int afinada;
    // medición del cuadro actual
    boolean intentada;
    boolean medida;
    double mu;
    double mv;
    double ncc;
  }

  final ArrayList<Marca> mapa = new ArrayList<>();

  // ---- pirámide de la imagen actual (0: completa, 1: mitad, 2: cuarto) ----
  private final float[][] niv = new float[3][];
  private final int[] nw = new int[3];
  private final int[] nh = new int[3];
  private double fx;
  private double fy;
  private double cx;
  private double cy;

  // ---- resultado del último cuadro ----
  /** Cuánto debe moverse la cámara (m) antes de confirmar una marca. Probado: exigir paralaje retrasa
   * las marcas nuevas justo al acercarse (empeora); lo de fuera del papel ya lo saca el ajuste robusto
   * en cuanto la cámara se mueve. Se deja en 0. */
  static final double BASE_CONFIRMAR = 0.0;
  /** Marcas (confirmadas) encontradas y usadas en la pose. */
  public int usadas;
  /** Marcas confirmadas que deberían verse. */
  public int esperadas;
  public double rms;
  public double ms;
  public int agregadas;
  /** Fracción de las celdas de una rejilla 4x3 de la imagen que tienen una marca encontrada. */
  public double cobertura;

  public void reiniciar() {
    mapa.clear();
    usadas = 0;
    esperadas = 0;
  }

  /** La hoja resultó f veces más grande: el mapa escala con ella. */
  public void escalar(double f) {
    for (Marca m : mapa) {
      m.x *= f;
      m.z *= f;
      m.s *= f;
    }
  }

  public int confirmadas() {
    int n = 0;
    for (Marca m : mapa) if (m.fija) n++;
    return n;
  }

  public int total() {
    return mapa.size();
  }

  // =====================================================================================
  // Imagen
  // =====================================================================================

  /** Carga la imagen (luminancia) y arma la pirámide. */
  public void imagen(byte[] y, int w, int h, int stride, double fx, double fy, double cx, double cy) {
    this.fx = fx;
    this.fy = fy;
    this.cx = cx;
    this.cy = cy;
    if (niv[0] == null || nw[0] != w || nh[0] != h) {
      nw[0] = w;
      nh[0] = h;
      for (int l = 1; l < 3; l++) {
        nw[l] = nw[l - 1] / 2;
        nh[l] = nh[l - 1] / 2;
      }
      for (int l = 0; l < 3; l++) niv[l] = new float[nw[l] * nh[l]];
    }
    float[] a = niv[0];
    for (int j = 0; j < h; j++) {
      int o = j * stride;
      int d = j * w;
      for (int i = 0; i < w; i++) a[d + i] = y[o + i] & 0xff;
    }
    for (int l = 1; l < 3; l++) {
      float[] s = niv[l - 1];
      float[] t = niv[l];
      int ws = nw[l - 1];
      for (int j = 0; j < nh[l]; j++)
        for (int i = 0; i < nw[l]; i++) {
          int o = 2 * j * ws + 2 * i;
          t[j * nw[l] + i] = 0.25f * (s[o] + s[o + 1] + s[o + ws] + s[o + ws + 1]);
        }
    }
  }

  /** Luminancia bilineal en el nivel l, con coordenadas del nivel 0. NaN fuera. */
  private double muestra(int l, double u, double v) {
    double x = l == 0 ? u : (u - (1 << l) * 0.5 + 0.5) / (1 << l);
    double y = l == 0 ? v : (v - (1 << l) * 0.5 + 0.5) / (1 << l);
    int w = nw[l];
    int h = nh[l];
    if (!(x >= 0 && y >= 0 && x < w - 1 && y < h - 1)) return Double.NaN;
    int xi = (int) x;
    int yi = (int) y;
    double ax = x - xi;
    double ay = y - yi;
    float[] I = niv[l];
    int o = yi * w + xi;
    return (I[o] * (1 - ax) + I[o + 1] * ax) * (1 - ay) + (I[o + w] * (1 - ax) + I[o + w + 1] * ax) * ay;
  }

  // =====================================================================================
  // Proyección
  // =====================================================================================

  /** Punto del plano (x, 0, z) a la imagen con T_CP. false si queda detrás. */
  private boolean proyectar(double[] T, double x, double z, double[] out) {
    double X = T[0] * x + T[2] * z + T[9];
    double Y = T[3] * x + T[5] * z + T[10];
    double Z = T[6] * x + T[8] * z + T[11];
    if (Z < 0.01) return false;
    out[0] = fx * X / Z + cx;
    out[1] = fy * Y / Z + cy;
    return true;
  }

  /** Píxeles de imagen por metro del papel alrededor de (x, z) (escala de área). */
  private double escalaLocal(double[] T, double x, double z) {
    double[] a = new double[2];
    double[] b = new double[2];
    double[] c = new double[2];
    double e = 0.002;
    if (!proyectar(T, x, z, a) || !proyectar(T, x + e, z, b) || !proyectar(T, x, z + e, c)) return 0;
    double det = Math.abs((b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]));
    return Math.sqrt(det) / e;
  }

  // =====================================================================================
  // Seguimiento
  // =====================================================================================

  /**
   * Busca las marcas con la pose predicha y calcula la pose.
   *
   * @param pred pose predicha T_PC
   * @param radioPx cuánto puede estar desviada la predicción (píxeles)
   * @return la pose T_PC medida con las marcas, o null si no hubo suficientes
   */
  public double[] seguir(double[] pred, double radioPx) {
    return seguir(pred, radioPx, 1);
  }

  /**
   * @param pesoPrior cuánto pesa la predicción (1 = suave; mayor cuando la predicción es una medición
   *     buena, por ejemplo las orillas de la hoja: así orillas y marcas se combinan)
   */
  public double[] seguir(double[] pred, double radioPx, double pesoPrior) {
    long t0 = System.nanoTime();
    double[] Tcp = Geo.inversa(pred);
    usadas = 0;
    esperadas = 0;
    rms = 0;
    double[] p = new double[2];
    int nm = 0;
    double[] mx = new double[mapa.size()];
    double[] mz = new double[mapa.size()];
    double[] mu = new double[mapa.size()];
    double[] mv = new double[mapa.size()];
    for (Marca m : mapa) {
      m.medida = false;
      m.intentada = false;
    }
    // candidatas: las que caen en la imagen a un tamaño utilizable, confirmadas primero; luego se
    // toman por turnos de cada celda de una rejilla para que queden repartidas (mejor geometría)
    ArrayList<Marca> cand = new ArrayList<>();
    ArrayList<Integer> celda = new ArrayList<>();
    for (int pasada = 0; pasada < 2; pasada++) {
      ArrayList<ArrayList<Marca>> cel = new ArrayList<>();
      for (int c = 0; c < RX * RY; c++) cel.add(new ArrayList<>());
      for (Marca m : mapa) {
        if ((pasada == 0) != m.fija) continue;
        if (!proyectar(Tcp, m.x, m.z, p)) continue;
        double mg = 0.02 * nw[0];
        if (p[0] < mg || p[1] < mg || p[0] > nw[0] - mg || p[1] > nh[0] - mg) continue;
        double f = escalaLocal(Tcp, m.x, m.z) * m.s; // píxeles por muestra del parche
        if (f < 0.35) continue; // demasiado chica a esta distancia
        int c = REPARTIR ? Math.min(RX - 1, (int) (p[0] * RX / nw[0])) + RX * Math.min(RY - 1, (int) (p[1] * RY / nh[0])) : 0;
        cel.get(c).add(m);
      }
      boolean quedan = true;
      for (int k = 0; quedan; k++) {
        quedan = false;
        for (int c = 0; c < RX * RY; c++)
          if (k < cel.get(c).size()) {
            cand.add(cel.get(c).get(k));
            celda.add(c);
            quedan = true;
          }
      }
    }
    boolean[] conMarca = new boolean[RX * RY];
    int intentos = 0;
    for (int i = 0; i < cand.size() && intentos < MAX_INTENTOS; i++) {
      Marca m = cand.get(i);
      if (!proyectar(Tcp, m.x, m.z, p)) continue;
      double f = escalaLocal(Tcp, m.x, m.z) * m.s;
      if (m.fija) esperadas++;
      m.intentos++;
      m.intentada = true;
      intentos++;
      if (buscar(m, Tcp, f, radioPx)) {
        m.medida = true;
        int c = Math.min(RX - 1, (int) (m.mu * RX / nw[0])) + RX * Math.min(RY - 1, (int) (m.mv * RY / nh[0]));
        if (c >= 0 && c < RX * RY) conMarca[c] = true;
        if (m.fija) {
          mx[nm] = m.x;
          mz[nm] = m.z;
          mu[nm] = m.mu;
          mv[nm] = m.mv;
          nm++;
        }
      }
    }
    int cc = 0;
    for (boolean b : conMarca) if (b) cc++;
    cobertura = cc / (double) (RX * RY);
    double[] res = null;
    if (nm >= 4) {
      boolean[] in = new boolean[nm];
      double[] T = poseDesdePuntos(Tcp, mx, mz, mu, mv, nm, in, pesoPrior);
      if (T != null) {
        int ni = 0;
        for (boolean b : in) if (b) ni++;
        usadas = ni;
        if (ni >= 4 && ni >= 0.5 * nm && rms < 1.6) {
          res = Geo.inversa(T);
          if (ni >= 6) afinar(T, in);
        }
      }
    }
    if (res == null) {
      // si el cuadro falló, la culpa es de la predicción, no de las marcas: no cuentan como intentos
      // (antes, perdido un rato, se iban borrando las marcas buenas: en una prueba el mapa quedó en 5)
      for (int i = 0; i < cand.size(); i++) {
        Marca m = cand.get(i);
        if (m.intentada) {
          m.intentos--;
          m.intentada = false;
        }
      }
    }
    ms = (System.nanoTime() - t0) / 1e6;
    return res;
  }

  /** Correlación del parche guardado contra la imagen "aplanada" alrededor de la predicción. */
  private boolean buscar(Marca m, double[] Tcp, double f, double radioPx) {
    int l = f <= 1.6 ? 0 : f <= 3.2 ? 1 : 2;
    int R = (int) Math.max(3, Math.min(10, Math.ceil(radioPx / f)));
    int N = PS + 2 * R;
    double c0 = (N - 1) / 2.0;
    float[] win = new float[N * N];
    double[] p = new double[2];
    for (int b = 0; b < N; b++)
      for (int a = 0; a < N; a++) {
        double x = m.x + (a - c0) * m.s;
        double z = m.z + (b - c0) * m.s;
        if (!proyectar(Tcp, x, z, p)) return false;
        double v = muestra(l, p[0], p[1]);
        if (Double.isNaN(v)) return false;
        win[b * N + a] = (float) v;
      }
    // integrales para la media y la varianza de cada ventana
    double[] S = new double[(N + 1) * (N + 1)];
    double[] S2 = new double[(N + 1) * (N + 1)];
    for (int b = 0; b < N; b++) {
      double r1 = 0;
      double r2 = 0;
      for (int a = 0; a < N; a++) {
        double v = win[b * N + a];
        r1 += v;
        r2 += v * v;
        S[(b + 1) * (N + 1) + a + 1] = S[b * (N + 1) + a + 1] + r1;
        S2[(b + 1) * (N + 1) + a + 1] = S2[b * (N + 1) + a + 1] + r2;
      }
    }
    int D = 2 * R + 1;
    double[] nc = new double[D * D];
    Arrays.fill(nc, Double.NaN);
    double mejor = -2;
    int bi = R;
    int bj = R;
    // grueso (cada 2) y luego fino alrededor del mejor
    int paso = 1; // los trazos de lápiz son finos: el pico es angosto, un paso grueso se lo salta
    for (int oy = 0; oy < D; oy += paso)
      for (int ox = 0; ox < D; ox += paso) {
        double v = ncc(m, win, S, S2, N, ox, oy);
        nc[oy * D + ox] = v;
        if (v > mejor) {
          mejor = v;
          bi = ox;
          bj = oy;
        }
      }
    if (paso > 1) {
      int ci = bi;
      int cj = bj;
      for (int oy = Math.max(0, cj - 2); oy <= Math.min(D - 1, cj + 2); oy++)
        for (int ox = Math.max(0, ci - 2); ox <= Math.min(D - 1, ci + 2); ox++) {
          if (!Double.isNaN(nc[oy * D + ox])) continue;
          double v = ncc(m, win, S, S2, N, ox, oy);
          nc[oy * D + ox] = v;
          if (v > mejor) {
            mejor = v;
            bi = ox;
            bj = oy;
          }
        }
    }
    // vecinos para el subpíxel
    for (int oy = Math.max(0, bj - 1); oy <= Math.min(D - 1, bj + 1); oy++)
      for (int ox = Math.max(0, bi - 1); ox <= Math.min(D - 1, bi + 1); ox++)
        if (Double.isNaN(nc[oy * D + ox])) nc[oy * D + ox] = ncc(m, win, S, S2, N, ox, oy);
    m.ncc = mejor;
    if (mejor < 0.72) return false;
    // ¿hay otro pico parecido lejos del mejor? (patrón repetido): ambiguo
    for (int oy = 0; oy < D; oy++)
      for (int ox = 0; ox < D; ox++)
        if (Math.abs(ox - bi) > 2 || Math.abs(oy - bj) > 2)
          if (!Double.isNaN(nc[oy * D + ox]) && nc[oy * D + ox] > mejor - 0.04 && nc[oy * D + ox] > 0.8)
            return false;
    // subpíxel por parábola
    double dx = 0;
    double dy = 0;
    if (bi > 0 && bi < D - 1) {
      double l1 = nc[bj * D + bi - 1];
      double r1 = nc[bj * D + bi + 1];
      double den = l1 - 2 * mejor + r1;
      if (den < 0) dx = Math.max(-0.5, Math.min(0.5, 0.5 * (l1 - r1) / den));
    }
    if (bj > 0 && bj < D - 1) {
      double u1 = nc[(bj - 1) * D + bi];
      double d1 = nc[(bj + 1) * D + bi];
      double den = u1 - 2 * mejor + d1;
      if (den < 0) dy = Math.max(-0.5, Math.min(0.5, 0.5 * (u1 - d1) / den));
    }
    double ox = bi + dx - R;
    double oy = bj + dy - R;
    if (!proyectar(Tcp, m.x + ox * m.s, m.z + oy * m.s, p)) return false;
    m.mu = p[0];
    m.mv = p[1];
    return true;
  }

  /** Correlación normalizada del parche contra la ventana en el desplazamiento (ox, oy). */
  private static double ncc(Marca m, float[] win, double[] S, double[] S2, int N, int ox, int oy) {
    int a0 = ox;
    int b0 = oy;
    int a1 = ox + PS;
    int b1 = oy + PS;
    double n = PS * PS;
    double s1 = S[b1 * (N + 1) + a1] - S[b0 * (N + 1) + a1] - S[b1 * (N + 1) + a0] + S[b0 * (N + 1) + a0];
    double s2 = S2[b1 * (N + 1) + a1] - S2[b0 * (N + 1) + a1] - S2[b1 * (N + 1) + a0] + S2[b0 * (N + 1) + a0];
    double var = s2 - s1 * s1 / n;
    if (var < 1e-3) return -1;
    double dot = 0;
    for (int j = 0; j < PS; j++) {
      int o = (oy + j) * N + ox;
      int q = j * PS;
      for (int i = 0; i < PS; i++) dot += m.parche[q + i] * win[o + i];
    }
    return dot / Math.sqrt(var); // el parche guardado ya tiene media 0 y norma 1
  }

  /**
   * Pose T_CP que mejor reproyecta los puntos del papel (x, z) en las posiciones medidas (u, v).
   * Robusta (primero Huber, luego Tukey) y con un empuje suave hacia la inicial.
   */
  private double[] poseDesdePuntos(double[] T0, double[] mx, double[] mz, double[] mu, double[] mv, int n, boolean[] in, double pesoPrior) {
    double[] T = T0.clone();
    double dist = Math.max(0.03, RastreoCercano.len(new double[] {T[9], T[10], T[11]}));
    double wr = pesoPrior / Math.toRadians(0.5);
    double wt = pesoPrior / (0.03 * dist);
    double[] r0 = residuos(T, T0, mx, mz, mu, mv, n, wr, wt);
    if (r0 == null) return null;
    double[] w = new double[2 * n];
    for (int it = 0; it < 8; it++) {
      int m = r0.length;
      double[] J = new double[m * 6];
      for (int k = 0; k < 6; k++) {
        double[] rk = residuos(mover(T, k, 1e-6), T0, mx, mz, mu, mv, n, wr, wt);
        if (rk == null) return null;
        for (int i = 0; i < m; i++) J[i * 6 + k] = (rk[i] - r0[i]) / 1e-6;
      }
      for (int i = 0; i < n; i++) {
        double e = Math.hypot(r0[2 * i], r0[2 * i + 1]);
        double wi;
        if (it < 3) wi = e <= 8 ? 1 : 8 / e;
        else {
          double u = e / 3.0;
          wi = u < 1 ? (1 - u * u) * (1 - u * u) : 0;
        }
        w[2 * i] = wi;
        w[2 * i + 1] = wi;
      }
      double[] A = new double[36];
      double[] g = new double[6];
      for (int i = 0; i < m; i++) {
        double wi = i < 2 * n ? w[i] : 1;
        if (wi == 0) continue;
        for (int a = 0; a < 6; a++) {
          g[a] -= wi * J[i * 6 + a] * r0[i];
          for (int b = 0; b < 6; b++) A[a * 6 + b] += wi * J[i * 6 + a] * J[i * 6 + b];
        }
      }
      for (int a = 0; a < 6; a++) A[a * 6 + a] *= 1.0001;
      double[] dx = RastreoHoja.resolver(A, g, 6);
      if (dx == null) break;
      double[] Tn = T;
      for (int k = 0; k < 6; k++) Tn = mover(Tn, k, dx[k]);
      double[] rn = residuos(Tn, T0, mx, mz, mu, mv, n, wr, wt);
      if (rn == null) break;
      T = Tn;
      r0 = rn;
      if (it >= 3 && RastreoCercano.len(dx) < 1e-9) break;
    }
    double s2 = 0;
    int ni = 0;
    for (int i = 0; i < n; i++) {
      double e = Math.hypot(r0[2 * i], r0[2 * i + 1]);
      in[i] = e < 3.0;
      if (in[i]) {
        s2 += e * e;
        ni++;
      }
    }
    rms = ni > 0 ? Math.sqrt(s2 / ni) : 99;
    return T;
  }

  private double[] residuos(double[] T, double[] T0, double[] mx, double[] mz, double[] mu, double[] mv, int n, double wr, double wt) {
    double[] r = new double[2 * n + 6];
    double[] p = new double[2];
    for (int i = 0; i < n; i++) {
      if (!proyectar(T, mx[i], mz[i], p)) return null;
      r[2 * i] = p[0] - mu[i];
      r[2 * i + 1] = p[1] - mv[i];
    }
    double[] w = RastreoCercano.log3(RastreoCercano.mul3(RastreoCercano.trans3(Geo.rot(T0)), Geo.rot(T)));
    for (int k = 0; k < 3; k++) r[2 * n + k] = wr * w[k];
    for (int k = 0; k < 3; k++) r[2 * n + 3 + k] = wt * (T[9 + k] - T0[9 + k]);
    return r;
  }

  private static double[] mover(double[] p, int k, double e) {
    if (k < 3) {
      double[] w3 = new double[3];
      w3[k] = e;
      double[] R = RastreoCercano.mul3(RastreoCercano.exp3(w3), Geo.rot(p));
      return Geo.pose(R, new double[] {p[9], p[10], p[11]});
    }
    double[] r = p.clone();
    r[9 + k - 3] += e;
    return r;
  }

  /**
   * Afina la posición de cada marca usada con lo que se midió en este cuadro (promedio que se va
   * cerrando, como el refinamiento de puntos de PTAM pero sabiendo que están en el plano). Cambios
   * grandes se ignoran: serían errores de esta medición, no de la marca.
   */
  private void afinar(double[] Tcp, boolean[] in) {
    double[] Tpc = Geo.inversa(Tcp);
    double[] R = Geo.rot(Tpc);
    int k = 0;
    for (Marca m : mapa) {
      if (!m.fija || !m.medida) continue;
      boolean ok = k < in.length && in[k];
      k++;
      if (!ok) continue;
      double[] d = {(m.mu - cx) / fx, (m.mv - cy) / fy, 1};
      double[] dw = RastreoCercano.mulv(R, d);
      if (Math.abs(dw[1]) < 1e-6) continue;
      double lam = -Tpc[10] / dw[1];
      if (lam <= 0) continue;
      double x = Tpc[9] + lam * dw[0];
      double z = Tpc[11] + lam * dw[2];
      double dx = x - m.x;
      double dz = z - m.z;
      if (Math.hypot(dx, dz) > 0.002) continue;
      int n = Math.min(m.afinada + 2, 30);
      m.x += dx / n;
      m.z += dz / n;
      m.afinada++;
    }
  }

  /**
   * Diagnóstico: por marca, (u, v) proyectada con la pose dada, estado (2 encontrada, 1 buscada y no
   * encontrada, 0 no buscada) y si está confirmada (1/0). Cuatro números por marca.
   */
  public double[] depuracion(double[] Tpc) {
    double[] Tcp = Geo.inversa(Tpc);
    double[] r = new double[4 * mapa.size()];
    double[] p = new double[2];
    int i = 0;
    for (Marca m : mapa) {
      if (!proyectar(Tcp, m.x, m.z, p)) {
        p[0] = -1;
        p[1] = -1;
      }
      r[i++] = p[0];
      r[i++] = p[1];
      r[i++] = m.medida ? 2 : m.intentada ? 1 : 0;
      r[i++] = m.fija ? 1 : 0;
    }
    return r;
  }

  // =====================================================================================
  // Mantenimiento del mapa
  // =====================================================================================

  /**
   * Con la pose final del cuadro (venga de donde venga), confirma o descarta marcas: las que cayeron
   * donde la pose dice suman, las que no, restan. Las que fallan mucho se borran.
   */
  public void confirmar(double[] Tpc) {
    confirmar(Tpc, true);
  }

  /**
   * @param penalizar false si la pose de este cuadro no está comprobada (ni marcas ni orillas): solo
   *     suman las que coinciden; las que no, no se castigan (la culpa puede ser de la pose)
   */
  public void confirmar(double[] Tpc, boolean penalizar) {
    double[] Tcp = Geo.inversa(Tpc);
    double camx = Tpc[9];
    double camy = Tpc[10];
    double camz = Tpc[11];
    double[] p = new double[2];
    for (int i = mapa.size() - 1; i >= 0; i--) {
      Marca m = mapa.get(i);
      if (m.medida && proyectar(Tcp, m.x, m.z, p)) {
        double e = Math.hypot(p[0] - m.mu, p[1] - m.mv);
        if (e < 2.5) {
          m.vistas++;
          m.fallas = 0;
          double base = Math.sqrt((camx - m.c0x) * (camx - m.c0x) + (camy - m.c0y) * (camy - m.c0y) + (camz - m.c0z) * (camz - m.c0z));
          if (!m.fija && m.vistas >= CONFIRMAR && base >= BASE_CONFIRMAR) m.fija = true;
        } else if (penalizar) {
          m.fallas += m.fija ? 1 : 2;
        }
      } else if (penalizar && m.intentada && !m.medida) {
        m.fallas++;
      }
      if (!penalizar) continue;
      boolean borrar = m.fija ? m.fallas > 45 : (m.fallas > 4 || (m.intentos > 20 && m.vistas < 0.3 * m.intentos));
      if (m.fija && m.intentos > 40 && m.vistas < 0.25 * m.intentos) borrar = true;
      if (!m.fija && m.intentos > 90) borrar = true; // nunca hubo paralaje suficiente: se vuelve a intentar luego
      if (borrar) mapa.remove(i);
    }
  }

  /**
   * Agrega marcas nuevas (esquinas fuertes) con una pose confiable. W, H: tamaño de la hoja (para
   * agregar solo dentro de ella) o NaN si no se conoce. Agrega pocas por cuadro.
   */
  public void agregar(double[] Tpc, double W, double H, int maxNuevas) {
    agregadas = 0;
    if (mapa.size() >= MAXM) return;
    double[] Tcp = Geo.inversa(Tpc);
    double[] es = esquinas();
    int nc = es.length / 3;
    double maxL = nc > 0 ? es[2] : 0;
    double[] cand = es;
    Integer[] ix = new Integer[nc];
    for (int i = 0; i < nc; i++) ix[i] = i;
    double umbral = Math.max(400, 0.04 * maxL);
    double[] p = new double[2];
    // marcas existentes en la imagen (para no repetir)
    ArrayList<double[]> ocupadas = new ArrayList<>();
    for (Marca m : mapa) if (proyectar(Tcp, m.x, m.z, p)) ocupadas.add(new double[] {p[0], p[1]});
    double[] camara = {Tpc[9], Tpc[10], Tpc[11]};
    for (int k = 0; k < nc && agregadas < maxNuevas && mapa.size() < MAXM; k++) {
      int i = ix[k];
      if (cand[3 * i + 2] < umbral) break;
      double u = cand[3 * i];
      double v = cand[3 * i + 1];
      boolean cerca = false;
      for (double[] o : ocupadas) if (Math.hypot(o[0] - u, o[1] - v) < 22) cerca = true;
      if (cerca) continue;
      // rayo al plano de la hoja
      double[] d = {(u - cx) / fx, (v - cy) / fy, 1};
      double[] dw = RastreoCercano.mulv(Geo.rot(Tpc), d);
      if (Math.abs(dw[1]) < 1e-6) continue;
      double lam = -camara[1] / dw[1];
      if (lam <= 0) continue;
      double x = camara[0] + lam * dw[0];
      double z = camara[2] + lam * dw[2];
      if (!Double.isNaN(W) && (Math.abs(x) > 0.49 * W || Math.abs(z) > 0.49 * H)) continue;
      Marca m = new Marca();
      m.x = x;
      m.z = z;
      double esc = escalaLocal(Tcp, x, z);
      if (esc <= 0) continue;
      m.s = 1.0 / esc; // ~1 píxel por muestra al crearla
      if (!extraer(m, Tcp)) continue;
      m.c0x = Tpc[9];
      m.c0y = Tpc[10];
      m.c0z = Tpc[11];
      mapa.add(m);
      ocupadas.add(new double[] {u, v});
      agregadas++;
    }
  }

  /**
   * Esquinas fuertes (Shi-Tomasi: menor valor propio del tensor de estructura, ventana 5x5) en el
   * nivel 1, la mejor de cada celda. Devuelve (u, v, fuerza) en píxeles del nivel 0, de la más fuerte
   * a la más débil.
   */
  double[] esquinas() {
    int l = 1;
    int w = nw[l];
    int h = nh[l];
    float[] I = niv[l];
    double[] ixx = new double[(w + 1) * (h + 1)];
    double[] iyy = new double[(w + 1) * (h + 1)];
    double[] ixy = new double[(w + 1) * (h + 1)];
    for (int y = 0; y < h; y++) {
      double a = 0;
      double b = 0;
      double c = 0;
      for (int x = 0; x < w; x++) {
        double gx = 0;
        double gy = 0;
        if (x > 0 && x < w - 1 && y > 0 && y < h - 1) {
          gx = 0.5 * (I[y * w + x + 1] - I[y * w + x - 1]);
          gy = 0.5 * (I[(y + 1) * w + x] - I[(y - 1) * w + x]);
        }
        a += gx * gx;
        b += gy * gy;
        c += gx * gy;
        int o = (y + 1) * (w + 1) + x + 1;
        ixx[o] = ixx[o - (w + 1)] + a;
        iyy[o] = iyy[o - (w + 1)] + b;
        ixy[o] = ixy[o - (w + 1)] + c;
      }
    }
    int C = 20;
    int ncx = w / C;
    int ncy = h / C;
    double[] cand = new double[ncx * ncy * 3];
    int nc = 0;
    for (int gyc = 0; gyc < ncy; gyc++)
      for (int gxc = 0; gxc < ncx; gxc++) {
        double best = 0;
        int bx = -1;
        int by = -1;
        for (int y = gyc * C + 3; y < (gyc + 1) * C - 3; y++)
          for (int x = gxc * C + 3; x < (gxc + 1) * C - 3; x++) {
            double sxx = suma(ixx, w, x - 2, y - 2, x + 3, y + 3);
            double syy = suma(iyy, w, x - 2, y - 2, x + 3, y + 3);
            double sxy = suma(ixy, w, x - 2, y - 2, x + 3, y + 3);
            double tr = (sxx + syy) / 2;
            double lam = tr - Math.sqrt((sxx - syy) * (sxx - syy) / 4 + sxy * sxy);
            if (lam > best) {
              best = lam;
              bx = x;
              by = y;
            }
          }
        if (bx >= 0) {
          cand[3 * nc] = 2 * bx + 0.5;
          cand[3 * nc + 1] = 2 * by + 0.5;
          cand[3 * nc + 2] = best;
          nc++;
        }
      }
    Integer[] ix = new Integer[nc];
    for (int i = 0; i < nc; i++) ix[i] = i;
    final double[] cc = cand;
    Arrays.sort(ix, (a, b) -> Double.compare(cc[3 * b + 2], cc[3 * a + 2]));
    double[] out = new double[3 * nc];
    for (int i = 0; i < nc; i++) System.arraycopy(cand, 3 * ix[i], out, 3 * i, 3);
    return out;
  }

  /** Veces que se recuperó la pose con reubicar(). */
  public int reubicaciones = 0;

  /**
   * Relocalizador: la predicción quedó lejos (se tapó todo, ARCore brincó). El giro de la cámara sí
   * se conoce bien (giroscopio/ARCore); con él se proyectan al papel las esquinas que se ven ahora y
   * cada pareja (esquina, marca del mapa) "vota" por cuánto está corrida la posición. El corrimiento
   * con más votos se verifica siguiendo las marcas desde ahí. Prueba también alturas un poco
   * distintas (la altura predicha puede estar mal).
   *
   * @return la pose T_PC recuperada, o null
   */
  public double[] reubicar(double[] pred, double maxCorrimiento) {
    if (confirmadas() < 5) return null;
    double[] es = esquinas();
    int nc = Math.min(40, es.length / 3);
    if (nc < 5) return null;
    double[] umbralL = {Math.max(400, 0.04 * (nc > 0 ? es[2] : 0))};
    double bin = 0.004;
    int nb = (int) Math.ceil(2 * maxCorrimiento / bin) + 1;
    double[] R = Geo.rot(pred);
    // alturas en pasos de ~15%: si la altura está mal por más de eso, las esquinas proyectadas quedan a
    // otra escala que el mapa y los votos ya no se juntan (en la grabación real se bajó 4 cm de 12 tapado)
    for (double fh : new double[] {1.0, 0.85, 1.18, 0.72, 1.39, 0.61, 1.64}) {
      double[] cam = {pred[9], pred[10] * fh, pred[11]};
      if (cam[1] <= 0.02) continue;
      // esquinas proyectadas al papel con el giro conocido y la posición predicha
      double[] px = new double[nc];
      double[] pz = new double[nc];
      int np = 0;
      for (int i = 0; i < nc; i++) {
        if (es[3 * i + 2] < umbralL[0]) break;
        double[] d = {(es[3 * i] - cx) / fx, (es[3 * i + 1] - cy) / fy, 1};
        double[] dw = RastreoCercano.mulv(R, d);
        if (dw[1] > -1e-6) continue;
        double lam = -cam[1] / dw[1];
        px[np] = cam[0] + lam * dw[0];
        pz[np] = cam[2] + lam * dw[2];
        np++;
      }
      if (np < 5) continue;
      int[] votos = new int[nb * nb];
      for (Marca m : mapa) {
        if (!m.fija) continue;
        for (int i = 0; i < np; i++) {
          double sx = m.x - px[i];
          double sz = m.z - pz[i];
          if (Math.abs(sx) > maxCorrimiento || Math.abs(sz) > maxCorrimiento) continue;
          int bx = (int) Math.round((sx + maxCorrimiento) / bin);
          int bz = (int) Math.round((sz + maxCorrimiento) / bin);
          votos[bz * nb + bx]++;
        }
      }
      // pico (sumando vecinos, por si cae entre dos casillas)
      int mejor = 0;
      int mbx = 0;
      int mbz = 0;
      for (int bz = 1; bz < nb - 1; bz++)
        for (int bx = 1; bx < nb - 1; bx++) {
          int v = 0;
          for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) v += votos[(bz + dz) * nb + bx + dx];
          if (v > mejor) {
            mejor = v;
            mbx = bx;
            mbz = bz;
          }
        }
      if (mejor < 4) continue;
      double sx = mbx * bin - maxCorrimiento;
      double sz = mbz * bin - maxCorrimiento;
      double[] cand = Geo.pose(R, new double[] {cam[0] + sx, cam[1], cam[2] + sz});
      double[] r = seguir(cand, 14);
      if (r != null && usadas >= 5) {
        reubicaciones++;
        return r;
      }
    }
    return null;
  }

  private static double suma(double[] S, int w, int x0, int y0, int x1, int y1) {
    int W1 = w + 1;
    return S[y1 * W1 + x1] - S[y0 * W1 + x1] - S[y1 * W1 + x0] + S[y0 * W1 + x0];
  }

  /** Toma el parche aplanado de la marca. false si no tiene suficiente detalle en 2 direcciones. */
  private boolean extraer(Marca m, double[] Tcp) {
    double c0 = (PS - 1) / 2.0;
    double[] p = new double[2];
    double sum = 0;
    for (int b = 0; b < PS; b++)
      for (int a = 0; a < PS; a++) {
        if (!proyectar(Tcp, m.x + (a - c0) * m.s, m.z + (b - c0) * m.s, p)) return false;
        double v = muestra(0, p[0], p[1]);
        if (Double.isNaN(v)) return false;
        m.parche[b * PS + a] = (float) v;
        sum += v;
      }
    double media = sum / (PS * PS);
    double n2 = 0;
    for (int i = 0; i < PS * PS; i++) {
      m.parche[i] -= (float) media;
      n2 += m.parche[i] * m.parche[i];
    }
    double sd = Math.sqrt(n2 / (PS * PS));
    if (sd < 5) return false; // casi liso: no sirve
    // detalle en las dos direcciones (no una línea recta: se resbalaría a lo largo)
    double sxx = 0;
    double syy = 0;
    double sxy = 0;
    for (int b = 1; b < PS - 1; b++)
      for (int a = 1; a < PS - 1; a++) {
        double gx = 0.5 * (m.parche[b * PS + a + 1] - m.parche[b * PS + a - 1]);
        double gy = 0.5 * (m.parche[(b + 1) * PS + a] - m.parche[(b - 1) * PS + a]);
        sxx += gx * gx;
        syy += gy * gy;
        sxy += gx * gy;
      }
    double tr = (sxx + syy) / 2;
    double lmin = tr - Math.sqrt((sxx - syy) * (sxx - syy) / 4 + sxy * sxy);
    double lmax = tr + Math.sqrt((sxx - syy) * (sxx - syy) / 4 + sxy * sxy);
    if (lmax <= 0 || lmin / lmax < 0.15) return false;
    double nrm = Math.sqrt(n2);
    for (int i = 0; i < PS * PS; i++) m.parche[i] /= (float) nrm;
    return true;
  }
}
