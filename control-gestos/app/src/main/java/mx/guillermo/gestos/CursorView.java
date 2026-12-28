package mx.guillermo.gestos;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

/** Circulo que marca donde se va a tocar. */
final class CursorView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp = getResources().getDisplayMetrics().density;
    private final int[] at = new int[2];
    private float x = -1, y;
    private boolean pressed;
    private float open = 1;
    private String note = "";

    CursorView(Context c) { super(c); }

    /** open: 1 con los dedos abiertos, 0 cuando ya se tocan. El anillo se cierra contigo. */
    void show(float x, float y, boolean pressed, float open, String note) {
        this.open = open;
        this.x = x; this.y = y; this.pressed = pressed; this.note = note;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        getLocationOnScreen(at);
        if (x >= 0) {
            float cx = x - at[0], cy = y - at[1], r = (pressed ? 9 : 11 + 9 * open) * dp;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(5 * dp); p.setColor(0x99000000); c.drawCircle(cx, cy, r, p);
            p.setStrokeWidth(3 * dp); p.setColor(pressed ? 0xFF81C784 : 0xFF4FC3F7); c.drawCircle(cx, cy, r, p);
            p.setStyle(Paint.Style.FILL); c.drawCircle(cx, cy, 3 * dp, p);
        }
        if (!note.isEmpty()) {
            p.setStyle(Paint.Style.FILL); p.setTextSize(15 * dp); p.setTextAlign(Paint.Align.CENTER);
            float w = p.measureText(note) / 2 + 14 * dp, cx = getWidth() / 2f, cy = 70 * dp;
            p.setColor(0xCC000000); c.drawRoundRect(cx - w, cy - 22 * dp, cx + w, cy + 12 * dp, 17 * dp, 17 * dp, p);
            p.setColor(Color.WHITE); c.drawText(note, cx, cy, p);
        }
    }
}
