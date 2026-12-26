package gr.s8.radio;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Optional "direct control" mode. When on, a tiny system-signed helper (gr.s8.radio.sys) keeps the factory
 * radio alive on an invisible display, so this app never has to open it on the panel. The helper is downloaded
 * and installed only while the option is on, and removed when it is turned off; the main app is untouched.
 *
 * Everything here is best-effort: on a unit that refuses a system-signed app, install or start simply fails
 * and the app falls back to opening the factory radio as before. Main thread only.
 */
class SystemMode {
    static final String PKG = "gr.s8.radio.sys";
    private static final String SERVICE = "gr.s8.radio.sys.RadioHostService";
    private static final String ACTION_START = "gr.s8.radio.sys.START";
    private static final String ACTION_STOP = "gr.s8.radio.sys.STOP";
    static final String ACTION_STATUS = "gr.s8.radio.sys.STATUS";

    enum State { OFF, DOWNLOADING, NEEDS_PERMISSION, INSTALLING, STARTING, RUNNING, FAILED }

    private static SystemMode instance;

    static SystemMode get(Context c, SharedPreferences prefs, Updates updates) {
        if (instance == null) instance = new SystemMode(c, prefs, updates);
        return instance;
    }

    static SystemMode peek() { return instance; }

    State state = State.OFF;
    String error = "";
    Runnable listener;

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Updates updates;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private SystemMode(Context c, SharedPreferences prefs, Updates updates) {
        this.ctx = c.getApplicationContext();
        this.prefs = prefs;
        this.updates = updates;
        if (wanted()) state = installed() ? State.STARTING : State.OFF;
    }

    boolean wanted() { return prefs.getBoolean("systemMode", false); }

    boolean installed() {
        try {
            ctx.getPackageManager().getPackageInfo(PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** The user asked for it and the helper is present; the app then stops opening the factory radio itself. */
    boolean active() { return wanted() && installed(); }

    boolean running() { return state == State.RUNNING; }

    private void changed() { if (listener != null) listener.run(); }

    private void set(State s, String e) {
        state = s;
        error = e;
        changed();
    }

    void setWanted(boolean on) {
        prefs.edit().putBoolean("systemMode", on).apply();
        if (on) enable();
        else disable();
    }

    /** Called when the option is turned on and on every resume while it is on. */
    void enable() {
        if (!wanted()) return;
        if (installed()) {
            if (state != State.RUNNING && state != State.STARTING) start();
        } else if (state != State.DOWNLOADING && state != State.INSTALLING) {
            installHelper();
        }
    }

    private void installHelper() {
        Updates.Release h = updates.helper;
        if (h == null) {
            set(State.FAILED, "Το βοηθητικό δεν βρέθηκε στο GitHub (δοκίμασε έλεγχο ενημερώσεων).");
            return;
        }
        if (!ctx.getPackageManager().canRequestPackageInstalls()) {
            set(State.NEEDS_PERMISSION, "");
            return;
        }
        set(State.DOWNLOADING, "");
        io.execute(new Runnable() {
            @Override public void run() {
                String failed = null;
                try {
                    byte[] apk = updates.fetch(h.url, h.size);
                    if (apk.length != h.size || !Updates.sha256(apk).equals(h.sha256))
                        throw new IOException("Η λήψη του βοηθητικού αλλοιώθηκε.");
                    installApk(apk);
                } catch (IOException | RuntimeException e) {
                    failed = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                final String f = failed;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (f != null) set(State.FAILED, f);
                        else set(State.INSTALLING, ""); // Android now asks the user to confirm the install
                    }
                });
            }
        });
    }

    private void installApk(byte[] apk) throws IOException {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(PKG);
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (OutputStream out = s.openWrite("host.apk", 0, apk.length)) {
                out.write(apk);
                s.fsync(out);
            }
            Intent answer = new Intent(ctx, InstallReceiver.class).setPackage(ctx.getPackageName());
            s.commit(android.app.PendingIntent.getBroadcast(ctx, id + 1, answer,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT).getIntentSender());
        }
    }

    /** Answer from Android's installer for the helper package, routed by {@link InstallReceiver}. */
    void onInstallStatus(int status, String message) {
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) set(State.INSTALLING, "");
        else if (status == PackageInstaller.STATUS_SUCCESS) { if (wanted()) start(); else changed(); }
        else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) set(wanted() ? State.FAILED : State.OFF,
                wanted() ? "Η εγκατάσταση του βοηθητικού ακυρώθηκε." : "");
        else set(State.FAILED, "Το head unit δεν δέχτηκε το βοηθητικό (δικαιώματα συστήματος). " + (message == null ? "" : message));
    }

    private void start() {
        set(State.STARTING, "");
        try {
            ctx.startForegroundService(new Intent(ACTION_START).setComponent(new ComponentName(PKG, SERVICE)));
        } catch (RuntimeException e) {
            set(State.FAILED, e.toString());
        }
    }

    /** The helper reports whether it put the factory radio on its hidden display. */
    void onHostStatus(boolean ok, String e) {
        if (!wanted()) return;
        set(ok ? State.RUNNING : State.FAILED, ok ? "" : "Ο άμεσος έλεγχος απέτυχε. " + e);
    }

    /** Re-launch the hidden factory radio if it was closed (e.g. the service was killed). */
    void ensureRunning() {
        if (active() && state != State.RUNNING && state != State.DOWNLOADING && state != State.INSTALLING) start();
    }

    private void disable() {
        try {
            ctx.startService(new Intent(ACTION_STOP).setComponent(new ComponentName(PKG, SERVICE)));
        } catch (RuntimeException ignored) {
        }
        if (installed()) uninstall();
        set(State.OFF, "");
    }

    private void uninstall() {
        Intent answer = new Intent(ctx, InstallReceiver.class).setPackage(ctx.getPackageName());
        ctx.getPackageManager().getPackageInstaller().uninstall(PKG,
                android.app.PendingIntent.getBroadcast(ctx, 2, answer,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT).getIntentSender());
    }

    void openPermission(Context activity) { updates.openPermission(activity); }
}
