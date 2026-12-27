package mx.guillermo.gestos.core;

/** Convierte los 478 puntos de la cara (en pixeles, imagen sin espejo) en numeros sobre los ojos y la cabeza. */
public final class GazeFeatures {
    /** Bajo esta apertura (alto/ancho del ojo) se toma como parpadeo. */
    private static final double BLINK = 0.12;
    private static final int[] EL = {33, 246, 161, 160, 159, 158, 157, 173, 133, 155, 154, 153, 145, 144, 163, 7};
    private static final int[] ER = {263, 466, 388, 387, 386, 385, 384, 398, 362, 382, 381, 380, 374, 373, 390, 249};
    private static final int[] FACE = {1, 4, 152, 10, 234, 454, 61, 291, 168, 199};

    private GazeFeatures() {}

    private static double[] eye(float[][] p, int a, int b, int up, int lo, int iris) {
        double ux = p[b][0] - p[a][0], uy = p[b][1] - p[a][1], w = Math.max(1, Math.hypot(ux, uy));
        ux /= w; uy /= w;
        double dx = p[iris][0] - (p[a][0] + p[b][0]) / 2, dy = p[iris][1] - (p[a][1] + p[b][1]) / 2;
        return new double[]{(dx * ux + dy * uy) / w, (-dx * uy + dy * ux) / w,
                Math.hypot(p[up][0] - p[lo][0], p[up][1] - p[lo][1]) / w};
    }

    public static boolean blink(float[][] p) {
        return (eye(p, 33, 133, 159, 145, 468)[2] + eye(p, 362, 263, 386, 374, 473)[2]) / 2 < BLINK;
    }

    /** Distancia entre las comisuras externas de los ojos entre el ancho de la imagen. Sirve para saber si estas lejos. */
    public static double closeness(float[][] p, float w) {
        return Math.hypot(p[263][0] - p[33][0], p[263][1] - p[33][1]) / w;
    }

    /** Resumen: iris dentro de cada ojo, giro y posicion de la cabeza. */
    public static double[] summary(float[][] p, float w, float h) {
        double[] a = eye(p, 33, 133, 159, 145, 468), b = eye(p, 362, 263, 386, 374, 473);
        double ux = p[263][0] - p[33][0], uy = p[263][1] - p[33][1], s = Math.max(1, Math.hypot(ux, uy));
        ux /= s; uy /= s;
        double mx = (p[33][0] + p[263][0]) / 2, my = (p[33][1] + p[263][1]) / 2, nx = p[1][0] - mx, ny = p[1][1] - my;
        double ix = (a[0] + b[0]) / 2, iy = (a[1] + b[1]) / 2;
        return new double[]{ix, iy, a[0] - b[0], (a[2] + b[2]) / 2, (nx * ux + ny * uy) / s, (-nx * uy + ny * ux) / s, uy,
                mx / w, my / h, s / w, ix * ix, iy * iy, ix * iy};
    }

    private static int contour(float[][] p, int[] c, int iris, double[] o, int k) {
        double ax = p[c[0]][0], ay = p[c[0]][1], bx = p[c[8]][0], by = p[c[8]][1];
        double ux = bx - ax, uy = by - ay, w = Math.max(1, Math.hypot(ux, uy)), mx = (ax + bx) / 2, my = (ay + by) / 2;
        ux /= w; uy /= w;
        for (int i = 0; i < 21; i++) {
            float[] q = p[i < 5 ? iris + i : c[i - 5]];
            double x = q[0] - mx, y = q[1] - my;
            o[k++] = (x * ux + y * uy) / w;
            o[k++] = (-x * uy + y * ux) / w;
        }
        return k;
    }

    /** Forma completa de iris y parpados, relativa a cada ojo. */
    public static double[] eyes(float[][] p) {
        double[] o = new double[84];
        contour(p, ER, 473, o, contour(p, EL, 468, o, 0));
        return o;
    }

    /** Giro de la cabeza (puntos de la cara relativos a los ojos) y posicion en la imagen. */
    public static double[] head(float[][] p, float w, float h) {
        double ux = p[263][0] - p[33][0], uy = p[263][1] - p[33][1], s = Math.max(1, Math.hypot(ux, uy));
        ux /= s; uy /= s;
        double mx = (p[33][0] + p[263][0]) / 2, my = (p[33][1] + p[263][1]) / 2;
        double[] o = new double[24];
        int k = 0;
        for (int i : FACE) {
            double x = p[i][0] - mx, y = p[i][1] - my;
            o[k++] = (x * ux + y * uy) / s;
            o[k++] = (-x * uy + y * ux) / s;
        }
        o[k++] = uy; o[k++] = mx / w; o[k++] = my / h; o[k] = s / w;
        return o;
    }
}
