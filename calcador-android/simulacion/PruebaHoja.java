import com.guillermo.calcadorar.RastreoHoja;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.PrintWriter;
import java.nio.file.Files;
import javax.imageio.ImageIO;

/**
 * Banco de prueba del rastreador de orillas con un video real (cuadros grises crudos).
 * Uso: java PruebaHoja video.gray ancho alto salida/ [cuadros_a_dibujar...]
 *
 * <p>Sin ARCore: la predicción es el cuadro anterior + velocidad. Si se pierde, vuelve a detectar
 * usando el centro de la última hoja como semilla. Escribe un CSV por cuadro y PNGs con la hoja
 * marcada para revisar a ojo.
 */
public class PruebaHoja {
  public static void main(String[] a) throws Exception {
    byte[] all = Files.readAllBytes(new File(a[0]).toPath());
    int w = Integer.parseInt(a[1]);
    int h = Integer.parseInt(a[2]);
    File out = new File(a[3]);
    out.mkdirs();
    java.util.Set<Integer> dibujar = new java.util.HashSet<>();
    for (int i = 4; i < a.length; i++) dibujar.add(Integer.parseInt(a[i]));
    int nf = all.length / (w * h);
    RastreoHoja rh = new RastreoHoja();
    double[] Q = null;
    double[] V = new double[8];
    int perdido = 0;
    int conHoja = 0;
    int detecciones = 0;
    long tSeg = 0;
    long tDet = 0;
    int nSeg = 0;
    int nDet = 0;
    double[] semilla = {w / 2.0, h / 2.0};
    PrintWriter csv = new PrintWriter(new File(out, "hoja.csv"));
    csv.println("cuadro,estado,buenos,calidad,x0,y0,x1,y1,x2,y2,x3,y3,f_est");
    for (int f = 0; f < nf; f++) {
      byte[] y = new byte[w * h];
      System.arraycopy(all, f * w * h, y, 0, w * h);
      rh.imagen(y, w, h, w);
      RastreoHoja.Res r = null;
      String estado = "nada";
      if (Q != null) {
        double[] pred = new double[8];
        for (int i = 0; i < 8; i++) pred[i] = Q[i] + V[i];
        long t0 = System.nanoTime();
        r = rh.seguir(pred, 12, false);
        if (r == null || r.buenos < 2) r = rh.seguir(pred, 28, false);
        tSeg += System.nanoTime() - t0;
        nSeg++;
        if (r != null && r.buenos >= 2 && r.calidad > 0.12) {
          for (int i = 0; i < 8; i++) V[i] = (r.q[i] - Q[i]) * 0.6;
          Q = r.q.clone();
          perdido = 0;
          estado = "sigue";
        } else {
          r = null;
          perdido++;
          for (int i = 0; i < 8; i++) V[i] *= 0.4;
          estado = "pierde";
        }
      }
      if (Q == null || perdido > 5) {
        long t0 = System.nanoTime();
        RastreoHoja.Res d = rh.detectar(semilla[0], semilla[1]);
        if (d == null) d = rh.detectar(-1, -1);
        tDet += System.nanoTime() - t0;
        nDet++;
        if (d != null) {
          r = d;
          Q = d.q.clone();
          V = new double[8];
          perdido = 0;
          detecciones++;
          estado = "detecta";
        } else if (perdido > 5) {
          Q = null;
        }
      }
      if (Q != null) {
        semilla[0] = (Q[0] + Q[2] + Q[4] + Q[6]) / 4;
        semilla[1] = (Q[1] + Q[3] + Q[5] + Q[7]) / 4;
      }
      double fEst = Double.NaN;
      if (r != null && r.buenos == 4) {
        fEst = focal(r.q, w / 2.0, h / 2.0);
        conHoja++;
      } else if (r != null) conHoja++;
      StringBuilder sb = new StringBuilder();
      sb.append(f).append(',').append(estado).append(',').append(r == null ? 0 : r.buenos).append(',');
      sb.append(r == null ? 0 : String.format("%.3f", r.calidad));
      for (int i = 0; i < 8; i++) sb.append(',').append(Q == null ? "" : String.format("%.2f", Q[i]));
      sb.append(',').append(Double.isNaN(fEst) ? "" : String.format("%.1f", fEst));
      csv.println(sb);
      if (dibujar.contains(f)) pintar(y, w, h, Q, r, new File(out, String.format("c%03d.png", f)));
    }
    csv.close();
    System.out.printf(
        "cuadros %d, con hoja %d (%.0f%%), detecciones %d, seguir %.2f ms, detectar %.1f ms%n",
        nf, conHoja, 100.0 * conHoja / nf, detecciones, tSeg / 1e6 / Math.max(1, nSeg),
        tDet / 1e6 / Math.max(1, nDet));
  }

  /** Focal (px) que hace que el cuadrilátero sea un rectángulo, con el punto principal al centro. */
  static double focal(double[] q, double cx, double cy) {
    double[] qq = q.clone();
    for (int i = 0; i < 4; i++) {
      qq[2 * i] -= cx;
      qq[2 * i + 1] -= cy;
    }
    // homografía del cuadrado unidad a la imagen (sin el punto principal)
    double[] H = Hu(qq);
    if (H == null) return Double.NaN;
    double num = -(H[0] * H[1] + H[3] * H[4]);
    double den = H[6] * H[7];
    if (Math.abs(den) < 1e-12) return Double.NaN;
    double f2 = num / den;
    return f2 > 0 ? Math.sqrt(f2) : Double.NaN;
  }

  static double[] Hu(double[] q) {
    try {
      java.lang.reflect.Method m =
          RastreoHoja.class.getDeclaredMethod("homografia", double[].class, double[].class);
      m.setAccessible(true);
      return (double[]) m.invoke(null, new double[] {0, 0, 1, 0, 1, 1, 0, 1}, q);
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  static void pintar(byte[] y, int w, int h, double[] Q, RastreoHoja.Res r, File f) throws Exception {
    BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    for (int j = 0; j < h; j++)
      for (int i = 0; i < w; i++) {
        int v = y[j * w + i] & 0xff;
        im.setRGB(i, j, (v << 16) | (v << 8) | v);
      }
    Graphics2D g = im.createGraphics();
    g.setStroke(new BasicStroke(2f));
    if (Q != null)
      for (int k = 0; k < 4; k++) {
        boolean ok = r != null && r.lado[k];
        g.setColor(ok ? new Color(255, 60, 120) : new Color(80, 160, 255));
        g.drawLine(
            (int) Q[2 * k], (int) Q[2 * k + 1], (int) Q[(2 * k + 2) % 8], (int) Q[(2 * k + 3) % 8]);
      }
    g.dispose();
    ImageIO.write(im, "png", f);
  }
}
