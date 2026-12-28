package mx.guillermo.gestos;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** Pantalla con una lista larga para las pruebas automaticas. */
public final class ProbeActivity extends Activity {
    int clicks, longs, ups, cancels;
    ScrollView scroll;
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        android.util.Log.i("GestosPrueba", "toque " + android.view.MotionEvent.actionToString(e.getAction()) + " " + (int) e.getX() + "," + (int) e.getY() + " t" + (e.getEventTime() - e.getDownTime()) + " hist " + e.getHistorySize());
        if (e.getAction() == android.view.MotionEvent.ACTION_UP) ups++;
        if (e.getAction() == android.view.MotionEvent.ACTION_CANCEL) cancels++;
        return super.dispatchTouchEvent(e);
    }
    @Override protected void onCreate(Bundle s) {
        super.onCreate(s);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 80; i++) {
            Button b = new Button(this);
            b.setText("Fila " + i);
            b.setOnClickListener(v -> clicks++);
            b.setOnLongClickListener(v -> { longs++; return true; });
            l.addView(b);
        }
        scroll = new ScrollView(this);
        scroll.addView(l);
        setContentView(scroll);
    }
}
