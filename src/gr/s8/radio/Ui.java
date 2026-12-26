package gr.s8.radio;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.widget.TextView;

/** Colours and shapes. The dark theme is that of the TEF6686 FM Radio app (its ui/theme/Theme.kt). */
final class Ui {
    static boolean dark;
    static int BG, PANEL, BUTTON, TEXT, MUTED, ACCENT, SELECTED, TICK, WARNING;
    static { theme(true); }
    static final Typeface BOLD = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface NORMAL = Typeface.create("sans-serif", Typeface.NORMAL);

    private Ui() {}

    static void theme(boolean d) {
        dark = d;
        BG = d ? 0xFF15171B : 0xFFE6E8EB;
        PANEL = d ? 0xFF23262C : 0xFFFFFFFF;
        BUTTON = d ? 0xFF2D3138 : 0xFFE3E6EA;
        TEXT = d ? 0xFFECEAE4 : 0xFF1B1E23;
        MUTED = d ? 0xFF9A988F : 0xFF5C6068;
        ACCENT = d ? 0xFF5DCAA5 : 0xFF0B7A5B;
        SELECTED = d ? 0xFF173A31 : 0xFFD5F0E6;
        TICK = d ? 0xFF5F5E5A : 0xFF9AA0A8;
        WARNING = d ? 0xFFEF9F27 : 0xFF965500;
    }

    static GradientDrawable plain(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    /** Touchable box; frame 0 = no border. */
    static Drawable box(int color, float radius, int frame, int frameColor) {
        GradientDrawable d = plain(color, radius);
        if (frame > 0) d.setStroke(frame, frameColor);
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x30FFFFFF : 0x28000000), d, plain(0xFFFFFFFF, radius));
    }

    static void style(TextView t, float px, int color, Typeface f) {
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px);
        t.setTextColor(color);
        t.setTypeface(f);
    }
}
