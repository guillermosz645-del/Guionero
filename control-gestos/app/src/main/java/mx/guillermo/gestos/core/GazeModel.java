package mx.guillermo.gestos.core;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * Calibracion personal: aprende de tus muestras a pasar de rasgos a un punto de la pantalla (0 a 1).
 * Es una regresion con nucleo (lineal mas gaussiano). Cada bloque de rasgos pesa igual.
 */
public final class GazeModel {
    public static final class Sample {
        public final double[][] f; public final double x, y; public final int part;
        /** part: tramo de la calibracion; sirve para probar con tramos que no se usaron. */
        public Sample(double[][] f, double x, double y, int part) { this.f = f; this.x = x; this.y = y; this.part = part; }
    }

    static final double LIN = 1, RBF = 1, GAMMA = 0.3;
    private static final double[] LAMBDAS = {0.003, 0.01, 0.03, 0.1, 0.3};
    private static final int VERSION = 2;

    private final int[] dims;
    private final double[] mean, scale, bias;
    private final double[][] a, w; // muestras normalizadas y sus pesos [n][2]
    /** Error medido en puntos que no se usaron para aprender, en cm. */
    public final double errCm;
    /** Error al adivinar tramos que no vio, como fraccion de pantalla. */
    public double cv;
    private double[] resid;

    private GazeModel(int[] dims, double[] mean, double[] scale, double[] bias, double[][] a, double[][] w, double errCm) {
        this.dims = dims; this.mean = mean; this.scale = scale; this.bias = bias; this.a = a; this.w = w; this.errCm = errCm;
    }

    public GazeModel withError(double cm) { return new GazeModel(dims, mean, scale, bias, a, w, cm); }

    private static double kernel(double[] p, double[] q) {
        double dot = 0, d2 = 0;
        for (int i = 0; i < p.length; i++) { dot += p[i] * q[i]; double d = p[i] - q[i]; d2 += d * d; }
        return LIN * dot + RBF * Math.exp(-GAMMA * d2);
    }

    private double[] norm(double[][] f) {
        double[] z = new double[mean.length];
        int k = 0;
        for (double[] b : f) for (double v : b) { z[k] = Math.max(-5 , Math.min(5, (v - mean[k]) * scale[k] * Math.sqrt(b.length))) / Math.sqrt(b.length); k++; }
        return z;
    }

    /** Ajusta, quita las muestras raras (parpadeos, miradas que se escaparon) y vuelve a ajustar. */
    public static GazeModel fit(List<Sample> all) {
        GazeModel m = fitOnce(all);
        double[] s = m.resid.clone();
        java.util.Arrays.sort(s);
        double lim = Math.max(2.5 * s[s.length / 2], s[(int) (s.length * 0.8)]);
        List<Sample> good = new java.util.ArrayList<>();
        for (int i = 0; i < s.length; i++) if (m.resid[i] <= lim) good.add(all.get(i));
        return good.size() == all.size() ? m : fitOnce(good);
    }

    private static GazeModel fitOnce(List<Sample> all) {
        int[] dims = new int[all.get(0).f.length];
        int n = all.size(), d = 0;
        for (int i = 0; i < dims.length; i++) d += dims[i] = all.get(0).f[i].length;
        double[] mean = new double[d], sc = new double[d];
        for (Sample s : all) { int k = 0; for (double[] b : s.f) for (double v : b) mean[k++] += v / n; }
        for (Sample s : all) { int k = 0; for (double[] b : s.f) for (double v : b) { double e = v - mean[k]; sc[k++] += e * e / n; } }
        int k = 0;
        for (int b : dims) for (int i = 0; i < b; i++, k++) sc[k] = 1 / ((Math.sqrt(sc[k]) + 1e-6) * Math.sqrt(b));
        GazeModel m = new GazeModel(dims, mean, sc, new double[2], new double[n][], null, 0);
        for (int i = 0; i < n; i++) m.a[i] = m.norm(all.get(i).f);
        double[][] g = new double[n][n];
        for (int i = 0; i < n; i++) for (int j = 0; j <= i; j++) g[i][j] = g[j][i] = kernel(m.a[i], m.a[j]);

        // Se elige la suavidad que mejor adivina tramos completos que no vio.
        double best = Double.MAX_VALUE, lambda = 0.03;
        double[] resid = new double[n];
        for (double l : LAMBDAS) {
            double e = 0;
            double[] res = new double[n];
            for (int fold = 0; fold < 6; fold++) {
                int c = 0;
                int[] in = new int[n];
                for (int i = 0; i < n; i++) if (all.get(i).part % 6 != fold) in[c++] = i;
                if (c == n || c < 10) continue;
                double[] b = new double[2];
                double[][] w = solve(g, in, c, all, l, b);
                for (int i = 0; i < n; i++) if (all.get(i).part % 6 == fold) {
                    double x = b[0], y = b[1];
                    for (int j = 0; j < c; j++) { x += g[i][in[j]] * w[j][0]; y += g[i][in[j]] * w[j][1]; }
                    e += res[i] = Math.hypot(x - all.get(i).x, y - all.get(i).y);
                }
            }
            if (e < best) { best = e; lambda = l; resid = res; }
        }
        int[] in = new int[n];
        for (int i = 0; i < n; i++) in[i] = i;
        double[][] w = solve(g, in, n, all, lambda, m.bias);
        GazeModel o = new GazeModel(dims, mean, sc, m.bias, m.a, w, 0);
        o.cv = best / n; o.resid = resid;
        return o;
    }

