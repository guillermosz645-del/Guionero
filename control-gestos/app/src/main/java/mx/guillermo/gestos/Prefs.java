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

    /** Pixeles por centimetro {x, y} de la pantalla que esta en uso. */
    double[] perCm() {
        DisplayMetrics m = ctx.getResources().getDisplayMetrics();
        double x = m.xdpi / 2.54, y = m.ydpi / 2.54;
        Rect r = screen();
        double diag = Math.hypot(r.width() / x, r.height() / y);
        // Si el sistema da un tamano imposible para un celular se usa la densidad nominal.
        if (!(diag > 11 && diag < 26) || Math.abs(x / y - 1) > 0.15) x = y = m.densityDpi / 2.54;
        return new double[]{x, y};
    }
    /** Sensibilidad de la mano, 1 = normal. */
    double sens() { return p.getInt("sens", 100) / 100.0; }
    void sens(int v) { p.edit().putInt("sens", v).apply(); }

    private String key() { Rect r = screen(); return "modelo_" + r.width() + "x" + r.height() + "_" + camera(); }
    private File file() { return new File(ctx.getFilesDir(), key() + ".bin"); }
    /** Muestras de la calibracion, para poder analizarla despues. */
    File samples() { return new File(ctx.getFilesDir(), key() + ".txt"); }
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
