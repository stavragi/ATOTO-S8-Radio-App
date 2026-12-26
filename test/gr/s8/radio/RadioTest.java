package gr.s8.radio;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import com.syu.ipc.*;
import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowApplication;

/** Runs the app against a fake com.syu.ms built from the head unit's own (decompiled) com.syu.ipc stubs. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 29, qualifiers = "w1024dp-h600dp-land-mdpi")
public class RadioTest {
    static class Module extends IRemoteModule.Stub {
        final List<String> cmds = new ArrayList<>();
        final Map<Integer, IModuleCallback> cbs = new TreeMap<>();
        boolean ignoreFirst;
        public void cmd(int c, int[] i, float[] f, String[] s) {
            cmds.add(c + Arrays.toString(i));
            if (this == main && c == 0) { if (ignoreFirst) ignoreFirst = false; else push(0, i[0]); }
            if (this == radio && c == 13 && factoryAlive) push(1, i[1]);
        }
        public ModuleObject get(int c, int[] i, float[] f, String[] s) { return null; }
        public void register(IModuleCallback cb, int code, int now) { cbs.put(code, cb); }
        public void unregister(IModuleCallback cb, int code) { cbs.remove(code); }
        void push(int code, int... v) {
            try { cbs.get(code).update(code, v, null, null); } catch (Exception e) { throw new RuntimeException(e); }
        }
    }
    static Module main, radio;
    static boolean factoryAlive; // type 4 tuners answer only while the factory radio's screen exists
    ActivityController<MainActivity> c;
    MainActivity a;

    @Before public void up() throws Exception {
        factoryAlive = true; org.robolectric.shadows.ShadowSystemProperties.override("sys.fyt.radio_type", "1"); setWoken(false, 0);
        java.lang.reflect.Field smf = SystemMode.class.getDeclaredField("instance"); smf.setAccessible(true); smf.set(null, null);
        Ui.theme(true); setUpdates(null); main = new Module(); radio = new Module();
        IRemoteToolkit.Stub tk = new IRemoteToolkit.Stub() {
            public IRemoteModule getRemoteModule(int i) { return i == 0 ? main : radio; }
        };
        ComponentName n = new ComponentName("com.syu.ms", "app.ToolkitService");
        ShadowApplication app = Shadows.shadowOf(RuntimeEnvironment.getApplication());
        app.setComponentNameAndServiceForBindService(n, tk);
    }

    void open() {
        c = Robolectric.buildActivity(MainActivity.class).setup();
        a = c.get();
        idle(50);
    }
    void idle(long ms) { Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); }

    View find(View v, String s) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof TextView && ((TextView) v).getText().toString().startsWith(s)) return v;
        if (s.contentEquals(v.getContentDescription() == null ? "" : v.getContentDescription())) return v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            View r = find(((ViewGroup) v).getChildAt(i), s);
            if (r != null) return r;
        }
        return null;
    }
    View find(String s) { View v = find(a.getWindow().getDecorView(), s); assertNotNull(s, v); return v; }
    void tap(String s) {
        View v = find(s);
        while (!v.hasOnClickListeners()) v = (View) v.getParent();
        v.performClick(); idle(50);
    }

    void shot(String name) throws Exception { shot(a.getWindow().getDecorView(), name); }
    void shot(View v, String name) throws Exception {
        idle(100);
        Bitmap b = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(b));
        File f = new File(System.getProperty("shots"), name + ".png");
        b.compress(Bitmap.CompressFormat.PNG, 100, new FileOutputStream(f));
    }

    @Test public void tunesThroughTheRealProtocol() throws Exception {
        main.ignoreFirst = true;
        open();
        assertEquals("[0[1]]", main.cmds.toString());
        idle(600);
        assertEquals("asks again when ignored", "[0[1], 0[1]]", main.cmds.toString());
        idle(5000);
        assertEquals("then stops asking", 2, main.cmds.size());
        radio.push(0, 65536); radio.push(1, 8800); radio.push(21, 1); radio.push(23, 1);
        idle(50);
        find("FM · Stereo · LOC"); find("Παύση");
        shot("main_text");
        tap("ΡΥΘΜΟΣ");
        assertEquals("13[3, 9490]", radio.cmds.get(radio.cmds.size() - 1));
        assertEquals("94.9", ((TextView) get("frequency")).getText().toString());
        radio.cbs.get(26).update(26, null, null, new String[]{"RYTHMOS "}); radio.cbs.get(13).update(13, null, null, new String[]{"Ρυθμός 94,9: μόνο ελληνικές επιτυχίες"});
        idle(50); find("RYTHMOS"); find("FM · Stereo · RDS"); shot("rds");
        tap("Συν 0,1"); assertEquals("95.0", ((TextView) get("frequency")).getText().toString());
        assertEquals("RDS of the old station is gone", "", ((TextView) get("stationName")).getText().toString());
        assertEquals("13[3, 9500]", radio.cmds.get(radio.cmds.size() - 1));
        tap("Αναζήτηση προς τα πάνω"); assertEquals("5null", radio.cmds.get(radio.cmds.size() - 1));
        tap("Παύση"); assertEquals("0[0]", main.cmds.get(main.cmds.size() - 1)); find("FM · Σε παύση");
        tap("Αναπαραγωγή"); assertEquals("0[1]", main.cmds.get(main.cmds.size() - 1));
    }

    void setWoken(boolean w, long at) throws Exception {
        java.lang.reflect.Field f = MainActivity.class.getDeclaredField("woken"); f.setAccessible(true); f.set(null, w);
        f = MainActivity.class.getDeclaredField("wokenAt"); f.setAccessible(true); f.set(null, at);
    }
    /** What Android does when we open the factory radio: checks both hops, then comes back to us. */
    void factoryOpensAndWeReturn() {
        android.content.Intent hop = Shadows.shadowOf(a).getNextStartedActivity();
        assertEquals(WakeActivity.class.getName(), hop.getComponent().getClassName());
        WakeActivity w = Robolectric.buildActivity(WakeActivity.class, hop).create().get(); assertTrue(w.isFinishing());
        assertEquals("com.syu.radio.act.ActRadio", Shadows.shadowOf(w).getNextStartedActivity().getComponent().getClassName());
        c.pause().stop(); factoryAlive = true; idle(1400);
        assertNull("waits for its tuner page", Shadows.shadowOf(a).getNextStartedActivity());
        idle(200);
        assertEquals(MainActivity.class.getName(), Shadows.shadowOf(a).getNextStartedActivity().getComponent().getClassName());
        c.restart().start().resume(); idle(900);
    }
    String last() { return radio.cmds.get(radio.cmds.size() - 1); }

    @Test public void type4WakesTheFactoryRadio() throws Exception {
        org.robolectric.shadows.ShadowSystemProperties.override("sys.fyt.radio_type", "4"); factoryAlive = false;
        open(); radio.push(0, 65536); radio.push(1, 8800); idle(50); find("Ξεκινάει ο δέκτης"); shot("waking");
        factoryOpensAndWeReturn(); find("FM");
        tap("ΡΥΘΜΟΣ"); assertEquals("13[1, 9490]", last()); int n = radio.cmds.size();
        assertEquals("94.9", ((TextView) get("frequency")).getText().toString());
        idle(20000); assertEquals("confirmed, so not repeated", n, radio.cmds.size());
        c.pause().resume(); idle(100); assertNull("once per process", Shadows.shadowOf(a).getNextStartedActivity());
        tap("Επιλογές"); assertNull(find(latest().getWindow().getDecorView(), "Εναλλακτικές")); shot(latest().getWindow().getDecorView(), "type4_options"); latest().dismiss();
        // later someone closes the factory radio: the next tap brings it back and still tunes
        factoryAlive = false; tap("ΜΕΝΤΑ"); idle(3100); factoryOpensAndWeReturn();
        assertEquals("88.0", ((TextView) get("frequency")).getText().toString());
        // it never answers: say so, and stop
        factoryAlive = false; tap("ΔΙΕΣΗ"); idle(10000); find("Ο δέκτης δεν απαντά"); n = radio.cmds.size(); idle(20000); assertEquals(n, radio.cmds.size());
        factoryAlive = true; tap("ΔΙΕΣΗ"); assertNull(find(a.getWindow().getDecorView(), "Ο δέκτης δεν"));
        radio.push(0, 0); radio.push(1, 720); idle(50); tap("ΜΕΝΤΑ"); assertEquals("33[28, 27]", last());
    }

    void state(String key, boolean v) { a.sendBroadcast(new android.content.Intent("com.syu.radio.data").putExtra(key, v)); idle(50); }

    @Test public void type4SwitchesAndText() throws Exception {
        org.robolectric.shadows.ShadowSystemProperties.override("sys.fyt.radio_type", "4"); setWoken(true, 0);
        open(); radio.push(0, 65536); radio.push(1, 10130); state("loc", true); state("st", true); find("FM · LOC");
        tap("Επιλογές"); View d = latest().getWindow().getDecorView();
        android.widget.Switch loc = (android.widget.Switch) find(d, "Μόνο ισχυροί"), st = (android.widget.Switch) find(d, "Stereo");
        assertTrue(loc.isChecked()); assertTrue(st.isChecked());
        loc.performClick(); assertEquals("18[2]", last()); state("loc", false); idle(3000); assertFalse(loc.isChecked());
        loc.performClick(); state("loc", true); idle(3000); assertTrue(loc.isChecked());
        st.performClick(); assertEquals("17[2]", last()); state("st", false); idle(3000); assertFalse(st.isChecked()); find("FM · Mono");
        st.performClick(); state("st", false); idle(3000); assertTrue("weak station: still allowed", st.isChecked()); latest().dismiss();

        tap("Επιλογές"); d = latest().getWindow().getDecorView();
        android.widget.Switch rds = (android.widget.Switch) find(d, "RDS");
        assertTrue("on by default", rds.isChecked());
        rds.performClick(); assertEquals("one relay = one toggle", "16[1]", last()); idle(3000);
        assertFalse(rds.isChecked()); latest().dismiss(); state("loc", false); find("FM · RDS κλειστό");
        tap("Επιλογές"); rds = (android.widget.Switch) find(latest().getWindow().getDecorView(), "RDS");
        rds.performClick(); assertEquals("16[1]", last()); idle(3000); assertTrue(rds.isChecked()); latest().dismiss();

        String full = "ELA NA DEIS - MELINA ASLANIDOU  /  DIESI 101.3 GIATI ETSI MOU AR";
        rt("ELA NA DE"); rt(full); rt("ELA NA"); rt(null); assertEquals(full, ((TextView) get("text")).getText().toString());
        // the window under the unit's status bar is about 80 px shorter than the screen
        View root = (View) ((View) get("grid")).getParent(); root.measure(1024 | 1 << 30, 520 | 1 << 30); root.layout(0, 0, 1024, 520);
        TextView t = (TextView) get("text"); assertTrue(t.getLayout().getHeight() + " in " + t.getHeight(), t.getLayout().getHeight() <= t.getHeight());
        assertEquals(full.length(), t.getLayout().getLineEnd(t.getLineCount() - 1)); shot(root, "short_window");
        rt("NEO TRAGOUDI"); assertEquals("NEO TRAGOUDI", t.getText().toString());
        tap("ΡΥΘΜΟΣ"); assertEquals("", t.getText().toString());
        setWoken(true, 0); tap("Επιλογές"); find(latest().getWindow().getDecorView(), "έκδοση");
    }
    void rt(String s) throws Exception { radio.cbs.get(13).update(13, null, null, new String[]{s}); idle(50); }

    @Test public void systemModeHostsTheFactoryRadio() throws Exception {
        org.robolectric.shadows.ShadowSystemProperties.override("sys.fyt.radio_type", "4"); setWoken(true, 0);
        android.content.pm.PackageInfo pi = new android.content.pm.PackageInfo(); pi.packageName = SystemMode.PKG;
        Shadows.shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).installPackage(pi);
        open(); radio.push(0, 65536); radio.push(1, 8800); idle(50);
        tap("Επιλογές"); View d = latest().getWindow().getDecorView();
        android.widget.Switch direct = (android.widget.Switch) find(d, "Άμεσος έλεγχος");
        assertFalse(direct.isChecked());
        org.robolectric.shadows.ShadowApplication app = Shadows.shadowOf(RuntimeEnvironment.getApplication());
        while (app.getNextStartedService() != null) { /* drain MsClient's binds */ }
        direct.performClick(); idle(50);
        android.content.Intent svc = app.getNextStartedService();
        assertEquals("gr.s8.radio.sys.RadioHostService", svc.getComponent().getClassName());
        assertEquals("gr.s8.radio.sys.START", svc.getAction());
        find(d, "Ξεκινάει ο άμεσος");
        a.sendBroadcast(new android.content.Intent("gr.s8.radio.sys.STATUS").putExtra("ok", true).putExtra("error", "")); idle(50);
        find(d, "Ενεργό"); latest().dismiss();
        // the factory radio is never opened on the panel while hosting
        setWoken(true, 0); c.pause().resume(); idle(100);
        assertNull("no factory flash while hosting", app.getNextStartedActivity());
        // turning it off stops the host
        tap("Επιλογές"); d = latest().getWindow().getDecorView();
        direct = (android.widget.Switch) find(d, "Άμεσος έλεγχος"); assertTrue(direct.isChecked());
        while (app.getNextStartedService() != null) { /* drain */ }
        direct.performClick(); idle(50);
        android.content.Intent stop = app.getNextStartedService();
        assertEquals("gr.s8.radio.sys.STOP", stop.getAction());
        find(d, "Κλειστό"); latest().dismiss();
    }

    @Test public void systemModeNeedsInstallPermission() throws Exception {
        org.robolectric.shadows.ShadowSystemProperties.override("sys.fyt.radio_type", "4"); setWoken(true, 0);
        Map<String, byte[]> files = new java.util.concurrent.ConcurrentHashMap<>();
        fakeGitHub(files, Collections.synchronizedList(new ArrayList<>()));
        byte[] host = new byte[5000]; new Random(2).nextBytes(host);
        files.put(M, ("{\"app\":{\"version\":\"1\",\"code\":1,\"url\":\"https://x/a.apk\",\"sha256\":\"" + Updates.sha256(new byte[1])
                + "\",\"size\":1},\"helper\":{\"version\":\"1\",\"code\":1,\"url\":\"https://x/h.apk\",\"sha256\":\""
                + Updates.sha256(host) + "\",\"size\":" + host.length + "}}").getBytes());
        Shadows.shadowOf(RuntimeEnvironment.getApplication().getPackageManager()).setCanRequestPackageInstalls(false);
        open(); tap("Επιλογές"); waitFor("Έχεις την τελευταία"); // updates.json loaded, helper known
        View d = latest().getWindow().getDecorView();
        ((android.widget.Switch) find(d, "Άμεσος έλεγχος")).performClick(); idle(50);
        waitFor("Το Android χρειάζεται την άδειά σου για να εγκατασταθεί"); scrollTo("Άμεσος έλεγχος");
        shot(latest().getWindow().getDecorView(), "system_permission");
        find(latest().getWindow().getDecorView(), "Άδεια").performClick();
        assertEquals("android.settings.MANAGE_UNKNOWN_APP_SOURCES", Shadows.shadowOf(a).getNextStartedActivity().getAction());
        latest().dismiss();
    }

    @Test public void factoryRadioMissing() throws Exception {
        org.robolectric.shadows.ShadowSystemProperties.override("sys.fyt.radio_type", "4"); factoryAlive = false;
        open(); radio.push(0, 65536); radio.push(1, 8800); c.pause().resume(); // the invisible screen came and went
        idle(6000); find("FM"); assertNull(find(a.getWindow().getDecorView(), "Ξεκινάει"));
    }

    @Test public void amGoesToFmFirst() {
        open(); radio.push(0, 0); radio.push(1, 720); idle(50); find("720");
        tap("ΜΕΝΤΑ"); assertEquals("[11[65536]]", radio.cmds.toString());
        idle(600); assertEquals("[11[65536], 13[3, 8800]]", radio.cmds.toString());
    }

    @Test public void otherAppsAreNotInterrupted() {
        open(); main.push(0, 2); idle(50); find("FM · Σε παύση"); // phone call takes the sound
        int n = main.cmds.size(); idle(10000); assertEquals(n, main.cmds.size());
        main.push(0, 1); idle(50); find("Παύση");
        c.pause(); assertEquals("keeps playing in the background", n, main.cmds.size());
    }

    static byte[] fakeLogo(int color, String t) {
        Bitmap b = Bitmap.createBitmap(400, 220, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b); android.graphics.Paint p = new android.graphics.Paint(1);
        p.setColor(color); cv.drawRoundRect(0, 0, 400, 220, 40, 40, p);
        p.setColor(Color.WHITE); p.setTextSize(90); p.setTextAlign(android.graphics.Paint.Align.CENTER); cv.drawText(t, 200, 140, p);
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, o); return Logos.prepare(o.toByteArray());
    }

    @Test public void logosOnTilesSettingsAndRestart() throws Exception {
        open(); radio.push(0, 65536); radio.push(1, 9490); radio.push(21, 1); idle(50);
        Stations st = (Stations) get("stations"); Logos lg = (Logos) get("logos");
        int[] cols = {0xFF2E9E5B, 0xFFE08A00, 0xFF2563C9, 0xFFC4202A};
        for (int i = 0; i < 6; i++) lg.use(st.list.get(i), i < 4 ? fakeLogo(cols[i], "LOGO " + (i + 1)) : null, true);
        shot("main_logos");
        find("ΡΥΘΜΟΣ · 94.9");
        assertEquals(4, new File(a.getFilesDir(), "logos").list().length);
        lg.remove(st.list.get(3)); assertEquals(3, new File(a.getFilesDir(), "logos").list().length);
        tap("Επιλογές"); AlertDialog o = latest(); shot(o.getWindow().getDecorView(), "options");
        View sw = find(o.getWindow().getDecorView(), "Μόνο ισχυροί"); sw.performClick();
        assertEquals("18[2]", radio.cmds.get(radio.cmds.size() - 1));
        idle(1000); assertFalse("shows the tuner's state", ((android.widget.Switch) sw).isChecked());
        radio.push(23, 1); idle(50); assertTrue(((android.widget.Switch) sw).isChecked()); o.dismiss();
        c.pause().stop().destroy(); open(); radio.push(1, 9490); idle(50);
        st = (Stations) get("stations"); assertTrue(st.list.get(0).searched);
        assertNotNull(((Logos) get("logos")).get(st.list.get(0)));
    }
    Object get(String f) throws Exception { java.lang.reflect.Field x = MainActivity.class.getDeclaredField(f); x.setAccessible(true); return x.get(a); }

    @Test public void editDialogAndLogoDialog() throws Exception {
        open(); radio.push(1, 9490); idle(50);
        View t = find("RED FM"); while (!t.isLongClickable()) t = (View) t.getParent();
        t.performLongClick(); idle(50);
        AlertDialog d = latest();
        shot(d.getWindow().getDecorView(), "edit");
        View b = find(d.getWindow().getDecorView(), "Λογότυπο σταθμού…"); b.performClick(); idle(50);
        AlertDialog l = latest();
        assertNotSame(d, l); assertFalse(d.isShowing()); assertTrue(l.isShowing());
        for (int i = 0; i < 100 && find(l.getWindow().getDecorView(), "Σήμα συχνότητας") == null; i++) { Thread.sleep(100); idle(20); }
        shot(l.getWindow().getDecorView(), "logo_dialog");
        View badge = find(l.getWindow().getDecorView(), "Σήμα συχνότητας"); assertNotNull(badge);
        ((View) badge.getParent()).performClick(); idle(50);
        assertFalse(((Stations) get("stations")).at(3).logo.isEmpty());
    }

    AlertDialog latest() { return (AlertDialog) org.robolectric.shadows.ShadowDialog.getLatestDialog(); }

    @Test public void emptyTileSavesAndMenuRenamesAndClears() throws Exception {
        open(); radio.push(1, 9880); radio.cbs.get(26).update(26, null, null, new String[]{"STAR"}); idle(50);
        Stations st = (Stations) get("stations");
        tap("Αποθήκευση στη θέση 9"); assertEquals("STAR", st.at(8).name); assertEquals(9880, st.at(8).freq);
        menu("STAR", "Μετονομασία"); AlertDialog r = latest();
        android.widget.EditText e = edit(r.getWindow().getDecorView()); e.setText("ΝΕΟ"); r.getButton(-1).performClick(); idle(50);
        assertEquals("ΝΕΟ", new Stations(a.getSharedPreferences("radio", 0)).at(8).name);
        menu("ΝΕΟ", "Διαγραφή μνήμης"); assertNull(new Stations(a.getSharedPreferences("radio", 0)).at(8));
    }
    void menu(String tile, String item) {
        View t = find(((View) grid()), tile); while (!t.isLongClickable()) t = (View) t.getParent();
        t.performLongClick(); idle(50); find(latest().getWindow().getDecorView(), item).performClick(); idle(50);
    }
    Object grid() { try { return get("grid"); } catch (Exception e) { throw new RuntimeException(e); } }
    android.widget.EditText edit(View v) {
        if (v instanceof android.widget.EditText) return (android.widget.EditText) v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { android.widget.EditText r = edit(((ViewGroup) v).getChildAt(i)); if (r != null) return r; }
        return null;
    }

    @Test public void draggingTheRulerPreviewsThenTunes() throws Exception {
        open(); radio.push(1, 8800); idle(50); View v = (View) get("scale"); int n = radio.cmds.size();
        float x = 16 + (v.getWidth() - 32) * (10130 - 8750) / 2050f;
        v.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, 0, 40, 20, 0)); v.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 9, 2, x, 20, 0)); idle(50);
        assertEquals("101.3", ((TextView) get("frequency")).getText().toString()); assertEquals(n, radio.cmds.size());
        v.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 19, 1, x, 20, 0)); idle(50);
        assertEquals("13[3, 10130]", radio.cmds.get(radio.cmds.size() - 1));
    }

    @Test public void lightTheme() throws Exception {
        open(); radio.push(0, 65536); radio.push(1, 9490); radio.push(21, 1); idle(50);
        Stations st = (Stations) get("stations"); Logos lg = (Logos) get("logos");
        Bitmap w = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888); android.graphics.Paint p = new android.graphics.Paint(1); p.setColor(Color.WHITE); p.setTextSize(60); new Canvas(w).drawText("WHITE", 5, 70, p);
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); w.compress(Bitmap.CompressFormat.PNG, 100, o);
        lg.use(st.at(0), fakeLogo(0xFF2563C9, "LOGO 1"), true); lg.use(st.at(1), null, true); lg.use(st.at(2), Logos.prepare(o.toByteArray()), true);
        int n = main.cmds.size() + radio.cmds.size();
        tap("Επιλογές"); find(latest().getWindow().getDecorView(), "Φωτεινό").performClick(); idle(50);
        assertFalse(Ui.dark); assertEquals("radio untouched", n, main.cmds.size() + radio.cmds.size());
        shot("light"); tap("Επιλογές"); shot(latest().getWindow().getDecorView(), "light_options"); latest().dismiss();
        c.pause().stop().destroy(); Ui.theme(true); open(); assertFalse("remembered", Ui.dark);
        tap("Επιλογές"); find(latest().getWindow().getDecorView(), "Σκούρο").performClick(); idle(50); assertTrue(Ui.dark);
    }

    Updates fakeGitHub(final Map<String, byte[]> files, final List<byte[]> installed) throws Exception {
        final com.sun.net.httpserver.HttpServer s = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", x -> { byte[] b = files.get(x.getRequestURI().getPath()); x.sendResponseHeaders(b == null ? 404 : 200, b == null ? -1 : b.length); if (b != null) x.getResponseBody().write(b); x.close(); });
        s.start();
        Updates u = new Updates(RuntimeEnvironment.getApplication()) {
            @Override java.net.HttpURLConnection open(String url) throws java.io.IOException { return (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + s.getAddress().getPort() + new java.net.URL(url).getPath()).openConnection(java.net.Proxy.NO_PROXY); }
            @Override void startInstall(byte[] apk) { installed.add(apk); }
        };
        setUpdates(u); return u;
    }
    void setUpdates(Updates u) throws Exception { java.lang.reflect.Field f = Updates.class.getDeclaredField("instance"); f.setAccessible(true); f.set(null, u); }
    View waitFor(String s) throws Exception {
        for (int i = 0; i < 300; i++) { idle(20); View v = find(latest().getWindow().getDecorView(), s); if (v != null) return v; Thread.sleep(50); }
        fail("never showed: " + s); return null;
    }
    void scrollTo(String s) {
        View v = find(latest().getWindow().getDecorView(), s), p = v; int y = 0;
        while (!(p instanceof android.widget.ScrollView)) { y += p.getTop(); p = (View) p.getParent(); }
        p.scrollTo(0, y);
    }
    static byte[] manifest(int code, byte[] apk, int size) { return ("{\"app\":{\"version\":\"9.9\",\"code\":" + code + ",\"url\":\"https://x/a.apk\",\"sha256\":\"" + Updates.sha256(apk) + "\",\"size\":" + size + "}}").getBytes(); }
    static final String M = "/stavragi/ATOTO-S8-Radio-App/main/updates.json";

    @Test public void updatesFromGitHub() throws Exception {
        Map<String, byte[]> files = new java.util.concurrent.ConcurrentHashMap<>(); List<byte[]> installed = Collections.synchronizedList(new ArrayList<>());
        fakeGitHub(files, installed); byte[] apk = new byte[200000]; new Random(1).nextBytes(apk);
        open(); tap("Επιλογές");
        waitFor("Το GitHub δεν έστειλε"); // nothing there yet
        files.put(M, manifest(1, apk, apk.length)); waitFor("Ξανά").performClick(); waitFor("Έχεις την τελευταία");
        files.put(M, manifest(99, apk, apk.length)); waitFor("Έλεγχος ξανά").performClick(); waitFor("Υπάρχει η έκδοση 9.9");
        org.robolectric.shadows.ShadowPackageManager pm = Shadows.shadowOf(a.getPackageManager());
        pm.setCanRequestPackageInstalls(false); waitFor("Εγκατάσταση").performClick(); waitFor("Το Android χρειάζεται"); scrollTo("Ενημερώσεις"); shot(latest().getWindow().getDecorView(), "upd_permission");
        waitFor("Άδεια").performClick(); assertEquals("android.settings.MANAGE_UNKNOWN_APP_SOURCES", Shadows.shadowOf(a).getNextStartedActivity().getAction());
        pm.setCanRequestPackageInstalls(true);
        files.put("/a.apk", new byte[apk.length]); waitFor("Εγκατάσταση").performClick(); waitFor("Η ενημέρωση δεν εγκαταστάθηκε: Η λήψη αλλοιώθηκε"); assertEquals(0, installed.size());
        files.put("/a.apk", apk); waitFor("Ξανά").performClick(); waitFor("Το Android ζητά"); assertArrayEquals(apk, installed.get(0));
        // the driver cancels Android's question
        new InstallReceiver().onReceive(a, new android.content.Intent().putExtra("android.content.pm.extra.STATUS", 3)); waitFor("Υπάρχει η έκδοση 9.9");
    }

    @Test public void installerSessionIsCommitted() throws Exception {
        setUpdates(null); Updates.get(RuntimeEnvironment.getApplication()).startInstall(new byte[]{1, 2, 3});
        android.content.Intent q = new android.content.Intent("confirm");
        new InstallReceiver().onReceive(RuntimeEnvironment.getApplication(), new android.content.Intent().putExtra("android.content.pm.extra.STATUS", -1).putExtra(android.content.Intent.EXTRA_INTENT, q));
        assertEquals("confirm", Shadows.shadowOf(RuntimeEnvironment.getApplication()).getNextStartedActivity().getAction());
        assertEquals(Updates.Install.INSTALLING, Updates.get(null).install);
    }

    @Test public void badManifestsAreRefused() throws Exception {
        String h = Updates.sha256(new byte[1]), ok = "{\"app\":{\"version\":\"1\",\"code\":5,\"url\":\"https://x/a\",\"sha256\":\"" + h + "\",\"size\":9}}";
        assertNotNull(Updates.parse(ok)); assertNull(Updates.parse("{}"));
        for (String[] r : new String[][]{{"https:", "http:"}, {h, "abc"}, {":9}", ":0}"}, {":9}", ":99999999}"}, {":5,", ":0,"}}) assertNull(r[1], Updates.parse(ok.replace(r[0], r[1])));
    }

    /** Only with -Dlive=true: the real updates.json and APK on GitHub. */
    @Test public void liveGitHub() throws Exception {
        org.junit.Assume.assumeTrue(Boolean.getBoolean("live"));
        final List<byte[]> installed = Collections.synchronizedList(new ArrayList<>());
        Updates u = new Updates(RuntimeEnvironment.getApplication()) { @Override void startInstall(byte[] apk) { installed.add(apk); } };
        setUpdates(u); open(); tap("Επιλογές"); waitFor("Έχεις την τελευταία"); scrollTo("Ενημερώσεις"); shot(latest().getWindow().getDecorView(), "upd_live");
        java.lang.reflect.Field f = Updates.class.getDeclaredField("code"); f.setAccessible(true); f.setInt(u, 1); // as if an older app
        Shadows.shadowOf(a.getPackageManager()).setCanRequestPackageInstalls(true);
        waitFor("Έλεγχος ξανά").performClick(); waitFor("Εγκατάσταση").performClick(); waitFor("Το Android ζητά");
        assertEquals(u.latest.sha256, Updates.sha256(installed.get(0)));
    }

    @Test public void missingServiceIsReported() throws Exception {
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).declareComponentUnbindable(new ComponentName("com.syu.ms", "app.ToolkitService"));
        open(); idle(3500); find("Δεν βρέθηκε η υπηρεσία");
        tap("ΜΕΝΤΑ"); // must not crash
    }

    @Test @Config(sdk = 29, qualifiers = "w1280dp-h720dp-land-mdpi") public void hd() throws Exception {
        open(); radio.push(0, 65536); radio.push(1, 10130); idle(50); Stations st = (Stations) get("stations"); st.at(5).name = "ΕΛΛΗΝΙΚΟΣ FM ΑΘΗΝΑ"; for (Stations.Station s : st.list) ((Logos) get("logos")).use(s, null, true); shot("hd");
    }

    @Test public void stationsMath() {
        assertEquals("100.35", Stations.format(10035)); assertEquals("88.0", Stations.format(8800));
        Stations s = new Stations(RuntimeEnvironment.getApplication().getSharedPreferences("x", 0));
        assertEquals(6, s.freeSlot()); s.put(0, new Stations.Station("", 9000)); assertEquals(6, s.list.size()); assertEquals(9000, s.at(0).freq);
    }

    // The cases of LogoTextTest.kt
    static LogoText.Entry e(String src, String n) { return new LogoText.Entry(src, n); }
    static List<String> names(List<LogoText.Entry> l) { List<String> r = new ArrayList<>(); for (LogoText.Entry x : l) r.add(x.name); return r; }
    @Test public void logoText() {
        assertEquals("rythmos 94 9", LogoText.normalize("Ρυθμός 94,9"));
        for (String s : new String[]{"rythmos 94.9", "ρυθμός 94,9", "rythmos-949-athens", "radio 94.90"}) assertTrue(s, LogoText.frequency(9490).matcher(s).find());
        for (String s : new String[]{"rythmos 94.6", "1949 fm", "94.95", "194.9"}) assertFalse(s, LogoText.frequency(9490).matcher(s).find());
        assertTrue(LogoText.frequency(10200).matcher("102 fm").find()); assertFalse(LogoText.frequency(10200).matcher("sfera 102.2").find());
        String B = LogoText.RADIO_BROWSER;
        assertEquals(Arrays.asList("Rythmos 949 Athens", "Rythmos 94.6", "Gemini 949"), names(LogoText.rank(Arrays.asList(
                e(B, "Rythmos 94.6"), e(B, "Gemini 949"), e(LogoText.E_RADIO, "Rythmos 949 Athens"), e(B, "Sfera 102.2")), "ΡΥΘΜΟΣ", 9490, false)));
        LogoText.Entry far = e(B, "Hallo Kids Radio"); far.local = false;
        assertEquals(Arrays.asList("Kids Radio", "Hallo Kids Radio"), names(LogoText.rank(Arrays.asList(e(B, "Alpha 88.6"), far, e(B, "Kids Radio")), "Kids Radio", 8860, true)));
        LogoText.Entry w = e(LogoText.WIKIDATA, "102 FM"); w.freqs = Arrays.asList(10090);
        assertEquals(0, LogoText.score(w, "", 10200)); assertEquals(3, LogoText.score(w, "", 10090));
        List<LogoText.Entry> s = LogoText.parseERadioSitemap("<url><loc>https://www.e-radio.gr/Rythmos-949-Athens-i215/live</loc></url><loc>https://www.e-radio.gr/1055-xtreme-Internet-Radio-i1266/live</loc>");
        assertEquals(Arrays.asList("Rythmos 949 Athens"), names(s));
        assertEquals("https://cdn.e-radio.gr/logos/gr/500/r.png", LogoText.eRadioLogo("<link rel=\"preload\" as=\"image\" href=\"https://cdn.e-radio.gr/logos/gr/500/r.png\">"));
        s = LogoText.parseLive24Area("<li class=\"stationblock x\"><a class=\"name\" href=\"/r\">929 Kiss&nbsp;92.9</a><a href=\"/stationinfo.jsp?sid=1300\">i</a></li>");
        assertEquals("929 Kiss 92.9", s.get(0).name); assertEquals("https://live24.gr/stationinfo.jsp?sid=1300", s.get(0).pageUrl);
        assertEquals("https://resources.live24.gr/resources/images/stations/95ca20a5-1400.png", LogoText.live24Logo(
                "url(https://resources.live24.gr/resources/images/stations/mini-0f50.png) src=\"https://resources.live24.gr/resources/images/stations/95ca20a5-1400.png\""));
        assertEquals(Arrays.asList("https://sfera.gr/touch.png", "https://sfera.gr/big.webp", "https://sfera.gr/small.png", "https://sfera.gr/banner.jpg"),
                LogoText.websiteIcons("<link rel=\"icon\" href=\"/small.png\" sizes=\"32x32\" /><link rel=\"icon\" href=\"https://sfera.gr/big.webp\" sizes=\"192x192\" /><meta property=\"og:image\" content=\"/banner.jpg\" /><meta property=\"og:image:width\" content=\"1200\" /><link rel=\"apple-touch-icon\" href=\"/touch.png\" />", "https://sfera.gr/"));
    }
}
