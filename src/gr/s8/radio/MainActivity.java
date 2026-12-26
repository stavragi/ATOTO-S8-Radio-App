package gr.s8.radio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

public class MainActivity extends Activity implements MsClient.Listener {
    private static final int UNKNOWN = -1;
    private static final int APP_ID_TRIES = 5, PICK_IMAGE = 1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayDeque<String> log = new ArrayDeque<String>();
    private final ArrayDeque<String> rdsLog = new ArrayDeque<String>();
    private final TreeSet<Integer> tunerPresets = new TreeSet<Integer>();
    private final AudioManager.OnAudioFocusChangeListener focus = new AudioManager.OnAudioFocusChangeListener() {
        @Override public void onAudioFocusChange(int change) { log("focus " + change); }
    };

    private SharedPreferences prefs;
    private Stations stations;
    private MsClient ms;
    private Logos logos;
    private float u;

    // what the head unit last told us
    private int freq = UNKNOWN, band = UNKNOWN, appId = UNKNOWN;
    private int stereo, loc, af, ta, search, rds = 1;
    private String ps = "", radioText = "";
    private String range = "-";

    private boolean stoppedByUser, visible;
    private int appIdTries;

    private int preview = -1;
    private TextView label, frequency, stationName, text;
    private IconButton play;
    private LinearLayout grid;
    private ScaleView scale;
    private ImageView nowLogo;
    private Options options;
    private SystemMode system;
    private Stations.Station pickFor;

