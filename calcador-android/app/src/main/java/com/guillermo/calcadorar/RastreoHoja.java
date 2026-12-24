package com.guillermo.calcadorar;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Detecta y sigue las orillas de la hoja en la imagen de CPU de la cámara.
 *
 * <p>Es un rastreador "por modelo" de un rectángulo (como los de ViSP): proyecta los 4 lados donde
 * se espera la hoja, busca el borde real perpendicular a cada lado, descarta con RANSAC lo que no
 * cae en línea recta (mano, lápiz, sombra del celular) y ajusta las 4 esquinas con mínimos cuadrados
 * robustos. Si un lado queda fuera de la vista o tapado, sus esquinas siguen a la predicción.
 *
 * <p>Si la hoja está pegada sobre algo claro y rectangular (la tapa de una laptop), puede engancharse
 * a esa orilla: da igual, está en el mismo plano.
 *
 * <p>También convierte las 4 esquinas en la pose 3D de la hoja (homografía + cámara conocida).
 * Java puro, sin Android, para poder probarlo con videos reales fuera del celular.
 */
public final class RastreoHoja {

  /** Resultado de seguir o detectar la hoja. Esquinas en píxeles de la imagen completa. */
  public static final class Res {
    public final double[] q = new double[8];
    /** Lados con borde confirmado (0..4). */
    public int buenos;
    /** Fracción de muestras que cayeron en línea recta. */
    public double calidad;
    /** Peor fracción de muestras buenas entre los lados. */
    public double minLado = 1;
    /** Mediana de (luz afuera / luz adentro) en las orillas encontradas. */
    public double fuera = 0;
    /** Puntos de orilla aceptados por lado (x, y alternados), del último paso. */
    public final double[][] pts = new double[4][];
    public final boolean[] lado = new boolean[4];
  }

  // ---------------- imagen actual ----------------
  private byte[] yy;
  private int w;
  private int h;
  private int st;
  /** Píxeles de esta imagen por píxel de referencia (imagen de 640 de largo). */
  private double paso = 1;
  private double papelL = 180;
  /**
   * Máximo de (luz afuera / luz adentro) para aceptar una orilla. Se calibra al colocar: si la hoja
   * (o la tapa de la laptop) está sobre algo oscuro, una orilla con afuera claro es otra cosa (la
   * orilla del papel dentro de la tapa, un trazo) y se ignora. Sobre una mesa clara queda en 1.
   */
  public double fueraMax = 1.0;
  private final Random rnd = new Random(7);

  /** Indica la imagen (plano Y) sobre la que trabajan las demás funciones. */
  public void imagen(byte[] y, int w, int h, int stride) {
    this.yy = y;
    this.w = w;
    this.h = h;
    this.st = stride;
    this.paso = Math.max(w, h) / 640.0;
  }

  public int ancho() {
    return w;
  }

  public int alto() {
    return h;
  }

  /** Luminancia bilineal; -1 fuera de la imagen. */
  double I(double x, double y) {
    if (!(x >= 0 && y >= 0 && x < w - 1 && y < h - 1)) return -1;
    int xi = (int) x;
    int yi = (int) y;
    double fx = x - xi;
    double fy = y - yi;
    int o = yi * st + xi;
    double a = yy[o] & 0xff;
    double b = yy[o + 1] & 0xff;
    double c = yy[o + st] & 0xff;
    double d = yy[o + st + 1] & 0xff;
    return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy;
  }

  // =====================================================================================
  // Seguimiento por bordes
  // =====================================================================================

  private static final class Pt {
    double t;
    double d;
    double x;
    double y;
    double wt = 1;
    double rel;
  }

  private static final class Lado {
    int k;
    double nx;
    double ny;
    int n;
    List<Pt> pts = new ArrayList<>();
    List<Pt> in = new ArrayList<>();
  }

  static double[] puntoQuad(double[] q, double u, double v) {
    double a = (1 - u) * (1 - v);
    double b = u * (1 - v);
    double c = u * v;
    double d = (1 - u) * v;
    return new double[] {
      a * q[0] + b * q[2] + c * q[4] + d * q[6], a * q[1] + b * q[3] + c * q[5] + d * q[7]
    };
  }

  /** Brillo típico del papel (percentil 80 de una rejilla dentro del cuadrilátero). */
  private double luzPapel(double[] q) {
    double[] v = new double[49];
    int n = 0;
    for (int i = 1; i < 8; i++)
      for (int j = 1; j < 8; j++) {
        double[] p = puntoQuad(q, i / 8.0, j / 8.0);
        double l = I(p[0], p[1]);
        if (l >= 0) v[n++] = l;
      }
    if (n < 5) return papelL;
    Arrays.sort(v, 0, n);
    return v[(int) (n * 0.8)];
  }

