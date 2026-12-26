package gr.s8.radio;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLException;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * App updates from GitHub: reads updates.json, downloads a newer APK, checks it and hands it to Android's
 * installer. Same behaviour and file format as UpdateManager.kt in the TEF6686 app.
 * One per process, so closing the options does not stop a download. Main thread only.
 */
class Updates {
    static final String MANIFEST = "https://raw.githubusercontent.com/stavragi/ATOTO-S8-Radio-App/main/updates.json";
    private static final long RECHECK_MS = 10 * 60 * 1000L;
    private static final int MAX_APK = 64 << 20;

    enum Check { IDLE, CHECKING, FAILED, READY }
    enum Install { IDLE, DOWNLOADING, NEEDS_PERMISSION, INSTALLING, FAILED }

    static final class Release {
        String version, url, sha256;
        int code, size;
    }

    /** What went wrong, in words for the driver; the cause is for reporting. */
    static final class Failure extends IOException {
        Failure(String text, String detail) { super(text + (detail.isEmpty() ? "" : "\n(" + detail + ")")); }
    }

    private static Updates instance;

    static Updates get(Context c) {
        if (instance == null) instance = new Updates(c);
        return instance;
    }

    Check check = Check.IDLE;
    Install install = Install.IDLE;
    /** The app on GitHub; null when updates.json lists none. */
    Release latest;
    /** The system helper on GitHub; null when updates.json lists none. */
    Release helper;
    int percent;
    String checkError = "", installError = "";
    /** Told about every change; the open options dialog, or null. */
    Runnable listener;

    final String version;
    private final int code;
    private final Context context;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private long checkedAt;

