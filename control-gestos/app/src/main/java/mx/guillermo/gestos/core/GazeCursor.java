package mx.guillermo.gestos.core;

import java.util.Arrays;

/** Los ojos llevan el cursor a la zona y la mano lo afina. Todo en centimetros de pantalla. */
public final class GazeCursor {
    private static final int WIN = 7;
    private static final long JUMP_MS = 120, FINE_MS = 1500;
    /** Centimetros que avanza el cursor por cada palma que mueves la mano. */
    private static final double HAND_GAIN = 3.0;

    private final double w, h, jump;
    private final double[] gx = new double[WIN], gy = new double[WIN];
    private int n;
    private double cx, cy, dx, dy, ox, oy, mx, my;
    private boolean has;
    private long away = -1, fineUntil;
    private final OneEuro hx = new OneEuro(1.5, 0.8), hy = new OneEuro(1.5, 0.8);
    private double lastHx, lastHy, moved;
    private boolean hand;

    /** err: error de la calibracion en cm. */
    public GazeCursor(double wCm, double hCm, double err) {
        w = wCm; h = hCm;
        jump = Math.max(1.3, Math.min(2.8, 1.5 * err));
        cx = w / 2; cy = h / 2;
    }

    private static double median(double[] v, int n) {
        double[] s = Arrays.copyOf(v, n);
        Arrays.sort(s);
        return n % 2 == 1 ? s[n / 2] : (s[n / 2 - 1] + s[n / 2]) / 2;
    }
    private static double cl(double v, double m) { return Math.max(0, Math.min(m, v)); }

    public void gaze(double x, double y, long t) {
        int i = n % WIN;
        gx[i] = x + ox; gy[i] = y + oy; n++;
        int c = Math.min(n, WIN);
        mx = median(gx, c); my = median(gy, c);
        if (!has) { cx = mx; cy = my; has = true; return; }
        double d = Math.hypot(mx - cx, my - cy), lim = t < fineUntil ? jump * 1.8 : jump;
        if (d > lim) {
            if (away < 0) away = t;
            if (t - away >= JUMP_MS) { cx = mx; cy = my; dx = dy = 0; away = -1; fineUntil = 0; }
        } else {
            away = -1;
            // Mientras afinas con la mano los ojos no mueven el cursor.
            if (t >= fineUntil) { cx += 0.06 * (mx - cx); cy += 0.06 * (my - cy); }
        }
    }

    /** Posicion de la mano medida en palmas, o NaN si no se ve. */
    public void hand(double x, double y, long t) {
        if (Double.isNaN(x)) { hand = false; hx.reset(); hy.reset(); return; }
        double px = hx.filter(x, t), py = hy.filter(y, t);
        if (hand) {
            double mvx = px - lastHx, mvy = py - lastHy, v = Math.hypot(mvx, mvy);
            moved = 0.8 * moved + v;
            // Temblor y mano quieta no cuentan.
            if (moved > 0.05) {
                dx = cl(cx + dx + mvx * HAND_GAIN, w) - cx;
                dy = cl(cy + dy + mvy * HAND_GAIN, h) - cy;
                fineUntil = t + FINE_MS;
            }
        }
        lastHx = px; lastHy = py; hand = true;
    }

    /** Al hacer clic se supone que veias el cursor: con eso se corrige poco a poco la calibracion. */
    public void clicked(double x, double y) {
        double ex = x - mx, ey = y - my, e = Math.hypot(ex, ey);
        if (!has || e > 2.2 * jump) return;
        ox = Math.max(-3, Math.min(3, ox + 0.3 * ex));
        oy = Math.max(-3, Math.min(3, oy + 0.3 * ey));
    }

    public boolean fine(long t) { return t < fineUntil; }
    public double x() { return cl(cx + dx, w); }
    public double y() { return cl(cy + dy, h); }
}
