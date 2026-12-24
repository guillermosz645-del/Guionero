package com.guillermo.calcadorar;

/**
 * La hoja como ancla: geometría de la colocación, medición de las orillas en cada cuadro, corrección
 * de dónde está la hoja en el mundo de ARCore y medición de su tamaño real.
 *
 * <p>Convenciones (las de Geo): poses {R(9, por filas), t(3)} con X_destino = R X_origen + t.
 * "Hoja" = marco del ancla: plano y = 0, normal +y hacia la cámara, ancho W en x, alto H en z.
 * Cámara de visión: x derecha, y abajo, z hacia adelante. Java puro para probarlo fuera del celular.
 */
public final class HojaAncla {
  public final RastreoHoja rast = new RastreoHoja();
  final EscalaHoja escala = new EscalaHoja();

  /** Tamaño real (m): ancho (eje x, lado q0-q1) y alto (eje z). */
  public double W = 0.28;
  public double H = 0.21;
  /** Corrección ancla -> hoja que van midiendo las orillas. */
  public double[] corr = identidad();
  /** Lados vistos en la última medición. */
  public int buenos = 0;
  /** Calidad (fracción de muestras en línea) de la última medición. */
  public double calidad = 0;
  /** Último cuadrilátero medido (píxeles de la imagen de CPU), para diagnóstico. */
  public double[] ultimoQuad = null;
  /** Diagnóstico: el último cuadrilátero que se intentó (aunque se rechazara). */
  public double[] intento = null;
  /** Cuadros seguidos sin medir orillas: mientras más, menos se confía en la predicción. */
  public int sinOrillas = 0;
  /** Veces que se volvió a encontrar la hoja completa tras perder sus orillas. */
  public int reubicaciones = 0;
  /** Cuadros sin orillas a partir de los que la predicción ya no basta para buscarlas cerca. */
  static final int INCIERTO = 15;

  static double[] identidad() {
    return Geo.pose(Geo.identidad(), new double[] {0, 0, 0});
  }

  /** Ancho supuesto si ARCore no da una distancia creíble (m); luego se mide el real. */
  static final double W_INICIAL = 0.25;

  public void reiniciar() {
    corr = identidad();
    rast.fueraMax = 1.0;
    escala.reiniciar();
    ultEscala = null;
    revisiones = 0;
    buenos = 0;
    ultimoQuad = null;
    sinOrillas = 0;
  }

  /**
   * Geometría de la colocación a partir de las 4 esquinas detectadas. El tamaño real sale de la
   * distancia que da ARCore en el punto tocado (distHit, m, o <= 0 si no hay): basta con que sea
   * aproximada, luego se afina con el movimiento.
   *
   * @return T_CP (hoja -> cámara de visión) o null
   */
  public double[] colocar(
      double[] q, double fx, double fy, double cx, double cy, double semX, double semY, double distHit) {
    double asp = RastreoHoja.aspecto(q, fx, fy, cx, cy);
    if (!Double.isFinite(asp) || asp < 0.2 || asp > 5) return null;
    double[] pose1 = rast.poseDesdeQuad(q, fx, fy, cx, cy, 1.0, asp);
    if (pose1 == null) return null;
    // tamaño inicial: el que diga la distancia de ARCore al punto tocado, si es creíble; si ARCore
    // "pega" en el piso o en otra superficie lejana, una hoja normal (después se mide la real)
    double w = W_INICIAL;
    if (distHit > 0 && distHit < 1.5) {
      double[] d = RastreoCercano.norm(new double[] {(semX - cx) / fx, (semY - cy) / fy, 1.0});
      double[] n = {pose1[1], pose1[4], pose1[7]};
      double[] p0 = {pose1[9], pose1[10], pose1[11]};
      double den = RastreoCercano.dot(n, d);
      if (Math.abs(den) > 1e-6) {
        double dist1 = RastreoCercano.dot(n, p0) / den;
        if (dist1 > 1e-6) w = distHit / dist1;
      }
      if (!(w >= 0.08 && w <= 0.6)) w = W_INICIAL;
    }
    double[] tcp = rast.poseDesdeQuad(q, fx, fy, cx, cy, w, asp * w);
    if (tcp == null || rast.errorPose > 3.0) return null;
    W = w;
    H = asp * w;
    reiniciar();
    rast.calibrar(q);
    return tcp;
  }

