package mx.guillermo.gestos.core;

/** Entiende los gestos. Un pinch largo o con movimiento se vuelve un dedo apoyado en la pantalla. */
public final class PinchEngine {
    public interface Listener {
        void pinchDown();
        void tap();
        void touchDown();
        /** Desplazamiento de la mano en cm desde que empezo el pinch. */
        void touchMove(double dx, double dy);
        void touchUp();
        void back();
        void home();
    }

    public static final double IN = 2.3, OUT = 3.4;
    private static final double MOVE = 0.8, UNSTICK = 0.7;
    private static final long HOLD_MS = 550, OTHER_MS = 300, LOST_MS = 400;
    public enum S { IDLE, PENDING, TOUCH, WAIT }

    private final Listener out;
    private S s = S.IDLE;
    private boolean armed, moving;
    private int frames, kind, open;
    private long since, seen;
    private double sx, sy;

    public PinchEngine(Listener out) { this.out = out; }

    public S state() { return s; }
    public boolean pinching() { return s == S.PENDING || s == S.TOUCH; }

    /** x, y: recorrido de la mano en cm. */
    public void update(Hand h, double x, double y, long t) {
        if (h == null) {
            // Si la mano se pierde nunca se hace clic: solo se levanta el dedo.
            if (t - seen > LOST_MS) { if (s == S.TOUCH) out.touchUp(); s = S.IDLE; armed = false; frames = 0; }
            return;
        }
        seen = t;
        double min = Math.min(h.index, Math.min(h.middle, h.ring));
        // Un cuadro malo no suelta el pinch.
        open = h.index > OUT ? open + 1 : 0;
        boolean released = open >= 2 || h.index > OUT * 1.4;
        switch (s) {
            case IDLE:
                if (min > OUT) { armed = true; frames = 0; return; }
                int k = h.index < IN ? 0 : h.index < OUT ? -1 : h.middle < IN ? 1 : h.ring < IN && h.middle > OUT * 0.8 ? 2 : -1;
                if (!armed || h.fist || k < 0) { frames = 0; return; }
                if (frames == 0 || k != kind) { kind = k; frames = 1; since = t; sx = x; sy = y; return; }
                frames++;
                if (kind == 0) { s = S.PENDING; out.pinchDown(); }
                else if (t - since >= OTHER_MS) { s = S.WAIT; if (kind == 1) out.back(); else out.home(); }
                return;
            case PENDING:
                if (released) { release(); out.tap(); return; }
                if (Math.hypot(x - sx, y - sy) > MOVE) { s = S.TOUCH; moving = true; out.touchDown(); out.touchMove(x - sx, y - sy); }
                else if (t - since > HOLD_MS) { s = S.TOUCH; moving = false; sx = x; sy = y; out.touchDown(); }
                return;
            case TOUCH:
                if (released) { release(); out.touchUp(); return; }
                // Al mantener presionado, el temblor no debe mover el dedo.
                if (!moving) { if (Math.hypot(x - sx, y - sy) < UNSTICK) return; moving = true; sx = x; sy = y; }
                out.touchMove(x - sx, y - sy);
                return;
            case WAIT:
                if (min > OUT) release();
        }
    }

    private void release() { s = S.IDLE; frames = 0; open = 0; armed = true; }
}
