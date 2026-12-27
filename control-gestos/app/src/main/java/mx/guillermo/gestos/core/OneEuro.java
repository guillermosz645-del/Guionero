package mx.guillermo.gestos.core;

/** Filtro que quita el temblor cuando hay poco movimiento y responde rapido cuando hay mucho. */
public final class OneEuro {
    private final double minCut, beta;
    private double x, dx;
    private long last = -1;

    public OneEuro(double minCut, double beta) { this.minCut = minCut; this.beta = beta; }

    public void reset() { last = -1; }

    private static double alpha(double cut, double dt) {
        double r = 2 * Math.PI * cut * dt;
        return r / (r + 1);
    }

    public double filter(double v, long ms) {
        if (last < 0 || ms - last > 500) { x = v; dx = 0; last = ms; return v; }
        double dt = Math.max(1, ms - last) / 1000.0;
        last = ms;
        double d = (v - x) / dt;
        dx += alpha(1.0, dt) * (d - dx);
        x += alpha(minCut + beta * Math.abs(dx), dt) * (v - x);
        return x;
    }
}
