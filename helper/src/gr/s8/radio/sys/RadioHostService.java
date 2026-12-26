package gr.s8.radio.sys;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.app.ActivityOptions;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.ImageReader;
import android.os.IBinder;
import android.util.Log;
import android.view.Display;

/**
 * System-signed helper (shared UID android.uid.system) for the ATOTO S8 FM Radio app.
 *
 * Only the factory radio app (com.syu.radio) can drive this unit's tuner; the service com.syu.ms relays
 * commands to it, but only while its screen (ActRadio) exists. Instead of flashing that screen on the panel,
 * this helper — with system privileges the main app cannot have — launches ActRadio onto a tiny, invisible
 * virtual display, where it stays resumed and keeps executing the relayed commands.
 *
 * It renders nothing the user sees. The main app installs it only when its "direct control" option is on,
 * and removes it when the option is off.
 */
public class RadioHostService extends Service {
    private static final String TAG = "S8RadioHost";
    static final String ACTION_START = "gr.s8.radio.sys.START";
    static final String ACTION_STOP = "gr.s8.radio.sys.STOP";
    static final String ACTION_STATUS = "gr.s8.radio.sys.STATUS";
    private static final ComponentName FACTORY = new ComponentName("com.syu.radio", "com.syu.radio.act.ActRadio");
    private static final int W = 1024, H = 600, DPI = 160;

    private ImageReader reader;
    private VirtualDisplay display;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        foreground();
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            release();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            ensureDisplay();
            launchFactory();
            report(true, "");
        } catch (Throwable t) {
            Log.e(TAG, "start failed", t);
            release();
            report(false, t.toString());
            stopForeground(true);
            stopSelf();
        }
        return START_STICKY;
    }

    private void ensureDisplay() {
        if (display != null) return;
        reader = ImageReader.newInstance(W, H, android.graphics.PixelFormat.RGBA_8888, 2);
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
        flags |= flag("VIRTUAL_DISPLAY_FLAG_TRUSTED", 1 << 10);     // lets another app's activity run here
        flags |= flag("VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS", 1 << 9);
        display = dm.createVirtualDisplay("s8radio", W, H, DPI, reader.getSurface(), flags);
        if (display == null) throw new IllegalStateException("createVirtualDisplay returned null");
    }

    private void launchFactory() {
        Display d = display.getDisplay();
        int id = d == null ? Display.DEFAULT_DISPLAY : d.getDisplayId();
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(id);
        Intent i = new Intent(Intent.ACTION_MAIN).setComponent(FACTORY)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(i, options.toBundle());
        Log.i(TAG, "launched factory radio on display " + id);
    }

    private static int flag(String name, int fallback) {
        try {
            return DisplayManager.class.getField(name).getInt(null);
        } catch (ReflectiveOperationException e) {
            return fallback; // the constant is hidden on this API level, use its known value
        }
    }

    private void report(boolean ok, String error) {
        sendBroadcast(new Intent(ACTION_STATUS).setPackage("gr.s8.radio")
                .putExtra("ok", ok).putExtra("error", error));
    }

    private void foreground() {
        String ch = "host";
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(ch) == null) {
            NotificationChannel c = new NotificationChannel(ch, "FM Radio", NotificationManager.IMPORTANCE_MIN);
            c.setShowBadge(false);
            nm.createNotificationChannel(c);
        }
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("FM Radio").setContentText("Άμεσος έλεγχος δέκτη")
                .setSmallIcon(android.R.drawable.ic_lock_idle_low_battery).setOngoing(true).build();
        startForeground(7, n);
    }

    private void release() {
        if (display != null) { display.release(); display = null; }
        if (reader != null) { reader.close(); reader = null; }
    }

    @Override public void onDestroy() {
        release();
        super.onDestroy();
    }
}
