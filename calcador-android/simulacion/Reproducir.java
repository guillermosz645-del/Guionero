import com.guillermo.calcadorar.Geo;
import com.guillermo.calcadorar.HojaAncla;
import com.guillermo.calcadorar.RastreoCercano;
import com.guillermo.calcadorar.RastreoHoja;
import com.guillermo.calcadorar.RastreoMarcas;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;

/**
 * Reproduce una grabación de diagnóstico del celular (calcador_diag_*.zip) con el MISMO código de
 * rastreo de la app (RastreoHoja, HojaAncla, RastreoMarcas, RastreoCercano) y la misma lógica que
 * Render.kt, usando lo que ARCore y el giroscopio dijeron en cada cuadro.
 *
 * <p>Uso: java Reproducir grabacion.zip salida/ [cada_cuantos_cuadros_dibujar]
 *
 * <p>Saca: de dónde salió la pose en cada cuadro, cuántas marcas, residuos, cuánto se aparta de lo que
 * calculó el celular (debe ser casi 0 si el código es el mismo), y PNGs con la hoja (azul), las
 * marcas encontradas (verde) y las buscadas que no se encontraron (rojo).
 */
public class Reproducir {
  static boolean COBERTURA = Boolean.getBoolean("cobertura");
  static boolean DEP = Boolean.getBoolean("dep");
  /** Prueba: tapa las marcas 15 cuadros de cada 100 para ver qué sostiene el dibujo. */
  static boolean TAPAR = Boolean.getBoolean("tapar");
  static boolean SIN_DUDA = Boolean.getBoolean("sinduda");
  static final double DUDA_AR = 0.003;
  static final int SOSTENER = 30;
  static final int CREAR_CON_AR = 90;
  /** Reproduce también la detección de la hoja al tocar (en vez de usar la colocación grabada). */
  static boolean DETECTAR = Boolean.getBoolean("detectar");
  static boolean SIN_CREAR_AR = Boolean.getBoolean("sincrearar");
  public static void main(String[] a) throws Exception {
    File zipF = new File(a[0]);
    File out = new File(a[1]);
    out.mkdirs();
    int cada = a.length > 2 ? Integer.parseInt(a[2]) : 15;
    ZipFile zf = new ZipFile(zipF);
    String info = leer(zf, "info.txt");
    System.out.println("== " + zipF.getName() + "\n" + (info == null ? "" : info.trim()));
    String datos = leer(zf, "datos.csv");
    String[] lineas = datos.split("\n");
    String[] cab = lineas[0].split(",");
    Map<String, Integer> col = new HashMap<>();
    for (int i = 0; i < cab.length; i++) col.put(cab[i].trim(), i);
    List<String[]> filas = new ArrayList<>();
    Map<Long, String[]> eventos = new HashMap<>();
    for (int i = 1; i < lineas.length; i++) {
      String l = lineas[i].trim();
      if (l.isEmpty()) continue;
      if (l.startsWith("#")) {
        String[] e = l.substring(1).split(",");
        if (e.length > 1) eventos.put(Long.parseLong(e[1]) * 10 + (e[0].startsWith("coloca") ? 1 : 0), e);
        System.out.println("evento: " + l.substring(0, Math.min(90, l.length())));
        continue;
      }
      filas.add(l.split(",", -1));
    }
    System.out.printf("cuadros: %d%n", filas.size());

    Estado e = new Estado();
    int conImg = 0, conPose = 0, nMarcas = 0, nOrillas = 0, nArcore = 0, nCerca = 0, oculto = 0;
    double sumUsadas = 0, sumRms = 0, sumMs = 0;
    int nRms = 0;
    List<Double> difT = new ArrayList<>(), difR = new ArrayList<>();
    StringBuilder serie = new StringBuilder("cuadro,fuente,orillas,marcas_usadas,marcas_conf,rms,ms,dif_mm,dif_grados,p0,p1,p2,p3,p4,p5,p6,p7,p8,p9,p10,p11\n");
    boolean hayColoca = false;
    for (String[] v : eventos.values()) if (v[0].startsWith("coloca")) hayColoca = true;
    long tsAnt = Long.MIN_VALUE;
    boolean iniciado = false;
    for (String[] f : filas) {
      long n = Long.parseLong(f[col.get("cuadro")]);
      long ts = Long.parseLong(f[col.get("ts")]);
      if (ts == tsAnt) continue; // la pantalla va a 60 Hz y la cámara a 30: mismo cuadro de cámara
      tsAnt = ts;
      boolean img = f[col.get("img")].equals("1");
      byte[] y = null;
      int w = Integer.parseInt(f[col.get("w")]), h = Integer.parseInt(f[col.get("h")]);
      if (img) {
        ZipEntry ze = zf.getEntry(String.format("f%06d.jpg", n));
        if (ze != null) {
          BufferedImage bi = ImageIO.read(zf.getInputStream(ze));
          w = bi.getWidth();
          h = bi.getHeight();
          y = new byte[w * h];
          for (int j = 0; j < h; j++)
            for (int i = 0; i < w; i++) {
              int rgb = bi.getRGB(i, j);
              y[j * w + i] = (byte) ((((rgb >> 16) & 255) * 77 + ((rgb >> 8) & 255) * 150 + (rgb & 255) * 29) >> 8);
            }
          conImg++;
        }
      }
      if (y == null && !f[col.get("img")].equals("1") && eventos.get(n * 10 + 1) == null) {
        // cuadro sin imagen (la app guarda 1 de cada 2): solo datos; se salta y el siguiente usa el
        // giro acumulado desde el último cuadro procesado
        continue;
      }
      if (!iniciado && !hayColoca && y != null && e.ancla == null && f[col.get("ancla")].equals("1") && arr(f, col, "pose0", 12) != null) {
        // la grabación empezó con la hoja ya colocada: se arranca del estado que tenía la app
        e.iniciarDesde(f, col, y, w, h);
        iniciado = true;
      }
      e.cuadro(n, f, col, y, w, h, eventos);
      if (e.pose != null) conPose++;
      else if (e.ancla != null) oculto++;
      switch (e.fuente) {
        case "marcas": nMarcas++; break;
        case "orillas": nOrillas++; break;
        case "cerca": nCerca++; break;
        case "-": break;
        default: nArcore++;
      }
      if (e.fuente.equals("marcas")) {
        sumUsadas += e.marcas.usadas;
        sumRms += e.marcas.rms;
        nRms++;
      }
      sumMs += e.ms;
      double[] rec = arr(f, col, "pose0", 12);
      double dT = Double.NaN, dR = Double.NaN;
      if (rec != null && e.pose != null) {
        dT = Geo.distancia(rec, e.pose) * 1000;
        dR = Geo.angulo(Geo.rot(rec), Geo.rot(e.pose));
        difT.add(dT);
        difR.add(dR);
      }
      serie.append(String.format(java.util.Locale.US, "%d,%s,%d,%d,%d,%.2f,%.1f,%.2f,%.3f", n, e.fuente, e.ha.buenos, e.marcas.usadas, e.marcas.confirmadas(), e.marcas.rms, e.ms, dT, dR));
      for (int k = 0; k < 12; k++) serie.append(e.pose == null ? ",nan" : String.format(java.util.Locale.US, ",%.6f", e.pose[k]));
      serie.append('\n');
      if (y != null && (n % cada == 0)) pintar(y, w, h, e, new File(out, String.format("r%06d.png", n)));
    }
    java.nio.file.Files.write(new File(out, "serie.csv").toPath(), serie.toString().getBytes(StandardCharsets.UTF_8));
    int N = filas.size();
    System.out.printf("con imagen %d/%d | con pose %d (oculto %d) | fuente: marcas %d, orillas %d, cerca %d, arcore %d%n", conImg, N, conPose, oculto, nMarcas, nOrillas, nCerca, nArcore);
    if (nRms > 0) System.out.printf("marcas: usadas en promedio %.1f, residuo medio %.2f px, mapa final %d (confirmadas %d), reubicaciones %d%n", sumUsadas / nRms, sumRms / nRms, e.marcas.total(), e.marcas.confirmadas(), e.marcas.reubicaciones);
    System.out.printf("tiempo de rastreo (escritorio): %.1f ms por cuadro%n", sumMs / Math.max(1, N));
    System.out.printf("hoja al final: %.1f x %.1f cm | ARCore dudoso %d cuadros%n", e.ha.W * 100, e.ha.H * 100, e.cuadrosDudoso);
    if (!difT.isEmpty()) System.out.printf("diferencia con lo que calculó el celular: mediana %.2f mm / %.3f°, p95 %.2f mm%n", med(difT, 0.5), med(difR, 0.5), med(difT, 0.95));
  }