  /** Busca el borde real a lo largo de la normal de cada lado (radio R en píxeles de referencia). */
  private Lado[] buscar(double[] q, double R) {
    double cx = (q[0] + q[2] + q[4] + q[6]) / 4;
    double cy = (q[1] + q[3] + q[5] + q[7]) / 4;
    int R2 = (int) Math.ceil(R) + 8;
    double[] prof = new double[2 * R2 + 1];
    double minIn = papelL * 0.6;
    double minC = Math.max(10, papelL * 0.1);
    Lado[] lados = new Lado[4];
    for (int k = 0; k < 4; k++) {
      double ax = q[2 * k];
      double ay = q[2 * k + 1];
      double bx = q[(2 * k + 2) % 8];
      double by = q[(2 * k + 3) % 8];
      double L = Math.hypot(bx - ax, by - ay);
      if (L < 1e-6) L = 1;
      double ux = (bx - ax) / L;
      double uy = (by - ay) / L;
      double nx = uy;
      double ny = -ux;
      if (((ax + bx) / 2 - cx) * nx + ((ay + by) / 2 - cy) * ny < 0) {
        nx = -nx;
        ny = -ny;
      }
      Lado s = new Lado();
      s.k = k;
      s.nx = nx;
      s.ny = ny;
      int N = (int) Math.max(16, Math.min(72, Math.round(L / (5 * paso))));
      s.n = N;
      for (int i = 0; i < N; i++) {
        double t = 0.04 + 0.92 * (i + 0.5) / N;
        double px = ax + t * (bx - ax);
        double py = ay + t * (by - ay);
        // solo cuenta la parte del lado que está dentro de la vista
        if (px < 2 || py < 2 || px > w - 3 || py > h - 3) {
          s.n--;
          continue;
        }
        for (int j = 0; j < prof.length; j++)
          prof[j] = I(px + (j - R2) * paso * nx, py + (j - R2) * paso * ny);
        double best = 0;
        int bj = -1;
        for (int j = 4; j < prof.length - 8; j++) {
          if (Math.abs(j - R2) > R || prof[j - 4] < 0 || prof[j + 8] < 0) continue;
          double g = prof[j - 1] - prof[j + 1];
          if (g <= best) continue;
          double inn = (prof[j - 3] + prof[j - 4]) / 2;
          double ou = (prof[j + 3] + prof[j + 4]) / 2;
          if (inn < minIn || inn - ou < minC || ou > fueraMax * inn) continue;
          // más afuera tampoco debe haber papel: descarta trazos de lápiz paralelos a la orilla
          if (inn - (prof[j + 6] + prof[j + 7] + prof[j + 8]) / 3 < minC) continue;
          best = g;
          bj = j;
        }
        if (bj < 0 || best < 6) continue;
        double gm = prof[bj - 2] - prof[bj];
        double gp = prof[bj] - prof[bj + 2];
        double den = gm - 2 * best + gp;
        double off = den < 0 ? Math.max(-0.5, Math.min(0.5, 0.5 * (gm - gp) / den)) : 0;
        double d = (bj - R2 + off) * paso;
        Pt p = new Pt();
        p.rel = ((prof[bj + 3] + prof[bj + 4]) / 2) / Math.max(1, (prof[bj - 3] + prof[bj - 4]) / 2);
        p.t = t;
        p.d = d;
        p.x = px + d * nx;
        p.y = py + d * ny;
        s.pts.add(p);
      }
      if (s.n < 0) s.n = 0;
      lados[k] = s;
    }
    return lados;
  }

  private List<Pt> ransac(List<Pt> pts) {
    List<Pt> bi = new ArrayList<>();
    int n = pts.size();
    if (n < 6) return bi;
    double umbral = 1.3 * paso;
    for (int it = 0; it < 40; it++) {
      Pt a = pts.get(rnd.nextInt(n));
      Pt b = pts.get(rnd.nextInt(n));
      if (a == b) continue;
      double lx = b.x - a.x;
      double ly = b.y - a.y;
      double l = Math.hypot(lx, ly);
      if (l < 8 * paso) continue;
      double nx = -ly / l;
      double ny = lx / l;
      List<Pt> inl = new ArrayList<>();
      for (Pt p : pts) if (Math.abs((p.x - a.x) * nx + (p.y - a.y) * ny) < umbral) inl.add(p);
      if (inl.size() > bi.size()) bi = inl;
    }
    return bi.size() >= Math.max(6, n * 0.3) ? bi : new ArrayList<>();
  }

  private static double[] coef(Lado s, Pt p) {
    double[] c = new double[8];
    int i0 = 2 * s.k;
    int i1 = 2 * ((s.k + 1) % 4);
    c[i0] = (1 - p.t) * s.nx;
    c[i0 + 1] = (1 - p.t) * s.ny;
    c[i1] = p.t * s.nx;
    c[i1 + 1] = p.t * s.ny;
    return c;
  }

  /** Desplazamiento de las 4 esquinas que mejor explica los bordes encontrados. */
  private static double[] resolverD(Lado[] lados, boolean prior) {
    double[] M = new double[64];
    double[] b = new double[8];
    for (Lado s : lados)
      for (Pt p : s.in) {
        if (p.wt == 0) continue;
        double[] c = coef(s, p);
        for (int r = 0; r < 8; r++) {
          if (c[r] == 0) continue;
          b[r] += p.wt * c[r] * p.d;
          for (int k = 0; k < 8; k++) M[r * 8 + k] += p.wt * c[r] * c[k];
        }
      }
    if (prior) {
      // las esquinas sin datos se quedan donde dice la predicción
      for (int r = 0; r < 8; r++) M[r * 8 + r] += 1.5;
    } else {
      // las esquinas sin datos se mueven como el promedio
      for (int r = 0; r < 8; r++) {
        for (int k = 0; k < 8; k++) if (r % 2 == k % 2) M[r * 8 + k] += 4 * ((r == k ? 1 : 0) - 0.25);
        M[r * 8 + r] += 1e-3;
      }
    }
    return resolver(M, b, 8);
  }

  /**
   * Sigue la hoja partiendo del cuadrilátero predicho.
   *
   * @param R radio de búsqueda (píxeles de referencia)
   * @param prior true si la predicción es buena (viene de la pose 3D): los lados sin borde no se mueven
   */
  public Res seguir(double[] q0, double R, boolean prior) {
    double[] q = q0.clone();
    double pl = luzPapel(q);
    if (pl > 40) papelL = pl;
    Res res = null;
    for (double r : new double[] {R, 3}) {
      Lado[] lados = buscar(q, r);
      int tot = 0;
      int usados = 0;
      int buenos = 0;
      for (Lado s : lados) {
        s.in = ransac(s.pts);
        tot += s.n;
        usados += s.in.size();
        if (!s.in.isEmpty()) buenos++;
      }
      if (buenos < (prior ? 1 : 2) || usados < (prior ? 8 : 12)) return null;
      double[] x = null;
      for (int it = 0; it < 3; it++) {
        x = resolverD(lados, prior);
        if (x == null) return null;
        for (Lado s : lados)
          for (Pt p : s.in) {
            double[] c = coef(s, p);
            double pr = 0;
            for (int k = 0; k < 8; k++) pr += c[k] * x[k];
            double e = (p.d - pr) / (2 * paso);
            p.wt = Math.abs(e) < 1 ? (1 - e * e) * (1 - e * e) : 0;
          }
      }
      for (int i = 0; i < 8; i++) q[i] += x[i];
      res = new Res();
      System.arraycopy(q, 0, res.q, 0, 8);
      res.calidad = tot > 0 ? (double) usados / tot : 0;
      res.buenos = buenos;
      double mn = 1;
      for (Lado s : lados) {
        res.lado[s.k] = !s.in.isEmpty();
        if (s.n > 0) mn = Math.min(mn, (double) s.in.size() / s.n);
        else mn = 0;
      }
      res.minLado = mn;
      for (Lado s : lados) {
        int c = 0;
        for (Pt p : s.in) if (p.wt > 0) c++;
        double[] v = new double[2 * c];
        c = 0;
        for (Pt p : s.in)
          if (p.wt > 0) {
            v[2 * c] = p.x;
            v[2 * c + 1] = p.y;
            c++;
          }
        res.pts[s.k] = v;
      }
      double[] rels = new double[usados];
      int nr = 0;
      for (Lado s : lados) for (Pt p : s.in) if (nr < rels.length) rels[nr++] = p.rel;
      if (nr > 0) {
        Arrays.sort(rels, 0, nr);
        res.fuera = rels[nr / 2];
      }
    }
    if (!convexo(res.q) || area(res.q) < w * h * 0.03) return null;
    for (int i = 0; i < 4; i++) {
      double x = res.q[2 * i];
      double y = res.q[2 * i + 1];
      if (!(x > -w * 1.5 && x < w * 2.5 && y > -h * 1.5 && y < h * 2.5)) return null;
    }
    return res;
  }

