package mx.guillermo.gestos;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;

/** El modelo en Android debe dar casi lo mismo que en Python con la misma foto y los mismos puntos. */
@RunWith(AndroidJUnit4.class)
public class GazeNetTest {
    @Test public void igualQuePython() throws Exception {
        Context c = InstrumentationRegistry.getInstrumentation().getTargetContext(), t = InstrumentationRegistry.getInstrumentation().getContext();
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inScaled = false;
        Bitmap b;
        try (java.io.InputStream i = t.getAssets().open("frame.png")) { b = BitmapFactory.decodeStream(i, null, o); }
        String[] q;
        try (java.io.InputStream i = t.getAssets().open("puntos.txt")) { q = new String(i.readAllBytes()).trim().split("\\s+"); }
        float[][] p = new float[478][2];
        for (int i = 0; i < 956; i++) p[i / 2][i % 2] = Float.parseFloat(q[i]);
        try (GazeNet n = new GazeNet(c)) {
            long t0 = System.nanoTime();
            double[] d = n.run(b, p);
            android.util.Log.i("GestosPrueba", "ms " + (System.nanoTime() - t0) / 1000000 + " x " + d[0] + " y " + d[1] + " python " + q[956] + " " + q[957]);
            assertNotNull(d);
            assertEquals(Double.parseDouble(q[956]), d[0], 0.4);
            assertEquals(Double.parseDouble(q[957]), d[1], 0.4);
        }
    }
}
