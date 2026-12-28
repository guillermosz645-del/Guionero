package mx.guillermo.gestos;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Guarda en memoria los ultimos minutos de numeros (puntos de la mano, mirada, cursor y gestos).
 * No guarda video ni fotos ni lo que hay en la pantalla. Solo escribe un archivo cuando tu lo pides.
 */
final class Recorder {
    private static final long NORMAL = 90_000, TEST = 600_000;
    private static final ArrayDeque<Object[]> data = new ArrayDeque<>(); // {tiempo, texto o cuadro}
    static boolean test;
    static String header = "";

    private Recorder() {}

    private static synchronized void add(long t, Object o) {
        data.add(new Object[]{t, o});
        while (t - (Long) data.peek()[0] > (test ? TEST : NORMAL)) data.poll();
    }
    static synchronized void clear() { data.clear(); }
    static void event(long t, String s) { add(t, s); }

    /** v: escala, dedos, puno, estado, cursor y mirada. Los rasgos de los ojos van en 1 de cada 3 cuadros. */
    static void frame(Tracker.Frame f, double[] v, boolean features) {
        add(f.t, new Object[]{f.w, f.h, f.hand, f.world, v, features ? f.gaze : null, f.ms});
    }

    private static void nums(StringBuilder b, float[][] p, double k, String fmt) {
        if (p == null) { b.append(";"); return; }
        for (float[] q : p) for (float x : q) b.append(String.format(Locale.ROOT, fmt, x * k)).append(' ');
        b.append(';');
    }

    /** Lo deja en Descargas y devuelve su direccion para compartirlo. */
    static synchronized Uri save(Context c, String name, String extra, File calib) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name + "-" + new SimpleDateFormat("MMdd-HHmm", Locale.ROOT).format(new Date()) + ".txt");
        v.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
        Uri u = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("Descargas no disponible");
        List<Object[]> all = new ArrayList<>(data);
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(c.getContentResolver().openOutputStream(u)))) {
            w.write("H;v3;" + Build.MODEL + ";" + Build.VERSION.SDK_INT + ";" + header + "\n");
            if (!extra.isEmpty()) w.write("N;" + extra.replace('\n', ' ') + "\n");
            for (Object[] o : all) {
                if (o[1] instanceof String) { w.write("E;" + o[0] + ";" + o[1] + "\n"); continue; }
                Object[] f = (Object[]) o[1];
                StringBuilder b = new StringBuilder("F;").append(o[0]).append(';').append(f[6]).append(';').append(f[0]).append(' ').append(f[1]).append(';');
                for (double x : (double[]) f[4]) b.append(String.format(Locale.ROOT, "%.3f ", x));
                b.append(';');
                nums(b, (float[][]) f[2], 1, "%.1f");
                nums(b, (float[][]) f[3], 1000, "%.0f");
                if (f[5] != null) features(b, (double[][]) f[5]);
                w.write(b.append('\n').toString());
            }
            if (calib != null && calib.exists()) try (BufferedReader r = new BufferedReader(new FileReader(calib))) {
                for (String l; (l = r.readLine()) != null; ) { w.write(l); w.write('\n'); }
            }
        }
        return u;
    }

    static void features(StringBuilder b, double[][] g) {
        for (double[] q : g) for (double x : q) b.append(String.format(Locale.ROOT, "%.3f ", x));
    }
}