  /** Aprende qué tipo de orilla tiene la hoja colocada (ver fueraMax). */
  public void calibrar(double[] q) {
    fueraMax = 1.0;
    Res r = seguir(q, 6, false);
    if (r != null && r.buenos >= 3) fueraMax = Math.min(1.0, r.fuera + 0.25);
  }

  // =====================================================================================
  // Reenganche: la predicción quedó lejos (decenas de píxeles)
  // =====================================================================================

  /**
   * Busca el desplazamiento (dx, dy) del cuadrilátero predicho que mejor cae sobre orillas reales
   * (claro adentro, oscuro afuera), en una ventana de ±maxPx. Grueso a fino. Sirve para reengancharse
   * cuando ARCore se desvió mientras no se veían orillas.
   *
   * @return {dx, dy, puntaje, puntaje_en_cero} o null si casi nada de la hoja cae en la vista
   */
  public double[] buscarDesplazamiento(double[] q, double maxPx) {
    // muestras a lo largo de cada lado, con su normal hacia afuera
    double cx = (q[0] + q[2] + q[4] + q[6]) / 4;
    double cy = (q[1] + q[3] + q[5] + q[7]) / 4;
    int n = 0;
    double[] px = new double[4 * 60];
    double[] py = new double[4 * 60];
    double[] nx = new double[4 * 60];
    double[] ny = new double[4 * 60];
    for (int k = 0; k < 4; k++) {
      double ax = q[2 * k];
      double ay = q[2 * k + 1];
      double bx = q[(2 * k + 2) % 8];
      double by = q[(2 * k + 3) % 8];
      double L = Math.hypot(bx - ax, by - ay);
      if (L < 1e-6) continue;
      double vx = (by - ay) / L;
      double vy = -(bx - ax) / L;
      if (((ax + bx) / 2 - cx) * vx + ((ay + by) / 2 - cy) * vy < 0) {
        vx = -vx;
        vy = -vy;
      }
      for (int i = 0; i < 60; i++) {
        double t = (i + 0.5) / 60;
        px[n] = ax + t * (bx - ax);
        py[n] = ay + t * (by - ay);
        nx[n] = vx;
        ny[n] = vy;
        n++;
      }
    }
    double paso = Math.max(2, maxPx / 20);
    double[] mejor = {0, 0, puntaje(px, py, nx, ny, n, 0, 0)};
    double cero = mejor[2];
    for (int nivel = 0; nivel < 3; nivel++) {
      double r = nivel == 0 ? maxPx : paso * 2;
      double bx0 = mejor[0];
      double by0 = mejor[1];
      for (double dy = -r; dy <= r + 1e-9; dy += paso)
        for (double dx = -r; dx <= r + 1e-9; dx += paso) {
          double sc = puntaje(px, py, nx, ny, n, bx0 + dx, by0 + dy);
          if (sc > mejor[2]) {
            mejor[0] = bx0 + dx;
            mejor[1] = by0 + dy;
            mejor[2] = sc;
          }
        }
      paso = Math.max(1, paso / 4);
    }
    if (mejor[2] <= 0) return null;
    return new double[] {mejor[0], mejor[1], mejor[2], cero};
  }

  private double puntaje(double[] px, double[] py, double[] nx, double[] ny, int n, double dx, double dy) {
    double s = 0;
    double a = 2 * paso;
    for (int i = 0; i < n; i++) {
      double x = px[i] + dx;
      double y = py[i] + dy;
      double adentro = I(x - a * nx[i], y - a * ny[i]);
      double afuera = I(x + a * nx[i], y + a * ny[i]);
      if (adentro < 0 || afuera < 0 || afuera > fueraMax * adentro) continue;
      double g = adentro - afuera;
      if (g > 0) s += Math.min(g, 60);
    }
    return s;
  }

  // =====================================================================================
  // Detección (sin predicción): umbrales + componente conexa + envolvente convexa
  // =====================================================================================

  private int pw;
  private int ph;
  private int[] lum;
  private int[] lab;
  private int[] stk;
  private int[] tam;
  private float[] tex;
  private byte[] mk;
  private double[] tI;