  /** La lógica de Render.kt (modo AR) en Java, con las mismas clases de rastreo. */
  static class Estado {
    final HojaAncla ha = new HojaAncla();
    final RastreoMarcas marcas = new RastreoMarcas();
    final RastreoCercano cerca = new RastreoCercano();
    boolean hoja = false;
    double[] ancla, ultM, antM, poseIner, pose, rDevAnt, rSc, giroDesdeM;
    int edadM = 99;
    String fuente = "-";
    double ms, fx, fy, cx, cy;

    long nc = 0; // cuadros de cámara procesados (la app ya no cuenta los repetidos de pantalla)
    double errAr = 0; // qué tanto se ha separado ARCore de las marcas (promedio, m por cuadro)
    int cuadrosDudoso = 0;
    int desdeComprobada = 999;
    int buscar = 0;
    double[] semilla, candidato;

    void cuadro(long n, String[] f, Map<String, Integer> col, byte[] y, int w, int h, Map<Long, String[]> ev) {
      nc++;
      long t0 = System.nanoTime();
      boolean rastrea = f[col.get("rastrea")].equals("1");
      ha.estadoArcore(rastrea);
      double fx = num(f, col, "fx"), fy = num(f, col, "fy"), cx = num(f, col, "cx"), cy = num(f, col, "cy");
      this.fx = fx; this.fy = fy; this.cx = cx; this.cy = cy;
      double[] pFis = arr(f, col, "pfis0", 12);
      double[] pSen = arr(f, col, "psen0", 12);
      double[] rDev = arr(f, col, "rdev0", 9);
      boolean modoCerca = f[col.get("modo_cerca")].equals("1");
      if (pFis == null) rastrea = false;
      double[] giro = null;
      if (pSen != null && pFis != null) rSc = Geo.rot(Geo.componer(Geo.inversa(pSen), pFis));
      if (rDev != null && rDevAnt != null && rSc != null) giro = Geo.giroCamara(rDevAnt, rDev, rSc);
      rDevAnt = rDev;
      if (giro != null) giroDesdeM = giroDesdeM != null && !SIN_DUDA ? mul(giroDesdeM, giro) : giro;
      fuente = "-";
      pose = null;
      String[] rec = DETECTAR ? null : ev.get(n * 10 + 1);
      if (rec != null && y != null) colocar(rec, f, col, y, w, h, fx, fy, cx, cy, pFis);
      if (DETECTAR) {
        String[] tq = ev.get(n * 10);
        if (tq != null && tq[0].equals("toque")) {
          buscar = 16;
          semilla = new double[] {Double.parseDouble(tq[4]), Double.parseDouble(tq[5])};
          candidato = null;
        }
        if (buscar > 0 && y != null && pFis != null && Double.isFinite(fx)) {
          buscar--;
          if (!(buscar % 2 == 1 && buscar > 0)) {
            ha.rast.imagen(y, w, h, w);
            RastreoHoja.Res r = ha.rast.detectar(semilla[0], semilla[1]);
            if (r != null) {
              boolean segura = r.calidad > 0.85 && r.minLado > 0.6;
              boolean repetida = candidato != null && RastreoHoja.distMedia(RastreoHoja.ordenar(r.q, candidato), candidato) < 0.04 * RastreoHoja.diagonal(candidato);
              if (segura || repetida) {
                String[] e2 = new String[15];
                e2[0] = "coloca_hoja"; e2[1] = "" + n; e2[2] = "-1"; e2[3] = "" + semilla[0]; e2[4] = "" + semilla[1]; e2[5] = e2[6] = "0";
                for (int i = 0; i < 8; i++) e2[7 + i] = "" + r.q[i];
                colocar(e2, f, col, y, w, h, fx, fy, cx, cy, pFis);
                buscar = 0;
              } else candidato = r.q;
            }
            if (buscar == 0 && !hoja) System.out.println("  (detección falló: caería a superficie)");
          }
        }
      }
      if (ev.get(n * 10) != null && ev.get(n * 10)[0].equals("recolocar")) {
        ancla = null;
        hoja = false;
      }
      if (ancla == null || !Double.isFinite(fx)) {
        ms = (System.nanoTime() - t0) / 1e6;
        return;
      }
      double[] pAncla = DETECTAR ? ancla : arr(f, col, "pancla0", 12); // con detección propia, el ancla es la nuestra
      if (pAncla == null) pAncla = ancla;
      if (hoja && rastrea && nc % 30 == 0) {
        double fe = ha.revisarEscala(pAncla, pFis);
        if (fe != 1) {
          if (DEP) System.out.printf("  escala x%.3f en cuadro %d -> hoja %.1f cm%n", fe, n, ha.W * 100);
          marcas.escalar(fe);
          if (ultM != null) for (int i = 9; i < 12; i++) ultM[i] *= fe;
          antM = null;
        }
      }
      double[] pHoja = Geo.componer(pAncla, ha.corr);
      double[] ar = rastrea ? Geo.glAVision(Geo.componer(Geo.inversa(pHoja), pFis)) : null;
      boolean dudoso = !SIN_DUDA && (!ha.arcoreEstable || errAr > DUDA_AR);
      if (dudoso && hoja) cuadrosDudoso++;
      boolean tapado = TAPAR && nc % 100 >= 50 && nc % 100 < 65;
      double[] propagada = null;
      if (ultM != null && (edadM <= 15 || (dudoso && edadM <= SOSTENER))) {
        double[] R = Geo.rot(ultM);
        if (giroDesdeM != null) R = mul(R, giroDesdeM);
        double[] t = {ultM[9], ultM[10], ultM[11]};
        if (antM != null && edadM == 1) for (int i = 0; i < 3; i++) t[i] += 0.7 * (ultM[9 + i] - antM[9 + i]);
        propagada = Geo.pose(R, t);
      }
      if (poseIner != null && giro != null) poseIner = Geo.pose(mul(Geo.rot(poseIner), giro), new double[] {poseIner[9], poseIner[10], poseIner[11]});
      double[] pb = null;
      if (hoja && y != null) {
        double[] pred = ar != null ? ar : propagada != null ? propagada : (cerca.tienePose() && !cerca.perdido ? cerca.pose() : null);
        if (pred != null) {
          pb = ha.medir(y, w, h, w, fx, fy, cx, cy, pred, rastrea ? pFis : null, pAncla);
          if (pb != null && rastrea) {
            pHoja = Geo.componer(pAncla, ha.corr);
            ar = Geo.glAVision(Geo.componer(Geo.inversa(pHoja), pFis));
          }
        }
      }
      double[] pm = null;
      if (y != null && !tapado) {
        marcas.imagen(y, w, h, w, fx, fy, cx, cy);
        double radio = Math.min(40.0, 16.0 + 6.0 * Math.min(edadM, 4));
        double[] predM = pb != null ? pb : dudoso ? (propagada != null ? propagada : ar) : (ar != null ? ar : propagada);
        if (predM != null && marcas.total() > 0) pm = marcas.seguir(predM, radio);
        if (pm == null && propagada != null && marcas.total() > 0) pm = marcas.seguir(propagada, radio * 1.5);
        if (pm == null && edadM >= 3 && nc % 3 == 0) {
          double[] base;
          if (dudoso && ultM != null && (propagada != null || ar == null || nc % 6 == 0))
            base = propagada != null ? propagada : Geo.pose(Geo.rot(poseIner != null ? poseIner : ultM), new double[] {ultM[9], ultM[10], ultM[11]});
          else base = ar != null ? ar : propagada != null ? propagada : poseIner;
          if (base != null) pm = marcas.reubicar(base, 0.12);
        }
        if (pm == null) edadM++;
        else {
          antM = edadM == 1 ? ultM : null;
          ultM = pm;
          edadM = 1;
          giroDesdeM = null;
          if (rastrea) {
            boolean lejos = ar != null && Geo.distancia(ar, pm) > 0.01;
            if (ar != null && marcas.usadas >= 12) errAr = 0.85 * errAr + 0.15 * Math.min(0.05, Geo.distancia(ar, pm));
            ha.corregirMundo(pm, pFis, pAncla, lejos ? 1.0 : 0.5);
            if (hoja && !lejos && !dudoso && marcas.usadas >= 12) ha.escalaConMarcas(pm, pFis);
            pHoja = Geo.componer(pAncla, ha.corr);
            ar = Geo.glAVision(Geo.componer(Geo.inversa(pHoja), pFis));
          }
          cerca.fijarPose(pm);
        }
      } else if (tapado) edadM++;
      double alfaB = pb != null ? ha.alfa() : -1;
      double[] ref = pb != null ? (ar != null ? ar : pb) : ar;
      if (pm != null) { pose = pm; fuente = "marcas"; }
      else if (dudoso && propagada != null) { pose = propagada; fuente = "giro_tras_marcas"; }
      else if (edadM <= 20 && ar != null) { pose = ar; fuente = "arcore_tras_marcas"; }
      else if (modoCerca && cerca.confiable()) {
        if (ref != null && Math.abs(ref[10]) > 0.40) cerca.fijarPose(ref);
        else if (y != null) cerca.procesar(y, w, h, w, fx, fy, cx, cy, giro, ref, rastrea || pb != null, alfaB);
        if (cerca.tienePose() && !cerca.perdido) { pose = cerca.pose(); fuente = pb != null ? "orillas" : "cerca"; }
      } else { pose = ref; fuente = pb != null ? "orillas" : "arcore"; }
      if (pose != null) poseIner = pose.clone();
      if (pose != null && y != null) {
        boolean confiable = pm != null || ha.buenos >= 3 || (!hoja && ar != null && !dudoso);
        desdeComprobada = (pm != null || ha.buenos >= 3) ? 0 : desdeComprobada + 1;
        if (SIN_DUDA) marcas.confirmar(pose);
        else if (confiable || !dudoso) marcas.confirmar(pose, confiable);
        boolean conAr = !SIN_CREAR_AR && !confiable && ar != null && !dudoso && desdeComprobada <= CREAR_CON_AR;
        double[] base = confiable ? pose : conAr ? ar : null;
        if (base != null && nc % 2 == 0 && (marcas.usadas < 20 || (COBERTURA && marcas.cobertura < 0.5))) marcas.agregar(base, hoja ? ha.W : Double.NaN, hoja ? ha.H : Double.NaN, 6);
      }
      ms = (System.nanoTime() - t0) / 1e6;
    }

