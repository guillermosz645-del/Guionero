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
import java.util.ArrayList;
import java.util.List;
import mx.guillermo.gestos.core.GazeModel;
import mx.guillermo.gestos.core.OneEuro;

/** Miras 9 puntos y la app aprende hacia donde ves. Al final puedes probar antes de guardar. */
public final class CalibrationActivity extends Activity implements Tracker.Listener {
    private static final float[][] DOTS = {{.5f, .5f}, {.08f, .08f}, {.5f, .08f}, {.92f, .08f}, {.92f, .5f},
            {.92f, .92f}, {.5f, .92f}, {.08f, .92f}, {.08f, .5f}};
    private static final int PER_DOT = 30;
    private static final long SETTLE = 1000;

    private final List<GazeModel.Sample> samples = new ArrayList<>();
    private Prefs prefs;
    private Tracker tracker;
    private Dots view;
    private LinearLayout buttons;
    private GazeModel model;
    private OneEuro fx, fy;
    private int dot, got;
    private long since;
    private String msg = "";
    private float gx = -1, gy;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        WindowManager.LayoutParams p = getWindow().getAttributes();
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        getWindow().setAttributes(p);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        view = new Dots();
        root.addView(view);
        buttons = new LinearLayout(this);
        Button save = new Button(this), again = new Button(this);
        save.setText("Guardar"); again.setText("Repetir");
        save.setOnClickListener(v -> { prefs.model(model); finish(); });
        again.setOnClickListener(v -> restart());
        buttons.addView(again); buttons.addView(save);
        root.addView(buttons, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        setContentView(root);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsets.Type.systemBars());
        }
        restart();
    }

    private void restart() {
        samples.clear(); model = null; dot = 0; got = 0; gx = -1;
        since = SystemClock.uptimeMillis() + 1500;
        msg = "Mira cada punto sin mover mucho la cabeza";
        buttons.setVisibility(View.GONE);
        view.invalidate();
    }

    @Override protected void onStart() {
        super.onStart();
        if (ControlService.instance != null) ControlService.instance.stopControl();
        tracker = new Tracker(this, prefs.camera(), true, false, this);
        tracker.start();
    }

    @Override protected void onStop() {
        tracker.close();
        super.onStop();
    }

    @Override public void onFrame(Tracker.Frame f) {
        long now = SystemClock.uptimeMillis();
        if (model != null) {
            if (f.gaze != null) {
                double[] o = model.predict(f.gaze);
                gx = (float) fx.filter(o[0], f.t); gy = (float) fy.filter(o[1], f.t);
            }
        } else if (!f.face) {
            msg = "No veo tu cara. Acomoda el celular";
            since = now; // vuelve a dar tiempo de fijar la vista
        } else {
            if (dot > 0 || now > since) msg = "";
            if (f.gaze != null && now - since > SETTLE) {
                samples.add(new GazeModel.Sample(f.gaze, DOTS[dot][0], DOTS[dot][1], dot));
                if (++got == PER_DOT) { got = 0; dot++; since = now; if (dot == DOTS.length) done(); }
            }
        }
        view.invalidate();
    }

    private void done() {
        model = GazeModel.fit(samples, DOTS.length);
        fx = new OneEuro(0.5, 1.5); fy = new OneEuro(0.5, 1.5);
        double e = (model.errX + model.errY) / 2;
        msg = "Error aproximado: " + Math.round(e * 100) + "% de la pantalla ("
                + (e < 0.07 ? "bien" : e < 0.12 ? "regular" : "malo, mejor repite") + ")";
        buttons.setVisibility(View.VISIBLE);
    }

    @Override public void onError(String m) { msg = m; view.invalidate(); }

    private final class Dots extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float dp = getResources().getDisplayMetrics().density;
        Dots() { super(CalibrationActivity.this); setBackgroundColor(Color.BLACK); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (model == null && dot < DOTS.length) {
                float x = DOTS[dot][0] * w, y = DOTS[dot][1] * h, k = got / (float) PER_DOT;
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFF4FC3F7); c.drawCircle(x, y, (24 - 14 * k) * dp, p);
                p.setColor(Color.BLACK); c.drawCircle(x, y, 4 * dp, p);
            } else if (gx >= 0) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(4 * dp); p.setColor(0xFF81C784);
                c.drawCircle(Math.max(0, Math.min(1, gx)) * w, Math.max(0, Math.min(1, gy)) * h, 24 * dp, p);
            }
            p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); p.setTextAlign(Paint.Align.CENTER); p.setTextSize(16 * dp);
            c.drawText(msg, w / 2, h * 0.3f, p);
            if (model != null) c.drawText("El circulo verde es donde creo que ves", w / 2, h * 0.3f + 26 * dp, p);
        }
    }
}
