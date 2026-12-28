package mx.guillermo.gestos;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Mano simulada: revisa que el pinch haga clics, presione y deslice de verdad en Android. */
@RunWith(AndroidJUnit4.class)
public class ToquesTest {
    private final Instrumentation in = InstrumentationRegistry.getInstrumentation();
    private ControlService s;
    private double hx, hy;
    private static final double[][] Q = {{0, 9}, {-3, 7}, {-4.5, 5}, {-5, 3}, {-4.2, 0}, {-2, 1}, {-2.2, -2}, {-2.4, -4}, {0, 0}, {0, 0}, {0, -3.5}, {0, -6}, {0, -8},
            {1.8, .5}, {1.9, -2.8}, {2, -5}, {2.2, -7.5}, {3.6, 1.5}, {3.8, -1}, {4, -2.5}, {4.2, -4.5}};

    private void frame(boolean closed) {
        Tracker.Frame f = new Tracker.Frame();
        f.t = SystemClock.uptimeMillis(); f.w = 960; f.h = 1280;
        f.hand = new float[21][2]; f.world = new float[21][3];
        for (int i = 0; i < 21; i++) {
            double x = i == 8 ? -4.2 + (closed ? 0.8 : 5) : Q[i][0], y = Q[i][1];
            f.hand[i][0] = (float) ((x + hx) * 14 + 480); f.hand[i][1] = (float) ((y + hy) * 14 + 640);
            f.world[i][0] = (float) (x / 100); f.world[i][1] = (float) (y / 100);
        }
        in.runOnMainSync(() -> s.onFrame(f));
        SystemClock.sleep(35);
    }
    private void frames(int n, boolean closed) { for (int i = 0; i < n; i++) frame(closed); }

    @Test public void clicPresionaYDesliza() throws Exception {
        Context c = in.getTargetContext();
        c.getSharedPreferences("gestos", Context.MODE_PRIVATE).edit().putBoolean("ojos", false).putInt("sens", 100).commit();
        ProbeActivity a = (ProbeActivity) in.startActivitySync(new Intent(c, ProbeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        for (int i = 0; i < 400 && ControlService.instance == null; i++) SystemClock.sleep(200);
        s = ControlService.instance;
        assertNotNull("servicio", s);
        ControlService.fakeCamera = true;
        in.runOnMainSync(s::startControl);
        SystemClock.sleep(1500);
        frames(10, false);

        frames(6, true); frames(8, false); SystemClock.sleep(800);
        Log.i("GestosPrueba", "clic: clics " + a.clicks + " largos " + a.longs + " scroll " + a.scroll.getScrollY());
        assertEquals("clic", 1, a.clicks);

        frames(45, true); frames(8, false); SystemClock.sleep(800);
        Log.i("GestosPrueba", "mantener: clics " + a.clicks + " largos " + a.longs + " scroll " + a.scroll.getScrollY());
        assertEquals("mantener", 1, a.longs);
        assertEquals("el dedo se levanto", 2, a.ups);
        assertEquals("nada cancelado", 0, a.cancels);

        frames(3, true);
        for (int i = 0; i < 14; i++) { hy -= 0.35; frame(true); }
        frames(8, false); SystemClock.sleep(2000);
        int y1 = a.scroll.getScrollY();
        Log.i("GestosPrueba", "deslizar: clics " + a.clicks + " scroll " + y1);

        // Empieza lento y con pausa: antes se perdia. Puede quedar en mantener presionado o en deslizar, pero nunca en clic.
        frames(3, true);
        for (int i = 0; i < 30; i++) { hy += 0.15; frame(true); }
        frames(8, false); SystemClock.sleep(2000);
        int y2 = a.scroll.getScrollY();
        Log.i("GestosPrueba", "deslizar lento de regreso: clics " + a.clicks + " largos " + a.longs + " scroll " + y2);
        assertTrue("deslizar " + y1, y1 > 700);
        assertTrue("lento " + y2, y2 < y1 - 150);
        assertEquals("sin clics de mas", 1, a.clicks);
        assertEquals("nada cancelado", 0, a.cancels);
        in.runOnMainSync(s::stopControl);
        ControlService.fakeCamera = false;
    }
}