  private int[] preparar() {
    double f = w / 240.0;
    int nw = 240;
    int nh = (int) Math.round(h / f);
    if (nw != pw || nh != ph || lum == null) {
      pw = nw;
      ph = nh;
      int n = nw * nh;
      lum = new int[n];
      lab = new int[n];
      stk = new int[n];
      tam = new int[n + 2];
      tex = new float[n];
      mk = new byte[n];
      tI = new double[(nw + 1) * (nh + 1)];
    }
    int n = pw * ph;
    int[] hist = new int[256];
    for (int j = 0; j < ph; j++)
      for (int i = 0; i < pw; i++) {
        double s = 0;
        for (int q = 0; q < 4; q++) {
          double sx = (i + 0.25 + 0.5 * (q & 1)) * f - 0.5;
          double sy = (j + 0.25 + 0.5 * (q >> 1)) * f - 0.5;
          double v = I(Math.max(0, Math.min(w - 1.001, sx)), Math.max(0, Math.min(h - 1.001, sy)));
          s += v;
        }
        int v = (int) Math.round(s / 4);
        v = Math.max(0, Math.min(255, v));
        lum[j * pw + i] = v;
        hist[v]++;
      }
    // Otsu
    long sum = 0;
    for (int i = 0; i < 256; i++) sum += (long) i * hist[i];
    long sB = 0;
    long wB = 0;
    double best = 0;
    int t = 128;
    for (int i = 0; i < 256; i++) {
      wB += hist[i];
      if (wB == 0) continue;
      long wF = n - wB;
      if (wF == 0) break;
      sB += (long) i * hist[i];
      double mB = (double) sB / wB;
      double mF = (double) (sum - sB) / wF;
      double v = (double) wB * wF * (mB - mF) * (mB - mF);
      if (v > best) {
        best = v;
        t = i;
      }
    }
    // varios umbrales: Otsu y fracciones del blanco más brillante (mesas claras)
    int acc = 0;
    int P = 255;
    for (int i = 255; i >= 0; i--) {
      acc += hist[i];
      if (acc > n * 0.03) {
        P = i;
        break;
      }
    }
    int[] ts = new int[5];
    int nt = 0;
    ts[nt++] = t;
    for (double fr : new double[] {0.93, 0.86, 0.78, 0.7}) {
      int v = (int) Math.round(P * fr);
      boolean lejos = true;
      for (int k = 0; k < nt; k++) if (Math.abs(ts[k] - v) <= 5) lejos = false;
      if (lejos) ts[nt++] = v;
    }
    // textura local (gradiente medio 5x5): la hoja es lisa, la madera no
    int W1 = pw + 1;
    Arrays.fill(tI, 0);
    for (int y = 0; y < ph; y++) {
      double run = 0;
      for (int x = 0; x < pw; x++) {
        int p = y * pw + x;
        double g =
            (x > 0 && x < pw - 1 && y > 0 && y < ph - 1)
                ? Math.abs(lum[p + 1] - lum[p - 1]) + Math.abs(lum[p + pw] - lum[p - pw])
                : 0;
        run += g;
        tI[(y + 1) * W1 + x + 1] = tI[y * W1 + x + 1] + run;
      }
    }
    for (int y = 0; y < ph; y++)
      for (int x = 0; x < pw; x++) {
        int x0 = Math.max(0, x - 2);
        int x1 = Math.min(pw, x + 3);
        int y0 = Math.max(0, y - 2);
        int y1 = Math.min(ph, y + 3);
        tex[y * pw + x] =
            (float)
                ((tI[y1 * W1 + x1] - tI[y0 * W1 + x1] - tI[y1 * W1 + x0] + tI[y0 * W1 + x0])
                    / ((x1 - x0) * (y1 - y0)));
      }
    return Arrays.copyOf(ts, nt);
  }

  private void integral() {
    int W1 = pw + 1;
    Arrays.fill(tI, 0);
    for (int y = 0; y < ph; y++) {
      double run = 0;
      for (int x = 0; x < pw; x++) {
        run += mk[y * pw + x];
        tI[(y + 1) * W1 + x + 1] = tI[y * W1 + x + 1] + run;
      }
    }
  }

  private double cuenta(int x, int y, int r) {
    int W1 = pw + 1;
    int x0 = Math.max(0, x - r);
    int x1 = Math.min(pw, x + r + 1);
    int y0 = Math.max(0, y - r);
    int y1 = Math.min(ph, y + r + 1);
    return tI[y1 * W1 + x1] - tI[y0 * W1 + x1] - tI[y1 * W1 + x0] + tI[y0 * W1 + x0];
  }

  /** Cuadrilátero de la zona clara (umbral t) que contiene la semilla (o la más grande). */
  private double[] quadEn(int t, int suave, double semX, double semY) {
    int n = pw * ph;
    for (int i = 0; i < n; i++) mk[i] = (byte) (lum[i] > t && (suave != 2 || tex[i] < 6) ? 1 : 0);
    if (suave == 1) {
      // apertura 7x7: corta vetas claras delgadas pegadas a la hoja
      int R = 3;
      integral();
      for (int y = 0; y < ph; y++)
        for (int x = 0; x < pw; x++)
          mk[y * pw + x] =
              (byte) ((x >= R && y >= R && x < pw - R && y < ph - R && cuenta(x, y, R) == 49) ? 1 : 0);
      integral();
      for (int y = 0; y < ph; y++)
        for (int x = 0; x < pw; x++) mk[y * pw + x] = (byte) (cuenta(x, y, R) > 0 ? 1 : 0);
    }
    Arrays.fill(lab, 0);
    int id = 0;
    for (int i = 0; i < n; i++) {
      if (mk[i] == 0 || lab[i] != 0) continue;
      id++;
      int sp = 0;
      int sz = 0;
      stk[sp++] = i;
      lab[i] = id;
      while (sp > 0) {
        int p = stk[--sp];
        sz++;
        int x = p % pw;
        if (x > 0 && lab[p - 1] == 0 && mk[p - 1] != 0) {
          lab[p - 1] = id;
          stk[sp++] = p - 1;
        }
        if (x < pw - 1 && lab[p + 1] == 0 && mk[p + 1] != 0) {
          lab[p + 1] = id;
          stk[sp++] = p + 1;
        }
        if (p >= pw && lab[p - pw] == 0 && mk[p - pw] != 0) {
          lab[p - pw] = id;
          stk[sp++] = p - pw;
        }
        if (p < n - pw && lab[p + pw] == 0 && mk[p + pw] != 0) {
          lab[p + pw] = id;
          stk[sp++] = p + pw;
        }
      }
      if (id < tam.length) tam[id] = sz;
    }
    int bid = 0;
    int bsz = 0;
    if (semX >= 0) {
      // la zona clara que contiene (o casi) al punto que tocó el usuario
      int sx = (int) Math.round(semX);
      int sy = (int) Math.round(semY);
      double mejor = 1e9;
      for (int dy = -8; dy <= 8; dy++)
        for (int dx = -8; dx <= 8; dx++) {
          int x = sx + dx;
          int y = sy + dy;
          if (x < 0 || y < 0 || x >= pw || y >= ph) continue;
          int l = lab[y * pw + x];
          if (l == 0) continue;
          double d = dx * dx + dy * dy;
          if (d < mejor) {
            mejor = d;
            bid = l;
          }
        }
      if (bid == 0) return null;
      bsz = tam[bid];
    } else {
      for (int k = 1; k <= id && k < tam.length; k++)
        if (tam[k] > bsz) {
          bsz = tam[k];
          bid = k;
        }
    }
    if (bsz < n * 0.04) return null;
    List<double[]> pts = new ArrayList<>();
    for (int y = 0; y < ph; y++) {
      int l = -1;
      int r = -1;
      int o = y * pw;
      for (int x = 0; x < pw; x++)
        if (lab[o + x] == bid) {
          if (l < 0) l = x;
          r = x;
        }
      if (l >= 0) {
        pts.add(new double[] {l, y});
        pts.add(new double[] {l, y + 1});
        pts.add(new double[] {r + 1, y});
        pts.add(new double[] {r + 1, y + 1});
      }
    }
    List<double[]> hull = convexa(pts);
    if (hull.size() < 4) return null;
    // recorta el contorno a 6 vértices, toma los 4 lados más largos y los cruza:
    // así se recupera una esquina tapada por la mano o el lápiz
    List<double[]> h6 = reducir(new ArrayList<>(hull), 6);
    double[] q = null;
    if (h6.size() > 4) {
      int m = h6.size();
      double[] len = new double[m];
      Integer[] ix = new Integer[m];
      for (int i = 0; i < m; i++) {
        double[] a = h6.get(i);
        double[] b = h6.get((i + 1) % m);
        len[i] = Math.hypot(b[0] - a[0], b[1] - a[1]);
        ix[i] = i;
      }
      Arrays.sort(ix, (i, j) -> Double.compare(len[j], len[i]));
      int[] sel = new int[4];
      for (int k = 0; k < 4; k++) sel[k] = ix[k];
      Arrays.sort(sel);
      q = new double[8];
      boolean ok = true;
      for (int k = 0; k < 4 && ok; k++) {
        int i = sel[k];
        int j = sel[(k + 1) % 4];
        double[] c =
            cruce(h6.get(i), h6.get((i + 1) % m), h6.get(j), h6.get((j + 1) % m));
        if (c == null || c[0] < -pw * 0.5 || c[0] > pw * 1.5 || c[1] < -ph * 0.5 || c[1] > ph * 1.5)
          ok = false;
        else {
          q[2 * k] = c[0];
          q[2 * k + 1] = c[1];
        }
      }
      if (!ok || !convexo(q)) q = null;
    }
    if (q == null) {
      List<double[]> h4 = reducir(h6, 4);
      if (h4.size() < 4) return null;
      q = new double[8];
      for (int k = 0; k < 4; k++) {
        q[2 * k] = h4.get(k)[0];
        q[2 * k + 1] = h4.get(k)[1];
      }
    }
    double qa = area(q);
    if (qa < n * 0.05 || bsz / qa < 0.45) return null;
    return q;
  }