  /**
   * Busca las orillas cerca de donde la predicción dice que están.
   *
   * @param pred pose predicha de la cámara en la hoja, T_PC (visión)
   * @param pFis cámara física (OpenGL) en el mundo de ARCore, o null si ARCore no rastrea
   * @param pAncla ancla en el mundo de ARCore (o null)
   * @return pose medida T_PC, o null si no se vieron orillas suficientes
   */
  /** Diagnóstico (pruebas): si no es null, se anota por qué se rechaza cada medición. */
  public java.util.function.Consumer<String> dep = null;

  private void anota(String m) {
    if (dep != null) dep.accept(m);
  }

  public double[] medir(
      byte[] y, int w, int h, int stride, double fx, double fy, double cx, double cy,
      double[] pred, double[] pFis, double[] pAncla) {
    buenos = 0;
    boolean reciente = sinOrillas < INCIERTO;
    sinOrillas++;
    double[] q = RastreoHoja.proyectar(pred, fx, fy, cx, cy, W, H);
    if (q == null) return null;
    rast.imagen(y, w, h, stride);
    if (!reciente && sinOrillas % 2 == 0) {
      // reenganche: la predicción se desvió mientras no se veían orillas. Se busca cuánto se corrió
      // la hoja (las orillas más marcadas: la de afuera) antes de seguirlas de cerca.
      double[] d = rast.buscarDesplazamiento(q, Math.min(160, 0.25 * Math.max(w, h)));
      if (d != null && d[2] > 1.15 * d[3] + 1 && Math.hypot(d[0], d[1]) > 2) {
        for (int i = 0; i < 4; i++) {
          q[2 * i] += d[0];
          q[2 * i + 1] += d[1];
        }
        pred = null; // ya no sirve para juzgar coherencia
      }
    }
    // la búsqueda se abre conforme pasa el tiempo sin ver orillas (la predicción se va desviando)
    RastreoHoja.Res r = rast.seguir(q, 10 + Math.min(20, sinOrillas), true);
    if (r == null || r.buenos < 2) r = rast.seguir(q, Math.min(60, 22 + 2 * sinOrillas), true);
    if (r == null || r.buenos < 2 || r.calidad < 0.3) {
      anota(r == null ? "sin lados" : String.format("lados %d cal %.2f", r.buenos, r.calidad));
      return null;
    }
    // tras un rato sin orillas, dos lados sueltos pueden ser otra orilla (la del papel dentro de la
    // tapa, un trazo largo): solo se aceptan 3 o 4 lados bien marcados
    if (!reciente && r.buenos < 4 && (r.buenos < 3 || r.calidad < 0.5)) {
      anota(String.format("incierto: lados %d cal %.2f", r.buenos, r.calidad));
      return null;
    }
    intento = r.q;
    // pose inicial: la de las 4 esquinas si cuadran; si no, la predicha (corrida si hubo reenganche)
    double[] tcp0 = rast.poseDesdeQuad(r.q, fx, fy, cx, cy, W, H);
    if (tcp0 == null && pred != null) tcp0 = Geo.inversa(pred);
    if (tcp0 == null) {
      anota("sin pose inicial");
      return null;
    }
    double[] tcp = rast.poseDesdeLados(r, tcp0, fx, fy, cx, cy, W, H);
    if (tcp == null || rast.errorPose > 1.5) {
      anota(String.format("pose mala: lados %d err %.1f px", r.buenos, rast.errorPose));
      return null;
    }
    double[] tpc = Geo.inversa(tcp);
    // coherente con la predicción: evita engancharse a otra orilla (a menos que se vean las 4)
    if (pred != null) {
      double dAng = Geo.angulo(Geo.rot(tpc), Geo.rot(pred));
      double dPos = Geo.distancia(tpc, pred);
      double altura = Math.max(0.05, Math.abs(pred[10]));
      double maxAng = reciente ? 6.0 : 15.0;
      double maxPos = (reciente ? 0.12 : 0.3) * altura;
      if (r.buenos < 4 && (dAng > maxAng || dPos > maxPos)) {
        anota(String.format("incoherente: lados %d dAng %.1f dPos %.1f cm (max %.1f)", r.buenos, dAng, dPos * 100, maxPos * 100));
        return null;
      }
    } else if (r.buenos < 3 || r.calidad < 0.5) {
      return null;
    }
    // dos lados no fijan todo (por ejemplo, el corrimiento a lo largo de dos lados paralelos): la
    // búsqueda sigue abriéndose hasta ver tres o cuatro
    if (r.buenos >= 3) sinOrillas = 0;
    buenos = r.buenos;
    calidad = r.calidad;
    ultimoQuad = r.q;
    if (pFis != null && pAncla != null) {
      double[] tws = Geo.componer(Geo.glAVision(pFis), tcp);
      double[] c = Geo.componer(Geo.inversa(pAncla), tws);
      double salto = Geo.distancia(c, corr);
      double beta;
      if (r.buenos >= 4 && salto > 0.05) beta = 1.0; // la hoja se movió: se acepta de golpe
      else if (r.buenos >= 4) beta = 0.5;
      else if (r.buenos == 3) beta = 0.35;
      else beta = 0.2;
      corr = Geo.mezclar(corr, c, beta);
      // tamaño real: posición de la cámara en "anchos de hoja" contra metros de ARCore
      if (r.buenos >= 3) {
        double[] cam1 = {tpc[9] / W, tpc[10] / W, tpc[11] / W};
        if (arcoreEstable) escala.agregar(new double[] {pFis[9], pFis[10], pFis[11]}, cam1, Geo.rot(tws));
      }
    }
    return tpc;
  }

