import com.guillermo.calcadorar.RastreoCercano;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Corre RastreoCercano sobre el video simulado. Convierte la pose de ARCore (GL->visión ya hecha en la simulación). */
public class Prueba {
  static double[] parse(String s) {
    s = s.trim();
    if (s.equals("none")) return null;
    String[] p = s.split("\\s+");
    double[] v = new double[p.length];
    for (int i = 0; i < p.length; i++) v[i] = Double.parseDouble(p[i]);
    return v;
  }
  public static void main(String[] a) throws Exception {
    String pre = a[0];
    boolean usarOptico = a.length < 2 || !a[1].equals("solo-arcore");
    List<String> meta = Files.readAllLines(Paths.get(pre + "_meta.txt"));
    DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(pre + "_frames.bin"), 1 << 20));
    RastreoCercano rc = new RastreoCercano();
    rc.kiRumbo = Double.parseDouble(System.getProperty("ki", "0.08"));
    boolean sinGiro = System.getProperty("singiro") != null;
    PrintWriter out = new PrintWriter(pre + (usarOptico ? System.getProperty("suf", "_est.txt") : "_base.txt"));
    byte[] y = new byte[640 * 480];
    double[] ultima = null;
    long tt = 0;
    int cuenta = -1;
    for (String l : meta) {
      cuenta++;
      in.readFully(y);
      String[] c = l.split("\\|");
      double[] k = parse(c[0]);
      double[] g = sinGiro ? null : parse(c[1]);
      double[] ar = parse(c[2]);
      boolean bueno = c[3].trim().equals("1");
      double[] pose;
      if (usarOptico) {
        long t0 = System.nanoTime();
        rc.procesar(y, 640, 480, 640, k[0], k[1], k[2], k[3], g, ar, bueno);
        tt += System.nanoTime() - t0;
        pose = rc.pose();
        int fi = out.hashCode() == 0 ? 0 : cuenta;
        if (System.getProperty("dep") != null && fi >= 296 && fi <= 320 && fi % 2 == 0) {
          try (DataOutputStream d = new DataOutputStream(new FileOutputStream(pre + "_dep" + fi + ".bin"))) {
            for (float v : rc.depImagen()) d.writeFloat(v);
            d.write(rc.depMascara());
          }
          StringBuilder q = new StringBuilder("dep " + fi + " mano=" + String.format("%.2f", rc.fraccionMano));
          for (double[] pp : rc.depParches) q.append(String.format(" [%.1f,%.1f psr%.0f]", pp[0], pp[1], pp[2]));
          System.out.println(q);
        }
      } else {
        if (ar != null) ultima = ar;
        pose = ultima;
      }
      StringBuilder sb = new StringBuilder();
      sb.append(rc.modo).append(' ').append(rc.parchesBuenos).append(' ').append(String.format("%.1f", rc.psrMedio)).append(' ').append(String.format("%.3f", rc.alfaUsado));
      for (double v : pose) sb.append(' ').append(v);
      out.println(sb);
    }
    out.close();
    if (usarOptico) System.out.printf("tiempo medio por cuadro: %.2f ms, autoverificacion: err=%.1f mm confiable=%b%n", tt / 1e6 / meta.size(), rc.errOptico*1000, rc.confiable()); if (usarOptico) System.out.println("recuperaciones: " + rc.recuperaciones);
  }
}
