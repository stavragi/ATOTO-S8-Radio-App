package gr.s8.radio.direct;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Standalone FM radio that drives the tuner itself (system libfmjni.so), never opening the factory app.
 * This probe build runs nothing automatically: it shows any previous crash, then "Έναρξη δέκτη" powers the
 * tuner step by step. Opening the app does not claim audio, so it no longer cuts whatever is playing.
 */
public class DirectActivity extends Activity implements FmEngine.Listener {
    private static final int BG = 0xFF101418, FG = 0xFFECEFF3, MUTED = 0xFF8A94A0, ACCENT = 0xFF4FA8FF, WARN = 0xFFFF6B6B;
    private FmEngine fm;
    private SharedPreferences prefs;
    private TextView crashView, freqView, psView, textView, diagView;
    private Button startBtn, muteBtn, rdsBtn;
    private final Button[] presets = new Button[6];

    private int px(int dp) { return Math.round(dp * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle s) {
        super.onCreate(s);
        prefs = getSharedPreferences("direct", 0);
        installCrashHandler();
        fm = new FmEngine(this, this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(px(18), px(14), px(18), px(14));

        crashView = text(13, WARN);
        crashView.setPadding(0, 0, 0, px(8));
        root.addView(crashView);

        freqView = text(42, FG); freqView.setGravity(Gravity.CENTER);
        psView = text(22, ACCENT); psView.setGravity(Gravity.CENTER);
        root.addView(freqView);
        root.addView(psView);

        startBtn = btn("▶ Έναρξη δέκτη", new View.OnClickListener() { public void onClick(View v) {
            fm.claimAudio(); fm.start(); startBtn.setText("Έναρξη ξανά");
        }});
        LinearLayout.LayoutParams sb = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(56));
        sb.topMargin = px(10); root.addView(startBtn, sb);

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

        TextView dh = text(13, MUTED); dh.setText("Διαγνωστικά — δείξε μου φωτογραφία:"); dh.setPadding(0, px(8), 0, px(4));
        root.addView(dh);
        diagView = text(13, MUTED);
        root.addView(diagView);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        fm.connect();
        fm.station = prefs.getInt("last", 8750);
        refresh();
    }

    private void savePreset(int idx) { prefs.edit().putInt("p" + idx, fm.station).apply(); refresh(); }

    @Override public void onFm() { refresh(); }

    private void refresh() {
        String crumb = fm.lastCrumb(), crash = fm.lastCrash();
        boolean midStep = !crumb.isEmpty() && !crumb.startsWith("done");
        if (midStep || !crash.isEmpty()) {
            crashView.setText("⚠ Προηγούμενη εκτέλεση σταμάτησε στο βήμα: " + (crumb.isEmpty() ? "?" : crumb)
                    + (crash.isEmpty() ? "  (πιθανό native crash — δεν αφήνει ίχνος Java)" : "\n" + crash));
        } else crashView.setText("");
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
    }

    private void installCrashHandler() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable e) {
                try {
                    StringWriter w = new StringWriter();
                    e.printStackTrace(new PrintWriter(w));
                    prefs.edit().putString("crash", w.toString()).commit();
                } catch (Throwable ignored) {}
                if (prev != null) prev.uncaughtException(t, e);
            }
        });
    }

    @Override protected void onDestroy() { fm.release(); super.onDestroy(); }

    private TextView text(int sp, int color) { TextView t = new TextView(this); t.setTextSize(sp); t.setTextColor(color); return t; }
    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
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
