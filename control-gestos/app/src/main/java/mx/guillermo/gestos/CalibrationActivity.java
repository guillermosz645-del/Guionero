package mx.guillermo.gestos;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import mx.guillermo.gestos.core.GazeCursor;
import mx.guillermo.gestos.core.GazeModel;

/**
 * Calibracion en tres partes: puntos fijos, un punto que se mueve mientras giras un poco la cabeza,
 * y cinco puntos de examen que no se usan para aprender. El error que se muestra sale del examen.
 */
public final class CalibrationActivity extends Activity implements Tracker.Listener {
    private static final float[][] DOTS = {{.5f, .5f}, {.06f, .05f}, {.5f, .05f}, {.94f, .05f}, {.72f, .27f}, {.94f, .5f},
            {.72f, .73f}, {.94f, .95f}, {.5f, .95f}, {.06f, .95f}, {.28f, .73f}, {.06f, .5f}, {.28f, .27f}};
    private static final float[][] EXAM = {{.3f, .5f}, {.8f, .15f}, {.7f, .85f}, {.2f, .15f}, {.5f, .3f}};
    private static final int PER_DOT = 12, MAX = 480;
    private static final long SETTLE = 900, PURSUIT = 26000;
    /** Lo que tardan el ojo en seguir el punto y la camara en entregar la imagen. */
    private static final long LAG = 170;
    private static final long[] LAGS = {80, 170, 260, 350};
    private enum Step { READY, DOTS, PURSUIT, EXAM, FIT, DONE }

