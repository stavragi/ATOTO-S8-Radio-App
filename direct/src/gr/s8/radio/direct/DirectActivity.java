package gr.s8.radio.direct;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * A standalone FM radio that drives the tuner itself (system libfmjni.so), never opening the factory app.
 * This first version is deliberately plain and shows a diagnostics panel: once it plays on the unit, the
 * full interface can be ported over. Everything is system-privileged; a refused step is shown, not hidden.
 */
public class DirectActivity extends Activity implements FmEngine.Listener {
    private static final int BG = 0xFF101418, FG = 0xFFECEFF3, MUTED = 0xFF8A94A0, ACCENT = 0xFF4FA8FF;
    private FmEngine fm;
    private SharedPreferences prefs;
    private TextView freqView, psView, textView, diagView;
    private Button muteBtn, rdsBtn;
    private final Button[] presets = new Button[6];

    private int px(int dp) { return Math.round(dp * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle s) {
        super.onCreate(s);
        prefs = getSharedPreferences("direct", 0);
        fm = new FmEngine(this, this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(px(20), px(16), px(20), px(16));

        freqView = text(44, FG); freqView.setGravity(Gravity.CENTER);
        psView = text(22, ACCENT); psView.setGravity(Gravity.CENTER);
        root.addView(freqView);
        root.addView(psView);

        LinearLayout tune = row();
        tune.addView(btn("◀◀", new View.OnClickListener() { public void onClick(View v) { fm.seek(false); } }), one());
        tune.addView(btn("−", new View.OnClickListener() { public void onClick(View v) { fm.step(-1); } }), one());
        tune.addView(btn("+", new View.OnClickListener() { public void onClick(View v) { fm.step(1); } }), one());
        tune.addView(btn("▶▶", new View.OnClickListener() { public void onClick(View v) { fm.seek(true); } }), one());
        root.addView(tune);

        LinearLayout sw = row();
        muteBtn = btn("Σίγαση", new View.OnClickListener() { public void onClick(View v) { fm.setMuted(!fm.muted); } });
        rdsBtn = btn("RDS", new View.OnClickListener() { public void onClick(View v) { fm.setRds(!fm.rds); } });
        sw.addView(muteBtn, one());
        sw.addView(rdsBtn, one());
        root.addView(sw);

        LinearLayout pr = row();
        for (int i = 0; i < presets.length; i++) {
            final int idx = i;
            presets[i] = btn("—", new View.OnClickListener() { public void onClick(View v) {
                int st = prefs.getInt("p" + idx, 0);
                if (st > 0) fm.tune(st); else savePreset(idx);
            }});
            presets[i].setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) { savePreset(idx); return true; }});
            pr.addView(presets[i], one());
        }
        root.addView(pr);

        textView = text(16, FG); textView.setPadding(0, px(10), 0, px(10));
        root.addView(textView);

        TextView dh = text(13, MUTED); dh.setText("Διαγνωστικά (δείξε το μου μετά την πρώτη δοκιμή):"); dh.setPadding(0, px(8), 0, px(4));
        root.addView(dh);
        diagView = text(13, MUTED);
        root.addView(diagView);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        fm.connect();
        int last = prefs.getInt("last", 8750);
        fm.station = last;
        fm.start();
        refresh();
    }

    private void savePreset(int idx) {
        prefs.edit().putInt("p" + idx, fm.station).apply();
        refresh();
    }

    @Override public void onFm() { refresh(); }

    private void refresh() {
        freqView.setText(String.format("%.1f FM", fm.mhz()));
        psView.setText(fm.ps);
        textView.setText(fm.text);
        muteBtn.setText(fm.muted ? "Σίγαση ✓" : "Σίγαση");
        rdsBtn.setText(fm.rds ? "RDS ✓" : "RDS");
        for (int i = 0; i < presets.length; i++) {
            int st = prefs.getInt("p" + i, 0);
            presets[i].setText(st > 0 ? String.format("%.1f", st / 100f) : "—");
        }
        diagView.setText(fm.diagnostics());
        prefs.edit().putInt("last", fm.station).apply();
    }

    @Override protected void onDestroy() {
        fm.release();
        super.onDestroy();
    }

    // --- tiny UI helpers ---
    private TextView text(int sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(sp); t.setTextColor(color);
        return t;
    }
    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(10); l.setLayoutParams(lp);
        return l;
    }
    private LinearLayout.LayoutParams one() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, px(56), 1);
        lp.leftMargin = lp.rightMargin = px(4);
        return lp;
    }
    private Button btn(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label); b.setTextColor(FG); b.setBackgroundColor(0xFF1E2630);
        b.setOnClickListener(click);
        return b;
    }
}
