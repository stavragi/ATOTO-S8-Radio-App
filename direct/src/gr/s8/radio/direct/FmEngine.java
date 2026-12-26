package gr.s8.radio.direct;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import com.android.fmradio.FmNative;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Drives the tuner directly through the system libfmjni.so, with no factory app involved. Audio still goes
 * the way it already works on this unit: we hold the radio appId on com.syu.ms (the MCU routes FM audio),
 * which on this ARM-radio platform is all the routing that is needed. Every native step is recorded so the
 * first on-device run tells us exactly what the hardware accepts.
 */
final class FmEngine implements MsClient.Listener {
    interface Listener { void onFm(); }

    static final int LOW = 8750, HIGH = 10800, STEP = 10; // 10 kHz units, 100 kHz European grid

    private final FmNative fm = FmNative.getInstance();
    private final MsClient ms;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Handler bg;
    private final Listener listener;
    private final Map<String, String> diag = new LinkedHashMap<String, String>();

    int station = 8750;      // 87.5 .. 108.0 MHz
    boolean powered, muted, rds = true, appId;
    String ps = "", text = "";

    FmEngine(Context c, Listener listener) {
        this.listener = listener;
        this.ms = new MsClient(c, this);
        HandlerThread t = new HandlerThread("fm");
        t.start();
        bg = new Handler(t.getLooper());
    }

    float mhz() { return station / 100f; }

    String diagnostics() {
        StringBuilder b = new StringBuilder();
        synchronized (diag) {
            for (Map.Entry<String, String> e : diag.entrySet()) b.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
        }
        return b.toString().trim();
    }

    private void note(String k, String v) {
        synchronized (diag) { diag.put(k, v); }
        ui.post(new Runnable() { public void run() { listener.onFm(); } });
    }

    private void changed() { ui.post(new Runnable() { public void run() { listener.onFm(); } }); }

    void connect() { ms.start(); }

    void release() {
        bg.post(new Runnable() { public void run() {
            try { fm.powerDownFm(); } catch (Throwable ignored) {}
        }});
        ms.stop();
    }

    void start() {
        bg.post(new Runnable() { public void run() {
            note("lib libfmjni", fm.loaded() ? "φορτώθηκε" : "ΑΠΕΤΥΧΕ: " + fm.loadError());
            if (!fm.loaded()) return;
            ms.main(MsClient.C_APP_ID, MsClient.APP_RADIO); // claim FM audio (MCU routes it)
            try { note("powerUp " + mhz(), String.valueOf(powered = fm.powerUpFm(mhz()))); }
            catch (Throwable t) { note("powerUp", "EXC " + t); }
            if (!powered) return;
            try { note("rdsSupport", String.valueOf(fm.rdsSupported())); } catch (Throwable t) { note("rdsSupport", "EXC " + t); }
            try { fm.rdsEnable(rds); } catch (Throwable ignored) {}
            try { fm.mute(muted); } catch (Throwable ignored) {}
            poll();
        }});
    }

    void tune(final int s) {
        station = Math.max(LOW, Math.min(HIGH, s));
        changed();
        bg.post(new Runnable() { public void run() {
            ms.main(MsClient.C_APP_ID, MsClient.APP_RADIO);
            try {
                if (!powered) { powered = fm.powerUpFm(mhz()); note("powerUp " + mhz(), String.valueOf(powered)); }
                else note("tune " + mhz(), String.valueOf(fm.tuneFm(mhz())));
            } catch (Throwable t) { note("tune", "EXC " + t); }
        }});
    }

    void step(int dir) { int s = station + dir * STEP; if (s > HIGH) s = LOW; if (s < LOW) s = HIGH; tune(s); }

    void seek(final boolean up) {
        bg.post(new Runnable() { public void run() {
            try {
                float[] r = fm.seekFm(mhz(), up);
                note("seek", r == null ? "null" : java.util.Arrays.toString(r));
                if (r != null && r.length > 0 && r[0] > 80f) { station = Math.round(r[0] * 100); changed(); }
            } catch (Throwable t) { note("seek", "EXC " + t); }
        }});
    }

    void setMuted(final boolean m) {
        muted = m; changed();
        bg.post(new Runnable() { public void run() { try { fm.mute(m); } catch (Throwable ignored) {} }});
    }

    void setRds(final boolean on) {
        rds = on; changed();
        bg.post(new Runnable() { public void run() { try { fm.rdsEnable(on); } catch (Throwable ignored) {} }});
    }

    private final Runnable poller = new Runnable() { public void run() { poll(); } };

    private void poll() {
        bg.removeCallbacks(poller);
        if (powered && rds) {
            try {
                String p = ascii(30, "PSname");
                String t = ascii(31, "Text");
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

    // --- MsClient.Listener ---
    @Override public void onConnection(boolean connected) {
        note("com.syu.ms", connected ? "συνδέθηκε" : "αποσυνδέθηκε");
        if (connected) ms.main(MsClient.C_APP_ID, MsClient.APP_RADIO);
    }

    @Override public void onUpdate(int module, int code, int[] ints, String[] strs) {
        if (module == MsClient.MAIN && code == MsClient.U_APP_ID && ints != null && ints.length > 0) {
            appId = ints[0] == MsClient.APP_RADIO;
            note("appId (ήχος)", appId ? "ραδιόφωνο" : String.valueOf(ints[0]));
        }
    }
}