    void iniciarDesde(String[] f, Map<String, Integer> col, byte[] y, int w, int h) {
      ancla = arr(f, col, "pancla0", 12);
      hoja = f[col.get("hoja")].equals("1");
      ha.W = num(f, col, "W");
      ha.H = num(f, col, "H");
      double[] c = arr(f, col, "corr0", 12);
      if (c != null) ha.corr = c;
      double[] p = arr(f, col, "pose0", 12);
      marcas.reiniciar();
      marcas.imagen(y, w, h, w, num(f, col, "fx"), num(f, col, "fy"), num(f, col, "cx"), num(f, col, "cy"));
      marcas.agregar(p, hoja ? ha.W : Double.NaN, hoja ? ha.H : Double.NaN, 30);
      cerca.fijarPose(p);
      System.out.printf("  arranca con la hoja ya colocada: %.1f x %.1f cm, %d marcas nuevas%n", ha.W * 100, ha.H * 100, marcas.total());
    }

    void colocar(String[] e, String[] f, Map<String, Integer> col, byte[] y, int w, int h, double fx, double fy, double cx, double cy, double[] pFis) {
      if (e[0].equals("coloca_hoja") && pFis != null) {
        double dist = Double.parseDouble(e[2]), sx = Double.parseDouble(e[3]), sy = Double.parseDouble(e[4]);
        double[] q = new double[8];
        for (int i = 0; i < 8; i++) q[i] = Double.parseDouble(e[7 + i]);
        ha.rast.imagen(y, w, h, w);
        double[] tcp = ha.colocar(q, fx, fy, cx, cy, sx, sy, dist);
        if (tcp == null) { System.out.println("  (no se pudo recolocar la hoja al reproducir)"); return; }
        ancla = Geo.componer(Geo.glAVision(pFis), tcp);
        hoja = true;
        marcas.reiniciar();
        marcas.imagen(y, w, h, w, fx, fy, cx, cy);
        marcas.agregar(Geo.inversa(tcp), ha.W, ha.H, 30);
        cerca.reiniciar();
        ultM = antM = poseIner = null;
        edadM = 99;
        errAr = 0;
        desdeComprobada = 0;
        System.out.printf("  hoja colocada en cuadro %s: %.1f x %.1f cm, %d marcas iniciales%n", e[1], ha.W * 100, ha.H * 100, marcas.total());
      } else if (e[0].equals("coloca_superficie")) {
        double[] pA = arr(f, col, "pancla0", 12);
        ancla = pA;
        hoja = false;
        ha.reiniciar();
        marcas.reiniciar();
      }
    }
  }

