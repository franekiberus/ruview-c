package pl.ruview.c3;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Dark status panel: movement rings, state badge and live numbers. */
public final class DashView extends View {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;
    private String state = "BRAK DANYCH";
    private int stateColor = 0xFF8A94A6;
    private String line1 = "", line2 = "", hint = "";
    private float level, progress;
    private float[] bars = new float[0];
    private long shown;

    public DashView(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2 * d);
        text.setTextAlign(Paint.Align.CENTER);
    }

    public void update(String state, int color, float level, float progress,
                       String line1, String line2, String hint, float[] bars) {
        this.state = state;
        this.stateColor = color;
        this.level = level;
        this.progress = progress;
        this.line1 = line1;
        this.line2 = line2;
        this.hint = hint;
        this.bars = bars;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        fill.setColor(0xFF0B1220);
        c.drawRoundRect(0, 0, w, h, 16 * d, 16 * d, fill);

        float cx = w / 2, cy = h * 0.40f, max = Math.min(w, h) * 0.34f;
        float pulse = (shown++ % 60) / 60f;
        for (int i = 0; i < 3; i++) {
            float r = max * (0.35f + 0.65f * ((i + pulse * (0.3f + level)) % 3) / 3f);
            ring.setColor((stateColor & 0x00FFFFFF) | ((int) (200 - 55 * i) << 24));
            c.drawCircle(cx, cy, r, ring);
        }
        fill.setColor(stateColor);
        c.drawCircle(cx, cy, max * (0.12f + 0.12f * level), fill);

        text.setColor(stateColor);
        text.setTextSize(24 * d);
        text.setFakeBoldText(true);
        c.drawText(state, cx, cy + max + 34 * d, text);
        text.setFakeBoldText(false);
        text.setColor(0xFFB8C2D6);
        text.setTextSize(13 * d);
        c.drawText(line1, cx, cy + max + 58 * d, text);
        c.drawText(line2, cx, cy + max + 76 * d, text);
        text.setColor(0xFF7C879B);
        text.setTextSize(11 * d);
        c.drawText(hint, cx, h - 12 * d, text);

        if (progress > 0) {
            fill.setColor(0xFF1E2A44);
            c.drawRect(16 * d, 12 * d, w - 16 * d, 18 * d, fill);
            fill.setColor(0xFFF2B84B);
            c.drawRect(16 * d, 12 * d, 16 * d + (w - 32 * d) * progress, 18 * d, fill);
        }
        if (bars.length > 0) {                    // CSI amplitude strip
            float bw = (w - 32 * d) / bars.length, base = h - 28 * d, top = 28 * d;
            float peak = 1e-3f;
            for (float b : bars) peak = Math.max(peak, b);
            fill.setColor(0xFF1D4ED8);
            for (int i = 0; i < bars.length; i++) {
                float bh = top * bars[i] / peak;
                c.drawRect(16 * d + i * bw, base - bh, 16 * d + (i + 1) * bw - 1, base, fill);
            }
        }
    }
}
