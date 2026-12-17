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

  /**
   * Matriz de vista (columnas) para dibujar: mundo <- cámara física estimada, llevada a la cámara
   * orientada a la pantalla con la misma relación que da ARCore (física <- pantalla).
   */
  public static float[] matrizVista(double[] mundoCamFisica, double[] fisicaPantalla) {
    return aColumnas(inversa(componer(mundoCamFisica, fisicaPantalla)));
  }
}
