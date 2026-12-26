package gr.s8.radio.direct;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * Talks to the head unit's own service (com.syu.ms), the same one the factory radio app uses.
 * Hand-written binder calls: the wire format must match com.syu.ipc.* exactly.
 */
final class MsClient implements ServiceConnection {
    static final int MAIN = 0, RADIO = 1;

    // main module
    static final int C_APP_ID = 0, U_APP_ID = 0;
    static final int APP_NONE = 0, APP_RADIO = 1;

    // radio module: commands
    static final int C_SEEK_UP = 5, C_SEEK_DOWN = 6, C_BAND = 11, C_FREQ = 13,
            C_RDS = 16, C_STEREO = 17, C_LOC = 18, C_TA = 19, C_AF = 20, C_RELAY = 33;
    static final int FREQ_DIRECT = 1, FREQ_DIRECT_MCU = 3, SWITCH = 2, BAND_FM1 = 65536;
    /** Arguments of C_RELAY on a type 4 tuner: "tell the factory app (update 28) to go to FM1 (27)". */
    static final int[] RELAY_FM1 = {28, 27};

    // radio module: updates
    static final int U_BAND = 0, U_FREQ = 1, U_AREA = 2, U_PRESET = 4, U_RDS = 15, U_AF = 6, U_TA = 9,
            U_TEXT = 13, U_RANGE = 16, U_STEREO = 21, U_SEARCH = 22, U_LOC = 23, U_PS = 26;
    private static final int[] RADIO_UPDATES = {U_BAND, U_FREQ, U_AREA, U_PRESET, U_RDS, U_AF, U_TA,
            U_TEXT, U_RANGE, U_STEREO, U_SEARCH, U_LOC, U_PS};

    private static final String D_TOOLKIT = "com.syu.ipc.IRemoteToolkit";
    private static final String D_MODULE = "com.syu.ipc.IRemoteModule";
    private static final String D_CALLBACK = "com.syu.ipc.IModuleCallback";
    private static final long RETRY_MS = 3000;

    interface Listener {
        void onConnection(boolean connected);
        void onUpdate(int module, int code, int[] ints, String[] strs);
    }

    private final Context context;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private IBinder main, radio;
    private boolean started, bound;
    String lastError = "";

    private final Runnable bind = new Runnable() {
        @Override public void run() {
            if (!started || radio != null) return;
            unbind();
            Intent i = new Intent().setComponent(new ComponentName("com.syu.ms", "app.ToolkitService"));
            try {
                bound = true; // unbind is required even when bindService returns false
                if (!context.bindService(i, MsClient.this, Context.BIND_AUTO_CREATE))
                    lastError = "bindService: false";
            } catch (SecurityException e) {
                lastError = e.toString();
            }
            ui.postDelayed(this, RETRY_MS);
        }
    };

    MsClient(Context c, Listener l) {
        context = c.getApplicationContext();
        listener = l;
    }

    void start() {
        started = true;
        ui.removeCallbacks(bind);
        ui.post(bind);
    }

    void stop() {
        started = false;
        ui.removeCallbacks(bind);
        unbind();
        main = radio = null;
    }

    private void unbind() {
        if (!bound) return;
        bound = false;
        try {
            context.unbindService(this);
        } catch (IllegalArgumentException ignored) {
            // the system had already dropped the binding
        }
    }

    boolean connected() {
        return radio != null;
    }

    @Override public void onServiceConnected(ComponentName n, IBinder toolkit) {
        try {
            main = module(toolkit, MAIN);
            radio = module(toolkit, RADIO);
            if (main == null || radio == null) throw new RemoteException("null module");
            lastError = "";
            register(main, new Callback(MAIN), U_APP_ID);
            Callback cb = new Callback(RADIO);
            for (int code : RADIO_UPDATES) register(radio, cb, code);
            listener.onConnection(true); // after registering, so no answer is missed
        } catch (RemoteException | RuntimeException e) {
            main = radio = null;
            lastError = e.toString();
            listener.onConnection(false);
        }
    }

    @Override public void onServiceDisconnected(ComponentName n) {
        main = radio = null;
        listener.onConnection(false);
        if (started) {
            ui.removeCallbacks(bind);
            ui.postDelayed(bind, RETRY_MS);
        }
    }

    void main(int code, int... ints) { cmd(main, code, ints); }

    void radio(int code, int... ints) { cmd(radio, code, ints); }

    private void cmd(IBinder module, int code, int[] ints) {
        if (module == null) return;
        Parcel d = Parcel.obtain();
        try {
            d.writeInterfaceToken(D_MODULE);
            d.writeInt(code);
            d.writeIntArray(ints.length == 0 ? null : ints);
            d.writeFloatArray(null);
            d.writeStringArray(null);
            module.transact(1, d, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException e) {
            lastError = e.toString();
        } finally {
            d.recycle();
        }
    }

    private static IBinder module(IBinder toolkit, int id) throws RemoteException {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(D_TOOLKIT);
            d.writeInt(id);
            toolkit.transact(1, d, r, 0);
            r.readException();
            return r.readStrongBinder();
        } finally {
            r.recycle();
            d.recycle();
        }
    }

    private static void register(IBinder module, IBinder cb, int code) throws RemoteException {
        Parcel d = Parcel.obtain();
        try {
            d.writeInterfaceToken(D_MODULE);
            d.writeStrongBinder(cb);
            d.writeInt(code);
            d.writeInt(1); // send the current value straight away
            module.transact(3, d, null, IBinder.FLAG_ONEWAY);
        } finally {
            d.recycle();
        }
    }

    private final class Callback extends Binder {
        private final int module;

        Callback(int module) { this.module = module; }

        @Override protected boolean onTransact(int tx, Parcel d, Parcel reply, int flags) throws RemoteException {
            if (tx != 1) return super.onTransact(tx, d, reply, flags);
            d.enforceInterface(D_CALLBACK);
            final int code = d.readInt();
            final int[] ints = d.createIntArray();
            d.createFloatArray();
            final String[] strs = d.createStringArray();
            ui.post(new Runnable() {
                @Override public void run() {
                    if (started) listener.onUpdate(module, code, ints, strs);
                }
            });
            return true;
        }
    }
}
