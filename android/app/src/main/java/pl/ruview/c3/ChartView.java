package pl.ruview.c3;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Minimal line chart: either a scrolling history or a whole series. */
public final class ChartView extends View {
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String title;
    private final float[] history = new float[200];
    private float[] data = new float[0];
    private int count;

    public ChartView(Context c, String title, int color) {
        super(c);
        this.title = title;
        float d = c.getResources().getDisplayMetrics().density;
        line.setColor(color);
        line.setStrokeWidth(2 * d);
        text.setColor(0xFF555555);
        text.setTextSize(12 * d);
    }

    public void push(float v) {
        if (count == history.length) {
            System.arraycopy(history, 1, history, 0, count - 1);
            count--;
        }
        history[count++] = v;
        data = java.util.Arrays.copyOf(history, count);
        invalidate();
    }

    public void series(float[] values) {
        data = values;
        invalidate();
    }

    public void clear() {
        count = 0;
        data = new float[0];
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float top = text.getTextSize() * 1.5f;
        float w = getWidth(), h = getHeight() - top;
        if (data.length == 0) {
            canvas.drawText(title + ": brak danych", 0, text.getTextSize(), text);
            return;
        }
        float min = data[0], max = data[0];
        for (float v : data) {
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        canvas.drawText(String.format(java.util.Locale.US, "%s  [%.0f … %.0f]", title, min, max),
                0, text.getTextSize(), text);
        float span = Math.max(1f, max - min);
        float step = data.length > 1 ? w / (data.length - 1) : 0;
        for (int i = 1; i < data.length; i++) {
            canvas.drawLine((i - 1) * step, top + h - (data[i - 1] - min) / span * h,
                    i * step, top + h - (data[i] - min) / span * h, line);
        }
    }
}
