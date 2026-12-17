package com.guillermo.calcadorar;
import java.util.Random;
public class PruebaGeo {
  static Random r = new Random(3);
  static double[] rotAl() { return RastreoCercano.exp3(new double[]{r.nextGaussian(), r.nextGaussian(), r.nextGaussian()}); }
  static double[] poseAl() { return Geo.pose(rotAl(), new double[]{r.nextGaussian(), r.nextGaussian(), r.nextGaussian()}); }
  static double err(double[] a, double[] b) { double m = 0; for (int i = 0; i < a.length; i++) m = Math.max(m, Math.abs(a[i]-b[i])); return m; }
  static double[] apl(double[] p, double[] x) { return RastreoCercano.add(RastreoCercano.mulv(Geo.rot(p), x), new double[]{p[9],p[10],p[11]}); }
  public static void main(String[] a) {
    double peor = 0;
    for (int k = 0; k < 200; k++) {
      // 1) ida y vuelta columnas
      double[] p = poseAl();
      peor = Math.max(peor, err(p, Geo.desdeColumnas(Geo.aColumnas(p))));
      // 2) proyeccion GL vs vision de un punto del plano del ancla
      double[] A = Geo.pose(RastreoCercano.exp3(new double[]{0, r.nextGaussian(), 0}), new double[]{r.nextGaussian(), 0, r.nextGaussian()});
      double[] P = poseAl();
      double[] Tgl = Geo.componer(Geo.inversa(A), P);
      double[] Tcv = Geo.glAVision(Tgl);
      double[] X = {r.nextGaussian(), 0, r.nextGaussian()};
      double[] xg = apl(Geo.inversa(Tgl), X);
      double[] xc = apl(Geo.inversa(Tcv), X);
      double ug = 300 + 500 * xg[0] / -xg[2], vg = 200 - 500 * xg[1] / -xg[2];
      double uc = 300 + 500 * xc[0] / xc[2], vc = 200 + 500 * xc[1] / xc[2];
      if (Math.abs(xg[2]) > 0.1) peor = Math.max(peor, Math.max(Math.abs(ug-uc), Math.abs(vg-vc)) * 1e-6);
      // ida y vuelta GL<->vision
      peor = Math.max(peor, err(Tgl, Geo.visionAGl(Tcv)));
      // 3) giro de camara desde el sensor
      double[] Rsc = rotAl(), Rd0 = rotAl(), Rd1 = rotAl();
      double[] Rc0 = RastreoCercano.mul3(Rd0, Rsc), Rc1 = RastreoCercano.mul3(Rd1, Rsc);
      double[] relGl = RastreoCercano.mul3(RastreoCercano.trans3(Rc0), Rc1);
      double[] relCv = Geo.giroCamara(Rd0, Rd1, Rsc);
      double[] v = {r.nextGaussian(), r.nextGaussian(), r.nextGaussian()};
      // X_prev_cv = relCv X_cur_cv  <=>  F X_prev_gl = relCv F X_cur_gl
      double[] izq = RastreoCercano.mulv(Geo.F, RastreoCercano.mulv(relGl, v));
      double[] der = RastreoCercano.mulv(relCv, RastreoCercano.mulv(Geo.F, v));
      peor = Math.max(peor, err(izq, der));
      // 4) matriz de vista: si la estimacion es la pose fisica real, debe dar inversa(pantalla)
      double[] Pdisp = Geo.componer(P, Geo.pose(RastreoCercano.exp3(new double[]{0,0,Math.PI/2*(k%4)}), new double[]{0,0,0}));
      double[] fp = Geo.componer(Geo.inversa(P), Pdisp);
      float[] V1 = Geo.matrizVista(P, fp);
      float[] V2 = Geo.aColumnas(Geo.inversa(Pdisp));
      for (int i = 0; i < 16; i++) peor = Math.max(peor, Math.abs(V1[i]-V2[i]) * 1e-3);
    }
    System.out.println("error maximo (debe ser ~0): " + peor);
  }
}