  /**
   * Busca la hoja en toda la imagen. Si se da una semilla (píxeles de la imagen completa), solo
   * acepta la hoja que la contiene. Verifica los 4 lados con el seguidor de bordes.
   */
  public Res detectar(double semX, double semY) {
    // la hoja nueva puede tener otro tipo de orilla que la anterior: se busca sin la calibración vieja
    // (en una grabación real la calibración de la hoja de antes hacía fallar la detección 3 veces)
    double fueraAnt = fueraMax;
    fueraMax = 1.0;
    try {
      return detectarSinCalibrar(semX, semY);
    } finally {
      fueraMax = fueraAnt;
    }
  }

  private Res detectarSinCalibrar(double semX, double semY) {
    int[] ts = preparar();
    double f = (double) w / pw;
    double sx = semX >= 0 ? semX / f : -1;
    double sy = semX >= 0 ? semY / f : -1;
    Res mejor = null;
    for (int sm = 0; sm < 3; sm++)
      for (int t : ts) {
        double[] q = quadEn(t, sm, sx, sy);
        if (dep != null) dep.add("sm=" + sm + " t=" + t + " quad=" + (q == null ? "no" : Arrays.toString(redondear(q))));
        if (q == null) continue;
        for (int i = 0; i < 8; i++) q[i] *= f;
        q = ordenar(q, null);
        Res r = seguir(q, 20, false);
        if (r == null) continue;
        for (int k = 0; k < 4 && r.buenos < 4; k++) {
          Res r2 = seguir(r.q, 16, false);
          if (r2 == null) break;
          r = r2;
        }
        Res r3 = seguir(r.q, 6, false);
        if (r3 != null) r = r3;
        if (dep != null)
          dep.add(String.format("   buenos=%d minLado=%.2f cal=%.2f q=%s", r.buenos, r.minLado, r.calidad, Arrays.toString(redondear(r.q))));
        if (r.buenos < 4 || r.minLado < 0.35 || r.calidad < 0.5) continue;
        if (semX >= 0 && !dentro(r.q, semX, semY)) continue;
        if (mejor == null || r.calidad > mejor.calidad) mejor = r;
      }
    if (mejor != null) {
      double[] o = ordenar(mejor.q, null);
      System.arraycopy(o, 0, mejor.q, 0, 8);
    }
    return mejor;
  }

  /** Diagnóstico: si no es null, detectar() anota aquí cada intento. */
  public List<String> dep = null;

  private static long[] redondear(double[] q) {
    long[] r = new long[q.length];
    for (int i = 0; i < q.length; i++) r[i] = Math.round(q[i]);
    return r;
  }

  // =====================================================================================
  // Geometría 2D
  // =====================================================================================

  static List<double[]> convexa(List<double[]> p) {
    p.sort((a, b) -> a[0] != b[0] ? Double.compare(a[0], b[0]) : Double.compare(a[1], b[1]));
    int n = p.size();
    if (n < 3) return new ArrayList<>(p);
    double[][] H = new double[2 * n][];
    int k = 0;
    for (int i = 0; i < n; i++) {
      while (k >= 2 && cr(H[k - 2], H[k - 1], p.get(i)) <= 0) k--;
      H[k++] = p.get(i);
    }
    for (int i = n - 2, t = k + 1; i >= 0; i--) {
      while (k >= t && cr(H[k - 2], H[k - 1], p.get(i)) <= 0) k--;
      H[k++] = p.get(i);
    }
    List<double[]> r = new ArrayList<>();
    for (int i = 0; i < k - 1; i++) r.add(H[i]);
    return r;
  }

