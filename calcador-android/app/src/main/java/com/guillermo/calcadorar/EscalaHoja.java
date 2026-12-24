package com.guillermo.calcadorar;

import java.util.Arrays;

/**
 * Mide el tamaño real de la hoja (metros) comparando cuánto se movió el celular según ARCore con
 * cuánto se movió según las orillas de la hoja.
 *
 * <p>Las orillas dan la posición de la cámara respecto a la hoja, pero solo "en anchos de hoja" (una
 * hoja el doble de grande al doble de distancia se ve igual). ARCore da el movimiento en metros
 * (giroscopio + acelerómetro). La razón entre los dos desplazamientos es el ancho de la hoja.
 * Se usa la mediana de muchas parejas de cuadros para que un error aislado no la mueva.
 */
public final class EscalaHoja {
  private static final int MAXM = 90;
  // cada muestra nueva se compara con hasta 90 anteriores: con 300 razones la mediana solo "recordaba"
  // las últimas 3 o 4 muestras y se dejaba llevar (en la grabación real bajó de 24 a 16 cm)
  private static final int MAXR = 3000;
  /** Desplazamiento mínimo entre dos muestras para que su razón cuente (m). */
  static final double BASE_MIN = 0.04;

  private final double[][] pm = new double[MAXM][];
  private final double[][] cu = new double[MAXM][];
  private int nm = 0;
  private int im = 0;
  private final double[] razones = new double[MAXR];
  private int nr = 0;
  private int ir = 0;

  /**
   * ARCore perdió el rastreo: su mundo puede quedar movido al volver, así que no se comparan
   * muestras de antes con las de después (se conservan las razones ya medidas).
   */
  public void cortar() {
    nm = 0;
    im = 0;
  }

  public void reiniciar() {
    nm = 0;
    im = 0;
    nr = 0;
    ir = 0;
  }

  /**
   * @param camMundo centro de la cámara en el mundo de ARCore (m)
   * @param camHoja1 centro de la cámara en el marco de la hoja, para una hoja de ancho 1
   * @param Rmh giro mundo <- hoja (9, por filas)
   */
  public void agregar(double[] camMundo, double[] camHoja1, double[] Rmh) {
    double[] c = RastreoCercano.mulv(Rmh, camHoja1);
    for (int j = 0; j < nm; j++) {
      double[] dp = RastreoCercano.sub(camMundo, pm[j]);
      double[] dc = RastreoCercano.sub(c, cu[j]);
      double lp = RastreoCercano.len(dp);
      double lc = RastreoCercano.len(dc);
      if (lp < BASE_MIN || lc < 1e-6) continue;
      double cos = RastreoCercano.dot(dp, dc) / (lp * lc);
      if (cos < 0.9) continue; // las dos medidas no apuntan igual: una de las dos está mal
      razones[ir] = lp / lc;
      ir = (ir + 1) % MAXR;
      if (nr < MAXR) nr++;
    }
    pm[im] = camMundo.clone();
    cu[im] = c;
    im = (im + 1) % MAXM;
    if (nm < MAXM) nm++;
  }

  public int razones() {
    return nr;
  }

  /** Ancho estimado de la hoja (m), o NaN si aún no hay suficientes datos. */
  public double ancho() {
    if (nr < 20) return Double.NaN;
    double[] v = Arrays.copyOf(razones, nr);
    Arrays.sort(v);
    return v[nr / 2];
  }
}
