package mx.guillermo.gestos;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.view.WindowManager;
import mx.guillermo.gestos.core.GazeModel;

/** Ajustes. Cada pantalla del Fold y cada orientacion guarda su propia calibracion. */
final class Prefs {
    private final SharedPreferences p;
    private final WindowManager wm;

    Prefs(Context c) {
        p = c.getSharedPreferences("gestos", Context.MODE_PRIVATE);
        wm = c.getSystemService(WindowManager.class);
    }

    Rect screen() { return wm.getMaximumWindowMetrics().getBounds(); }
    boolean eyes() { return p.getBoolean("ojos", true); }
    void eyes(boolean v) { p.edit().putBoolean("ojos", v).apply(); }
    int camera() { return p.getInt("camara", 0); }
    void camera(int v) { p.edit().putInt("camara", v).apply(); }

    private String key() { Rect r = screen(); return "modelo_" + r.width() + "x" + r.height() + "_" + camera(); }
    GazeModel model() { return GazeModel.load(p.getString(key(), null)); }
    void model(GazeModel m) { p.edit().putString(key(), m.save()).apply(); }
}