  /**
   * Corrige dónde está la hoja en el mundo de ARCore con una pose medida por otra vía (las marcas):
   * así ARCore sigue alineado si luego se pierden las marcas.
   */
  private double[] ultEscala;
  private int cuadrosEstable;
  private int revisiones;
  /** ARCore lleva al menos 1 s rastreando seguido (recién recuperado sus metros no son confiables). */
  public boolean arcoreEstable;

  /** Llamar cada cuadro de cámara con si ARCore está rastreando. */
  public void estadoArcore(boolean rastrea) {
    if (!rastrea) {
      if (cuadrosEstable > 0) escala.cortar();
      cuadrosEstable = 0;
      ultEscala = null;
    } else cuadrosEstable++;
    arcoreEstable = cuadrosEstable >= 30;
  }

  /**
   * Tamaño real con las marcas: cuánto se movió la cámara según el mapa de marcas contra los metros
   * de ARCore. Sin esto, si solo se vieron marcas (sin orillas), el tamaño queda con el error de la
   * colocación (en la prueba real: 27% grande) y al taparse las marcas ARCore movía el dibujo de más.
   */
  public void escalaConMarcas(double[] tpc, double[] pFis) {
    if (pFis == null || !Double.isFinite(W) || !arcoreEstable) return;
    double[] cm = {pFis[9], pFis[10], pFis[11]};
    if (ultEscala != null && RastreoCercano.len(RastreoCercano.sub(cm, ultEscala)) < 0.015) return;
    ultEscala = cm;
    double[] tws = Geo.componer(Geo.glAVision(pFis), Geo.inversa(tpc));
    double[] cam1 = {tpc[9] / W, tpc[10] / W, tpc[11] / W};
    escala.agregar(cm, cam1, Geo.rot(tws));
  }

  public void corregirMundo(double[] tpc, double[] pFis, double[] pAncla, double beta) {
    if (pFis == null || pAncla == null) return;
    double[] tws = Geo.componer(Geo.glAVision(pFis), Geo.inversa(tpc));
    double[] c = Geo.componer(Geo.inversa(pAncla), tws);
    corr = Geo.mezclar(corr, c, beta);
  }

