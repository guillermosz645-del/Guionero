package mx.guillermo.gestos.core;

import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * Los ojos llevan el cursor a la zona y ahi se queda completamente quieto; la mano lo afina.
 * Solo brinca si dejas de ver esa zona. El tamano de la zona sale del error de tu calibracion y de tu pantalla.
 */
public final class GazeCursor {
    private static final long WINDOW = 450, LEAVE = 260, SETTLE = 350, HAND_LOCK = 900;

    private final double w, h, bx, by;
    private final ArrayDeque<double[]> q = new ArrayDeque<>();
    private double cx, cy, ox, oy, mx, my;
    private long away = -1, jumped = -10000, lock;
    private boolean has;

    /** err: error de la calibracion en cm. */
    public GazeCursor(double wCm, double hCm, double err) {
        w = wCm; h = hCm;
        double b = Math.max(1.0, 1.6 * err);
        // La zona nunca es tan grande que no puedas salir de ella.
        bx = Math.min(b, 0.32 * w); by = Math.min(b, 0.25 * h);
        cx = w / 2; cy = h / 2;
    }

    private double median(int i, long from) {
        double[] v = new double[q.size()];
        int n = 0;
        for (double[] s : q) if (s[2] >= from) v[n++] = s[i];
        if (n == 0) return i == 0 ? mx : my;
        Arrays.sort(v, 0, n);
        return n % 2 == 1 ? v[n / 2] : (v[n / 2 - 1] + v[n / 2]) / 2;
    }
    private static double cl(double v, double m) { return Math.max(0, Math.min(m, v)); }
    private boolean outside(double x, double y) { return Math.abs(cl(x, w) - cx) > bx || Math.abs(cl(y, h) - cy) > by; }

    public void gaze(double x, double y, long t) {
        q.add(new double[]{x + ox, y + oy, t});
        while (t - q.peek()[2] > WINDOW) q.poll();
        mx = median(0, 0); my = median(1, 0);
        if (!has) { has = q.size() >= 5; if (has) { cx = cl(mx, w); cy = cl(my, h); } return; }
        if (t < lock) { away = -1; return; }
        if (t - jumped < SETTLE) {
            // Recien llegado: termina de acomodarse con lo que ha visto desde que brinco y luego se congela.
            cx = cl(median(0, jumped - LEAVE), w); cy = cl(median(1, jumped - LEAVE), h);
            return;
        }
        // Cuenta como salida solo si la mayoria de lo reciente cae fuera.
        double rx = median(0, t - LEAVE), ry = median(1, t - LEAVE);
        if (!outside(rx, ry)) { away = -1; return; }
        if (away < 0) away = t;
        if (t - away >= LEAVE) { cx = cl(rx, w); cy = cl(ry, h); jumped = t; away = -1; }
    }

    /** Movimiento de la mano ya convertido a cm de pantalla. */
    public void nudge(double dx, double dy, double handSpeed, long t) {
        cx = cl(cx + dx, w); cy = cl(cy + dy, h);
        if (handSpeed > 2) { lock = t + HAND_LOCK; jumped = -10000; }
    }

    public void moveTo(double x, double y, long t) { cx = cl(x, w); cy = cl(y, h); lock = t + HAND_LOCK; }

    /** Al hacer clic se supone que veias el cursor: con eso se corrige poco a poco la calibracion. */
    public void clicked(double x, double y) {
        double ex = x - mx, ey = y - my;
        if (!has || Math.abs(ex) > 2 * bx || Math.abs(ey) > 2 * by) return;
        ox = Math.max(-3, Math.min(3, ox + 0.35 * ex));
        oy = Math.max(-3, Math.min(3, oy + 0.35 * ey));
    }

    public double x() { return cx; }
    public double y() { return cy; }
    public double zoneX() { return bx; }
    public double zoneY() { return by; }
}
