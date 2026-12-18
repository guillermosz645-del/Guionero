import com.guillermo.calcadorar.Geo;
import com.guillermo.calcadorar.HojaAncla;
import com.guillermo.calcadorar.RastreoCercano;
import com.guillermo.calcadorar.RastreoHoja;
import java.io.File;
import java.util.Random;

/**
 * Simulación 3D del caso real de Guillermo: hoja pegada sobre la tapa de una laptop que está sobre
 * la mesa (1.8 cm más alta e inclinada 2°), mesa con teclado, papel casi sin textura (como se midió
 * en su video), ARCore que deriva de cerca y que al tocar da la distancia a la MESA (plano
 * equivocado), giroscopio con ruido.
 *
 * <p>Compara v4.1 (ancla en la superficie de ARCore + modo cerca) con v4.2 (ancla = la hoja, orillas
 * + ARCore + modo cerca). Mide cuánto se mueve el dibujo respecto al papel desde que se colocó (mm).
 *
 * <p>Uso: java PruebaHoja3D [semilla] [textura_papel] [trazos(0/1)] [sombra(0/1)] [png_dir]
 */
public class PruebaHoja3D {
  static final int W = 640, H = 480;
  static final double FX = 490, FY = 490, CX = 320, CY = 240;
  // geometría (mundo real: y hacia arriba, metros)
  static final double TAPA_Y = 0.018, TAPA_INCL = Math.toRadians(2.0);
  static final double PAPEL_A = 0.140, PAPEL_B = 0.100, TAPA_A = 0.155, TAPA_B = 0.1075;
  static double[] Rl; // tapa: local -> mundo
  static double[] TWC_ACTUAL;
  static String fmt(double[] q) { StringBuilder b = new StringBuilder(); for (int i = 0; i < 4; i++) b.append(String.format("(%.0f,%.0f) ", q[2 * i], q[2 * i + 1])); return b.toString(); }
  static double[] L0 = {0, TAPA_Y, 0};
  static float[] texPapel, texMesa;
  static final int TP = 600, TM = 500;
  static double texAmp = 1.0;
  static boolean trazos = false, sombra = false;
  /** Altura (m) a la que se dibuja de cerca. */
  static double HC = 0.13;
  /** Marcas de lápiz/tape en el papel y trayectoria (0: original, 1: con inclinaciones fuertes). */
  static boolean marcas = false;
  static int tray = 0;
  static double[][] cruces;
  /** Cuadros en que algo tapa toda la vista (mano), y cuadro en que ARCore brinca 3 cm. */
  static int tapaDesde = -1, tapaHasta = -1, salto = -1;

