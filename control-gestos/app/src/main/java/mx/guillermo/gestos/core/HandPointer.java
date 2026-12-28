package mx.guillermo.gestos.core;

/** Mueve el cursor como un trackpad: cuenta cuanto se movio la mano, no donde esta. */
public final class HandPointer {
    private final OneEuro fx = new OneEuro(1.2, 0.18), fy = new OneEuro(1.2, 0.18);
    private double lastX, lastY, rawX, rawY, scale;
    private long last;
    private boolean seen;
    /** Recorrido acumulado de la mano en cm. */
    public double x, y;
    /** Ultimo movimiento de la mano en cm y su velocidad en cm/s. */
    public double dx, dy, speed;

    public void lost() { seen = false; dx = dy = speed = 0; }

    public void update(Hand h, long t) {
        dx = dy = 0;
        if (!seen) { start(h, t); return; }
        scale += 0.15 * (h.scale - scale);
        double mx = (h.x - lastX) / scale, my = (h.y - lastY) / scale;
        lastX = h.x; lastY = h.y;
        // Un brinco imposible es otra mano o una deteccion mala.
        if (Math.hypot(mx, my) > 12) { start(h, t); return; }
        rawX += mx; rawY += my;
        double nx = fx.filter(rawX, t), ny = fy.filter(rawY, t), dt = Math.max(1, t - last) / 1000.0;
        dx = nx - x; dy = ny - y; x = nx; y = ny;
        speed += 0.5 * (Math.hypot(dx, dy) / dt - speed);
        last = t;
    }

    private void start(Hand h, long t) {
        seen = true; scale = h.scale; lastX = h.x; lastY = h.y; last = t; speed = 0;
        rawX = x; rawY = y;
        fx.reset(); fy.reset(); fx.filter(x, t); fy.filter(y, t);
    }

    /** Lento = precision, rapido = cruza la pantalla. */
    public double gain() {
        double k = Math.max(0, Math.min(1, (speed - 2) / 14));
        return 0.55 + 1.85 * k * k * (3 - 2 * k);
    }
}
