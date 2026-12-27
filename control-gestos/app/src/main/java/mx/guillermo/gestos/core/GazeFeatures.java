package mx.guillermo.gestos.core;

/** Convierte los 478 puntos de la cara (en pixeles) en numeros que dicen hacia donde ves. */
public final class GazeFeatures {
    public static final int N = 13;
    /** Bajo esta apertura (alto/ancho del ojo) se toma como parpadeo. */
    private static final double BLINK = 0.12;

    private GazeFeatures() {}

    /** Posicion del iris dentro del ojo: {lado, altura, apertura}. */
    private static double[] eye(float[][] p, int a, int b, int up, int lo, int iris) {
        double ux = p[b][0] - p[a][0], uy = p[b][1] - p[a][1], w = Math.hypot(ux, uy);
        if (w < 1) return null;
        ux /= w; uy /= w;
        double dx = p[iris][0] - (p[a][0] + p[b][0]) / 2, dy = p[iris][1] - (p[a][1] + p[b][1]) / 2;
        return new double[]{(dx * ux + dy * uy) / w, (-dx * uy + dy * ux) / w,
                Math.hypot(p[up][0] - p[lo][0], p[up][1] - p[lo][1]) / w};
    }

    /** Devuelve null si no hay cara usable o los ojos estan cerrados. */
    public static double[] from(float[][] p, float w, float h) {
        if (p == null || p.length < 478) return null;
        // La imagen ya viene en espejo: se ordena cada ojo de izquierda a derecha.
        boolean flip = p[33][0] > p[263][0];
        double[] a = flip ? eye(p, 133, 33, 159, 145, 468) : eye(p, 33, 133, 159, 145, 468);
        double[] b = flip ? eye(p, 263, 362, 386, 374, 473) : eye(p, 362, 263, 386, 374, 473);
        if (a == null || b == null || (a[2] + b[2]) / 2 < BLINK) return null;
        int l = flip ? 263 : 33, r = flip ? 33 : 263;
        double ux = p[r][0] - p[l][0], uy = p[r][1] - p[l][1], s = Math.hypot(ux, uy);
        if (s < 1) return null;
        ux /= s; uy /= s;
        double mx = (p[l][0] + p[r][0]) / 2, my = (p[l][1] + p[r][1]) / 2;
        double nx = p[1][0] - mx, ny = p[1][1] - my;
        double ix = (a[0] + b[0]) / 2, iy = (a[1] + b[1]) / 2;
        return new double[]{ix, iy, a[0] - b[0], (a[2] + b[2]) / 2,
                (nx * ux + ny * uy) / s, (-nx * uy + ny * ux) / s, uy,
                mx / w, my / h, s / w, ix * ix, iy * iy, ix * iy};
    }
}
