package com.guillermo.calcadorar;

/**
 * Conversiones de poses entre ARCore (OpenGL: x derecha, y arriba, z hacia atrás) y el rastreador de
 * cerca (visión: x derecha, y abajo, z hacia adelante). Una pose es {R(9, por filas), t(3)} y
 * representa X_destino = R * X_origen + t. Java puro para poder probarlo fuera del celular.
 */
public final class Geo {
  private Geo() {}

  /** F = diag(1, -1, -1): cambia entre cámara OpenGL y cámara de visión (es su propia inversa). */
  static final double[] F = {1, 0, 0, 0, -1, 0, 0, 0, -1};

  /** Matriz 4x4 de columnas (la de Pose.toMatrix de ARCore) -> pose {R, t}. */
  public static double[] desdeColumnas(float[] m) {
    double[] p = new double[12];
    for (int i = 0; i < 3; i++)
      for (int j = 0; j < 3; j++) p[i * 3 + j] = m[j * 4 + i];
    p[9] = m[12];
    p[10] = m[13];
    p[11] = m[14];
    return p;
  }

  /** Pose {R, t} -> matriz 4x4 de columnas para OpenGL. */
  public static float[] aColumnas(double[] p) {
    float[] m = new float[16];
    for (int i = 0; i < 3; i++)
      for (int j = 0; j < 3; j++) m[j * 4 + i] = (float) p[i * 3 + j];
    m[12] = (float) p[9];
    m[13] = (float) p[10];
    m[14] = (float) p[11];
    m[15] = 1;
    return m;
  }

  /** a * b. */
  public static double[] componer(double[] a, double[] b) {
    double[] Ra = rot(a);
    double[] Rb = rot(b);
    double[] R = RastreoCercano.mul3(Ra, Rb);
    double[] t = RastreoCercano.add(RastreoCercano.mulv(Ra, new double[] {b[9], b[10], b[11]}),
        new double[] {a[9], a[10], a[11]});
    return pose(R, t);
  }

  public static double[] inversa(double[] a) {
    double[] RT = RastreoCercano.trans3(rot(a));
    double[] t = RastreoCercano.neg(RastreoCercano.mulv(RT, new double[] {a[9], a[10], a[11]}));
    return pose(RT, t);
  }

  public static double[] rot(double[] p) {
    double[] r = new double[9];
    System.arraycopy(p, 0, r, 0, 9);
    return r;
  }

  public static double[] pose(double[] R, double[] t) {
    double[] p = new double[12];
    System.arraycopy(R, 0, p, 0, 9);
    p[9] = t[0];
    p[10] = t[1];
    p[11] = t[2];
    return p;
  }

  /** Pose de la cámara (OpenGL) respecto al ancla -> convención de visión: R * F. */
  public static double[] glAVision(double[] p) {
    return pose(RastreoCercano.mul3(rot(p), F), new double[] {p[9], p[10], p[11]});
  }

  /** Inverso de glAVision. */
  public static double[] visionAGl(double[] p) {
    return glAVision(p);
  }

  /** Rotación de la cámara (OpenGL) expresada en visión: F * R * F. */
  public static double[] rotGlAVision(double[] R) {
    return RastreoCercano.mul3(RastreoCercano.mul3(F, R), F);
  }

  /**
   * Giro de la cámara entre dos cuadros (cam_anterior <- cam_actual, visión) a partir de dos
   * orientaciones absolutas del sensor (mundo <- dispositivo) y de la extrínseca sensor <- cámara.
   */
  public static double[] giroCamara(double[] RdevAnt, double[] RdevAct, double[] Rsc) {
    double[] dDev = RastreoCercano.mul3(RastreoCercano.trans3(RdevAnt), RdevAct);
    double[] dGl = RastreoCercano.mul3(RastreoCercano.mul3(RastreoCercano.trans3(Rsc), dDev), Rsc);
    return rotGlAVision(dGl);
  }

  public static double[] identidad() {
    return RastreoCercano.ident3();
  }

  /** Giro relativo anterior <- actual entre dos rotaciones absolutas de la cámara OpenGL, en visión. */
  public static double[] giroRelativoGl(double[] RcamAnt, double[] RcamAct) {
    return rotGlAVision(RastreoCercano.mul3(RastreoCercano.trans3(RcamAnt), RcamAct));
  }

  /** Ángulo (grados) entre dos rotaciones. */
  public static double angulo(double[] A, double[] B) {
    double[] w = RastreoCercano.log3(RastreoCercano.mul3(RastreoCercano.trans3(A), B));
    return Math.toDegrees(RastreoCercano.len(w));
  }

  /** Mezcla dos poses: f = 0 da a, f = 1 da b (giro por el camino más corto). */
  public static double[] mezclar(double[] a, double[] b, double f) {
    double[] Ra = rot(a);
    double[] w = RastreoCercano.log3(RastreoCercano.mul3(RastreoCercano.trans3(Ra), rot(b)));
    double[] R = RastreoCercano.mul3(Ra, RastreoCercano.exp3(RastreoCercano.scale(w, f)));
    RastreoCercano.ortonormalizar(R);
    double[] t = new double[3];
    for (int i = 0; i < 3; i++) t[i] = a[9 + i] + f * (b[9 + i] - a[9 + i]);
    return pose(R, t);
  }

  /** Distancia entre las posiciones de dos poses (m). */
  public static double distancia(double[] a, double[] b) {
    return Math.sqrt(sq(a[9] - b[9]) + sq(a[10] - b[10]) + sq(a[11] - b[11]));
  }

  private static double sq(double v) {
    return v * v;
  }

  /** Cuaternión (x, y, z, w) de una rotación por filas, para crear poses de ARCore. */
  public static float[] cuaternion(double[] R) {
    double tr = R[0] + R[4] + R[8];
    double x;
    double y;
    double z;
    double w;
    if (tr > 0) {
      double s = Math.sqrt(tr + 1.0) * 2;
      w = 0.25 * s;
      x = (R[7] - R[5]) / s;
      y = (R[2] - R[6]) / s;
      z = (R[3] - R[1]) / s;
    } else if (R[0] > R[4] && R[0] > R[8]) {
      double s = Math.sqrt(1.0 + R[0] - R[4] - R[8]) * 2;
      w = (R[7] - R[5]) / s;
      x = 0.25 * s;
      y = (R[1] + R[3]) / s;
      z = (R[2] + R[6]) / s;
    } else if (R[4] > R[8]) {
      double s = Math.sqrt(1.0 + R[4] - R[0] - R[8]) * 2;
      w = (R[2] - R[6]) / s;
      x = (R[1] + R[3]) / s;
      y = 0.25 * s;
      z = (R[5] + R[7]) / s;
    } else {
      double s = Math.sqrt(1.0 + R[8] - R[0] - R[4]) * 2;
      w = (R[3] - R[1]) / s;
      x = (R[2] + R[6]) / s;
      y = (R[5] + R[7]) / s;
      z = 0.25 * s;
    }
    double n = Math.sqrt(x * x + y * y + z * z + w * w);
    return new float[] {(float) (x / n), (float) (y / n), (float) (z / n), (float) (w / n)};
  }

  /**
   * Matriz de vista (columnas) para dibujar: mundo <- cámara física estimada, llevada a la cámara
   * orientada a la pantalla con la misma relación que da ARCore (física <- pantalla).
   */
  public static float[] matrizVista(double[] mundoCamFisica, double[] fisicaPantalla) {
    return aColumnas(inversa(componer(mundoCamFisica, fisicaPantalla)));
  }
}
