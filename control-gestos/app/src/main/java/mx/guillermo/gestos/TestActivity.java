package mx.guillermo.gestos;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Prueba guiada: 10 blancos para hacer clic y 4 para deslizar. Al final guarda la grabacion para analizarla. */
public final class TestActivity extends Activity {
    private static final int TARGETS = 10;
    private static final String[] SLIDE = {"arriba", "abajo", "izquierda", "derecha"};
    private static final int[][] DIR = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};
    private static final long GIVE_UP = 15000;

    private Prefs prefs;
    private Board board;
    private double[] cm;
    private final Random random = new Random(7);
    private int step = -1, hits, misses, slides;
    private long since;
    private float tx, ty, r;
    private final List<Float> secs = new ArrayList<>();
    private boolean finished;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        cm = prefs.perCm();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        board = new Board();
        setContentView(board);
        Recorder.clear();
        Recorder.test = true;
        ControlService s = ControlService.instance;
        if (s == null) { finish(); return; }
        if (!s.running()) s.startControl();
    }

    private void log(String t) { Recorder.event(SystemClock.uptimeMillis(), t); }

    private void next() {
        step++;
        since = SystemClock.uptimeMillis();
        if (step < TARGETS) {
            r = (float) (0.6 * cm[0]);
            float ox = tx, oy = ty;
            do {
                tx = r + random.nextFloat() * (board.getWidth() - 2 * r);
                ty = board.getHeight() * 0.12f + random.nextFloat() * board.getHeight() * 0.76f;
            } while (Math.hypot(tx - ox, ty - oy) < 2.5 * cm[0]);
            int[] at = new int[2];
            board.getLocationOnScreen(at);
            log("BLANCO " + step + " " + (int) (tx + at[0]) + " " + (int) (ty + at[1]) + " " + (int) r);
        } else if (step < TARGETS + SLIDE.length) log("DESLIZAR " + SLIDE[step - TARGETS]);
        else { done(); return; }
        int mine = step;
        board.postDelayed(() -> { if (step == mine && !finished) { log("SE ACABO EL TIEMPO"); next(); } }, GIVE_UP);
        board.invalidate();
    }

    private void done() {
        finished = true;
        ControlService s = ControlService.instance;
        if (s != null) s.stopControl();
        float sum = 0;
        for (float f : secs) sum += f;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (24 * getResources().getDisplayMetrics().density);
        box.setPadding(p, p, p, p);
        box.setFitsSystemWindows(true);
        TextView t = new TextView(this);
        String sumary = String.format(Locale.ROOT, "Blancos: %d de %d\nClics fallados: %d\nTiempo por blanco: %.1f s\nDeslizar: %d de %d",
                hits, TARGETS, misses, secs.isEmpty() ? 0 : sum / secs.size(), slides, SLIDE.length);
        t.setText(sumary);
        t.setTextSize(20);
        box.addView(t);
        EditText note = new EditText(this);
        note.setHint("Que sentiste mal? (lento, tiembla, no suelta...)");
        note.setMinLines(3);
        note.setGravity(Gravity.TOP);
        box.addView(note);
        Button share = new Button(this);
        share.setAllCaps(false);
        share.setText("Guardar y compartir");
        share.setOnClickListener(v -> {
            try {
                Uri u = Recorder.save(this, "control-gestos-prueba", sumary.replace('\n', ',') + " | " + note.getText(), prefs.eyes() ? prefs.samples() : null);
                Toast.makeText(this, "Guardado en Descargas", Toast.LENGTH_LONG).show();
                startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, u)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Enviar grabacion"));
            } catch (IOException e) { Toast.makeText(this, "No se pudo guardar", Toast.LENGTH_LONG).show(); }
        });
        box.addView(share);
        TextView w = new TextView(this);
        w.setText("El archivo lleva numeros: puntos de tu mano, medidas de tus ojos y cara, el cursor y tus gestos. No lleva video ni fotos.");
        w.setPadding(0, p / 2, 0, 0);
        box.addView(w);
        FrameLayout f = new FrameLayout(this);
        f.addView(box);
        setContentView(f);
    }

    @Override protected void onDestroy() {
        finished = true;
        Recorder.test = false;
        super.onDestroy();
    }

    private final class Board extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float dp = getResources().getDisplayMetrics().density;
        private float dx, dy;
        Board() { super(TestActivity.this); setBackgroundColor(0xFF15191C); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (finished) return true;
            if (e.getAction() == MotionEvent.ACTION_DOWN) { dx = e.getX(); dy = e.getY(); return true; }
            if (e.getAction() != MotionEvent.ACTION_UP) return true;
            float mx = e.getX() - dx, my = e.getY() - dy;
            if (step < 0) { next(); return true; }
            if (step < TARGETS) {
                double miss = Math.hypot(e.getX() - tx, e.getY() - ty);
                if (miss <= r * 1.15) {
                    hits++; secs.add((SystemClock.uptimeMillis() - since) / 1000f);
                    log("ACIERTO");
                    next();
                } else { misses++; log("FALLO " + (int) miss); }
            } else {
                int[] d = DIR[step - TARGETS];
                double along = mx * d[0] / cm[0] + my * d[1] / cm[1];
                if (along > 1.5) { slides++; log("DESLIZO"); next(); } else { log("NO DESLIZO " + (int) mx + " " + (int) my); }
            }
            return true;
        }

        private void line(Canvas c, String t, int sp, float y) {
            p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); p.setTextAlign(Paint.Align.CENTER); p.setTextSize(sp * dp);
            float m = p.measureText(t);
            if (m > getWidth() * 0.92f) p.setTextSize(sp * dp * getWidth() * 0.92f / m);
            c.drawText(t, getWidth() / 2f, y, p);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (step < 0) {
                line(c, "Prueba de 1 minuto", 24, h * 0.3f);
                line(c, "Haz clic en 10 circulos y desliza 4 veces", 17, h * 0.3f + 34 * dp);
                line(c, "Para empezar, haz pinch en cualquier parte", 17, h * 0.3f + 60 * dp);
                line(c, "(o toca la pantalla con el dedo)", 14, h * 0.3f + 84 * dp);
            } else if (step < TARGETS) {
                p.setStyle(Paint.Style.FILL); p.setColor(0xFFFFB74D); c.drawCircle(tx, ty, r, p);
                p.setColor(Color.BLACK); c.drawCircle(tx, ty, 3 * dp, p);
                line(c, (step + 1) + " de " + TARGETS, 14, h * 0.06f + 20 * dp);
            } else if (!finished) {
                int[] d = DIR[step - TARGETS];
                line(c, "Desliza hacia " + SLIDE[step - TARGETS], 24, h * 0.3f);
                float cx = w / 2, cy = h / 2, l = 70 * dp;
                p.setColor(0xFF81C784); p.setStrokeWidth(8 * dp); p.setStrokeCap(Paint.Cap.ROUND);
                float ex = cx + d[0] * l, ey = cy + d[1] * l;
                c.drawLine(cx - d[0] * l, cy - d[1] * l, ex, ey, p);
                c.drawLine(ex, ey, ex - d[0] * l / 2 + d[1] * l / 2, ey - d[1] * l / 2 + d[0] * l / 2, p);
                c.drawLine(ex, ey, ex - d[0] * l / 2 - d[1] * l / 2, ey - d[1] * l / 2 - d[0] * l / 2, p);
            }
        }
    }
}
