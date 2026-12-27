package mx.guillermo.gestos;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import mx.guillermo.gestos.core.GazeModel;

/** Ajustes. Cada pantalla del Fold y cada orientacion guarda su propia calibracion. */
final class Prefs {
    private final SharedPreferences p;
    private final WindowManager wm;
    private final Context ctx;

    Prefs(Context c) {
        ctx = c;
        p = c.getSharedPreferences("gestos", Context.MODE_PRIVATE);
        wm = c.getSystemService(WindowManager.class);
    }

    Rect screen() { return wm.getMaximumWindowMetrics().getBounds(); }
    boolean eyes() { return p.getBoolean("ojos", true); }
    void eyes(boolean v) { p.edit().putBoolean("ojos", v).apply(); }
    int camera() { return p.getInt("camara", 0); }
    void camera(int v) { p.edit().putInt("camara", v).apply(); }

    /** Pixeles por centimetro {x, y}. */
    double[] perCm() {
        DisplayMetrics m = ctx.getResources().getDisplayMetrics();
        return new double[]{Math.max(60, m.xdpi) / 2.54, Math.max(60, m.ydpi) / 2.54};
    }

    private String key() { Rect r = screen(); return "modelo_" + r.width() + "x" + r.height() + "_" + camera(); }
    private File file() { return new File(ctx.getFilesDir(), key() + ".bin"); }
    boolean calibrated() { return file().exists(); }
    GazeModel model() {
        if (!calibrated()) return null;
        try (DataInputStream i = new DataInputStream(new BufferedInputStream(new FileInputStream(file())))) { return GazeModel.load(i); }
        catch (IOException e) { return null; }
    }
    void model(GazeModel m) throws IOException {
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file())))) { m.save(o); }
    }
}
