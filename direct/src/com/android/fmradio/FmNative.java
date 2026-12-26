package com.android.fmradio;

/**
 * Binds to the head unit's own system library libfmjni.so — the same one the factory radio uses to drive
 * the tuner on this ARM-radio unit. The class name, package and native method signatures must match the
 * library exactly, or the JNI symbols will not resolve. Everything is best-effort: a missing symbol or a
 * refused device shows up as an UnsatisfiedLinkError / false result the engine can report.
 */
public class FmNative {
    // fmsyu_jni command codes, from the factory app.
    public static final int CMD_9_GETMONOSTERO = 9, CMD_10_SETMONOSTERO = 10, CMD_21_RDSONOFF = 21,
            CMD_22_GETRDSONOFF = 22, CMD_30_RDSGETPS = 30, CMD_31_RDSGETTEXT = 31;

    private static FmNative INSTANCE;
    private boolean loaded;
    Throwable loadError;

    private FmNative() {
        try {
            System.loadLibrary("fmjni");
            loaded = true;
        } catch (Throwable t) {
            loadError = t;
        }
    }

    public static synchronized FmNative getInstance() {
        if (INSTANCE == null) INSTANCE = new FmNative();
        return INSTANCE;
    }

    public boolean loaded() { return loaded; }
    public Throwable loadError() { return loadError; }

    // --- native surface, matching com.android.fmradio.FmNative in the factory app ---
    private native short[] autoScan(int i);
    private native boolean closeDev();
    private native int fmsyu_jni(int i, Object in, Object out);
    private native int getmonostero(int i);
    private native boolean openDev();
    private native boolean powerDown(int i);
    private native boolean powerUp(float f);
    private native float[] seek(float f, boolean up);
    private native int setMute(boolean mute);
    private native int setconfig(String s);
    private native int setmonostero(int i);
    private native int sqlautoScan(int i, short[] a, short[] b);
    private native boolean stopScan();
    private native int switchAntenna(int i);
    private native boolean tune(float f);
    native short activeAf();
    native byte[] getLrText();
    native byte[] getPs();
    native int isRdsSupport();
    native short readRds();
    native int setRds(boolean on);

    // --- public wrappers used by the engine ---
    public boolean openDevice() { return openDev(); }
    public boolean powerOn(float mhz) { return powerUp(mhz); }
    public boolean powerUpFm(float mhz) { return openDev() && powerUp(mhz); }
    public boolean powerDownFm() { return powerDown(0) && closeDev(); }
    public boolean tuneFm(float mhz) { return tune(mhz); }
    public float[] seekFm(float mhz, boolean up) { return seek(mhz, up); }
    public int mute(boolean m) { return setMute(m); }
    public int rdsEnable(boolean on) { return setRds(on); }
    public int rdsSupported() { return isRdsSupport(); }
    public int monoStereo(int i) { return setmonostero(i); }
    public int fmsyu(int cmd, Object in, Object out) { return fmsyu_jni(cmd, in, out); }
}
