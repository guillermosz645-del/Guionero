package mx.guillermo.gestos;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import mx.guillermo.gestos.core.GazeModel;

public final class MainActivity extends Activity {
    private Prefs prefs;
    private LinearLayout box;
    private Button cam, acc, mode, cal, which, run;
    private TextView sensText;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        ScrollView s = new ScrollView(this);
        s.setFitsSystemWindows(true);
        s.addView(box);
        text("Control Gestos", 26);
        cam = button(() -> requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.POST_NOTIFICATIONS}, 1));
        acc = button(() -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        mode = button(() -> { prefs.eyes(!prefs.eyes()); halt(); });
        which = button(() -> { prefs.camera(prefs.camera() == 0 ? 1 : 0); halt(); });
        cal = button(() -> { if (camera()) startActivity(new Intent(this, CalibrationActivity.class)); else toast("Primero da permiso de camara"); });
        run = button(this::toggle);
        sensText = text("", 15);
        SeekBar bar = new SeekBar(this);
        bar.setMin(40); bar.setMax(250); bar.setProgress((int) Math.round(prefs.sens() * 100));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) { if (user) { prefs.sens(v); refresh(); } }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) { halt(); refresh(); }
        });
        box.addView(bar);
        button(() -> { if (ready()) startActivity(new Intent(this, TestActivity.class)); }).setText("Grabar una prueba para mejorar");
        text("Gestos con la mano\n"
                + "• Con ojos: mira la zona y mueve la mano para afinar el cursor\n• Pulgar con indice: clic\n"
                + "• Igual, sin soltar: mantener presionado (y luego puedes arrastrar)\n"
                + "• Igual, moviendo la mano: deslizar\n"
                + "• Pulgar con medio: atras\n"
                + "• Pulgar con anular: inicio\n• Puno cerrado: pausa el cursor para reacomodar la mano\n\n"
                + "Para parar: boton Detener en la notificacion. Si algo falla usando el celular, toca ahi Guardar lo ultimo.\n"
                + "Deten el control antes de abrir el banco o escribir contrasenas.", 16);
        setContentView(s);
    }

    private TextView text(String t, int sp) {
        TextView v = new TextView(this);
        v.setText(t); v.setTextSize(sp); v.setPadding(0, 16, 0, 24);
        box.addView(v);
        return v;
    }
    private Button button(Runnable r) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setOnClickListener(v -> { r.run(); refresh(); });
        box.addView(b);
        return b;
    }
    private boolean camera() { return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED; }
    private void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_LONG).show(); }
    private void halt() { if (ControlService.instance != null) ControlService.instance.stopControl(); }

    private void toggle() {
        ControlService s = ControlService.instance;
        if (s != null && s.running()) s.stopControl();
        else if (ready()) s.startControl();
    }

    private boolean ready() {
        String m = !camera() ? "Primero da permiso de camara" : ControlService.instance == null ? "Primero activa Control Gestos en Accesibilidad"
                : prefs.eyes() && prefs.model() == null ? "Primero calibra tus ojos" : null;
        if (m != null) toast(m);
        return m == null;
    }

    private void refresh() {
        ControlService s = ControlService.instance;
        GazeModel m = prefs.model();
        sensText.setText("Sensibilidad de la mano: " + Math.round(prefs.sens() * 100) + "%");
        cam.setText(camera() ? "1. Camara: lista" : "1. Dar permiso de camara");
        acc.setText(s != null ? "2. Accesibilidad: activa" : "2. Activar en Accesibilidad");
        mode.setText("Cursor con: " + (prefs.eyes() ? "ojos" : "mano") + " (cambiar)");
        which.setText("Camara frontal " + (prefs.camera() + 1) + " (cambiar)");
        cal.setText(m == null ? "3. Calibrar ojos" : String.format(java.util.Locale.ROOT, "3. Ojos calibrados, error %.1f cm (repetir)", m.errCm));
        run.setText(s != null && s.running() ? "Detener" : "4. Iniciar");
    }

    @Override protected void onResume() { super.onResume(); refresh(); }
    @Override public void onRequestPermissionsResult(int c, String[] p, int[] r) { super.onRequestPermissionsResult(c, p, r); refresh(); }
}