  static void pintar(byte[] y, int w, int h, Estado e, File out) throws Exception {
    BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) { int v = y[j * w + i] & 255; im.setRGB(i, j, (v << 16) | (v << 8) | v); }
    Graphics2D g = im.createGraphics();
    g.setStroke(new BasicStroke(2f));
    if (e.pose != null) {
      if (e.hoja) {
        double[] q = RastreoHoja.proyectar(e.pose, e.fx, e.fy, e.cx, e.cy, e.ha.W, e.ha.H);
        if (q != null) {
          g.setColor(new Color(80, 160, 255));
          for (int k = 0; k < 4; k++) g.drawLine((int) q[2 * k], (int) q[2 * k + 1], (int) q[(2 * k + 2) % 8], (int) q[(2 * k + 3) % 8]);
        }
      }
      double[] d = e.marcas.depuracion(e.pose);
      for (int i = 0; i < d.length; i += 4) {
        if (d[i + 2] == 0) continue;
        g.setColor(d[i + 2] == 2 ? (d[i + 3] == 1 ? new Color(40, 220, 60) : new Color(200, 220, 60)) : new Color(255, 50, 50));
        g.drawOval((int) d[i] - 6, (int) d[i + 1] - 6, 12, 12);
      }
    }
    g.setColor(new Color(255, 255, 0));
    g.drawString(e.fuente + "  orillas " + e.ha.buenos + "  marcas " + e.marcas.usadas + "/" + e.marcas.confirmadas(), 8, 16);
    g.dispose();
    ImageIO.write(im, "png", out);
  }

  // ------------------------------------------------------------------ utilidades
  static String leer(ZipFile z, String nombre) throws Exception {
    ZipEntry e = z.getEntry(nombre);
    if (e == null) return null;
    try (InputStream in = z.getInputStream(e)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  static double num(String[] f, Map<String, Integer> col, String k) {
    Integer i = col.get(k);
    if (i == null || i >= f.length || f[i].isEmpty()) return Double.NaN;
    return Double.parseDouble(f[i]);
  }

  static double[] arr(String[] f, Map<String, Integer> col, String k0, int n) {
    Integer i0 = col.get(k0);
    if (i0 == null || i0 + n > f.length || f[i0].isEmpty()) return null;
    double[] v = new double[n];
    for (int i = 0; i < n; i++) v[i] = Double.parseDouble(f[i0 + i]);
    return v;
  }

  static double[] mul(double[] a, double[] b) {
    double[] c = new double[9];
    for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) for (int k = 0; k < 3; k++) c[i * 3 + j] += a[i * 3 + k] * b[k * 3 + j];
    return c;
  }

  static double med(List<Double> v, double p) {
    List<Double> s = new ArrayList<>(v);
    s.removeIf(x -> Double.isNaN(x));
    if (s.isEmpty()) return Double.NaN;
    s.sort(null);
    return s.get((int) Math.min(s.size() - 1, s.size() * p));
  }
}