  public static void main(String[] a) throws Exception {
    long semilla = a.length > 0 ? Long.parseLong(a[0]) : 1;
    texAmp = a.length > 1 ? Double.parseDouble(a[1]) : 1.0;
    trazos = a.length > 2 && a[2].equals("1");
    sombra = a.length > 3 && a[3].equals("1");
    File png = a.length > 4 && !a[4].equals("-") ? new File(a[4]) : null;
    if (a.length > 5) HC = Double.parseDouble(a[5]);
    if (a.length > 6) marcas = a[6].equals("1");
    if (a.length > 7) tray = Integer.parseInt(a[7]);
    if (a.length > 8 && a[8].equals("1")) { tapaDesde = 200; tapaHasta = 232; salto = 215; }
    Random rm = new Random(77);
    cruces = new double[28][];
    for (int i = 0; i < cruces.length; i++)
      cruces[i] = new double[] {(rm.nextDouble() - .5) * 0.25, (rm.nextDouble() - .5) * 0.17, rm.nextDouble() * Math.PI, rm.nextInt(3)};
    if (png != null) png.mkdirs();
    Random r = new Random(semilla);
    Rl = rotX(TAPA_INCL);
    texPapel = ruido(TP, r);
    texMesa = ruido(TM, r);

    int NF = 330;
    double[][] Twc = new double[NF][]; // cámara de visión -> mundo real
    for (int f = 0; f < NF; f++) Twc[f] = trayectoria(f, r);

    // ARCore: deriva (más de cerca), error de escala de 2 %
    double[][] arc = new double[NF][];
    double[] drift = Geo.pose(Geo.identidad(), new double[3]);
    for (int f = 0; f < NF; f++) {
      double alt = altura(Twc[f]);
      double s = alt < 0.15 ? 1.5e-3 : alt < 0.25 ? 0.7e-3 : 0.25e-3;
      double sr = alt < 0.15 ? 0.04 : 0.01;
      double[] dw = {r.nextGaussian() * sr, r.nextGaussian() * sr, r.nextGaussian() * sr};
      for (int i = 0; i < 3; i++) dw[i] = Math.toRadians(dw[i]);
      double[] paso = Geo.pose(RastreoCercano_exp(dw), new double[] {r.nextGaussian() * s + (f == salto ? 0.03 : 0), r.nextGaussian() * s, r.nextGaussian() * s + (f == salto ? -0.015 : 0)});
      drift = Geo.componer(paso, drift);
      double[] t = Twc[f].clone();
      for (int i = 9; i < 12; i++) t[i] *= 1.02;
      arc[f] = Geo.componer(drift, t); // cámara de visión en el mundo de ARCore
    }

    // puntos del dibujo sobre el papel (mundo real)
    double[][] P = new double[9][];
    int k = 0;
    for (int i = -1; i <= 1; i++)
      for (int j = -1; j <= 1; j++) P[k++] = enTapa(0.08 * i, 0.06 * j);

    int fCol = 10;
    Metodo viejo = new Metodo(true), nuevo = new Metodo(true), nuevoSinCerca = new Metodo(true);
    viejo.conMarcas = true; // marcas como v4.3
    nuevo.conMarcas = true;
    nuevo.reubica = true; // v4.4: + relocalizador por votos
    nuevoSinCerca.conMarcas = false; // solo orillas (v4.2)
    Metodo[] ms = {viejo, nuevo, nuevoSinCerca};
    double[][] errs = new double[3][NF];
    double[][] jits = new double[3][NF];
    byte[] img = new byte[W * H];
    double[] giroPrev = null;
    // GRABAR=archivo.zip: además escribe una grabación con el formato de la app (para probar Reproducir)
    String grabar = System.getenv("GRABAR");
    java.util.zip.ZipOutputStream zg = grabar == null ? null : new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(grabar));
    StringBuilder csvg = new StringBuilder();
    if (zg != null) { zg.putNextEntry(new java.util.zip.ZipEntry("info.txt")); zg.write("equipo=simulador\n".getBytes()); zg.closeEntry(); }
    for (int f = 0; f < NF; f++) {
      render(Twc[f], img, r);
      if (f >= tapaDesde && f <= tapaHasta) for (int i = 0; i < img.length; i++) img[i] = (byte) (35 + r.nextInt(6));
      TWC_ACTUAL = Twc[f];
      if (png != null && f % 30 == 0) PruebaHoja.pintar(img, W, H, null, null, new File(png, String.format("s%03d.png", f)));
      double[] rot = null;
      if (f > 0) {
        rot = RastreoCercano_mul(RastreoCercano_t(Geo.rot(Twc[f - 1])), Geo.rot(Twc[f]));
        double[] n = {Math.toRadians(r.nextGaussian() * 0.05), Math.toRadians(r.nextGaussian() * 0.05), Math.toRadians(r.nextGaussian() * 0.05)};
        rot = RastreoCercano_mul(rot, RastreoCercano_exp(n));
      }
      double[] pFis = visAGl(arc[f]);
      if (zg != null) {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_BYTE_GRAY);
        bi.getRaster().setDataElements(0, 0, W, H, img);
        javax.imageio.ImageWriter iw = javax.imageio.ImageIO.getImageWritersByFormatName("jpeg").next();
        javax.imageio.ImageWriteParam pr = iw.getDefaultWriteParam();
        pr.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
        pr.setCompressionQuality(0.88f);
        iw.setOutput(javax.imageio.ImageIO.createImageOutputStream(bo));
        iw.write(null, new javax.imageio.IIOImage(bi, null, null), pr);
        iw.dispose();
        zg.putNextEntry(new java.util.zip.ZipEntry(String.format("f%06d.jpg", f)));
        zg.write(bo.toByteArray());
        zg.closeEntry();
        double[] rd = Geo.rot(visAGl(Twc[f]));
        double[] nz = {Math.toRadians(r.nextGaussian() * 0.05), Math.toRadians(r.nextGaussian() * 0.05), Math.toRadians(r.nextGaussian() * 0.05)};
        rd = RastreoCercano_mul(rd, RastreoCercano_exp(nz));
        StringBuilder l = new StringBuilder();
        l.append(f).append(",1,").append(f * 33333333L).append(",1,0,").append(FX).append(',').append(FY).append(',').append(CX).append(',').append(CY).append(',').append(W).append(',').append(H).append(',');
        for (int kk = 0; kk < 12; kk++) l.append(pFis[kk]).append(',');
        for (int kk = 0; kk < 12; kk++) l.append(pFis[kk]).append(',');
        for (int kk = 0; kk < 9; kk++) l.append(rd[kk]).append(',');
        l.append(f > fCol ? 1 : 0).append(',');
        for (int kk = 0; kk < 24; kk++) l.append(',');
        l.append("1,0.28,0.21,");
        for (int kk = 0; kk < 12; kk++) l.append(',');
        l.append("0,0,0,0,99,0,0,0,1,1,-");
        csvg.append(l).append('\n');
      }
      for (int m = 0; m < 3; m++) {
        Metodo me = ms[m];
        if (f == fCol) me.colocar(img, Twc[f], pFis, P);
        if (f == fCol && m == 1 && zg != null) {
          StringBuilder ev = new StringBuilder("#coloca_hoja," + f + "," + me.distCol + "," + CX + "," + CY + ",0,0");
          for (double v : me.qCol) ev.append(',').append(v);
          csvg.append(ev).append('\n');
        }
        else if (f > fCol) me.cuadro(img, pFis, rot, f);
        if (f > fCol) { errs[m][f] = me.error(Twc[f], P); jits[m][f] = me.jit; }
      }
      if (System.getenv("SERIE") != null && f > fCol && f % 10 == 0)
        System.out.printf("f%3d alt %4.1f cm | v41 %5.1f | v42 %5.1f orillas %d cerca modo %d alfa %.2f | sinCerca %5.1f%n", f, altura(Twc[f]) * 100,
            errs[0][f], errs[1][f], nuevo.ha.buenos, nuevo.cerca.modo, nuevo.cerca.alfaUsado, errs[2][f]);
    }
    if (zg != null) {
      String cab = "cuadro,img,ts,rastrea,razon,fx,fy,cx,cy,w,h,";
      for (String pre : new String[] {"pfis", "psen"}) for (int kk = 0; kk < 12; kk++) cab += pre + kk + ",";
      for (int kk = 0; kk < 9; kk++) cab += "rdev" + kk + ",";
      cab += "ancla,";
      for (String pre : new String[] {"pancla", "corr"}) for (int kk = 0; kk < 12; kk++) cab += pre + kk + ",";
      cab += "hoja,W,H,";
      for (int kk = 0; kk < 12; kk++) cab += "pose" + kk + ",";
      cab += "orillas,marcas_usadas,marcas_conf,marcas_total,edad_marcas,ms_marcas,ms_cerca,cerca_perdido,usar_giro,modo_cerca,fuente\n";
      zg.putNextEntry(new java.util.zip.ZipEntry("datos.csv"));
      zg.write((cab + csvg).getBytes());
      zg.closeEntry();
      zg.close();
    }
    String[] nom = {"marcas (v4.3)", "marcas+reubicar (v4.4)", "solo orillas (v4.2)"};
    System.out.printf("textura=%.1f trazos=%b sombra=%b  hoja medida: %.1f x %.1f cm (real papel 28 x 20, tapa 31 x 21.5)%n",
        texAmp, trazos, sombra, nuevo.ha.W * 100, nuevo.ha.H * 100);
    for (int m = 0; m < 3; m++) {
      System.out.printf("%-22s lejos %s | acercándose %s | cerca %s | alejándose %s | oculto %d%n", nom[m],
          tramo(errs[m], 11, 60), tramo(errs[m], 60, 150), tramo(errs[m], 150, 260), tramo(errs[m], 260, NF), ms[m].ocultos);
    for (int mm = 0; mm < 2; mm++)
      System.out.printf("  temblor %-22s lejos %s | 2 %s | 3 %s | 4 %s (mm de un cuadro al otro)%n", nom[mm], tramo(jits[mm], 12, 60), tramo(jits[mm], 60, 150), tramo(jits[mm], 150, 260), tramo(jits[mm], 260, NF));
    }
    System.out.printf("orillas vistas (v4.2): %s  reubicaciones %d%n", nuevo.resumenOrillas(), nuevo.ha.reubicaciones);
    System.out.printf("v4.4: reubicaciones %d; cuadros con pose por marcas %d/%d, marcas en mapa %d (confirmadas %d), tiempo marcas medio %.1f ms, peor %.1f ms%n",
        nuevo.reubicados, nuevo.framesMarcas, NF - fCol - 1, nuevo.marcasR.total(), nuevo.marcasR.confirmadas(), nuevo.msSuma / Math.max(1, nuevo.msN), nuevo.msMax);
  }

  static String tramo(double[] e, int a, int b) {
    double[] v = new double[b - a];
    int n = 0;
    for (int i = a; i < b; i++) if (!Double.isNaN(e[i])) v[n++] = e[i];
    if (n == 0) return "   -   ";
    java.util.Arrays.sort(v, 0, n);
    return String.format("%4.1f/%4.1f", v[n / 2], v[(int) Math.min(n - 1, n * 0.95)]);
  }

  // ---------------------------------------------------------------- métodos
  static class Metodo {
    final boolean hoja;
    boolean usarCerca = true;
    final HojaAncla ha = new HojaAncla();
    final RastreoCercano cerca = new RastreoCercano();
    final com.guillermo.calcadorar.RastreoMarcas marcasR = new com.guillermo.calcadorar.RastreoMarcas();
    boolean conMarcas = false;
    boolean fusion = false;
    boolean reubica = false;
    double[] eAnt = null;
    double jit = Double.NaN;
    int framesMarcas = 0;
    int reubicados = 0;
    double[] ultM, antM;
    int edadM = 99;
    double msMax = 0, msSuma = 0; int msN = 0;
    double[] A; // ancla en el mundo de ARCore
    double[] qCol; double distCol;
    double[][] X; // puntos del dibujo en el marco del ancla
    double[] pose; // cámara en el marco del ancla (visión)
    int ocultos = 0;
    int[] orillas = new int[5];

    Metodo(boolean hoja) {
      this.hoja = hoja;
    }

    void colocar(byte[] img, double[] TwcReal, double[] pFis, double[][] P) {
      // distancia "de ARCore" en el centro de la imagen: la MESA (y = 0), no la tapa
      double[] dir = RastreoCercano_mulv(Geo.rot(TwcReal), RastreoCercano_norm(new double[] {0, 0, 1}));
      double tMesa = -TwcReal[10] / dir[1];
      if (hoja) {
        ha.rast.imagen(img, W, H, W);
        RastreoHoja.Res d = ha.rast.detectar(CX, CY);
        if (d == null) throw new RuntimeException("no detectó la hoja al colocar");
        qCol = d.q.clone(); distCol = tMesa;
        double[] tcp = ha.colocar(d.q, FX, FY, CX, CY, CX, CY, tMesa);
        if (tcp == null) throw new RuntimeException("sin pose al colocar");
        A = Geo.componer(Geo.glAVision(pFis), tcp);
        pose = Geo.inversa(tcp);
      } else {
        // ancla en el punto de la mesa al centro, ejes del mundo (y arriba)
        double[] C = {pFis[9], pFis[10], pFis[11]};
        double[] Rcv = Geo.rot(Geo.glAVision(pFis));
        double[] dAR = RastreoCercano_mulv(Rcv, new double[] {0, 0, 1});
        double[] p = new double[3];
        for (int i = 0; i < 3; i++) p[i] = C[i] + tMesa * dAR[i];
        A = Geo.pose(Geo.identidad(), p);
        pose = Geo.glAVision(Geo.componer(Geo.inversa(A), pFis));
      }
      cerca.fijarPose(pose);
      if (conMarcas) {
        marcasR.reiniciar();
        marcasR.imagen(img, W, H, W, FX, FY, CX, CY);
        marcasR.agregar(pose, hoja ? ha.W : Double.NaN, hoja ? ha.H : Double.NaN, 30);
      }
      // cada punto del dibujo: donde lo ve el método al colocarlo (rayo por su píxel)
      X = new double[P.length][];
      for (int i = 0; i < P.length; i++) {
        double[] u = proyecta(Geo.inversa(TwcReal), P[i]);
        double[] dc = {(u[0] - CX) / FX, (u[1] - CY) / FY, 1};
        double[] o = {pose[9], pose[10], pose[11]};
        double[] dd = RastreoCercano_mulv(Geo.rot(pose), dc);
        double t = -o[1] / dd[1];
        X[i] = new double[] {o[0] + t * dd[0], 0, o[2] + t * dd[2]};
      }
    }

    void cuadro(byte[] img, double[] pFis, double[] rot, int f) {
      if (hoja && f % 30 == 0) {
        double fe = ha.revisarEscala(A, pFis);
        if (fe != 1) {
          marcasR.escalar(fe);
          for (double[] x : X) for (int i = 0; i < 3; i++) x[i] *= fe;
          if (cerca.tienePose()) {
            double[] p = cerca.pose();
            for (int i = 9; i < 12; i++) p[i] *= fe;
            cerca.fijarPose(p);
          }
        }
      }
      double[] pHoja = Geo.componer(A, ha.corr);
      double[] ar = Geo.glAVision(Geo.componer(Geo.inversa(pHoja), pFis));
      double[] pb = null;
      if (hoja) {
        final int ff = f;
        ha.dep = System.getenv("DEPQ") != null && f >= 290 && f < 316 ? (m -> System.out.println("    f" + ff + " " + m)) : null;
        pb = ha.medir(img, W, H, W, FX, FY, CX, CY, ar, pFis, A);
        if (pb == null && ha.incierto() && f % 6 == 0) {
          pb = ha.reubicar(img, W, H, W, FX, FY, CX, CY, ar, pFis, A);
          if (pb != null) cerca.fijarPose(pb);
        }
        orillas[ha.buenos]++;
        if (System.getenv("DEPQ") != null && (f == 297 || f == 299 || f == 305) && ha.intento != null) {
          double[] Tcw = Geo.inversa(TWC_ACTUAL);
          StringBuilder b = new StringBuilder("    medido " + fmt(ha.intento) + "\n    tapa   ");
          for (double[] e : new double[][] {{-TAPA_A, -TAPA_B}, {TAPA_A, -TAPA_B}, {TAPA_A, TAPA_B}, {-TAPA_A, TAPA_B}}) { double[] u = proyecta(Tcw, enTapa(e[0], e[1])); b.append(String.format("(%.0f,%.0f) ", u[0], u[1])); }
          b.append("\n    papel  ");
          for (double[] e : new double[][] {{-PAPEL_A, -PAPEL_B}, {PAPEL_A, -PAPEL_B}, {PAPEL_A, PAPEL_B}, {-PAPEL_A, PAPEL_B}}) { double[] u = proyecta(Tcw, enTapa(e[0], e[1])); b.append(String.format("(%.0f,%.0f) ", u[0], u[1])); }
          System.out.println("    f" + f + "\n" + b);
        }
        if (System.getenv("DEPQ") != null && f >= 255 && f % 5 == 0) {
          try {
            double[] qp = RastreoHoja.proyectar(ar, FX, FY, CX, CY, ha.W, ha.H);
            PruebaHoja.pintar(img, W, H, qp, null, new File(System.getenv("DEPQ"), String.format("p%03d.png", f)));
            System.out.printf("  f%d sinOrillas %d buenos %d pb %s%n", f, ha.sinOrillas, ha.buenos, pb != null);
          } catch (Exception e) { throw new RuntimeException(e); }
        }
        if (pb != null) {
          pHoja = Geo.componer(A, ha.corr);
          ar = Geo.glAVision(Geo.componer(Geo.inversa(pHoja), pFis));
        }
      }
      double alfa = pb != null ? ha.alfa() : -1;
      double[] p = null;
      double[] pm = null;
      if (conMarcas) {
        long t0 = System.nanoTime();
        marcasR.imagen(img, W, H, W, FX, FY, CX, CY);
        double radio = Math.min(40, 16 + 6 * Math.min(edadM, 4));
        boolean orillasBuenas = pb != null && ha.buenos >= 3;
        pm = marcasR.seguir(pb != null ? pb : ar, radio, fusion && orillasBuenas ? 4 : 1);
        if (pm == null && ultM != null && edadM <= 15) {
          // segunda predicción: la última pose buena, girada con el giroscopio (+ su velocidad)
          double[] pg = ultM.clone();
          if (rot != null) pg = Geo.pose(PruebaHoja3D.RastreoCercano_mul(Geo.rot(ultM), rot), new double[] {ultM[9], ultM[10], ultM[11]});
          if (antM != null && edadM == 1) for (int i = 9; i < 12; i++) pg[i] += 0.7 * (ultM[i] - antM[i]);
          pm = marcasR.seguir(pg, radio * 1.5);
        }
        if (pm == null && reubica && edadM >= 3 && f % 3 == 0) {
          pm = marcasR.reubicar(ar, 0.12);
          if (pm != null) reubicados++;
        }
        if (pm == null) edadM++;
        else {
          antM = edadM == 1 ? ultM : null;
          ultM = pm;
          edadM = 1;
        }
        if (pm != null) {
          framesMarcas++;
          if (fusion) {
            // ARCore pone el movimiento (suave, sin retraso); las marcas corrigen su desvío, más fuerte
            // mientras más lejos esté (si ARCore brinca, se sigue a las marcas de inmediato)
            double prof = Math.max(0.05, Math.abs(pm[10]));
            double disc = Geo.distancia(ar, pm) * FX / prof + Math.toRadians(Geo.angulo(Geo.rot(ar), Geo.rot(pm))) * FX;
            double beta = Math.max(0.15, Math.min(1.0, disc / 3.0));
            ha.corregirMundo(pm, pFis, A, beta);
            double[] pH = Geo.componer(A, ha.corr);
            p = Geo.glAVision(Geo.componer(Geo.inversa(pH), pFis));
          } else {
            // si ARCore quedó lejos (brincó o se perdió), se corrige de golpe; si no, a medias
            double b = reubica && Geo.distancia(ar, pm) > 0.01 ? 1.0 : 0.5;
            ha.corregirMundo(pm, pFis, A, b);
            p = pm;
          }
          cerca.fijarPose(p);
        }
        msMax = Math.max(msMax, (System.nanoTime() - t0) / 1e6);
        msSuma += (System.nanoTime() - t0) / 1e6; msN++;
      }
      if (pm != null) {
        // listo: las marcas mandan
      } else if (usarCerca && cerca.confiable()) {
        if (Math.abs(ar[10]) > 0.40) cerca.fijarPose(ar);
        else cerca.procesar(img, W, H, W, FX, FY, CX, CY, rot, ar, true, alfa);
        if (cerca.tienePose() && !cerca.perdido) p = cerca.pose();
      } else p = ar;
      if (p == null) ocultos++;
      pose = p;
      if (conMarcas && p != null) {
        marcasR.confirmar(p);
        boolean confiable = pm != null || (pb != null && ha.buenos >= 3);
        if (confiable && f % 2 == 0 && marcasR.usadas < 20) marcasR.agregar(p, hoja ? ha.W : Double.NaN, hoja ? ha.H : Double.NaN, 6);
      }
    }

    /** Error medio (mm sobre el papel) entre donde se dibuja cada punto y donde debería verse. */
    double error(double[] TwcReal, double[][] P) {
      if (pose == null) { eAnt = null; jit = Double.NaN; return Double.NaN; }
      double s = 0, ex = 0, ey = 0;
      for (int i = 0; i < P.length; i++) {
        double[] ue = proyecta(Geo.inversa(pose), X[i]);
        double[] ur = proyecta(Geo.inversa(TwcReal), P[i]);
        double z = Geo.componer(Geo.inversa(TwcReal), Geo.pose(Geo.identidad(), P[i]))[11];
        s += Math.hypot(ue[0] - ur[0], ue[1] - ur[1]) * z / FX * 1000;
        ex += (ue[0] - ur[0]) * z / FX * 1000;
        ey += (ue[1] - ur[1]) * z / FX * 1000;
      }
      double[] e = {ex / P.length, ey / P.length};
      jit = eAnt == null ? Double.NaN : Math.hypot(e[0] - eAnt[0], e[1] - eAnt[1]);
      eAnt = e;
      return s / P.length;
    }

    String resumenOrillas() {
      int t = 0;
      for (int v : orillas) t += v;
      StringBuilder b = new StringBuilder();
      for (int i = 0; i < 5; i++) b.append(i).append(":").append(Math.round(100.0 * orillas[i] / Math.max(1, t))).append("% ");
      return b.toString();
    }
  }

  // ---------------------------------------------------------------- escena
  static double[] enTapa(double a, double b) {
    double[] v = RastreoCercano_mulv(Rl, new double[] {a, 0, b});
    return new double[] {L0[0] + v[0], L0[1] + v[1], L0[2] + v[2]};
  }

  static double altura(double[] Twc) {
    return Twc[10] - TAPA_Y;
  }

  /** Cámara: sobre la hoja, se acerca, dibuja de cerca, se aleja. */
  static double[] trayectoria(int f, Random r) {
    if (tray == 1) return trayectoriaInclinada(f);
    double[] C, T;
    double ph = f * 0.05;
    if (f < 60) {
      C = new double[] {0.02 + 0.01 * Math.sin(ph), 0.40, 0.16 + 0.01 * Math.cos(ph)};
      T = new double[] {0, TAPA_Y, 0};
    } else if (f < 150) {
      double u = (f - 60) / 90.0;
      u = u * u * (3 - 2 * u);
      C = new double[] {0.02 + 0.03 * u + 0.01 * Math.sin(ph), 0.40 - (0.40 - HC) * u, 0.16 - 0.10 * u};
      T = new double[] {0.05 * u, TAPA_Y, 0.03 * u};
    } else if (f < 260) {
      double u = (f - 150) / 110.0;
      double x = 0.05 + 0.06 * Math.sin(u * 2 * Math.PI);
      double z = 0.03 - 0.05 * Math.sin(u * Math.PI);
      double y = HC - 0.02 * Math.sin(u * Math.PI);
      C = new double[] {x + 0.01, y, z + 0.04};
      T = new double[] {x, TAPA_Y, z};
    } else {
      double u = (f - 260) / 70.0;
      u = u * u * (3 - 2 * u);
      C = new double[] {0.06 - 0.04 * u, HC + (0.35 - HC) * u, 0.07 + 0.08 * u};
      T = new double[] {0.05 * (1 - u), TAPA_Y, 0.03 * (1 - u)};
    }
    // temblor de la mano
    for (int i = 0; i < 3; i++) C[i] += 0.001 * Math.sin(f * 0.9 + i) ;
    double[] z = RastreoCercano_norm(new double[] {T[0] - C[0], T[1] - C[1], T[2] - C[2]});
    double[] hint = {0, 0, 1};
    double hz = RastreoCercano_dot(hint, z);
    double[] y = RastreoCercano_norm(new double[] {hint[0] - hz * z[0], hint[1] - hz * z[1], hint[2] - hz * z[2]});
    double[] x = RastreoCercano_cross(y, z);
    double[] R = {x[0], y[0], z[0], x[1], y[1], z[1], x[2], y[2], z[2]};
    return Geo.pose(R, C);
  }

  /** Mirando de frente, luego inclinando hasta ~40° sobre la hoja, de cerca y girando el celular. */
  static double[] trayectoriaInclinada(int f) {
    double el, az, dist, roll;
    double[] T;
    if (f < 60) { el = 85; az = 90; dist = 0.33; roll = 0; T = new double[] {0, TAPA_Y, 0}; }
    else if (f < 150) { double u = (f - 60) / 90.0; el = 85 - 45 * u; az = 90 + 50 * Math.sin(u * Math.PI); dist = 0.33 - 0.08 * u; roll = 0; T = new double[] {0.03 * u, TAPA_Y, 0.02 * u}; }
    else if (f < 240) { double u = (f - 150) / 90.0; el = 40 + 15 * u; az = 90 - 40 * Math.sin(u * Math.PI); dist = 0.25 - 0.12 * u; roll = 35 * Math.sin(u * Math.PI); T = new double[] {0.03 + 0.03 * u, TAPA_Y, 0.02}; }
    else if (f < 300) { double u = (f - 240) / 60.0; el = 55 + 30 * u; az = 90; dist = 0.13; roll = -25 * Math.sin(u * Math.PI); T = new double[] {0.06 - 0.02 * u, TAPA_Y, 0.02 - 0.03 * u}; }
    else { double u = (f - 300) / 30.0; el = 85; az = 90; dist = 0.13 + 0.2 * u; roll = 0; T = new double[] {0.04 * (1 - u), TAPA_Y, -0.01 * (1 - u)}; }
    double e = Math.toRadians(el), z = Math.toRadians(az);
    double[] C = {T[0] + dist * Math.cos(e) * Math.cos(z), T[1] + dist * Math.sin(e), T[2] + dist * Math.cos(e) * Math.sin(z)};
    for (int i = 0; i < 3; i++) C[i] += 0.001 * Math.sin(f * 0.9 + i);
    double[] zc = RastreoCercano_norm(new double[] {T[0] - C[0], T[1] - C[1], T[2] - C[2]});
    double[] hint = {0, 0, 1};
    double hz = RastreoCercano_dot(hint, zc);
    double[] y = RastreoCercano_norm(new double[] {hint[0] - hz * zc[0], hint[1] - hz * zc[1], hint[2] - hz * zc[2]});
    double[] x = RastreoCercano_cross(y, zc);
    double cr = Math.cos(Math.toRadians(roll)), sr = Math.sin(Math.toRadians(roll));
    double[] x2 = {cr * x[0] + sr * y[0], cr * x[1] + sr * y[1], cr * x[2] + sr * y[2]};
    double[] y2 = {-sr * x[0] + cr * y[0], -sr * x[1] + cr * y[1], -sr * x[2] + cr * y[2]};
    double[] R = {x2[0], y2[0], zc[0], x2[1], y2[1], zc[1], x2[2], y2[2], zc[2]};
    return Geo.pose(R, C);
  }

  static void render(double[] Twc, byte[] img, Random r) {
    double[] R = Geo.rot(Twc);
    double[] C = {Twc[9], Twc[10], Twc[11]};
    double[] nl = RastreoCercano_mulv(Rl, new double[] {0, 1, 0});
    double[] Rlt = RastreoCercano_t(Rl);
    double alt = altura(Twc);
    for (int j = 0; j < H; j++)
      for (int i = 0; i < W; i++) {
        double acc = 0;
        for (int q = 0; q < 4; q++) {
          double x = (i + 0.25 + 0.5 * (q & 1) - CX) / FX;
          double y = (j + 0.25 + 0.5 * (q >> 1) - CY) / FY;
          double dx = R[0] * x + R[1] * y + R[2], dy = R[3] * x + R[4] * y + R[5], dz = R[6] * x + R[7] * y + R[8];
          double v;
          double den = nl[0] * dx + nl[1] * dy + nl[2] * dz;
          double t = den != 0 ? (nl[0] * (L0[0] - C[0]) + nl[1] * (L0[1] - C[1]) + nl[2] * (L0[2] - C[2])) / den : -1;
          double la = 0, lb = 0;
          boolean tapa = false;
          if (t > 0) {
            double px = C[0] + t * dx - L0[0], py = C[1] + t * dy - L0[1], pz = C[2] + t * dz - L0[2];
            la = Rlt[0] * px + Rlt[1] * py + Rlt[2] * pz;
            lb = Rlt[6] * px + Rlt[7] * py + Rlt[8] * pz;
            tapa = Math.abs(la) < TAPA_A && Math.abs(lb) < TAPA_B;
          }
          if (tapa && Math.abs(la) < PAPEL_A && Math.abs(lb) < PAPEL_B) {
            v = 212 - 10 * lb / PAPEL_B + texAmp * tex(texPapel, TP, (la + 0.15) / 0.0005, (lb + 0.15) / 0.0005);
            if (trazos && enTrazo(la, lb)) v *= 0.45;
            if (marcas) v *= marca(la, lb);
          } else if (tapa) {
            v = 178 + 2 * tex(texPapel, TP, la / 0.002 + 300, lb / 0.002 + 300);
          } else {
            double tm = -C[1] / dy;
            double mx = C[0] + tm * dx, mz = C[2] + tm * dz;
            if (mz < -0.17 && mz > -0.32 && Math.abs(mx) < 0.22) {
              boolean tecla = ((int) Math.floor((mx + 1) / 0.019) % 1 == 0) && (frac((mx + 1) / 0.019) < 0.8) && (frac((mz + 1) / 0.019) < 0.8);
              v = tecla ? 70 : 25;
            } else v = 60 + 18 * tex(texMesa, TM, (mx + 0.5) / 0.002, (mz + 0.5) / 0.002) + 15 * Math.sin(mx * 90);
          }
          acc += v;
        }
        double v = acc / 4;
        // sombra del celular: mancha más oscura que se mueve con la cámara (abajo de la imagen)
        if (sombra && alt < 0.2 && j > 330 && i > 180 && i < 520) v *= 0.72;
        v += r.nextGaussian() * 1.5;
        img[j * W + i] = (byte) Math.max(0, Math.min(255, Math.round(v)));
      }
  }

  /** Multiplicador de luz por las marcas: cruces y puntos de lápiz, y dos pedazos de tape. */
  static double marca(double a, double b) {
    double m = 1;
    // tape (más oscurito y con orilla)
    for (double[] t : new double[][] {{-0.09, 0.06}, {0.10, -0.07}}) {
      double da = Math.abs(a - t[0]), db = Math.abs(b - t[1]);
      if (da < 0.011 && db < 0.007) m *= (da > 0.0105 || db > 0.0065) ? 0.8 : 0.93;
    }
    for (double[] c : cruces) {
      double da = a - c[0], db = b - c[1];
      if (Math.abs(da) > 0.006 || Math.abs(db) > 0.006) continue;
      double ca = Math.cos(c[2]), sa = Math.sin(c[2]);
      double u = ca * da + sa * db, w = -sa * da + ca * db;
      if (c[3] == 2) { if (Math.hypot(da, db) < 0.0011) m *= 0.5; }
      else if ((Math.abs(u) < 0.00035 && Math.abs(w) < 0.004) || (Math.abs(w) < 0.00035 && Math.abs(u) < 0.004)) m *= 0.5;
    }
    return m;
  }

  static boolean enTrazo(double a, double b) {
    // unos trazos de lápiz (curvas delgadas) en la zona donde se dibuja de cerca
    for (int k = 0; k < 6; k++) {
      double c = 0.02 + 0.012 * k;
      double d = Math.abs(b - (-0.04 + 0.015 * k) - 0.02 * Math.sin((a - c) * 60));
      if (d < 0.0004 && a > -0.02 && a < 0.12) return true;
    }
    return false;
  }

  static double frac(double v) {
    return v - Math.floor(v);
  }

  static float[] ruido(int n, Random r) {
    float[] t = new float[n * n];
    for (int i = 0; i < t.length; i++) t[i] = (float) r.nextGaussian();
    return t;
  }

  static double tex(float[] t, int n, double x, double y) {
    x = ((x % n) + n) % n;
    y = ((y % n) + n) % n;
    int xi = (int) x, yi = (int) y;
    double fx = x - xi, fy = y - yi;
    int x1 = (xi + 1) % n, y1 = (yi + 1) % n;
    return (t[yi * n + xi] * (1 - fx) + t[yi * n + x1] * fx) * (1 - fy) + (t[y1 * n + xi] * (1 - fx) + t[y1 * n + x1] * fx) * fy;
  }

  static double[] proyecta(double[] Tcw, double[] Xw) {
    double X = Tcw[0] * Xw[0] + Tcw[1] * Xw[1] + Tcw[2] * Xw[2] + Tcw[9];
    double Y = Tcw[3] * Xw[0] + Tcw[4] * Xw[1] + Tcw[5] * Xw[2] + Tcw[10];
    double Z = Tcw[6] * Xw[0] + Tcw[7] * Xw[1] + Tcw[8] * Xw[2] + Tcw[11];
    return new double[] {FX * X / Z + CX, FY * Y / Z + CY};
  }

  /** Cámara de visión en el mundo -> cámara física de ARCore (OpenGL). */
  static double[] visAGl(double[] p) {
    return Geo.visionAGl(p);
  }

  static double[] rotX(double a) {
    return new double[] {1, 0, 0, 0, Math.cos(a), -Math.sin(a), 0, Math.sin(a), Math.cos(a)};
  }

  // atajos a las funciones de RastreoCercano (son del paquete)
  static double[] RastreoCercano_exp(double[] w) {
    double th = Math.sqrt(w[0] * w[0] + w[1] * w[1] + w[2] * w[2]);
    if (th < 1e-12) return new double[] {1, 0, 0, 0, 1, 0, 0, 0, 1};
    double kx = w[0] / th, ky = w[1] / th, kz = w[2] / th, c = Math.cos(th), s = Math.sin(th), v = 1 - c;
    return new double[] {c + kx * kx * v, kx * ky * v - kz * s, kx * kz * v + ky * s, ky * kx * v + kz * s, c + ky * ky * v, ky * kz * v - kx * s, kz * kx * v - ky * s, kz * ky * v + kx * s, c + kz * kz * v};
  }
  static double[] RastreoCercano_mul(double[] a, double[] b) {
    double[] c = new double[9];
    for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) for (int k = 0; k < 3; k++) c[i * 3 + j] += a[i * 3 + k] * b[k * 3 + j];
    return c;
  }
  static double[] RastreoCercano_t(double[] a) { return new double[] {a[0], a[3], a[6], a[1], a[4], a[7], a[2], a[5], a[8]}; }
  static double[] RastreoCercano_mulv(double[] m, double[] v) { return new double[] {m[0] * v[0] + m[1] * v[1] + m[2] * v[2], m[3] * v[0] + m[4] * v[1] + m[5] * v[2], m[6] * v[0] + m[7] * v[1] + m[8] * v[2]}; }
  static double RastreoCercano_dot(double[] a, double[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
  static double[] RastreoCercano_norm(double[] a) { double l = Math.sqrt(RastreoCercano_dot(a, a)); return new double[] {a[0] / l, a[1] / l, a[2] / l}; }
  static double[] RastreoCercano_cross(double[] a, double[] b) { return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]}; }
}
