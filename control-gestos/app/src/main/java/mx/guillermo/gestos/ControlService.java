package mx.guillermo.gestos;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.GestureDescription.StrokeDescription;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;
import java.util.ArrayDeque;
import mx.guillermo.gestos.core.GazeCursor;
import mx.guillermo.gestos.core.GazeModel;
import mx.guillermo.gestos.core.Hand;
import mx.guillermo.gestos.core.HandPointer;
import mx.guillermo.gestos.core.PinchEngine;

/** Corre en segundo plano: mueve el cursor y hace los toques. */
public final class ControlService extends AccessibilityService implements Tracker.Listener, PinchEngine.Listener {
    static ControlService instance;
    private static final String STOP = "mx.guillermo.gestos.STOP", SAVE = "mx.guillermo.gestos.SAVE";
    /** Solo para las pruebas automaticas: no abre la camara. */
    static boolean fakeCamera;
    /** Los clics usan donde estaba el cursor un poco antes, porque el pinch lo mueve. */
    private static final long LOOK_BACK = 120;

    private Prefs prefs;
    private WindowManager wm;
    private CursorView view;
    private Tracker tracker;
    private PinchEngine pinch;
    private GazeModel model;
    private GazeCursor cursor;
    private double[] cm;
    private boolean eyes;
    private HandPointer hand;
    private double sens, size;
    private long handSeen;
    private int count;
    private boolean on;
    private Rect screen;
    private float x, y, ax, ay;
    private final ArrayDeque<float[]> history = new ArrayDeque<>();
    private final ArrayDeque<Long> times = new ArrayDeque<>();

    private StrokeDescription stroke;
    private boolean ending, jig;
    private float lx, ly, tx, ty;
    private final ArrayDeque<float[]> trail = new ArrayDeque<>();
    private long now;

