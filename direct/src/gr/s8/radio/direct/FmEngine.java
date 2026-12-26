package gr.s8.radio.direct;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import com.android.fmradio.FmNative;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Drives the tuner directly through the system libfmjni.so, with no factory app involved. Audio routes the
 * way it already works on this unit: holding the radio appId on com.syu.ms, which makes the MCU switch FM
 * audio in (on this ARM-radio platform that is the whole routing).
 *
 * Because a wrong call into a native library crashes the whole process (no Java catch can stop that), nothing
 * runs on its own: the user presses "start", and every step writes a breadcrumb to disk BEFORE it runs, so if
 * the process dies the next launch shows exactly which native call did it. Java-level errors (a missing symbol
 * throws UnsatisfiedLinkError) are caught and shown.
 */
final class FmEngine implements MsClient.Listener {
    interface Listener { void onFm(); }

    static final int LOW = 8750, HIGH = 10800, STEP = 10; // 10 kHz units, 100 kHz European grid

    private final FmNative fm = FmNative.getInstance();
    private final MsClient ms;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Handler bg;
    private final Listener listener;
    private final Map<String, String> diag = new LinkedHashMap<String, String>();

    int station = 8750;
    boolean powered, muted, rds = true, appId, audioClaimed;
    String ps = "", text = "";

    FmEngine(Context c, Listener listener) {
        this.listener = listener;
        this.prefs = c.getSharedPreferences("direct", 0);
        this.ms = new MsClient(c, this);
        HandlerThread t = new HandlerThread("fm");
        t.start();
        bg = new Handler(t.getLooper());
    }

    float mhz() { return station / 100f; }

    /** What was in flight if a previous run crashed the process; empty once a run finishes cleanly. */
    String lastCrumb() { return prefs.getString("crumb", ""); }
    String lastCrash() { return prefs.getString("crash", ""); }
    void clearCrash() { prefs.edit().remove("crash").remove("crumb").apply(); }

    private void crumb(String s) { prefs.edit().putString("crumb", s).commit(); }

    String diagnostics() {
        StringBuilder b = new StringBuilder();
        synchronized (diag) {
            for (Map.Entry<String, String> e : diag.entrySet()) b.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
        }
        return b.toString().trim();
    }

    private void note(String k, String v) {
        synchronized (diag) { diag.put(k, v); }
        changed();
    }

    private void changed() { ui.post(new Runnable() { public void run() { listener.onFm(); } }); }

    void connect() { ms.start(); }

    void release() {
        if (audioClaimed) { try { ms.main(MsClient.C_APP_ID, MsClient.APP_NONE); } catch (Throwable ignored) {} }
        bg.post(new Runnable() { public void run() { try { if (powered) fm.powerDownFm(); } catch (Throwable ignored) {} }});
        ms.stop();
    }

    /** Claim FM audio only when asked (opening the app should not cut whatever is playing). */
    void claimAudio() {
        audioClaimed = true;
        bg.post(new Runnable() { public void run() {
            try { ms.main(MsClient.C_APP_ID, MsClient.APP_RADIO); note("appId (ήχος)", "ζητήθηκε"); }
            catch (Throwable t) { note("appId (ήχος)", "EXC " + t); }
        }});
    }