  /**
   * Tras perder las orillas un rato: si la predicción dice que la hoja completa cabe en la vista,
   * la busca de nuevo desde cero (detección completa) y, si la encuentra con su tamaño y forma,
   * corrige de golpe. Es pesado: el que llama lo hace cada varios cuadros.
   *
   * @return la pose medida T_PC, o null
   */
  public double[] reubicar(
      byte[] y, int w, int h, int stride, double fx, double fy, double cx, double cy,
      double[] pred, double[] pFis, double[] pAncla) {
    double[] qp = RastreoHoja.proyectar(pred, fx, fy, cx, cy, W, H);
    if (qp == null) return null;
    double m = 0.02 * w;
    for (int i = 0; i < 4; i++)
      if (qp[2 * i] < m || qp[2 * i] > w - m || qp[2 * i + 1] < m || qp[2 * i + 1] > h - m) return null;
    rast.imagen(y, w, h, stride);
    double sx = (qp[0] + qp[2] + qp[4] + qp[6]) / 4;
    double sy = (qp[1] + qp[3] + qp[5] + qp[7]) / 4;
    RastreoHoja.Res d = rast.detectar(sx, sy);
    if (d == null) return null;
    double[] q = RastreoHoja.ordenar(d.q, qp);
    // misma forma que la hoja colocada (no otra cosa blanca)
    double asp = RastreoHoja.aspecto(q, fx, fy, cx, cy);
    if (!(Math.abs(asp / (H / W) - 1) < 0.15)) return null;
    double[] tcp = rast.poseDesdeQuad(q, fx, fy, cx, cy, W, H);
    if (tcp == null || rast.errorPose > 3.0) return null;
    double[] tpc = Geo.inversa(tcp);
    // a una distancia parecida a la que cree ARCore (no una hoja distinta)
    double alt = Math.abs(pred[10]);
    if (Math.abs(Math.abs(tpc[10]) - alt) > 0.35 * alt) return null;
    sinOrillas = 0;
    buenos = 4;
    calidad = d.calidad;
    ultimoQuad = q;
    reubicaciones++;
    if (pFis != null && pAncla != null) {
      double[] tws = Geo.componer(Geo.glAVision(pFis), tcp);
      corr = Geo.componer(Geo.inversa(pAncla), tws);
    }
    return tpc;
  }

  /** ¿Conviene intentar reubicar la hoja en este cuadro? */
  public boolean incierto() {
    return sinOrillas >= INCIERTO;
  }

  /**
   * Aplica el tamaño real medido, si cambió lo suficiente. Una hoja f veces más grande vista igual
   * está f veces más lejos: se escala su posición alrededor de la cámara para que no brinque.
   *
   * @return el factor aplicado (1 si no cambió nada)
   */
  public double revisarEscala(double[] pAncla, double[] pFis) {
    double wEst = escala.ancho();
    if (!Double.isFinite(wEst)) return 1;
    // las primeras correcciones pueden ser grandes (la colocación puede errar 30%); después, suaves
    double lim = revisiones < 3 ? 0.2 : 0.06;
    double f = Math.max(1 - lim, Math.min(1 + lim, wEst / W));
    if (Math.abs(f - 1) < 0.02) return 1;
    W *= f;
    H *= f;
    revisiones++;
    double[] pHoja = Geo.componer(pAncla, corr);
    double[] o = new double[3];
    for (int i = 0; i < 3; i++) o[i] = f * pHoja[9 + i] + (1 - f) * pFis[9 + i];
    corr = Geo.componer(Geo.inversa(pAncla), Geo.pose(Geo.rot(pHoja), o));
    return f;
  }

  /** Peso de la corrección por orillas para el modo cerca (-1 = no hay orillas). */
  public double alfa() {
    if (buenos >= 4) return 0.6;
    if (buenos == 3) return 0.45;
    if (buenos == 2) return 0.25;
    return -1;
  }
}