  private static double cr(double[] o, double[] a, double[] b) {
    return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0]);
  }

  static List<double[]> reducir(List<double[]> p, int k) {
    while (p.size() > k) {
      int mi = 0;
      double ma = Double.MAX_VALUE;
      int n = p.size();
      for (int i = 0; i < n; i++) {
        double[] a = p.get((i + n - 1) % n);
        double[] b = p.get(i);
        double[] c = p.get((i + 1) % n);
        double ar = Math.abs((b[0] - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (b[1] - a[1]));
        if (ar < ma) {
          ma = ar;
          mi = i;
        }
      }
      p.remove(mi);
    }
    return p;
  }

  static double[] cruce(double[] a1, double[] b1, double[] a2, double[] b2) {
    double d1x = b1[0] - a1[0];
    double d1y = b1[1] - a1[1];
    double d2x = b2[0] - a2[0];
    double d2y = b2[1] - a2[1];
    double den = d1x * d2y - d1y * d2x;
    if (Math.abs(den) < 1e-6) return null;
    double u = ((a2[0] - a1[0]) * d2y - (a2[1] - a1[1]) * d2x) / den;
    return new double[] {a1[0] + u * d1x, a1[1] + u * d1y};
  }

  /** Área con signo (positiva = sentido horario a la vista, con y hacia abajo). */
  static double areaSigno(double[] q) {
    double a = 0;
    for (int i = 0; i < 4; i++) {
      int j = (i + 1) % 4;
      a += q[2 * i] * q[2 * j + 1] - q[2 * j] * q[2 * i + 1];
    }
    return a / 2;
  }

  static double area(double[] q) {
    return Math.abs(areaSigno(q));
  }

  static boolean convexo(double[] q) {
    int s = 0;
    for (int i = 0; i < 4; i++) {
      double ax = q[2 * i];
      double ay = q[2 * i + 1];
      double bx = q[(2 * i + 2) % 8];
      double by = q[(2 * i + 3) % 8];
      double cx = q[(2 * i + 4) % 8];
      double cy = q[(2 * i + 5) % 8];
      double c = (bx - ax) * (cy - by) - (by - ay) * (cx - bx);
      if (!Double.isFinite(c) || Math.abs(c) < 1e-9) return false;
      int sg = c > 0 ? 1 : -1;
      if (s == 0) s = sg;
      else if (sg != s) return false;
    }
    return true;
  }

  static boolean dentro(double[] q, double x, double y) {
    int s = 0;
    for (int i = 0; i < 4; i++) {
      double ax = q[2 * i];
      double ay = q[2 * i + 1];
      double bx = q[(2 * i + 2) % 8];
      double by = q[(2 * i + 3) % 8];
      double c = (bx - ax) * (y - ay) - (by - ay) * (x - ax);
      int sg = c >= 0 ? 1 : -1;
      if (s == 0) s = sg;
      else if (sg != s) return false;
    }
    return true;
  }

  /**
   * Ordena las esquinas en sentido horario a la vista (y hacia abajo). Sin referencia empieza por la
   * de arriba a la izquierda; con referencia, por la que mejor coincide con ella.
   */
  public static double[] ordenar(double[] q, double[] ref) {
    double cx = (q[0] + q[2] + q[4] + q[6]) / 4;
    double cy = (q[1] + q[3] + q[5] + q[7]) / 4;
    Integer[] ix = {0, 1, 2, 3};
    Arrays.sort(
        ix,
        (a, b) ->
            Double.compare(
                Math.atan2(q[2 * a + 1] - cy, q[2 * a] - cx),
                Math.atan2(q[2 * b + 1] - cy, q[2 * b] - cx)));
    double[] s = new double[8];
    for (int i = 0; i < 4; i++) {
      s[2 * i] = q[2 * ix[i]];
      s[2 * i + 1] = q[2 * ix[i] + 1];
    }
    int sh = 0;
    if (ref != null) {
      double bd = Double.MAX_VALUE;
      for (int k = 0; k < 4; k++) {
        double dd = 0;
        for (int i = 0; i < 4; i++)
          dd += Math.hypot(s[2 * ((i + k) % 4)] - ref[2 * i], s[2 * ((i + k) % 4) + 1] - ref[2 * i + 1]);
        if (dd < bd) {
          bd = dd;
          sh = k;
        }
      }
    } else {
      double bm = Double.MAX_VALUE;
      for (int i = 0; i < 4; i++)
        if (s[2 * i] + s[2 * i + 1] < bm) {
          bm = s[2 * i] + s[2 * i + 1];
          sh = i;
        }
    }
    double[] o = new double[8];
    for (int i = 0; i < 4; i++) {
      o[2 * i] = s[2 * ((i + sh) % 4)];
      o[2 * i + 1] = s[2 * ((i + sh) % 4) + 1];
    }
    return o;
  }

  /** Distancia media entre esquinas de dos cuadriláteros. */
  public static double distMedia(double[] a, double[] b) {
    double s = 0;
    for (int i = 0; i < 4; i++) s += Math.hypot(a[2 * i] - b[2 * i], a[2 * i + 1] - b[2 * i + 1]);
    return s / 4;
  }

  public static double diagonal(double[] q) {
    return Math.max(Math.hypot(q[4] - q[0], q[5] - q[1]), Math.hypot(q[6] - q[2], q[7] - q[3]));
  }

  // =====================================================================================
  // Geometría 3D: de las 4 esquinas a la pose de la hoja
  // =====================================================================================

  /** Resuelve M x = b (n x n, por filas) con pivoteo parcial. null si es singular. */
  static double[] resolver(double[] M, double[] b, int n) {
    double[] A = M.clone();
    double[] x = b.clone();
    for (int c = 0; c < n; c++) {
      int p = c;
      for (int r = c + 1; r < n; r++) if (Math.abs(A[r * n + c]) > Math.abs(A[p * n + c])) p = r;
      if (Math.abs(A[p * n + c]) < 1e-12) return null;
      if (p != c) {
        for (int k = 0; k < n; k++) {
          double t = A[c * n + k];
          A[c * n + k] = A[p * n + k];
          A[p * n + k] = t;
        }
        double t = x[c];
        x[c] = x[p];
        x[p] = t;
      }
      for (int r = 0; r < n; r++) {
        if (r == c) continue;
        double f = A[r * n + c] / A[c * n + c];
        if (f == 0) continue;
        for (int k = c; k < n; k++) A[r * n + k] -= f * A[c * n + k];
        x[r] -= f * x[c];
      }
    }
    for (int i = 0; i < n; i++) x[i] /= A[i * n + i];
    return x;
  }

  /** Homografía (3x3 por filas, h22 = 1) que lleva src (4 puntos) a dst (4 puntos). */
  static double[] homografia(double[] src, double[] dst) {
    double[] M = new double[64];
    double[] b = new double[8];
    for (int i = 0; i < 4; i++) {
      double u = src[2 * i];
      double v = src[2 * i + 1];
      double x = dst[2 * i];
      double y = dst[2 * i + 1];
      int r = 2 * i;
      double[] f1 = {u, v, 1, 0, 0, 0, -u * x, -v * x};
      double[] f2 = {0, 0, 0, u, v, 1, -u * y, -v * y};
      System.arraycopy(f1, 0, M, r * 8, 8);
      System.arraycopy(f2, 0, M, (r + 1) * 8, 8);
      b[r] = x;
      b[r + 1] = y;
    }
    double[] s = resolver(M, b, 8);
    if (s == null) return null;
    return new double[] {s[0], s[1], s[2], s[3], s[4], s[5], s[6], s[7], 1};
  }

  /** Esquinas del modelo en el plano de la hoja (x, z), en el orden de las esquinas de la imagen. */
  static double[] modelo(double W, double H) {
    return new double[] {-W / 2, -H / 2, W / 2, -H / 2, W / 2, H / 2, -W / 2, H / 2};
  }

  /** Relación alto/ancho (lado q0-q3 entre lado q0-q1) que se deduce de la perspectiva. */
  public static double aspecto(double[] q, double fx, double fy, double cx, double cy) {
    double[] Hm = homografia(new double[] {0, 0, 1, 0, 1, 1, 0, 1}, q);
    if (Hm == null) return Double.NaN;
    double[] m1 = {(Hm[0] - cx * Hm[6]) / fx, (Hm[3] - cy * Hm[6]) / fy, Hm[6]};
    double[] m2 = {(Hm[1] - cx * Hm[7]) / fx, (Hm[4] - cy * Hm[7]) / fy, Hm[7]};
    return RastreoCercano.len(m2) / RastreoCercano.len(m1);
  }

  /** Último error de reproyección (píxeles, RMS) de poseDesdeQuad. */
  public double errorPose = 0;

  /**
   * Pose de la hoja T_CP (plano -> cámara, convención visión) a partir de sus 4 esquinas en la imagen.
   * El plano de la hoja es y = 0 con la normal (+y) hacia la cámara; ancho W en x, alto H en z.
   * Devuelve null si la geometría no tiene sentido.
   */
  public double[] poseDesdeQuad(double[] q, double fx, double fy, double cx, double cy, double W, double H) {
    double[] Hm = homografia(modelo(W, H), q);
    if (Hm == null) return null;
    double[] m1 = {(Hm[0] - cx * Hm[6]) / fx, (Hm[3] - cy * Hm[6]) / fy, Hm[6]};
    double[] m2 = {(Hm[1] - cx * Hm[7]) / fx, (Hm[4] - cy * Hm[7]) / fy, Hm[7]};
    double[] m3 = {(Hm[2] - cx * Hm[8]) / fx, (Hm[5] - cy * Hm[8]) / fy, Hm[8]};
    double lam = 2 / (RastreoCercano.len(m1) + RastreoCercano.len(m2));
    if (m3[2] * lam < 0) lam = -lam;
    double[] a = RastreoCercano.norm(RastreoCercano.scale(m1, lam));
    double[] b = RastreoCercano.norm(RastreoCercano.scale(m2, lam));
    double[] s = RastreoCercano.norm(RastreoCercano.add(a, b));
    double[] d = RastreoCercano.norm(RastreoCercano.sub(a, b));
    double k = Math.sqrt(0.5);
    double[] r1 = RastreoCercano.scale(RastreoCercano.add(s, d), k);
    double[] r3 = RastreoCercano.scale(RastreoCercano.sub(s, d), k);
    double[] r2 = RastreoCercano.cross(r3, r1);
    double[] t = RastreoCercano.scale(m3, lam);
    if (RastreoCercano.dot(r2, t) > 0) return null; // la normal no mira a la cámara: orden al revés
    double[] R = {r1[0], r2[0], r3[0], r1[1], r2[1], r3[1], r1[2], r2[2], r3[2]};
    double[] p = Geo.pose(R, t);
    return refinar(p, q, fx, fy, cx, cy, W, H);
  }

  /**
   * Pose T_CP ajustada directamente a los puntos de orilla encontrados (distancia punto-recta a cada
   * lado proyectado del modelo), con un empuje suave hacia la pose inicial para lo que las orillas
   * vistas no determinan (por ejemplo, con solo dos lados). Robusta (Tukey). errorPose queda en
   * píxeles (RMS de las distancias).
   */
  public double[] poseDesdeLados(Res r, double[] Tcp0, double fx, double fy, double cx, double cy, double W, double H) {
    int n = 0;
    for (int k = 0; k < 4; k++) if (r.pts[k] != null) n += r.pts[k].length / 2;
    if (n < 8) return null;
    double[] p = Tcp0.clone();
    double dist = Math.max(0.03, RastreoCercano.len(new double[] {p[9], p[10], p[11]}));
    // empuje hacia la inicial: 1 px por cada 0.5° de giro o 2 % de la distancia
    double wr = 1.0 / Math.toRadians(0.5);
    double wt = 1.0 / (0.02 * dist);
    double[] wts = new double[n];
    java.util.Arrays.fill(wts, 1);
    double[] r0 = residuoLados(p, Tcp0, r, fx, fy, cx, cy, W, H, wr, wt, n);
    if (r0 == null) return null;
    for (int it = 0; it < 9; it++) {
      int m = r0.length;
      double[] J = new double[m * 6];
      double e = 1e-6;
      for (int k = 0; k < 6; k++) {
        double[] rk = residuoLados(mover(p, k, e), Tcp0, r, fx, fy, cx, cy, W, H, wr, wt, n);
        if (rk == null) return null;
        for (int i = 0; i < m; i++) J[i * 6 + k] = (rk[i] - r0[i]) / e;
      }
      // pesos robustos de los puntos: primero amplios (Huber, se acerca aunque empiece lejos),
      // luego estrictos (Tukey, c = 3 px: ignora la mano, el lápiz y otras orillas)
      for (int i = 0; i < n; i++) {
        if (it < 3) {
          double c = 12.0;
          wts[i] = Math.abs(r0[i]) <= c ? 1 : c / Math.abs(r0[i]);
        } else {
          double u = r0[i] / 3.0;
          wts[i] = Math.abs(u) < 1 ? (1 - u * u) * (1 - u * u) : 0;
        }
      }
      double[] A = new double[36];
      double[] g = new double[6];
      for (int i = 0; i < m; i++) {
        double wi = i < n ? wts[i] : 1;
        if (wi == 0) continue;
        for (int a = 0; a < 6; a++) {
          g[a] -= wi * J[i * 6 + a] * r0[i];
          for (int b = 0; b < 6; b++) A[a * 6 + b] += wi * J[i * 6 + a] * J[i * 6 + b];
        }
      }
      for (int a = 0; a < 6; a++) A[a * 6 + a] *= 1.0001;
      double[] dx = resolver(A, g, 6);
      if (dx == null) break;
      double[] pn = p;
      for (int k = 0; k < 6; k++) pn = mover(pn, k, dx[k]);
      double[] rn = residuoLados(pn, Tcp0, r, fx, fy, cx, cy, W, H, wr, wt, n);
      if (rn == null) break;
      p = pn;
      r0 = rn;
      if (it >= 3 && RastreoCercano.len(dx) < 1e-9) break;
    }
    double s2 = 0;
    double sw = 0;
    for (int i = 0; i < n; i++) {
      double wi = Math.abs(r0[i]) < 3 ? 1 : 0;
      s2 += wi * r0[i] * r0[i];
      sw += wi;
    }
    if (sw < 0.6 * n) {
      errorPose = 99;
      return p;
    }
    errorPose = Math.sqrt(s2 / Math.max(1, sw));
    return p;
  }

  /** Residuos: distancia de cada punto a su lado proyectado (px) + 6 de empuje a la inicial. */
  private static double[] residuoLados(
      double[] Tcp, double[] Tcp0, Res r, double fx, double fy, double cx, double cy, double W, double H,
      double wr, double wt, int n) {
    double[] q = proyectarCP(Tcp, fx, fy, cx, cy, W, H);
    if (q == null) return null;
    double[] res = new double[n + 6];
    int i = 0;
    for (int k = 0; k < 4; k++) {
      double[] v = r.pts[k];
      if (v == null) continue;
      double ax = q[2 * k];
      double ay = q[2 * k + 1];
      double bx = q[(2 * k + 2) % 8];
      double by = q[(2 * k + 3) % 8];
      double L = Math.hypot(bx - ax, by - ay);
      if (L < 1e-9) return null;
      double nx = -(by - ay) / L;
      double ny = (bx - ax) / L;
      for (int j = 0; j < v.length; j += 2) res[i++] = (v[j] - ax) * nx + (v[j + 1] - ay) * ny;
    }
    double[] w = RastreoCercano.log3(RastreoCercano.mul3(RastreoCercano.trans3(Geo.rot(Tcp0)), Geo.rot(Tcp)));
    for (int k = 0; k < 3; k++) res[n + k] = wr * w[k];
    for (int k = 0; k < 3; k++) res[n + 3 + k] = wt * (Tcp[9 + k] - Tcp0[9 + k]);
    return res;
  }

  /** Proyecta las esquinas de la hoja con la pose T_CP. null si alguna queda detrás de la cámara. */
  public static double[] proyectarCP(double[] Tcp, double fx, double fy, double cx, double cy, double W, double H) {
    double[] m = modelo(W, H);
    double[] q = new double[8];
    for (int i = 0; i < 4; i++) {
      double x = m[2 * i];
      double z = m[2 * i + 1];
      double X = Tcp[0] * x + Tcp[2] * z + Tcp[9];
      double Y = Tcp[3] * x + Tcp[5] * z + Tcp[10];
      double Z = Tcp[6] * x + Tcp[8] * z + Tcp[11];
      if (Z < 0.005) return null;
      q[2 * i] = fx * X / Z + cx;
      q[2 * i + 1] = fy * Y / Z + cy;
    }
    return q;
  }

  /** Igual, con la pose de la cámara en la hoja T_PC (la que usa el resto de la app). */
  public static double[] proyectar(double[] Tpc, double fx, double fy, double cx, double cy, double W, double H) {
    return proyectarCP(Geo.inversa(Tpc), fx, fy, cx, cy, W, H);
  }

  /** Gauss-Newton sobre los 6 grados de libertad: pose rígida que mejor reproyecta las 4 esquinas. */
  private double[] refinar(double[] p0, double[] q, double fx, double fy, double cx, double cy, double W, double H) {
    double[] p = p0.clone();
    double[] r0 = residuo(p, q, fx, fy, cx, cy, W, H);
    if (r0 == null) return null;
    for (int it = 0; it < 6; it++) {
      double[] J = new double[8 * 6];
      double e = 1e-6;
      for (int k = 0; k < 6; k++) {
        double[] pk = mover(p, k, e);
        double[] rk = residuo(pk, q, fx, fy, cx, cy, W, H);
        if (rk == null) return null;
        for (int i = 0; i < 8; i++) J[i * 6 + k] = (rk[i] - r0[i]) / e;
      }
      double[] A = new double[36];
      double[] g = new double[6];
      for (int i = 0; i < 8; i++)
        for (int a = 0; a < 6; a++) {
          g[a] -= J[i * 6 + a] * r0[i];
          for (int b = 0; b < 6; b++) A[a * 6 + b] += J[i * 6 + a] * J[i * 6 + b];
        }
      for (int a = 0; a < 6; a++) A[a * 6 + a] *= 1.0001;
      double[] dx = resolver(A, g, 6);
      if (dx == null) break;
      double[] pn = p;
      for (int k = 0; k < 6; k++) pn = mover(pn, k, dx[k]);
      double[] rn = residuo(pn, q, fx, fy, cx, cy, W, H);
      if (rn == null) break;
      if (sq(rn) > sq(r0)) break;
      p = pn;
      r0 = rn;
      if (RastreoCercano.len(dx) < 1e-9) break;
    }
    errorPose = Math.sqrt(sq(r0) / 8);
    return p;
  }

  private static double sq(double[] v) {
    double s = 0;
    for (double x : v) s += x * x;
    return s;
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

  private static double[] residuo(double[] Tcp, double[] q, double fx, double fy, double cx, double cy, double W, double H) {
    double[] pr = proyectarCP(Tcp, fx, fy, cx, cy, W, H);
    if (pr == null) return null;
    double[] r = new double[8];
    for (int i = 0; i < 8; i++) r[i] = pr[i] - q[i];
    return r;
  }
}