    /** The staged power-up sequence; each native step is isolated so a crash is localizable. */
    void start() {
        bg.post(new Runnable() { public void run() {
            note("lib libfmjni", fm.loaded() ? "φορτώθηκε" : "ΑΠΕΤΥΧΕ: " + fm.loadError());
            if (!fm.loaded()) { crumb("done (no lib)"); return; }

            crumb("openDev");
            boolean dev = false;
            try { dev = fm.openDevice(); note("openDev", String.valueOf(dev)); }
            catch (Throwable t) { note("openDev", "EXC " + t); crumb("openDev EXC"); return; }
            if (!dev) { crumb("done (openDev=false)"); return; }

            crumb("powerUp " + mhz());
            try { powered = fm.powerOn(mhz()); note("powerUp " + mhz(), String.valueOf(powered)); }
            catch (Throwable t) { note("powerUp", "EXC " + t); crumb("powerUp EXC"); return; }
            if (!powered) { crumb("done (powerUp=false)"); return; }

            crumb("tune " + mhz());
            try { note("tune " + mhz(), String.valueOf(fm.tuneFm(mhz()))); } catch (Throwable t) { note("tune", "EXC " + t); }

            crumb("rdsSupport");
            try { note("rdsSupport", String.valueOf(fm.rdsSupported())); } catch (Throwable t) { note("rdsSupport", "EXC " + t); }
            crumb("rdsEnable");
            try { fm.rdsEnable(rds); } catch (Throwable ignored) {}
            crumb("mute");
            try { fm.mute(muted); } catch (Throwable ignored) {}

            crumb("done ok");
            poll();
        }});
    }

    void tune(final int s) {
        station = Math.max(LOW, Math.min(HIGH, s));
        prefs.edit().putInt("last", station).apply();
        changed();
        if (!powered) return;
        bg.post(new Runnable() { public void run() {
            crumb("tune " + mhz());
            try { note("tune " + mhz(), String.valueOf(fm.tuneFm(mhz()))); crumb("done ok"); }
            catch (Throwable t) { note("tune", "EXC " + t); }
        }});
    }

    void step(int dir) { int s = station + dir * STEP; if (s > HIGH) s = LOW; if (s < LOW) s = HIGH; tune(s); }

    void seek(final boolean up) {
        if (!powered) return;
        bg.post(new Runnable() { public void run() {
            crumb("seek");
            try {
                float[] r = fm.seekFm(mhz(), up);
                note("seek", r == null ? "null" : java.util.Arrays.toString(r));
                if (r != null && r.length > 0 && r[0] > 80f) { station = Math.round(r[0] * 100); changed(); }
                crumb("done ok");
            } catch (Throwable t) { note("seek", "EXC " + t); }
        }});
    }

    void setMuted(final boolean m) {
        muted = m; changed();
        if (!powered) return;
        bg.post(new Runnable() { public void run() { try { fm.mute(m); } catch (Throwable ignored) {} }});
    }

    void setRds(final boolean on) {
        rds = on; changed();
        if (!powered) return;
        bg.post(new Runnable() { public void run() { try { fm.rdsEnable(on); } catch (Throwable ignored) {} }});
    }

    private final Runnable poller = new Runnable() { public void run() { poll(); } };

    private void poll() {
        bg.removeCallbacks(poller);
        if (powered && rds) {
            try {
                String p = ascii(FmNative.CMD_30_RDSGETPS, "PSname");
                String t = ascii(FmNative.CMD_31_RDSGETTEXT, "Text");
                if (!p.isEmpty() || !t.isEmpty()) { ps = p; text = t; changed(); }
            } catch (Throwable ignored) {}
        }
        bg.postDelayed(poller, 1000);
    }

    private String ascii(int cmd, String key) {
        Bundle in = new Bundle(), out = new Bundle();
        if (fm.fmsyu(cmd, in, out) != 0) return "";
        byte[] b = out.getByteArray(key);
        if (b == null) return "";
        int n = 0; while (n < b.length && b[n] != 0) n++;
        if (n == 0) return "";
        try { return new String(b, 0, n, "ascii").trim(); } catch (Exception e) { return ""; }
    }

    @Override public void onConnection(boolean connected) {
        note("com.syu.ms", connected ? "συνδέθηκε" : "αποσυνδέθηκε");
    }

    @Override public void onUpdate(int module, int code, int[] ints, String[] strs) {
        if (module == MsClient.MAIN && code == MsClient.U_APP_ID && ints != null && ints.length > 0) {
            appId = ints[0] == MsClient.APP_RADIO;
            note("appId κατάσταση", appId ? "ραδιόφωνο" : String.valueOf(ints[0]));
        }
    }
}
