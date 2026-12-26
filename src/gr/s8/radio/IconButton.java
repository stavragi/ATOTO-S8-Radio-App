package gr.s8.radio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Icon drawn on a 24x24 grid; the shapes are those of RadioIcons.kt in the TEF6686 app. */
final class IconButton extends View {
    static final int SEEK_DOWN = 0, SEEK_UP = 1, LEFT = 2, RIGHT = 3, ADD = 4, SETTINGS = 5, PLAY = 6, PAUSE = 7;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float size;
    private int icon, color;

    IconButton(Context c, int icon, float size, int color, String label) {
        super(c);
        this.size = size;
        set(icon, color);
        setContentDescription(label);
    }

    void set(int icon, int color) {
        this.icon = icon;
        this.color = color;
        invalidate();
    }

    private void shape(boolean close, float... xy) {
        path.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
        if (close) path.close();
    }

    @Override protected void onDraw(Canvas c) {
        c.translate((getWidth() - size) / 2f, (getHeight() - size) / 2f);
        c.scale(size / 24, size / 24);
        boolean line = icon == LEFT || icon == RIGHT || icon == ADD;
        p.setColor(color);
        p.setStyle(line ? Paint.Style.STROKE : Paint.Style.FILL);
        p.setStrokeWidth(2.5f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        path.reset();
        path.setFillType(icon == SETTINGS ? Path.FillType.EVEN_ODD : Path.FillType.WINDING);
        switch (icon) {
            case SEEK_UP:
                c.scale(-1, 1, 12, 12); // mirror image of SEEK_DOWN
                // fall through
            case SEEK_DOWN:
                shape(true, 4, 6, 6, 6, 6, 18, 4, 18);
                shape(true, 13, 6, 6.5f, 12, 13, 18);
                shape(true, 20, 6, 13.5f, 12, 20, 18);
                break;
            case LEFT: shape(false, 15, 5, 8, 12, 15, 19); break;
            case RIGHT: shape(false, 9, 5, 16, 12, 9, 19); break;
            case ADD: shape(false, 12, 5, 12, 19); shape(false, 5, 12, 19, 12); break;
            case PLAY: shape(true, 7, 4.5f, 19.5f, 12, 7, 19.5f); break;
            case PAUSE: shape(true, 6, 5, 10, 5, 10, 19, 6, 19); shape(true, 14, 5, 18, 5, 18, 19, 14, 19); break;
            case SETTINGS:
                float[] angle = {-12, -7, 7, 12}, radius = {7.6f, 10.6f, 10.6f, 7.6f}, xy = new float[64];
                for (int i = 0; i < 32; i++) {
                    double a = Math.toRadians(i / 4 * 45 + angle[i % 4]);
                    xy[2 * i] = 12 + radius[i % 4] * (float) Math.cos(a);
                    xy[2 * i + 1] = 12 + radius[i % 4] * (float) Math.sin(a);
                }
                shape(true, xy);
                path.addCircle(12, 12, 3.2f, Path.Direction.CW);
                break;
        }
        c.drawPath(path, p);
    }
}
