package gr.s8.radio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/** Tuning ruler of the TEF6686 app: tap to jump, or drag and let go to tune. */
final class ScaleView extends View {
    interface Listener {
        void tune(int freq);
        /** Frequency under the finger, or -1 when it is lifted. */
        void preview(int freq);
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float u;
    private final Listener listener;
    private int freq = Stations.MIN, drag = -1;

    ScaleView(Context c, float unit, Listener l) {
        super(c);
        u = unit;
        listener = l;
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(14 * u);
        p.setTypeface(Ui.NORMAL);
        setContentDescription("Κλίμακα συχνοτήτων. Πάτα ή σύρε για συντονισμό");
    }

    void set(int f) {
        freq = f;
        invalidate();
    }

    private float x(int f) {
        return 16 * u + (getWidth() - 32 * u) * (f - Stations.MIN) / (Stations.MAX - Stations.MIN);
    }

    @Override protected void onDraw(Canvas c) {
        float h = getHeight(), bottom = h * .55f;
        for (int mhz = 88; mhz <= 108; mhz++) {
            boolean major = mhz % 4 == 0;
            float x = x(mhz * 100);
            p.setColor(Ui.TICK);
            p.setStrokeWidth(Math.max(1, u));
            p.setStrokeCap(Paint.Cap.BUTT);
            c.drawLine(x, major ? h * .12f : h * .3f, x, bottom, p);
            p.setColor(Ui.MUTED);
            if (major) c.drawText(String.valueOf(mhz), x, h - 4 * u, p);
        }
        int f = drag >= 0 ? drag : freq;
        if (!Stations.valid(f)) return;
        p.setColor(Ui.ACCENT);
        p.setStrokeWidth(3 * u);
        p.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(x(f), 2 * u, x(f), bottom + 2 * u, p);
    }

    private void drag(int f) {
        drag = f;
        listener.preview(f);
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                float r = (e.getX() - 16 * u) / (getWidth() - 32 * u);
                int f = Math.round((Stations.MIN + r * (Stations.MAX - Stations.MIN)) / 10f) * 10;
                drag(Math.max(Stations.MIN, Math.min(Stations.MAX, f)));
                return true;
            case MotionEvent.ACTION_UP:
                int chosen = drag;
                drag(-1);
                performClick();
                listener.tune(chosen);
                return true;
            case MotionEvent.ACTION_CANCEL:
                drag(-1);
                return true;
        }
        return super.onTouchEvent(e);
    }

    @Override public boolean performClick() { return super.performClick(); }
}