    // ---- lifecycle ----

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("radio", MODE_PRIVATE);
        applyTheme();
        stations = new Stations(prefs);
        ms = new MsClient(this, this);
        system = SystemMode.get(this, prefs, Updates.get(this));
        logos = new Logos(this, stations, new Runnable() {
            @Override public void run() { render(); }
        });
        registerReceiver(factoryState, new IntentFilter("com.syu.radio.data"));
        registerReceiver(hostStatus, new IntentFilter(SystemMode.ACTION_STATUS));
        ms.start();
        build();
    }

    private void applyTheme() {
        Ui.theme(!prefs.getBoolean("light", false));
        setTheme(Ui.dark ? R.style.App : R.style.App_Light); // for dialogs, text fields and switches
        Window w = getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Ui.BG));
        w.setStatusBarColor(Ui.BG);
        w.setNavigationBarColor(Ui.BG);
        w.getDecorView().setSystemUiVisibility(Ui.dark ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    /** Redraws in place, so the radio is not touched. */
    private void switchTheme(boolean light) {
        prefs.edit().putBoolean("light", light).apply();
        applyTheme();
        logos.themeChanged();
        gridKey = "";
        build();
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        stoppedByUser = false;
        if (waking && left) { // back from the factory radio's screen
            waking = false;
            ui.removeCallbacks(comeBack);
            log("back in front");
            if (tuneTries > 0) ui.postDelayed(pendingTune, 800);
        }
        if (relayed() && system.wanted()) { system.enable(); takeRadio(); }
        else if (relayed() && ms.connected() && !woken) wake();
        else takeRadio();
        logos.autoFind();
    }

    @Override protected void onStop() {
        super.onStop();
        if (!waking) return;
        left = true; // its screen is up; it loads the tuner page half a second later
        ui.removeCallbacks(comeBack);
        ui.postDelayed(comeBack, 1500);
    }

    @Override protected void onPause() {
        visible = false;
        ui.removeCallbacks(checkAppId);
        super.onPause();
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        unregisterReceiver(factoryState);
        unregisterReceiver(hostStatus);
        ms.stop();
        logos.close();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        moveTaskToBack(true); // the radio keeps playing, like any music app
    }

    // ---- tuners driven by the factory app (type 3 and 4) ----

    // There the service only passes our commands on to com.syu.radio, which obeys them as long as its screen
    // exists, even in the background. So that screen is opened once, and we return to the front.
    private static boolean woken; // per process
    private static long wokenAt;
    private boolean waking, left, silent;
    private int comeBackTries, tuneTries;

    private static boolean relayed() {
        String type = tunerType();
        return type.equals("3") || type.equals("4");
    }

    /**
     * The factory app never tells the service about LOC and stereo; it broadcasts them, for its home screen widget.
     * "loc" is the setting itself. "st" says that stereo is being received, so true proves that stereo is allowed,
     * but false may just be a weak or mono station: after a tap we then rely on what we asked for.
     */
    private final BroadcastReceiver factoryState = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!relayed()) return;
            if (i.hasExtra("loc")) {
                int now = i.getBooleanExtra("loc", false) ? 1 : 0;
                if (now != loc) log("← loc " + now);
                loc = now;
            }
            if (i.hasExtra("st")) {
                boolean received = i.getBooleanExtra("st", false);
                if (received != (stereo == 1)) log("← st " + received);
                stereo = received ? 1 : 0;
                if (received || !prefs.contains("stereo")) allowStereo(received);
            }
            render();
        }
    };

    private final BroadcastReceiver hostStatus = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            system.onHostStatus(i.getBooleanExtra("ok", false), i.getStringExtra("error"));
            render();
        }
    };

    private void allowStereo(boolean on) {
        if (!prefs.contains("stereo") || stereoAllowed() != on) prefs.edit().putBoolean("stereo", on).apply();
    }

    private boolean stereoAllowed() { return prefs.getBoolean("stereo", true); }

    // RDS the same way: the factory app does not report its RDS state, so remember what we asked for (default on).
    private boolean rdsAllowed() { return relayed() ? prefs.getBoolean("rds", true) : rds == 1; }

    private void allowRds(boolean on) { if (rdsAllowed() != on) prefs.edit().putBoolean("rds", on).apply(); }

    private void wake() {
        woken = waking = true;
        left = false;
        comeBackTries = 0;
        wokenAt = SystemClock.elapsedRealtime();
        log("opening the factory radio");
        startActivity(new Intent(this, WakeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
        ui.removeCallbacks(comeBack);
        ui.postDelayed(comeBack, 5000);
        render();
    }

    private final Runnable comeBack = new Runnable() {
        @Override public void run() {
            if (visible) { // never left: the factory radio did not open
                waking = false;
                takeRadio();
                render();
                return;
            }
            if (++comeBackTries > 3) { // Android refused; the driver returns by hand and all works from then on
                log("could not come back");
                return;
            }
            startActivity(new Intent(MainActivity.this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            ui.postDelayed(this, 1000);
        }
    };

    /** Nobody reports a lost command, so see whether the frequency really changed. */
    private final Runnable confirmTune = new Runnable() {
        @Override public void run() {
            if (freq == pendingFreq || !visible || stoppedByUser) {
                tuneTries = 0;
                return;
            }
            tuneTries++;
            if (tuneTries == 2 && SystemClock.elapsedRealtime() - wokenAt > 20000) {
                if (system.active()) system.ensureRunning(); // the hidden host should still be driving it
                else wake(); // its screen has been closed meanwhile; onResume tunes again
            } else if (tuneTries <= 3) {
                pendingTune.run();
            } else {
                tuneTries = 0;
                silent = true;
                render();
            }
        }
    };

    // ---- radio ----

    /** Asks the unit to route the tuner to the speakers. It can ignore the first request, so check and repeat. */
    private void takeRadio() {
        if (stoppedByUser || !ms.connected()) return;
        ((AudioManager) getSystemService(Context.AUDIO_SERVICE))
                .requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        appIdTries = 0;
        sendMain(MsClient.APP_RADIO);
        ui.removeCallbacks(checkAppId);
        ui.postDelayed(checkAppId, 500);
    }

    private final Runnable checkAppId = new Runnable() {
        @Override public void run() {
            if (!visible || stoppedByUser || appId == MsClient.APP_RADIO || ++appIdTries > APP_ID_TRIES) return;
            sendMain(MsClient.APP_RADIO);
            ui.postDelayed(this, 1000);
        }
    };

    private void toggle() {
        if (playing()) {
            stoppedByUser = true;
            ui.removeCallbacks(checkAppId);
            sendMain(MsClient.APP_NONE);
            ((AudioManager) getSystemService(Context.AUDIO_SERVICE)).abandonAudioFocus(focus);
        } else {
            stoppedByUser = false;
            takeRadio();
        }
    }

    private boolean playing() { return ms.connected() && appId == MsClient.APP_RADIO; }

    private void tune(final int f) {
        if (!Stations.valid(f)) return;
        if (!playing()) {
            stoppedByUser = false;
            takeRadio();
        }
        cancelTune();
        pendingFreq = f;
        if (band >= 0 && band < MsClient.BAND_FM1) { // on AM: go to FM first
            if (tunerType().equals("4")) send(MsClient.C_RELAY, MsClient.RELAY_FM1);
            else send(MsClient.C_BAND, MsClient.BAND_FM1);
            ui.postDelayed(pendingTune, 500);
        } else {
            pendingTune.run();
        }
    }

    private int pendingFreq;
    private final Runnable pendingTune = new Runnable() {
        @Override public void run() {
            boolean relayed = relayed();
            send(MsClient.C_FREQ, relayed ? MsClient.FREQ_DIRECT : MsClient.FREQ_DIRECT_MCU, pendingFreq);
            if (!relayed) return;
            ui.removeCallbacks(confirmTune);
            ui.postDelayed(confirmTune, 1500);
        }
    };

    private void cancelTune() {
        ui.removeCallbacks(pendingTune);
        ui.removeCallbacks(confirmTune);
        tuneTries = 0;
    }

    private void send(int code, int... ints) {
        log("→ radio " + code + " " + Arrays.toString(ints));
        ms.radio(code, ints);
    }

    private void sendMain(int id) {
        log("→ appId " + id);
        ms.main(MsClient.C_APP_ID, id);
    }

    /** 1 = tuner on the MCU, 3/4 = tuner driven by the factory app itself. Empty when unreadable. */
    private static String tunerType() { return prop("sys.fyt.radio_type"); }

    private static String prop(String key) {
        try {
            return (String) Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class).invoke(null, key);
        } catch (ReflectiveOperationException e) {
            return "";
        }
    }

    // ---- updates from the unit ----

    @Override public void onConnection(boolean connected) {
        log(connected ? "connected" : "disconnected " + ms.lastError);
        if (!connected) appId = UNKNOWN;
        else if (visible && relayed() && system.wanted()) system.enable();
        else if (visible && relayed() && !woken) wake();
        else if (visible) takeRadio();
        render();
    }

    @Override public void onUpdate(int module, int code, int[] v, String[] s) {
        log("← " + (module == MsClient.MAIN ? "main " : "radio ") + code + " " + Arrays.toString(v)
                + (s == null ? "" : " " + Arrays.toString(s)));
        if (module == MsClient.RADIO && (code == MsClient.U_PS || code == MsClient.U_TEXT)) {
            String t = s != null && s.length > 0 && s[0] != null ? s[0].trim() : "";
            if (t.startsWith("--")) t = ""; // the tuner's placeholder for "no RDS"
            if (code == MsClient.U_PS) {
                ps = t;
            } else {
                rdsLog.addFirst(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + freq + " ("
                        + t.length() + ") " + visible(t));
                while (rdsLog.size() > 8) rdsLog.removeLast();
                // the text arrives in pieces and starts over at times: keep the longer one until something else comes
                if (!relayed() || !radioText.startsWith(t)) radioText = t;
            }
            render();
            return;
        }
        if (v == null || v.length == 0) return;
        if (module == MsClient.MAIN) {
            if (code == MsClient.U_APP_ID) {
                appId = v[0];
                // granted: from now on another source may take the sound without us asking for it back
                if (appId == MsClient.APP_RADIO) ui.removeCallbacks(checkAppId);
            }
        } else {
            switch (code) {
                case MsClient.U_BAND: band = v[0]; break;
                case MsClient.U_FREQ:
                    if (freq != v[0]) ps = radioText = ""; // RDS of the station we left
                    freq = v[0];
                    silent = false;
                    break;
                case MsClient.U_AF: af = v[0]; break;
                case MsClient.U_TA: ta = v[0]; break;
                case MsClient.U_STEREO: stereo = v[0]; break;
                case MsClient.U_RDS:
                    rds = v[0];
                    if (relayed()) prefs.edit().putBoolean("rds", v[0] == 1).apply();
                    break;
                case MsClient.U_SEARCH: search = v[0]; break;
                case MsClient.U_LOC: loc = v[0]; break;
                case MsClient.U_RANGE: range = Arrays.toString(v); break;
                case MsClient.U_PRESET:
                    if (v.length > 1 && v[0] >= MsClient.BAND_FM1 && Stations.valid(v[1])) tunerPresets.add(v[1]);
                    return;
            }
        }
        render();
    }

    /** Shows what a plain text view would hide. */
    private static String visible(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c < ' ' || c == 127 || c == 0xFFFD) b.append(String.format(Locale.US, "<%X>", (int) c));
            else b.append(c);
        }
        return b.toString();
    }

    private void log(String line) {
        log.addFirst(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + line);
        while (log.size() > 60) log.removeLast();
    }

    // ---- main screen: a copy of RadioScreen.kt in the TEF6686 app ----

    private static final int COLUMNS = 4, ROWS = Stations.SLOTS / COLUMNS, NAME_MAX = 20;
    private static final int FILL = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private int px(float v) { return Math.round(v * u); }

    private LinearLayout.LayoutParams lp(float w, float h, float weight) {
        return new LinearLayout.LayoutParams(w < 0 ? (int) w : px(w), h < 0 ? (int) h : px(h), weight);
    }

    private TextView text(float size, int color, boolean bold) {
        TextView t = new TextView(this);
        Ui.style(t, px(size), color, bold ? Ui.BOLD : Ui.NORMAL);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    /** One line that shrinks to fit. */
    private void fit(TextView t, float min, float max) {
        t.setSingleLine(false); // single-line views never shrink their text
        t.setMaxLines(1);
        t.setAutoSizeTextTypeUniformWithConfiguration(px(min), px(max), 1, android.util.TypedValue.COMPLEX_UNIT_PX);
    }

    private IconButton icon(int icon, float size, int color, int background, String label, View.OnClickListener click) {
        IconButton b = new IconButton(this, icon, px(size), color, label);
        b.setBackground(Ui.box(background, px(12), 0, 0));
        b.setOnClickListener(click);
        return b;
    }

    private void build() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        // Designed on 1024x600; scale so that both sides fit whatever the panel is.
        u = Math.min(Math.max(m.widthPixels, m.heightPixels) / 1024f, Math.min(m.widthPixels, m.heightPixels) / 600f);

        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(px(16), px(16), px(16), px(16));
        LinearLayout.LayoutParams left = lp(0, FILL, 2);
        left.rightMargin = px(12);
        root.addView(panel(), left);
        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        root.addView(grid, lp(0, FILL, 3));
        setContentView(root);
        render();
    }

    private View panel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(px(18), px(18), px(18), px(18));
        p.setBackground(Ui.plain(Ui.PANEL, px(12)));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(icon(IconButton.SETTINGS, 28, Ui.MUTED, 0, "Επιλογές", new View.OnClickListener() {
            @Override public void onClick(View v) { options = new Options(); }
        }), lp(44, 44, 0));
        label = text(16, Ui.MUTED, false);
        LinearLayout.LayoutParams ll = lp(0, WRAP, 1);
        ll.leftMargin = ll.rightMargin = px(8);
        head.addView(label, ll);
        play = icon(IconButton.PAUSE, 28, Ui.MUTED, 0, "Παύση", new View.OnClickListener() {
            @Override public void onClick(View v) { toggle(); }
        });
        head.addView(play, lp(56, 44, 0));
        p.addView(head, lp(FILL, 44, 0));

        LinearLayout now = new LinearLayout(this);
        now.setGravity(Gravity.CENTER_VERTICAL);
        nowLogo = new ImageView(this);
        LinearLayout.LayoutParams il = lp(84, 96, 0);
        il.rightMargin = px(12);
        now.addView(nowLogo, il);
        frequency = text(132, Ui.TEXT, true);
        frequency.setGravity(Gravity.CENTER);
        frequency.setIncludeFontPadding(false);
        fit(frequency, 40, 132);
        now.addView(frequency, lp(0, FILL, 1));
        LinearLayout.LayoutParams nl = lp(FILL, 112, 0);
        nl.topMargin = px(6);
        p.addView(now, nl);

        stationName = text(45, Ui.ACCENT, true);
        stationName.setIncludeFontPadding(false);
        stationName.setGravity(Gravity.CENTER);
        p.addView(stationName, lp(FILL, 56, 0));

        text = text(20, Ui.TEXT, false);
        text.setSingleLine(false);
        text.setMaxLines(4);
        text.setEllipsize(null);
        // the unit's tall status bar leaves little room here: shrink instead of losing the last lines
        text.setAutoSizeTextTypeUniformWithConfiguration(px(12), px(20), 1, android.util.TypedValue.COMPLEX_UNIT_PX);
        text.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams tl = lp(FILL, 0, 1);
        tl.topMargin = px(8);
        p.addView(text, tl);

        scale = new ScaleView(this, u, new ScaleView.Listener() {
            @Override public void tune(int f) { MainActivity.this.tune(f); }
            @Override public void preview(int f) { preview = f; render(); }
        });
        p.addView(scale, lp(FILL, 56, 0));

        LinearLayout buttons = new LinearLayout(this);
        View[] b = {
                icon(IconButton.SEEK_DOWN, 32, Ui.TEXT, Ui.BUTTON, "Αναζήτηση προς τα κάτω", seek(MsClient.C_SEEK_DOWN)),
                icon(IconButton.LEFT, 32, Ui.TEXT, Ui.BUTTON, "Μείον 0,1", nudge(-10)),
                icon(IconButton.RIGHT, 32, Ui.TEXT, Ui.BUTTON, "Συν 0,1", nudge(10)),
                icon(IconButton.SEEK_UP, 32, Ui.TEXT, Ui.BUTTON, "Αναζήτηση προς τα πάνω", seek(MsClient.C_SEEK_UP))};
        for (int i = 0; i < b.length; i++) {
            LinearLayout.LayoutParams l = lp(0, FILL, 1);
            if (i > 0) l.leftMargin = px(8);
            buttons.addView(b[i], l);
        }
        LinearLayout.LayoutParams bl = lp(FILL, 72, 0);
        bl.topMargin = px(32); // against accidental presses while using the ruler
        p.addView(buttons, bl);
        return p;
    }

    private View.OnClickListener seek(final int code) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!playing()) { stoppedByUser = false; takeRadio(); }
                cancelTune();
                send(code);
            }
        };
    }

    private View.OnClickListener nudge(final int d) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (Stations.valid(freq)) tune(Math.max(Stations.MIN, Math.min(Stations.MAX, freq + d)));
            }
        };
    }

    /** What is wrong, or null. */
    private String problem() {
        if (system.active() && system.state == SystemMode.State.FAILED) return system.error;
        if (system.active() && !system.running()) return "Ξεκινάει ο άμεσος έλεγχος…";
        if (waking) return "Ξεκινάει ο δέκτης…";
        if (silent) return "Ο δέκτης δεν απαντά. Άνοιξε μία φορά το αρχικό ραδιόφωνο από τις επιλογές";
        if (ms.connected()) return null;
        return ms.lastError.isEmpty() ? "Σύνδεση με τον δέκτη…" : "Δεν βρέθηκε η υπηρεσία ραδιοφώνου";
    }

    private void render() {
        boolean fm = Stations.valid(freq), on = playing();
        Stations.Station s = null;
        for (int i = 0; i < Stations.SLOTS && s == null; i++) {
            Stations.Station x = stations.at(i);
            if (x != null && x.freq == freq) s = x;
        }

        String problem = problem(), line = fm || freq <= 0 ? "FM" : "AM";
        if (on && relayed()) line += stereoAllowed() ? "" : " · Mono"; // it does not say what each station is
        else if (on) line += stereo == 1 ? " · Stereo" : " · Mono";
        if (on && !rdsAllowed()) line += " · RDS κλειστό";
        else if (on && !(ps + radioText).isEmpty()) line += " · RDS";
        if (on && loc == 1) line += " · LOC";
        if (!on) line += " · Σε παύση";
        label.setText(problem != null ? problem : line);
        label.setTextColor(problem != null ? Ui.WARNING : Ui.MUTED);
        label.setSingleLine(problem == null);
        label.setMaxLines(problem == null ? 1 : 2);

        play.set(on ? IconButton.PAUSE : IconButton.PLAY, on ? Ui.MUTED : Ui.ACCENT);
        play.setContentDescription(on ? "Παύση" : "Αναπαραγωγή");

        Bitmap logo = s != null && preview < 0 ? logos.get(s) : null;
        nowLogo.setImageBitmap(logo);
        nowLogo.setVisibility(logo == null ? View.GONE : View.VISIBLE);
        frequency.setText(preview >= 0 ? Stations.format(preview) : fm ? Stations.format(freq) : freq > 0 ? String.valueOf(freq) : "– –");
        frequency.setTextColor(preview >= 0 ? Ui.ACCENT : on ? Ui.TEXT : Ui.MUTED);
        // RDS name as in the TEF app; many stations here send none, so then the name on the tile
        stationName.setText(!ps.isEmpty() ? ps : s != null ? s.name : "");
        text.setText(search != 0 ? "Αναζήτηση…" : radioText);
        scale.set(freq);
        renderGrid();
        if (options != null) options.sync();
    }

    private String gridKey = "";

    private void renderGrid() {
        StringBuilder key = new StringBuilder();
        for (int i = 0; i < Stations.SLOTS; i++) {
            Stations.Station s = stations.at(i);
            key.append('/');
            if (s != null) key.append(s.name).append('|').append(s.freq).append(s.logo).append(s.freq == freq);
        }
        if (key.toString().equals(gridKey)) return; // keep touches alive: rebuild only on real change
        gridKey = key.toString();

        grid.removeAllViews();
        for (int r = 0; r < ROWS; r++) {
            LinearLayout row = new LinearLayout(this);
            LinearLayout.LayoutParams rl = lp(FILL, 0, 1);
            if (r > 0) rl.topMargin = px(10);
            grid.addView(row, rl);
            for (int c = 0; c < COLUMNS; c++) {
                LinearLayout.LayoutParams tl = lp(0, FILL, 1);
                if (c > 0) tl.leftMargin = px(10);
                row.addView(tile(r * COLUMNS + c), tl);
            }
        }
    }

    private View tile(final int slot) {
        final Stations.Station s = stations.at(slot);
        boolean selected = s != null && s.freq == freq;
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(10), px(10), px(10), px(10));
        t.setBackground(Ui.box(selected ? Ui.SELECTED : Ui.PANEL, px(12), selected ? px(2) : 0, Ui.ACCENT));
        Bitmap logo = s == null ? null : logos.get(s);
        if (s == null) {
            t.setContentDescription("Αποθήκευση στη θέση " + (slot + 1));
            t.addView(new IconButton(this, IconButton.ADD, px(32), Ui.MUTED, null), lp(32, 32, 0));
        } else if (logo != null) {
            ImageView image = new ImageView(this);
            image.setImageBitmap(logo);
            t.addView(image, lp(FILL, 0, 1));
            TextView c = text(18, Ui.MUTED, false);
            c.setGravity(Gravity.CENTER);
            c.setText(label(s));
            // long names shrink a little before they are cut
            fit(c, 12, 18);
            t.addView(c, lp(FILL, 26, 0));
        } else {
            TextView n = text(22, Ui.TEXT, true);
            n.setGravity(Gravity.CENTER);
            n.setText(s.name.isEmpty() ? Stations.format(s.freq) : s.name);
            t.addView(n);
            if (!s.name.isEmpty()) {
                TextView f = text(18, Ui.MUTED, false);
                f.setGravity(Gravity.CENTER);
                f.setText(Stations.format(s.freq));
                t.addView(f);
            }
        }
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (s == null) saveHere(slot);
                else tune(s.freq);
            }
        });
        t.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { presetMenu(slot); return true; }
        });
        return t;
    }

    private static String label(Stations.Station s) {
        return s.name.isEmpty() ? Stations.format(s.freq) : s.name + " · " + Stations.format(s.freq);
    }

    // ---- presets ----

    private void saveHere(int slot) {
        if (!Stations.valid(freq)) { toast("Συντονίσου πρώτα σε σταθμό FM"); return; }
        Stations.Station old = stations.at(slot), s = new Stations.Station(ps, freq);
        if (old != null && old.freq == freq) { // the same station again keeps its logo and name
            s.logo = old.logo;
            s.searched = old.searched;
            if (ps.isEmpty()) s.name = old.name;
        }
        stations.put(slot, s);
        presetsChanged();
    }

    private void presetsChanged() {
        stations.save();
        logos.removeUnused();
        render();
        logos.autoFind();
    }

    private LinearLayout column() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(24), px(12), px(24), px(8));
        return box;
    }

    private TextView outlined(String label, View.OnClickListener click) {
        TextView t = text(18, Ui.ACCENT, true);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(12), 0, px(12), 0);
        t.setBackground(Ui.box(0, px(28), Math.max(1, px(1)), Ui.MUTED));
        t.setOnClickListener(click);
        return t;
    }

    private void addButton(LinearLayout box, String label, View.OnClickListener click) {
        LinearLayout.LayoutParams l = lp(FILL, 56, 0);
        l.bottomMargin = px(8);
        box.addView(outlined(label, click), l);
    }

    private EditText field(String hint, String value, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(24));
        return e;
    }

    /** Long press on a tile: save here, rename, logo, clear. */
    private void presetMenu(final int slot) {
        final Stations.Station s = stations.at(slot);
        final AlertDialog[] d = new AlertDialog[1];
        LinearLayout box = column();
        addButton(box, "Αποθήκευση τρέχοντος σταθμού εδώ", new View.OnClickListener() {
            @Override public void onClick(View v) { d[0].dismiss(); saveHere(slot); }
        });
        if (s != null) {
            addButton(box, "Μετονομασία", new View.OnClickListener() {
                @Override public void onClick(View v) { d[0].dismiss(); rename(s); }
            });
            addButton(box, "Λογότυπο σταθμού…", new View.OnClickListener() {
                @Override public void onClick(View v) { d[0].dismiss(); chooseLogo(s); }
            });
            addButton(box, "Διαγραφή μνήμης", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    d[0].dismiss();
                    stations.list.remove(s);
                    presetsChanged();
                }
            });
        }
        d[0] = new AlertDialog.Builder(this).setTitle(s == null ? "Κενή μνήμη" : label(s)).setView(scrolling(box))
                .setPositiveButton("Άκυρο", null).show();
    }

    private ScrollView scrolling(View v) {
        ScrollView sv = new ScrollView(this);
        sv.addView(v);
        return sv;
    }

    private void rename(final Stations.Station s) {
        final EditText n = field("Κενό: μόνο η συχνότητα", s.name,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        n.setFilters(new InputFilter[]{new InputFilter.LengthFilter(NAME_MAX)});
        LinearLayout box = column();
        box.addView(n);
        AlertDialog d = new AlertDialog.Builder(this).setTitle("Όνομα για " + Stations.format(s.freq)).setView(box)
                .setNegativeButton("Άκυρο", null)
                .setPositiveButton("Αποθήκευση", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface x, int w) {
                        s.name = n.getText().toString().trim();
                        presetsChanged();
                    }
                }).create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
        n.requestFocus();
    }

    // ---- logos ----

    private void chooseLogo(final Stations.Station s) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(24), px(8), px(24), 0);
        final EditText query = field("Όνομα σταθμού", s.name, InputType.TYPE_CLASS_TEXT);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(query, lp(0, WRAP, 1));
        final TextView info = text(20, Ui.MUTED, false);
        info.setSingleLine(false);
        final LinearLayout results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        final AlertDialog[] d = new AlertDialog[1];
        final int[] turn = {0};
        final Runnable[] go = new Runnable[1];
        final boolean[] typed = {false};
        go[0] = new Runnable() {
            @Override public void run() {
                final int mine = ++turn[0]; // an older search must not overwrite a newer one
                info.setText("Αναζήτηση σε e-radio.gr, live24.gr, Wikidata, Radio Browser…");
                results.removeAllViews();
                logos.search(query.getText().toString().trim(), s.freq, typed[0], new Logos.Found() {
                    @Override public void onFound(List<Logos.Candidate> list) {
                        if (mine != turn[0] || !d[0].isShowing()) return;
                        info.setText(list.isEmpty() ? "Δεν βρέθηκε λογότυπο. Δοκίμασε άλλο όνομα ή ένα αρχείο εικόνας."
                                : "Πάτα το λογότυπο που θέλεις:");
                        list.add(new Logos.Candidate(null, "Σήμα συχνότητας"));
                        showCandidates(results, list, s, d[0]);
                    }
                });
            }
        };
        LinearLayout.LayoutParams sl = lp(150, 56, 0);
        sl.leftMargin = px(12);
        bar.addView(outlined("Αναζήτηση", new View.OnClickListener() {
            @Override public void onClick(View v) { typed[0] = true; go[0].run(); }
        }), sl);
        box.addView(bar);
        LinearLayout.LayoutParams ml = lp(FILL, WRAP, 0);
        ml.topMargin = ml.bottomMargin = px(10);
        box.addView(info, ml);
        box.addView(results);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        d[0] = new AlertDialog.Builder(this).setTitle("Λογότυπο · " + label(s)).setView(sv)
                .setPositiveButton("Κλείσιμο", null)
                .setNegativeButton("Χωρίς λογότυπο", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface x, int w) { logos.remove(s); }
                })
                .setNeutralButton("Από αρχείο…", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface x, int w) {
                        pickFor = s;
                        try {
                            startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                                    .addCategory(Intent.CATEGORY_OPENABLE), PICK_IMAGE);
                        } catch (ActivityNotFoundException e) {
                            toast("Το head unit δεν έχει εφαρμογή για επιλογή εικόνας");
                        }
                    }
                }).show();
        go[0].run();
    }

    private void showCandidates(LinearLayout results, List<Logos.Candidate> list, final Stations.Station s, final AlertDialog d) {
        LinearLayout row = null;
        for (int i = 0; i < list.size(); i++) {
            if (i % 4 == 0) results.addView(row = new LinearLayout(this));
            final Logos.Candidate c = list.get(i);
            LinearLayout t = new LinearLayout(this);
            t.setOrientation(LinearLayout.VERTICAL);
            t.setPadding(px(8), px(8), px(8), px(8));
            t.setBackground(Ui.box(Ui.BUTTON, px(12), 0, 0));
            ImageView im = new ImageView(this);
            im.setImageBitmap(c.png == null ? Logos.badge(s.freq)
                    : Logos.visible(BitmapFactory.decodeByteArray(c.png, 0, c.png.length)));
            t.addView(im, lp(FILL, 96, 0));
            TextView l = text(16, Ui.MUTED, false);
            l.setGravity(Gravity.CENTER);
            l.setText(c.source);
            t.addView(l, lp(FILL, WRAP, 0));
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { logos.use(s, c.png, true); d.dismiss(); }
            });
            LinearLayout.LayoutParams tl = lp(136, WRAP, 0);
            tl.rightMargin = tl.bottomMargin = px(10);
            row.addView(t, tl);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_IMAGE || result != RESULT_OK || data == null || data.getData() == null || pickFor == null) return;
        if (!logos.useFile(pickFor, data.getData())) toast("Το αρχείο δεν είναι εικόνα που διαβάζεται, ή είναι πολύ μικρό");
        pickFor = null;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---- options ----

    /** The gear's dialog. Switches always show what the tuner reports, not what was tapped. */
    private final class Options {
        private final AlertDialog dialog;
        private final Updates updates = Updates.get(MainActivity.this);
        private final LinearLayout news = new LinearLayout(MainActivity.this);
        private final LinearLayout sysNews = new LinearLayout(MainActivity.this);
        private Switch directSwitch;
        private final Switch mute, stereoSwitch, locSwitch, rdsSwitch, afSwitch, taSwitch;

        Options() {
            LinearLayout box = column();
            LinearLayout themes = new LinearLayout(MainActivity.this);
            themes.addView(theme("Σκούρο θέμα", false), lp(0, FILL, 1));
            LinearLayout.LayoutParams tl = lp(0, FILL, 1);
            tl.leftMargin = px(8);
            themes.addView(theme("Φωτεινό θέμα", true), tl);
            box.addView(themes, lp(FILL, 56, 0));
            mute = row(box, "Σίγαση", new View.OnClickListener() {
                @Override public void onClick(View v) { toggle(); later(); }
            });
            stereoSwitch = row(box, "Stereo", tuner(MsClient.C_STEREO));
            locSwitch = row(box, "Μόνο ισχυροί σταθμοί (LOC)", tuner(MsClient.C_LOC));
            rdsSwitch = row(box, "RDS", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (relayed()) { allowRds(!rdsAllowed()); send(MsClient.C_RDS, 1); } // one relay = one toggle
                    else send(MsClient.C_RDS, MsClient.SWITCH);
                    later();
                }
            });
            if (!relayed()) { // the factory app ignores these two when they come from outside
                afSwitch = row(box, "Εναλλακτικές συχνότητες (AF)", tuner(MsClient.C_AF));
                taSwitch = row(box, "Δελτία κίνησης (TA)", tuner(MsClient.C_TA));
            } else {
                afSwitch = taSwitch = null;
            }
            box.addView(new View(MainActivity.this), lp(FILL, 12, 0));
            addButton(box, "Εισαγωγή μνημών από το αρχικό ραδιόφωνο", new View.OnClickListener() {
                @Override public void onClick(View v) { importPresets(); }
            });
            addButton(box, "Άνοιγμα αρχικού ραδιοφώνου", new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Intent i = getPackageManager().getLaunchIntentForPackage("com.syu.radio");
                    if (i != null) startActivity(i);
                    else toast("Δεν βρέθηκε το αρχικό ραδιόφωνο");
                }
            });
            if (relayed()) { // only tuners driven by the factory app can be hosted invisibly
                box.addView(new View(MainActivity.this), lp(FILL, 8, 0));
                directSwitch = row(box, "Άμεσος έλεγχος δέκτη (χωρίς την εργοστασιακή)", new View.OnClickListener() {
                    @Override public void onClick(View v) { system.setWanted(directSwitch.isChecked()); showSystem(); }
                });
                sysNews.setOrientation(LinearLayout.VERTICAL);
                box.addView(sysNews, lp(FILL, WRAP, 0));
                system.listener = new Runnable() { @Override public void run() { showSystem(); } };
                showSystem();
            }
            news.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams nl = lp(FILL, WRAP, 0);
            nl.topMargin = nl.bottomMargin = px(12);
            box.addView(news, nl);
            updates.listener = new Runnable() {
                @Override public void run() { showUpdates(); }
            };
            showUpdates();
            updates.check(false);
            TextView title = text(16, Ui.MUTED, false), d = text(15, Ui.TEXT, false);
            title.setText("Διάγνωση");
            d.setSingleLine(false);
            d.setEllipsize(null);
            d.setText(diagnostics());
            box.addView(title);
            box.addView(d);
            sync();
            dialog = new AlertDialog.Builder(MainActivity.this).setTitle("Επιλογές ραδιοφώνου").setView(scrolling(box))
                    .setPositiveButton("Κλείσιμο", null).show();
            dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override public void onDismiss(DialogInterface x) { options = null; updates.listener = null; system.listener = null; }
            });
        }

        private void showSystem() {
            sysNews.removeAllViews();
            if (directSwitch != null) directSwitch.setChecked(system.wanted());
            View.OnClickListener retry = new View.OnClickListener() {
                @Override public void onClick(View v) { system.enable(); }
            };
            if (!system.wanted()) {
                line(sysNews, system.installed() ? "Κλειστό. Το βοηθητικό είναι εγκατεστημένο αλλά ανενεργό."
                        : "Κλειστό. Η εργοστασιακή ανοίγει στιγμιαία στην εκκίνηση.", Ui.MUTED, null, null);
                return;
            }
            switch (system.state) {
                case DOWNLOADING: line(sysNews, "Λήψη του βοηθητικού…", Ui.TEXT, null, null); break;
                case NEEDS_PERMISSION:
                    line(sysNews, "Το Android χρειάζεται την άδειά σου για να εγκατασταθεί το βοηθητικό.",
                            Ui.WARNING, "Άδεια", new View.OnClickListener() {
                        @Override public void onClick(View v) { system.openPermission(MainActivity.this); }
                    });
                    break;
                case INSTALLING: line(sysNews, "Επιβεβαίωσε την εγκατάσταση του βοηθητικού.", Ui.TEXT, null, null); break;
                case STARTING: line(sysNews, "Ξεκινάει ο άμεσος έλεγχος…", Ui.TEXT, null, null); break;
                case RUNNING: line(sysNews, "Ενεργό. Η εργοστασιακή δεν ανοίγει πια.", Ui.ACCENT, null, null); break;
                case FAILED: line(sysNews, system.error, Ui.WARNING, "Ξανά", retry); break;
                default: line(sysNews, "Ξεκινάει…", Ui.TEXT, null, null);
            }
        }

        private void showUpdates() {
            news.removeAllViews();
            TextView title = text(16, Ui.MUTED, false);
            title.setText("Ενημερώσεις από το GitHub");
            news.addView(title);
            View.OnClickListener again = new View.OnClickListener() {
                @Override public void onClick(View v) { updates.check(true); }
            };
            View.OnClickListener get = new View.OnClickListener() {
                @Override public void onClick(View v) { updates.install(); }
            };
            switch (updates.install) { // a running update matters more than the check
                case DOWNLOADING: line("Λήψη της εφαρμογής… " + updates.percent + "%", Ui.TEXT, null, null); return;
                case INSTALLING:
                    line("Το Android ζητά επιβεβαίωση για την ενημέρωση. Μετά άνοιξε ξανά το ράδιο.", Ui.TEXT, null, null);
                    return;
                case NEEDS_PERMISSION:
                    line("Το Android χρειάζεται την άδειά σου για να εγκαθιστά το ράδιο τις ενημερώσεις του. Δώσ' την και γύρνα εδώ.",
                            Ui.WARNING, "Άδεια", new View.OnClickListener() {
                        @Override public void onClick(View v) { updates.openPermission(MainActivity.this); }
                    });
                    return;
                case FAILED:
                    line("Η ενημέρωση δεν εγκαταστάθηκε: " + updates.installError, Ui.WARNING, "Ξανά", get);
                    return;
                default:
            }
            switch (updates.check) {
                case FAILED: line(updates.checkError, Ui.WARNING, "Ξανά", again); break;
                case READY:
                    if (updates.available())
                        line("Υπάρχει η έκδοση " + updates.latest.version + " (έχεις την " + updates.version + ").",
                                Ui.ACCENT, "Εγκατάσταση", get);
                    else line(updates.latest == null ? "Δεν υπάρχει έκδοση στο GitHub."
                            : "Έχεις την τελευταία έκδοση (" + updates.version + ").", Ui.TEXT, "Έλεγχος ξανά", again);
                    break;
                default: line("Έλεγχος για ενημερώσεις…", Ui.TEXT, null, null);
            }
        }

        private void line(String message, int color, String button, View.OnClickListener click) {
            line(news, message, color, button, click);
        }

        private void line(LinearLayout into, String message, int color, String button, View.OnClickListener click) {
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(px(56));
            TextView t = text(18, color, false);
            t.setSingleLine(false);
            t.setEllipsize(null);
            t.setText(message);
            row.addView(t, lp(0, WRAP, 1));
            if (button != null) {
                LinearLayout.LayoutParams l = lp(170, 52, 0);
                l.leftMargin = px(12);
                row.addView(outlined(button, click), l);
            }
            into.addView(row);
        }

        private View theme(String label, final boolean light) {
            TextView t = outlined(label, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (light != Ui.dark) return; // already in use
                    dialog.dismiss();
                    switchTheme(light);
                }
            });
            if (light != Ui.dark) t.setBackground(Ui.box(Ui.SELECTED, px(28), px(2), Ui.ACCENT));
            return t;
        }

        private Switch row(LinearLayout box, String label, View.OnClickListener click) {
            Switch s = new Switch(MainActivity.this);
            Ui.style(s, px(18), Ui.TEXT, Ui.NORMAL);
            s.setText(label);
            s.setOnClickListener(click);
            box.addView(s, lp(FILL, 56, 0));
            return s;
        }

        private View.OnClickListener tuner(final int code) {
            return new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (relayed() && code == MsClient.C_STEREO) allowStereo(!stereoAllowed());
                    send(code, MsClient.SWITCH);
                    later();
                }
            };
        }

        private void later() {
            ui.postDelayed(new Runnable() {
                @Override public void run() { sync(); }
            }, 800);
        }

        void sync() {
            mute.setChecked(!playing());
            stereoSwitch.setChecked(relayed() ? stereoAllowed() : stereo == 1);
            locSwitch.setChecked(loc == 1);
            rdsSwitch.setChecked(rdsAllowed());
            if (directSwitch != null) directSwitch.setChecked(system.wanted());
            if (afSwitch == null) return;
            afSwitch.setChecked(af == 1);
            taSwitch.setChecked(ta == 1);
        }
    }

    private void importPresets() {
        int added = 0, full = 0;
        for (int f : tunerPresets) {
            if (stations.indexOf(f) >= 0) continue;
            int slot = stations.freeSlot();
            if (slot < 0) { full++; continue; }
            stations.put(slot, new Stations.Station("", f));
            added++;
        }
        if (added > 0) presetsChanged();
        toast((added == 0 ? "Δεν προστέθηκε νέος σταθμός" : "Προστέθηκαν " + added) + (full > 0 ? ". Δεν χώρεσαν " + full : ""));
    }

    private String diagnostics() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        String type = tunerType();
        StringBuilder b = new StringBuilder();
        b.append("έκδοση ").append(Updates.get(this).version).append(" · Android ").append(Build.VERSION.RELEASE).append(" · οθόνη ")
                .append(m.widthPixels).append('×').append(m.heightPixels).append(" @").append(m.densityDpi).append('\n');
        b.append("υπηρεσία: ").append(ms.connected() ? "ναι" : "όχι").append(' ').append(ms.lastError)
                .append(" · τύπος δέκτη: ").append(type.isEmpty() ? "άγνωστος" : type).append(" · appId: ").append(appId).append('\n');
        b.append("συχνότητα: ").append(freq).append(" · μπάντα: ").append(band).append(" · όρια: ").append(range)
                .append("\nμνήμες: ").append(tunerPresets).append("\n\n");
        b.insert(b.length() - 1, "RDS: withrdsfn=" + prop("persist.fyt.withrdsfn") + " surport=" + prop("persist.fyt.fm.surport") + "\n");
        if (!rdsLog.isEmpty()) {
            b.append("κείμενα RDS:\n");
            for (String s : rdsLog) b.append(s).append('\n');
            b.append('\n');
        }
        for (String s : log) b.append(s).append('\n');
        return b.toString();
    }
}
