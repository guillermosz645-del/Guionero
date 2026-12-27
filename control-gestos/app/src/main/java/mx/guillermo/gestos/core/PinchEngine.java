package mx.guillermo.gestos.core;

/** Entiende los gestos de la mano a partir de sus 21 puntos (en pixeles). */
public final class PinchEngine {
    public interface Listener {
        void pinchDown();
        void tap();
        void longPress();
        void dragStart();
        /** Desplazamiento desde el pinch, medido en tamanos de palma. */
        void dragMove(double dx, double dy);
        void dragEnd();
        void back();
        void home();
    }

    private static final double IN = 0.25, OUT = 0.38, MOVE = 0.22;
    private static final long LONG_MS = 700, HOLD_MS = 300, LOST_MS = 250;
    private enum S { IDLE, PENDING, DRAG, WAIT }

    private final Listener out;
    private S s = S.IDLE;
    private boolean armed;
    private int frames, kind;
    private long since, seen;
    private double sx, sy;

    public PinchEngine(Listener out) { this.out = out; }

    private static double d(float[][] h, int a, int b) { return Math.hypot(h[a][0] - h[b][0], h[a][1] - h[b][1]); }

    public static double palm(float[][] h) { return Math.max(1, Math.max(d(h, 0, 9), 1.3 * d(h, 5, 17))); }

    private static boolean fist(float[][] h) {
        int c = 0;
        for (int t = 8; t <= 20; t += 4) if (d(h, t, 0) < d(h, t - 2, 0)) c++;
        return c == 4;
    }

    public boolean pinching() { return s == S.PENDING || s == S.DRAG; }

    public void update(float[][] h, long t) {
        if (h == null) {
            // Si la mano se pierde nunca se hace clic: solo se suelta el arrastre.
            if (t - seen > LOST_MS) { if (s == S.DRAG) out.dragEnd(); s = S.IDLE; armed = false; frames = 0; }
            return;
        }
        seen = t;
        double p = palm(h), i = d(h, 4, 8) / p, m = d(h, 4, 12) / p, r = d(h, 4, 16) / p;
        double min = Math.min(i, Math.min(m, r));
        double x = (h[5][0] + h[9][0]) / 2, y = (h[5][1] + h[9][1]) / 2;
        switch (s) {
            case IDLE:
                if (min > OUT) { armed = true; frames = 0; return; }
                if (!armed || min > IN || fist(h)) { frames = 0; return; }
                int k = min == i ? 0 : min == m ? 1 : 2;
                if (frames == 0 || k != kind) { kind = k; frames = 1; since = t; return; }
                frames++;
                if (kind == 0) {
                    if (frames >= 2) { s = S.PENDING; sx = x; sy = y; out.pinchDown(); }
                } else if (t - since >= HOLD_MS) {
                    s = S.WAIT;
                    if (kind == 1) out.back(); else out.home();
                }
                return;
            case PENDING:
                if (i > OUT) { out.tap(); release(); return; }
                if (Math.hypot(x - sx, y - sy) / p > MOVE) { s = S.DRAG; sx = x; sy = y; out.dragStart(); return; }
                if (t - since > LONG_MS) { out.longPress(); s = S.WAIT; }
                return;
            case DRAG:
                if (i > OUT) { out.dragEnd(); release(); return; }
                out.dragMove((x - sx) / p, (y - sy) / p);
                return;
            case WAIT:
                if (min > OUT) release();
        }
    }

    private void release() { s = S.IDLE; frames = 0; armed = true; }
}