    Updates(Context c) {
        context = c.getApplicationContext();
        try {
            PackageInfo p = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            version = p.versionName;
            code = p.versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    boolean available() { return latest != null && latest.code > code; }

    private void changed() { if (listener != null) listener.run(); }

    /** Without force, an answer younger than 10 minutes is kept. */
    void check(boolean force) {
        if (check == Check.CHECKING) return;
        if (!force && check == Check.READY && SystemClock.elapsedRealtime() - checkedAt < RECHECK_MS) return;
        check = Check.CHECKING;
        changed();
        io.execute(new Runnable() {
            @Override public void run() {
                Release r = null, h = null;
                String error = null;
                try {
                    String body = new String(download(MANIFEST, 64 * 1024, false), "UTF-8");
                    r = parse(body);
                    h = parseHelper(body);
                } catch (JSONException e) {
                    error = "Το GitHub δεν έστειλε σωστά στοιχεία ενημέρωσης.";
                } catch (IOException e) {
                    error = e.getMessage();
                }
                final Release found = r, foundHelper = h;
                final String failed = error;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (failed == null) {
                            latest = found;
                            helper = foundHelper;
                            checkedAt = SystemClock.elapsedRealtime();
                        }
                        checkError = failed;
                        check = failed == null ? Check.READY : Check.FAILED;
                        changed();
                    }
                });
            }
        });
    }

    /** The app part of updates.json, or null when it is missing or not safe to use. */
    static Release parse(String json) throws JSONException {
        return release(new JSONObject(json).optJSONObject("app"));
    }

    /** The system-helper part of updates.json, or null when it is missing or not safe to use. */
    static Release parseHelper(String json) throws JSONException {
        return release(new JSONObject(json).optJSONObject("helper"));
    }

    private static Release release(JSONObject o) {
        if (o == null) return null;
        Release r = new Release();
        r.version = o.optString("version");
        r.code = o.optInt("code");
        r.url = o.optString("url");
        r.sha256 = o.optString("sha256").toLowerCase(Locale.ROOT);
        r.size = o.optInt("size");
        return r.code > 0 && !r.version.isEmpty() && r.url.startsWith("https://")
                && r.sha256.matches("[0-9a-f]{64}") && r.size > 0 && r.size <= MAX_APK ? r : null;
    }

    /** Download for a caller such as {@link SystemMode}; same checks as an app update. */
    byte[] fetch(String url, int max) throws IOException { return download(url, max, false); }

    void install() {
        if (install == Install.DOWNLOADING || !available()) return;
        if (!context.getPackageManager().canRequestPackageInstalls()) {
            set(Install.NEEDS_PERMISSION, "");
            return;
        }
        percent = 0;
        set(Install.DOWNLOADING, "");
        final Release r = latest;
        io.execute(new Runnable() {
            @Override public void run() {
                String error = null;
                try {
                    byte[] apk = download(r.url, r.size, true);
                    if (apk.length != r.size || !sha256(apk).equals(r.sha256))
                        throw new Failure("Η λήψη αλλοιώθηκε. Δοκίμασε ξανά σε λίγα λεπτά.", apk.length + " bytes");
                    startInstall(apk);
                } catch (IOException | RuntimeException e) {
                    error = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                final String failed = error;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (failed != null) set(Install.FAILED, failed);
                        else if (install == Install.DOWNLOADING) set(Install.INSTALLING, ""); // unless the installer answered first
                    }
                });
            }
        });
    }

    private void set(Install state, String error) {
        install = state;
        installError = error;
        changed();
    }

    /** Android's "Install unknown apps" page for this app. */
    void openPermission(Context activity) {
        set(Install.IDLE, "");
        Uri me = Uri.parse("package:" + context.getPackageName());
        try {
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, me));
        } catch (RuntimeException e) { // head units leave some settings pages out
            set(Install.FAILED, "Το head unit δεν έχει τη σελίδα «Εγκατάσταση άγνωστων εφαρμογών». Άνοιξέ την από τις ρυθμίσεις του Android.");
        }
    }

    /** Answer from Android's installer, through {@link InstallReceiver}. */
    void onInstallStatus(int status, String message) {
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) set(Install.INSTALLING, "");
        else if (status == PackageInstaller.STATUS_SUCCESS || status == PackageInstaller.STATUS_FAILURE_ABORTED) set(Install.IDLE, "");
        else set(Install.FAILED, message == null ? "installer " + status : message);
    }

    /** Not private: tests replace it. */
    void startInstall(byte[] apk) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(context.getPackageName());
        int id = installer.createSession(p);
        try (PackageInstaller.Session s = installer.openSession(id)) {
            try (OutputStream out = s.openWrite("S8Radio.apk", 0, apk.length)) {
                out.write(apk);
                s.fsync(out);
            }
            Intent answer = new Intent(context, InstallReceiver.class).setPackage(context.getPackageName());
            s.commit(PendingIntent.getBroadcast(context, id, answer, PendingIntent.FLAG_UPDATE_CURRENT).getIntentSender());
        }
    }

    HttpURLConnection open(String url) throws IOException { return (HttpURLConnection) new URL(url).openConnection(); }

    private byte[] download(String url, int max, boolean progress) throws IOException {
        HttpURLConnection c = open(url);
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "FmRadioApp");
            int status = c.getResponseCode();
            if (status != 200) throw new Failure("Το GitHub δεν έστειλε το αρχείο.", "HTTP " + status);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[32768];
            try (InputStream in = c.getInputStream()) {
                for (int n; (n = in.read(b)) >= 0; ) {
                    out.write(b, 0, n);
                    if (out.size() > max) throw new Failure("Η λήψη αλλοιώθηκε. Δοκίμασε ξανά σε λίγα λεπτά.", "μεγάλο αρχείο");
                    if (progress) progress((int) (100L * out.size() / max));
                }
            }
            return out.toByteArray();
        } catch (Failure e) {
            throw e;
        } catch (SSLException e) {
            throw new Failure("Η ασφαλής σύνδεση με το GitHub απέτυχε. Έλεγξε την ημερομηνία και την ώρα του head unit.", e.toString());
        } catch (IOException e) {
            throw new Failure("Δεν υπάρχει σύνδεση με το GitHub. Έλεγξε το internet του head unit.", e.toString());
        } finally {
            c.disconnect();
        }
    }

    private void progress(final int p) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (p == percent) return;
                percent = p;
                changed();
            }
        });
    }

    static String sha256(byte[] b) {
        try {
            StringBuilder s = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
            return s.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
