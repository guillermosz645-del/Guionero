package mx.guillermo.gestos;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;

/** Modelo de GazeFollower: mira recortes de la cara y los ojos y saca 258 rasgos de la mirada. Ver AVISO.md. */
final class GazeNet implements AutoCloseable {
    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final Patch face = new Patch(224), left = new Patch(112), right = new Patch(112);

    GazeNet(Context c) throws IOException, OrtException {
        byte[] b;
        try (InputStream i = c.getAssets().open("gaze.onnx")) { b = i.readAllBytes(); }
        OrtSession.SessionOptions o = new OrtSession.SessionOptions();
        o.setIntraOpNumThreads(4);
        session = env.createSession(b, o);
    }

    private static final class Patch {
        final int n; final Bitmap bmp; final Canvas canvas; final int[] px; final FloatBuffer buf;
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        Patch(int n) {
            this.n = n;
            bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
            canvas = new Canvas(bmp); px = new int[n * n];
            buf = ByteBuffer.allocateDirect(n * n * 12).order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        FloatBuffer cut(Bitmap src, int[] r, boolean flip) {
            canvas.drawBitmap(src, new Rect(r[0], r[1], r[0] + r[2], r[1] + r[3]), new Rect(0, 0, n, n), paint);
            bmp.getPixels(px, 0, n, 0, 0, n, n);
            for (int s = 16, k = 0; s >= 0; s -= 8)
                for (int y = 0; y < n; y++) for (int x = 0; x < n; x++)
                    buf.put(k++, ((px[y * n + (flip ? n - 1 - x : x)] >> s) & 255) / 255f);
            return buf;
        }
    }

    /** Recorte de un ojo a partir de sus comisuras. Mismas medidas que GazeFollower. */
    private static int[] eye(float[][] p, int a, int b, double pad) {
        double x0 = Math.round(p[a][0]) - pad, x1 = Math.round(p[b][0]) + pad, h = Math.abs(x0 - x1) * 0.75;
        double y = (Math.round(p[a][1]) + Math.round(p[b][1])) / 2.0;
        int l = (int) x0, t = (int) (y - h * 0.6);
        return new int[]{l, t, (int) x1 - l, (int) (y + h * 0.4) - t};
    }

    private static int[] faceBox(float[][] p, int w, int h) {
        double x0 = w, y0 = h, x1 = 0, y1 = 0;
        for (float[] q : p) {
            x0 = Math.min(x0, Math.round(q[0])); x1 = Math.max(x1, Math.round(q[0]));
            y0 = Math.min(y0, Math.round(q[1])); y1 = Math.max(y1, Math.round(q[1]));
        }
        x0 = Math.max(0, x0); y0 = Math.max(0, y0); x1 = Math.min(w, x1); y1 = Math.min(h, y1);
        double d = ((x1 - x0) - (y1 - y0)) / 4;
        int l = (int) Math.max(0, x0 + d), t = (int) Math.max(0, y0 - d);
        double r = x1 - d, b = y1 + d;
        if (r > w) r = w - 1;
        if (b > h) b = h - 1;
        return new int[]{l, t, (int) r - l, (int) b - t};
    }

    /** Devuelve null si los ojos se salen de la imagen. La imagen va sin espejo. */
    double[] run(Bitmap img, float[][] p) throws OrtException {
        int w = img.getWidth(), h = img.getHeight();
        double pad = 0.2 * Math.abs(Math.round(p[362][0]) - Math.round(p[133][0]));
        int[][] r = {faceBox(p, w, h), eye(p, 33, 133, pad), eye(p, 362, 263, pad)};
        for (int[] q : r) if (q[0] < 0 || q[1] < 0 || q[2] < 5 || q[3] < 5 || q[0] + q[2] > w || q[1] + q[3] > h) return null;
        FloatBuffer rect = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder()).asFloatBuffer();
        for (int i = 0; i < 3; i++) {
            rect.put(i * 4, r[i][2] / (float) w); rect.put(i * 4 + 1, r[i][3] / (float) h);
            rect.put(i * 4 + 2, r[i][0] / (float) w); rect.put(i * 4 + 3, r[i][1] / (float) h);
        }
        try (OnnxTensor f = OnnxTensor.createTensor(env, face.cut(img, r[0], false), new long[]{1, 3, 224, 224});
             OnnxTensor a = OnnxTensor.createTensor(env, left.cut(img, r[1], false), new long[]{1, 3, 112, 112});
             OnnxTensor b = OnnxTensor.createTensor(env, right.cut(img, r[2], true), new long[]{1, 3, 112, 112});
             OnnxTensor c = OnnxTensor.createTensor(env, rect, new long[]{1, 12})) {
            Map<String, OnnxTensor> in = new HashMap<>();
            in.put("face", f); in.put("left", a); in.put("right", b); in.put("rect", c);
            try (OrtSession.Result o = session.run(in)) {
                float[] v = ((float[][]) o.get(0).getValue())[0];
                double[] d = new double[v.length];
                for (int i = 0; i < d.length; i++) d[i] = v[i];
                return d;
            }
        }
    }

    @Override public void close() throws OrtException { session.close(); }
}