    private final BroadcastReceiver stopper = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { if (SAVE.equals(i.getAction())) saveLast(); else stopControl(); }
    };

    @Override protected void onServiceConnected() {
        instance = this;
        prefs = new Prefs(this);
        wm = getSystemService(WindowManager.class);
        IntentFilter f = new IntentFilter(STOP);
        f.addAction(SAVE);
        registerReceiver(stopper, f, Context.RECEIVER_NOT_EXPORTED);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("control", "Control activo", NotificationManager.IMPORTANCE_LOW));
    }

    boolean running() { return on; }

    private void saveLast() {
        String m;
        try { Recorder.save(this, "control-gestos-uso", "", eyes ? prefs.samples() : null); m = "Guardado en Descargas"; }
        catch (java.io.IOException e) { m = "No se pudo guardar"; }
        Toast.makeText(this, m, Toast.LENGTH_LONG).show();
    }

    /** Se llama con la app a la vista: Android exige eso para usar la camara despues en segundo plano. */
    void startControl() {
        if (running()) return;
        PendingIntent stop = PendingIntent.getBroadcast(this, 0, new Intent(STOP).setPackage(getPackageName()), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent save = PendingIntent.getBroadcast(this, 2, new Intent(SAVE).setPackage(getPackageName()), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 1, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "control").setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("Control por gestos activo").setContentText("La camara esta encendida")
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Detener", stop).build())
                .addAction(new Notification.Action.Builder(null, "Guardar lo ultimo", save).build()).build();
        try {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
        } catch (RuntimeException e) {
            Toast.makeText(this, "Android no dejo usar la camara: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        pinch = new PinchEngine(this);
        stroke = null; ending = false;
        reload();
        view = new CursorView(this);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.setFitInsetsTypes(0);
        wm.addView(view, p);
        on = true;
        if (fakeCamera) return;
        tracker = new Tracker(this, prefs.camera(), eyes, true, this);
        tracker.start();
    }

    void stopControl() {
        on = false;
        if (tracker != null) { tracker.close(); tracker = null; }
        if (view != null) { wm.removeView(view); view = null; }
        ending = true;
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void reload() {
        screen = prefs.screen();
        eyes = prefs.eyes();
        model = prefs.model();
        cm = prefs.perCm();
        cursor = model == null ? null : new GazeCursor(screen.width() / cm[0], screen.height() / cm[1], model.errCm);
        hand = new HandPointer();
        sens = prefs.sens();
        // Pantalla mas grande, cursor mas rapido: cruzarla cuesta el mismo movimiento de mano.
        size = Math.max(0.8, Math.min(2, Math.min(screen.width() / cm[0], screen.height() / cm[1]) / 7));
        Recorder.header = (eyes ? "ojos" : "mano") + ";" + screen.width() + "x" + screen.height() + ";"
                + String.format(java.util.Locale.ROOT, "%.1f %.1f px/cm;sens %.2f;tam %.2f;err %.2f", cm[0], cm[1], sens, size, model == null ? 0 : model.errCm);
        x = screen.width() / 2f; y = screen.height() / 2f;
        history.clear(); times.clear();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (running() && !prefs.screen().equals(screen)) { reload(); if (tracker != null) tracker.updateRotation(); }
    }

    private float clamp(double v, int max) { return (float) Math.max(2, Math.min(max - 3, v)); }

    private void move(double px, double py, long t) {
        x = clamp(px, screen.width());
        y = clamp(py, screen.height());
        history.add(new float[]{x, y}); times.add(t);
        while (times.size() > 1 && t - times.peek() > LOOK_BACK) { times.poll(); history.poll(); }
    }

    @Override public void onFrame(Tracker.Frame f) {
        if (view == null) return;
        now = f.t;
        String note = "";
        double gx = -1, gy = -1;
        Hand h = f.hand == null ? null : Hand.of(f.hand, f.world);
        if (h != null) { hand.update(h, f.t); handSeen = f.t; }
        else { hand.dx = hand.dy = 0; if (f.t - handSeen > 250) hand.lost(); }
        // Con el puno cerrado el cursor no se mueve: sirve para reacomodar la mano.
        double mx = 0, my = 0;
        if (h != null && !h.fist) {
            // Al ir cerrando los dedos el cursor frena, para que el pinch no lo saque del blanco.
            double k = Math.max(0.1, Math.min(1, (h.index - PinchEngine.IN) / 2.2)), g = hand.gain() * sens * size * k;
            mx = hand.dx * g; my = hand.dy * g;
        }
        boolean ready = !eyes || model != null;
        if (eyes && model != null && f.gaze != null) {
            double[] o = model.predict(f.gaze);
            gx = o[0] * screen.width() / cm[0]; gy = o[1] * screen.height() / cm[1];
        }
        if (!pinch.pinching() && stroke == null) {
            if (!eyes) move(x + mx * cm[0], y + my * cm[1], f.t);
            else if (model != null) {
                if (gx != -1) cursor.gaze(gx, gy, f.t);
                cursor.nudge(mx, my, h == null || h.fist ? 0 : hand.speed, f.t);
                move(cursor.x() * cm[0], cursor.y() * cm[1], f.t);
            }
        }
        if (!ready) note = "Falta calibrar esta pantalla";
        else if (eyes && !f.face) note = "No veo tu cara";
        else if (!eyes && h == null) note = "No veo tu mano";
        else if (h != null && h.fist) note = "Puno: cursor en pausa";
        if (ready) pinch.update(h, hand.x, hand.y, f.t);
        boolean touch = stroke != null, held = pinch.pinching() || touch;
        float open = h == null ? 1 : (float) Math.max(0, Math.min(1, (h.index - PinchEngine.IN) / 3));
        view.show(ready ? (touch ? tx : held ? ax : x) : -1, touch ? ty : held ? ay : y, held, open, note);
        Recorder.frame(f, new double[]{h == null ? 0 : h.scale, h == null ? 0 : h.index, h == null ? 0 : h.middle, h == null ? 0 : h.ring,
                h != null && h.fist ? 1 : 0, pinch.state().ordinal(), hand.x, hand.y, hand.speed, x / cm[0], y / cm[1], gx, gy}, eyes && count++ % 3 == 0);
    }

    @Override public void onError(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        stopControl();
    }

    @Override public void pinchDown() {
        float[] a = history.isEmpty() ? new float[]{x, y} : history.peek();
        ax = a[0]; ay = a[1];
    }
    @Override public void tap() {
        Recorder.event(now, "CLIC " + (int) ax + " " + (int) ay);
        press(60);
        if (eyes && cursor != null) cursor.clicked(ax / cm[0], ay / cm[1]);
    }
    @Override public void back() { Recorder.event(now, "ATRAS"); performGlobalAction(GLOBAL_ACTION_BACK); }
    @Override public void home() { Recorder.event(now, "INICIO"); performGlobalAction(GLOBAL_ACTION_HOME); }

    private static Path path(float x0, float y0, float x1, float y1) {
        Path p = new Path();
        p.moveTo(x0, y0);
        if (x0 != x1 || y0 != y1) p.lineTo(x1, y1);
        return p;
    }

    private void press(long ms) {
        if (stroke != null) return;
        dispatchGesture(new GestureDescription.Builder().addStroke(new StrokeDescription(path(ax, ay, ax, ay), 0, ms)).build(), null, null);
    }

    @Override public void touchDown() {
        Recorder.event(now, "DEDO ABAJO " + (int) ax + " " + (int) ay);
        if (stroke != null) return;
        ending = false;
        trail.clear();
        lx = tx = ax; ly = ty = ay;
        send(new StrokeDescription(path(ax, ay, ax, ay), 0, 20, true));
    }
    @Override public void touchMove(double dx, double dy) {
        if (ending) return;
        double g = 1.6 * sens * size;
        tx = clamp(ax + dx * g * cm[0], screen.width());
        ty = clamp(ay + dy * g * cm[1], screen.height());
        trail.add(new float[]{tx, ty, now - trail0()});
        while (trail.size() > 2 && trail.peekLast()[2] - trail.peek()[2] > 220) trail.poll();
    }
    private long t0;
    private long trail0() { if (trail.isEmpty()) t0 = now; return t0; }

    @Override public void touchUp() {
        Recorder.event(now, "DEDO ARRIBA " + (int) tx + " " + (int) ty);
        // El cursor regresa a donde empezo, para poder deslizar otra vez sin reacomodarse.
        x = ax; y = ay;
        history.clear(); times.clear();
        if (eyes && cursor != null) cursor.moveTo(x / cm[0], y / cm[1], now);
        // Si venias rapido, el ultimo tramo conserva esa velocidad para que la lista siga deslizandose.
        if (trail.size() > 2) {
            float[] a = trail.peek(), b = trail.peekLast();
            float dt = Math.max(40, b[2] - a[2]), vx = (b[0] - a[0]) / dt, vy = (b[1] - a[1]) / dt;
            if (Math.hypot(vx, vy) * 1000 > 5 * cm[0]) { tx = clamp(tx + vx * END_MS, screen.width()); ty = clamp(ty + vy * END_MS, screen.height()); }
        }
        ending = true;
    }
    private static final int END_MS = 50;

    /** El arrastre es una cadena de tramos cortos: al terminar uno se manda el siguiente. */
    private void send(StrokeDescription s) {
        stroke = s;
        boolean ok = dispatchGesture(new GestureDescription.Builder().addStroke(s).build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) {
                if (!s.willContinue()) { stroke = null; return; }
                float nx = tx, ny = ty;
                // Android cancela un tramo sin movimiento: con el dedo quieto se mueve 1 pixel de ida y vuelta.
                if (!ending && Math.abs(nx - lx) < 1 && Math.abs(ny - ly) < 1) { nx = lx; jig = !jig; ny = ly + (jig ? 1 : -1); }
                StrokeDescription next = s.continueStroke(path(lx, ly, nx, ny), 0, ending ? END_MS : 30, !ending);
                lx = nx; ly = ny;
                send(next);
            }
            @Override public void onCancelled(GestureDescription g) { Recorder.event(now, "TOQUE CANCELADO"); stroke = null; }
        }, null);
        if (!ok) stroke = null;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() {}

    @Override public void onDestroy() {
        if (instance == this) {
            stopControl();
            unregisterReceiver(stopper);
            instance = null;
        }
        super.onDestroy();
    }
}
