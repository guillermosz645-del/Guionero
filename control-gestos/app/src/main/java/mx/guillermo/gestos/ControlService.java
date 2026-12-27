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
import mx.guillermo.gestos.core.OneEuro;
import mx.guillermo.gestos.core.PinchEngine;

/** Corre en segundo plano: mueve el cursor y hace los toques. */
public final class ControlService extends AccessibilityService implements Tracker.Listener, PinchEngine.Listener {
    static ControlService instance;
    private static final String STOP = "mx.guillermo.gestos.STOP";
    /** Los clics usan donde estaba el cursor un poco antes, porque el pinch lo mueve. */
    private static final long LOOK_BACK = 180;

    private Prefs prefs;
    private WindowManager wm;
    private CursorView view;
    private Tracker tracker;
    private PinchEngine pinch;
    private GazeModel model;
    private GazeCursor cursor;
    private double[] cm;
    private boolean eyes;
    private OneEuro fx, fy;
    private Rect screen;
    private float x, y, ax, ay;
    private final ArrayDeque<float[]> history = new ArrayDeque<>();
    private final ArrayDeque<Long> times = new ArrayDeque<>();

    private StrokeDescription stroke;
    private boolean ending;
    private float lx, ly, tx, ty;

    private final BroadcastReceiver stopper = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { stopControl(); }
    };

    @Override protected void onServiceConnected() {
        instance = this;
        prefs = new Prefs(this);
        wm = getSystemService(WindowManager.class);
        registerReceiver(stopper, new IntentFilter(STOP), Context.RECEIVER_NOT_EXPORTED);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("control", "Control activo", NotificationManager.IMPORTANCE_LOW));
    }

    boolean running() { return tracker != null; }

    /** Se llama con la app a la vista: Android exige eso para usar la camara despues en segundo plano. */
    void startControl() {
        if (running()) return;
        PendingIntent stop = PendingIntent.getBroadcast(this, 0, new Intent(STOP).setPackage(getPackageName()), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 1, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "control").setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("Control por gestos activo").setContentText("La camara esta encendida")
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Detener", stop).build()).build();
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
        tracker = new Tracker(this, prefs.camera(), eyes, true, this);
        tracker.start();
    }

    void stopControl() {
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
        fx = new OneEuro(1.2, 4); fy = new OneEuro(1.2, 4);
        x = screen.width() / 2f; y = screen.height() / 2f;
        history.clear(); times.clear();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (running() && !prefs.screen().equals(screen)) { reload(); tracker.updateRotation(); }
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
        String note = "";
        if (!pinch.pinching()) {
            if (eyes) {
                if (model == null) note = "Falta calibrar esta pantalla";
                else if (!f.face) note = "No veo tu cara";
                else {
                    if (f.gaze != null) {
                        double[] o = model.predict(f.gaze);
                        cursor.gaze(o[0] * screen.width() / cm[0], o[1] * screen.height() / cm[1], f.t);
                    }
                    if (f.hand == null) cursor.hand(Double.NaN, 0, f.t);
                    else {
                        double p = PinchEngine.palm(f.hand);
                        cursor.hand((f.hand[5][0] + f.hand[9][0]) / 2 / p, (f.hand[5][1] + f.hand[9][1]) / 2 / p, f.t);
                    }
                    move(cursor.x() * cm[0], cursor.y() * cm[1], f.t);
                }
            } else if (f.hand != null) {
                // La zona central de la camara cubre toda la pantalla.
                double hx = (f.hand[5][0] + f.hand[9][0]) / 2 / f.w, hy = (f.hand[5][1] + f.hand[9][1]) / 2 / f.h;
                move(fx.filter((hx - 0.25) / 0.5, f.t) * screen.width(), fy.filter((hy - 0.25) / 0.5, f.t) * screen.height(), f.t);
            } else note = "No veo tu mano";
        }
        boolean ready = !eyes || model != null;
        if (ready) pinch.update(f.hand, f.t);
        boolean drag = stroke != null && !ending;
        view.show(ready ? (drag ? tx : pinch.pinching() ? ax : x) : -1, drag ? ty : pinch.pinching() ? ay : y, pinch.pinching(), note);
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
        press(60);
        if (eyes && cursor != null) cursor.clicked(ax / cm[0], ay / cm[1]);
    }
    @Override public void longPress() { press(700); }
    @Override public void back() { performGlobalAction(GLOBAL_ACTION_BACK); }
    @Override public void home() { performGlobalAction(GLOBAL_ACTION_HOME); }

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

    @Override public void dragStart() {
        if (stroke != null) return;
        ending = false;
        lx = tx = ax; ly = ty = ay;
        send(new StrokeDescription(path(ax, ay, ax, ay), 0, 20, true));
    }
    @Override public void dragMove(double dx, double dy) {
        double g = Math.min(screen.width(), screen.height()) * 0.6;
        tx = clamp(ax + dx * g, screen.width());
        ty = clamp(ay + dy * g, screen.height());
    }
    @Override public void dragEnd() { ending = true; }

    /** El arrastre es una cadena de tramos cortos: al terminar uno se manda el siguiente. */
    private void send(StrokeDescription s) {
        stroke = s;
        boolean ok = dispatchGesture(new GestureDescription.Builder().addStroke(s).build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) {
                if (!s.willContinue()) { stroke = null; return; }
                float nx = tx, ny = ty;
                StrokeDescription next = s.continueStroke(path(lx, ly, nx, ny), 0, 40, !ending);
                lx = nx; ly = ny;
                send(next);
            }
            @Override public void onCancelled(GestureDescription g) { stroke = null; }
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