    private final List<GazeModel.Sample> learn = new ArrayList<>(), exam = new ArrayList<>();
    /** Instante de cada muestra del recorrido, contado sin retraso. */
    private final List<Long> times = new ArrayList<>();
    private Prefs prefs;
    private Tracker tracker;
    private Dots view;
    private LinearLayout buttons;
    private Button left, right;
    private Step step;
    private GazeModel model;
    private GazeCursor cursor;
    private double[] cm;
    private int dot, got;
    private long since, last;
    private String msg = "", sub = "";
    private volatile String dump = "";
    private float gx = -1, gy;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        cm = prefs.perCm();
        WindowManager.LayoutParams p = getWindow().getAttributes();
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.screenBrightness = 1; // la pantalla tambien alumbra la cara
        getWindow().setAttributes(p);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        view = new Dots();
        root.addView(view);
        buttons = new LinearLayout(this);
        left = new Button(this); right = new Button(this);
        left.setAllCaps(false); right.setAllCaps(false);
        left.setOnClickListener(v -> { if (step == Step.READY) finish(); else ready(); });
        right.setOnClickListener(v -> { if (step == Step.READY) begin(); else save(); });
        buttons.addView(left); buttons.addView(right);
        root.addView(buttons, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        setContentView(root);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsets.Type.systemBars());
        }
        ready();
    }

    private void ready() {
        step = Step.READY;
        learn.clear(); exam.clear(); times.clear(); model = null; gx = -1;
        msg = "Buscando tu cara..."; sub = "Luz de frente y el celular quieto. Dura 1 minuto";
        left.setText("Salir"); right.setText("Empezar");
        buttons.setVisibility(View.VISIBLE);
        view.invalidate();
    }

    private void begin() {
        buttons.setVisibility(View.GONE);
        next(Step.DOTS, "Mira el centro de cada punto", "");
    }

    private void next(Step s, String m, String more) {
        step = s; msg = m; sub = more; dot = got = 0;
        since = last = SystemClock.uptimeMillis();
        view.invalidate();
    }

    private void save() {
        try {
            prefs.model(model);
            java.nio.file.Files.write(prefs.samples().toPath(), dump.getBytes());
            finish();
        }
        catch (IOException e) { Toast.makeText(this, "No se pudo guardar", Toast.LENGTH_LONG).show(); }
    }

    @Override protected void onStart() {
        super.onStart();
        if (ControlService.instance != null) ControlService.instance.stopControl();
        tracker = new Tracker(this, prefs.camera(), true, false, this);
        tracker.start();
    }

    @Override protected void onStop() {
        tracker.close();
        if (step != Step.DONE && step != Step.FIT) ready();
        super.onStop();
    }

    /** Curva suave que recorre toda la pantalla. */
    private static float[] path(long ms) {
        double t = Math.max(0, ms) / 1000.0;
        return new float[]{(float) (.5 + .44 * Math.sin(2 * Math.PI * t / 13)), (float) (.5 + .45 * Math.sin(2 * Math.PI * t / 8.7))};
    }

    private float[] target(long now) {
        if (step == Step.PURSUIT) return path(now - since - 1500);
        return step == Step.EXAM ? EXAM[dot] : DOTS[dot];
    }

    @Override public void onFrame(Tracker.Frame f) {
        long now = SystemClock.uptimeMillis();
        switch (step) {
            case READY:
                msg = !f.face ? "No veo tu cara. Prueba la otra camara si sigue asi" : f.closeness < 0.13 ? "Acercate mas al celular"
                        : f.closeness > 0.42 ? "Alejate un poco" : "Listo, te veo bien";
                break;
            case DOTS: case EXAM:
                if (!f.face) { since = now; break; }
                if (f.gaze != null && f.t - since > SETTLE) {
                    float[] d = target(now);
                    boolean ex = step == Step.EXAM;
                    (ex ? exam : learn).add(new GazeModel.Sample(f.gaze, d[0], d[1], dot));
                    if (++got >= PER_DOT) {
                        got = 0; since = now; dot++;
                        if (!ex && dot == DOTS.length) next(Step.PURSUIT, "Sigue el punto con los ojos", "Mientras, gira poquito la cabeza a los lados");
                        else if (ex && dot == EXAM.length) finishUp();
                        else { msg = sub = ""; }
                    }
                }
                break;
            case PURSUIT: {
                long at = f.t - LAG - since - 1500;
                if (at > 4000) msg = sub = "";
                if (!f.face) msg = "No veo tu cara";
                if (f.gaze != null && at > 600) {
                    float[] d = path(at);
                    learn.add(new GazeModel.Sample(f.gaze, d[0], d[1], 13 + (int) (at / 1100)));
                    times.add(at + LAG);
                }
                if (at > PURSUIT) next(Step.EXAM, "Ultimos 5 puntos: ahora te examino", "");
                break;
            }
            case DONE:
                if (f.gaze != null) {
                    double[] o = model.predict(f.gaze);
                    cursor.gaze(o[0] * view.getWidth() / cm[0], o[1] * view.getHeight() / cm[1], f.t);
                    gx = (float) (cursor.x() * cm[0]); gy = (float) (cursor.y() * cm[1]);
                }
                break;
            default:
        }
        view.invalidate();
    }

    private static List<GazeModel.Sample> thin(List<GazeModel.Sample> s) {
        if (s.size() <= MAX) return s;
        List<GazeModel.Sample> o = new ArrayList<>();
        for (int i = 0; i < MAX; i++) o.add(s.get((int) ((long) i * s.size() / MAX)));
        return o;
    }

    private void finishUp() {
        if (learn.size() < 120) { ready(); Toast.makeText(this, "Vi muy poco tus ojos. Repite con mas luz", Toast.LENGTH_LONG).show(); return; }
        next(Step.FIT, "Aprendiendo...", "");
        double w = view.getWidth() / cm[0], h = view.getHeight() / cm[1];
        List<GazeModel.Sample> fixed = new ArrayList<>(learn.subList(0, learn.size() - times.size())),
                moving = new ArrayList<>(learn.subList(learn.size() - times.size(), learn.size())), b = new ArrayList<>(exam);
        List<Long> at = new ArrayList<>(times);
        new Thread(() -> {
            // Prueba cuanto tarda tu ojo mas la camara y se queda con lo que mejor cuadra.
            GazeModel test = null;
            List<GazeModel.Sample> a = null;
            for (long lag : LAGS) {
                List<GazeModel.Sample> s = new ArrayList<>(fixed);
                for (int i = 0; i < moving.size(); i++) {
                    float[] d = path(at.get(i) - lag);
                    s.add(new GazeModel.Sample(moving.get(i).f, d[0], d[1], moving.get(i).part));
                }
                GazeModel g = GazeModel.fit(thin(s));
                if (test == null || g.cv < test.cv) { test = g; a = s; }
            }
            // Error de examen: por punto, ya promediado como lo hace el cursor.
            double e = 0;
            for (int d = 0; d < EXAM.length; d++) {
                double x = 0, y = 0; int n = 0;
                for (GazeModel.Sample s : b) if (s.part == d) { double[] o = test.predict(s.f); x += o[0]; y += o[1]; n++; }
                e += Math.hypot((x / n - EXAM[d][0]) * w, (y / n - EXAM[d][1]) * h) / EXAM.length;
            }
            for (GazeModel.Sample s : b) a.add(new GazeModel.Sample(s.f, s.x, s.y, 60 + s.part));
            GazeModel m = GazeModel.fit(thin(a)).withError(e);
            StringBuilder t = new StringBuilder();
            for (GazeModel.Sample s : a) { t.append(String.format(Locale.ROOT, "C;%d;%.4f %.4f;", s.part, s.x, s.y)); Recorder.features(t, s.f); t.append('\n'); }
            dump = t.toString();
            runOnUiThread(() -> done(m, w, h));
        }).start();
    }

    private void done(GazeModel m, double w, double h) {
        if (isDestroyed()) return;
        model = m;
        cursor = new GazeCursor(w, h, m.errCm);
        step = Step.DONE;
        msg = String.format(Locale.ROOT, "Error en el examen: %.1f cm (%s)", m.errCm, m.errCm < 1.3 ? "bien" : m.errCm < 2.2 ? "regular" : "malo, mejor repite");
        sub = "Ve de un lado a otro: el circulo debe seguirte y quedarse quieto";
        left.setText("Repetir"); right.setText("Guardar");
        buttons.setVisibility(View.VISIBLE);
    }

    @Override public void onError(String m) { msg = m; view.invalidate(); }

    private final class Dots extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float dp = getResources().getDisplayMetrics().density;
        Dots() { super(CalibrationActivity.this); setBackgroundColor(0xFF202428); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            long now = SystemClock.uptimeMillis();
            p.setStyle(Paint.Style.FILL);
            if (step == Step.DOTS || step == Step.EXAM || step == Step.PURSUIT) {
                float[] d = target(now);
                // Se encoge para atraer la vista al centro.
                float k = step == Step.PURSUIT ? 1 : Math.min(1, (now - since) / (float) SETTLE);
                p.setColor(step == Step.EXAM ? 0xFFFFB74D : 0xFF4FC3F7); c.drawCircle(d[0] * w, d[1] * h, (26 - 15 * k) * dp, p);
                p.setColor(Color.BLACK); c.drawCircle(d[0] * w, d[1] * h, 3 * dp, p);
                postInvalidateOnAnimation();
            } else if (gx >= 0) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(4 * dp); p.setColor(0xFF81C784);
                c.drawCircle(gx, gy, 24 * dp, p);
                // La zona que distingue: mientras veas adentro, el cursor no se mueve.
                p.setStrokeWidth(dp); p.setColor(0x6681C784);
                float zx = (float) (cursor.zoneX() * cm[0]), zy = (float) (cursor.zoneY() * cm[1]);
                c.drawRect(gx - zx, gy - zy, gx + zx, gy + zy, p);
                p.setStyle(Paint.Style.FILL);
            }
            p.setColor(Color.WHITE); p.setTextAlign(Paint.Align.CENTER);
            line(c, msg, 17, w, h * 0.36f);
            line(c, sub, 14, w, h * 0.36f + 26 * dp);
        }

        private void line(Canvas c, String t, int sp, float w, float y) {
            p.setTextSize(sp * dp);
            float m = p.measureText(t);
            if (m > w * 0.94f) p.setTextSize(sp * dp * w * 0.94f / m);
            c.drawText(t, w / 2, y, p);
        }
    }
}
