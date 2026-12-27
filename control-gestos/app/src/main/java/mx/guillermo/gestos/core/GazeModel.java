package mx.guillermo.gestos.core;

import java.util.List;

/** Aprende de la calibracion a pasar de rasgos de los ojos a un punto de la pantalla (0 a 1). */
public final class GazeModel {
    public static final class Sample {
        public final double[] f; public final double x, y; public final int point;
        public Sample(double[] f, double x, double y, int point) { this.f = f; this.x = x; this.y = y; this.point = point; }
    }

    private final double[] mean, sd, wx, wy;
    /** Error medio esperado {horizontal, vertical}, como fraccion de la pantalla. */
    public final double errX, errY;

    private GazeModel(double[] mean, double[] sd, double[] wx, double[] wy, double errX, double errY) {
        this.mean = mean; this.sd = sd; this.wx = wx; this.wy = wy; this.errX = errX; this.errY = errY;
    }

    private static GazeModel solve(List<Sample> all, int skip, double lambda) {
        int n = all.get(0).f.length, c = 0;
        double[] m = new double[n], s = new double[n];
        for (Sample q : all) if (q.point != skip) { c++; for (int i = 0; i < n; i++) m[i] += q.f[i]; }
        for (int i = 0; i < n; i++) m[i] /= c;
        for (Sample q : all) if (q.point != skip) for (int i = 0; i < n; i++) s[i] += (q.f[i] - m[i]) * (q.f[i] - m[i]);
        for (int i = 0; i < n; i++) s[i] = Math.sqrt(s[i] / c) + 1e-6;
        double[][] a = new double[n + 1][n + 3];
        double[] z = new double[n + 1];
        for (Sample q : all) if (q.point != skip) {
            for (int i = 0; i < n; i++) z[i] = (q.f[i] - m[i]) / s[i];
            z[n] = 1;
            for (int i = 0; i <= n; i++) {
                for (int j = 0; j <= n; j++) a[i][j] += z[i] * z[j];
                a[i][n + 1] += z[i] * q.x;
                a[i][n + 2] += z[i] * q.y;
            }
        }
        for (int i = 0; i < n; i++) a[i][i] += lambda * c;
        for (int i = 0; i <= n; i++) {
            int p = i;
            for (int r = i + 1; r <= n; r++) if (Math.abs(a[r][i]) > Math.abs(a[p][i])) p = r;
            double[] t = a[i]; a[i] = a[p]; a[p] = t;
            for (int r = 0; r <= n; r++) if (r != i) {
                double k = a[r][i] / a[i][i];
                for (int j = i; j < n + 3; j++) a[r][j] -= k * a[i][j];
            }
        }
        double[] wx = new double[n + 1], wy = new double[n + 1];
        for (int i = 0; i <= n; i++) { wx[i] = a[i][n + 1] / a[i][i]; wy[i] = a[i][n + 2] / a[i][i]; }
        return new GazeModel(m, s, wx, wy, 0, 0);
    }

    /** Prueba varios ajustes ocultando un punto a la vez y se queda con el que mejor adivina el oculto. */
    public static GazeModel fit(List<Sample> all, int points) {
        double best = 1e9, bl = 0.1, bx = 1, by = 1;
        for (double l : new double[]{0.0003, 0.001, 0.003, 0.01, 0.03, 0.1, 0.3}) {
            double ex = 0, ey = 0; int c = 0;
            for (int p = 0; p < points; p++) {
                GazeModel m = solve(all, p, l);
                for (Sample q : all) if (q.point == p) {
                    double[] o = m.predict(q.f);
                    ex += Math.abs(o[0] - q.x); ey += Math.abs(o[1] - q.y); c++;
                }
            }
            if (ex + ey < best * c) { best = (ex + ey) / c; bl = l; bx = ex / c; by = ey / c; }
        }
        GazeModel m = solve(all, -1, bl);
        return new GazeModel(m.mean, m.sd, m.wx, m.wy, bx, by);
    }

    public double[] predict(double[] f) {
        int n = mean.length;
        double x = wx[n], y = wy[n];
        for (int i = 0; i < n; i++) {
            double z = Math.max(-4, Math.min(4, (f[i] - mean[i]) / sd[i]));
            x += wx[i] * z; y += wy[i] * z;
        }
        return new double[]{x, y};
    }

    public String save() {
        StringBuilder b = new StringBuilder().append(mean.length).append(' ').append(errX).append(' ').append(errY);
        for (double[] v : new double[][]{mean, sd, wx, wy}) for (double d : v) b.append(' ').append(d);
        return b.toString();
    }

    public static GazeModel load(String t) {
        if (t == null) return null;
        try {
            String[] q = t.split(" ");
            int n = Integer.parseInt(q[0]), k = 3;
            if (n != GazeFeatures.N) return null;
            double[][] v = {new double[n], new double[n], new double[n + 1], new double[n + 1]};
            for (double[] d : v) for (int i = 0; i < d.length; i++) d[i] = Double.parseDouble(q[k++]);
            return new GazeModel(v[0], v[1], v[2], v[3], Double.parseDouble(q[1]), Double.parseDouble(q[2]));
        } catch (RuntimeException e) { return null; }
    }
}