    /** Resuelve (K + lambda I) w = y con Cholesky. */
    private static double[][] solve(double[][] g, int[] in, int n, List<Sample> all, double lambda, double[] bias) {
        bias[0] = bias[1] = 0;
        for (int i = 0; i < n; i++) { bias[0] += all.get(in[i]).x / n; bias[1] += all.get(in[i]).y / n; }
        double[][] l = new double[n][n], w = new double[n][2];
        for (int i = 0; i < n; i++) {
            double[] li = l[i];
            for (int j = 0; j <= i; j++) {
                double s = g[in[i]][in[j]] + (i == j ? lambda : 0);
                double[] lj = l[j];
                for (int k = 0; k < j; k++) s -= li[k] * lj[k];
                li[j] = i == j ? Math.sqrt(Math.max(s, 1e-9)) : s / lj[j];
            }
        }
        for (int c = 0; c < 2; c++) {
            for (int i = 0; i < n; i++) {
                double s = (c == 0 ? all.get(in[i]).x : all.get(in[i]).y) - bias[c];
                for (int k = 0; k < i; k++) s -= l[i][k] * w[k][c];
                w[i][c] = s / l[i][i];
            }
            for (int i = n - 1; i >= 0; i--) {
                double s = w[i][c];
                for (int k = i + 1; k < n; k++) s -= l[k][i] * w[k][c];
                w[i][c] = s / l[i][i];
            }
        }
        return w;
    }

    public double[] predict(double[][] f) {
        double[] z = norm(f);
        double x = bias[0], y = bias[1];
        for (int i = 0; i < a.length; i++) { double k = kernel(z, a[i]); x += k * w[i][0]; y += k * w[i][1]; }
        return new double[]{Math.max(-0.3, Math.min(1.3, x)), Math.max(-0.3, Math.min(1.3, y))};
    }

    public void save(DataOutputStream o) throws IOException {
        o.writeInt(VERSION); o.writeDouble(errCm); o.writeInt(dims.length);
        for (int d : dims) o.writeInt(d);
        for (double v : mean) o.writeDouble(v);
        for (double v : scale) o.writeDouble(v);
        for (double v : bias) o.writeDouble(v);
        o.writeInt(a.length);
        for (int i = 0; i < a.length; i++) { for (double v : a[i]) o.writeFloat((float) v); for (double v : w[i]) o.writeDouble(v); }
    }

    public static GazeModel load(DataInputStream i) throws IOException {
        if (i.readInt() != VERSION) throw new IOException("version");
        double err = i.readDouble();
        int[] dims = new int[i.readInt()];
        int d = 0;
        for (int k = 0; k < dims.length; k++) d += dims[k] = i.readInt();
        double[] mean = new double[d], sc = new double[d], bias = new double[2];
        for (int k = 0; k < d; k++) mean[k] = i.readDouble();
        for (int k = 0; k < d; k++) sc[k] = i.readDouble();
        for (int k = 0; k < 2; k++) bias[k] = i.readDouble();
        int n = i.readInt();
        double[][] a = new double[n][d], w = new double[n][2];
        for (int r = 0; r < n; r++) { for (int k = 0; k < d; k++) a[r][k] = i.readFloat(); w[r][0] = i.readDouble(); w[r][1] = i.readDouble(); }
        return new GazeModel(dims, mean, sc, bias, a, w, err);
    }
}
