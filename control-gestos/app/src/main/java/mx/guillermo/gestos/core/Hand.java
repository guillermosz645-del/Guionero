package mx.guillermo.gestos.core;

/** Medidas de la mano en centimetros reales, para que no importe a que distancia estes de la camara. */
public final class Hand {
    private static final int[][] BONES = {{0, 5}, {0, 9}, {0, 13}, {0, 17}, {5, 9}, {9, 13}, {13, 17}, {5, 17}};
    /** Pixeles de la imagen por centimetro a la distancia de la mano. */
    public double scale;
    /** Centro de los nudillos en pixeles. Casi no se mueve al juntar los dedos. */
    public double x, y;
    /** Distancia en cm del pulgar a la punta del indice, medio y anular. */
    public double index, middle, ring;
    public boolean fist;

    /** p: 21 puntos en pixeles. w: los mismos en metros (x, y, z), o null. */
    public static Hand of(float[][] p, float[][] w) {
        Hand h = new Hand();
        double img = 0, real = 0;
        for (int[] b : BONES) {
            img += d(p, b[0], b[1]);
            if (w != null) real += d(w, b[0], b[1]) * 100;
        }
        h.scale = w != null && real > 5 ? img / real : Math.max(d(p, 0, 9), 1.3 * d(p, 5, 17)) / 9;
        h.scale = Math.max(1, h.scale);
        for (int i = 5; i <= 17; i += 4) { h.x += p[i][0] / 4.0; h.y += p[i][1] / 4.0; }
        h.index = tip(p, w, 8, h.scale); h.middle = tip(p, w, 12, h.scale); h.ring = tip(p, w, 16, h.scale);
        int c = 0;
        for (int t = 8; t <= 20; t += 4) if (d(p, t, 0) < d(p, t - 2, 0)) c++;
        h.fist = c == 4;
        return h;
    }

    private static double tip(float[][] p, float[][] w, int t, double scale) {
        double a = d(p, 4, t) / scale;
        // De frente los dedos se enciman en la imagen aunque esten abiertos: se revisa la profundidad.
        if (w != null) {
            double z = Math.sqrt(sq(w[4][0] - w[t][0]) + sq(w[4][1] - w[t][1]) + sq(w[4][2] - w[t][2])) * 100;
            if (z > 5) a = Math.max(a, z);
        }
        return a;
    }
    private static double sq(double v) { return v * v; }
    private static double d(float[][] h, int a, int b) { return Math.hypot(h[a][0] - h[b][0], h[a][1] - h[b][1]); }
}
