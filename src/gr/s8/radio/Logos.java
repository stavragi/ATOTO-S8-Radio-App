package gr.s8.radio;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.icu.util.TimeZone;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.telephony.TelephonyManager;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Station logos: found online, picked from a file, or a drawn frequency badge. Ported from StationLogos.kt. */
final class Logos {
    static final int SIZE = 256;
    /** In place of a file name: the frequency badge, drawn in the colours of the theme in use. */
    static final String BADGE = "badge";
    private static final int MIN_SIZE = 48, MAX_MATCHES = 8, MAX_CANDIDATES = 8;

    static final class Candidate {
        final byte[] png; // null: the frequency badge
        final String source;
        Candidate(byte[] png, String source) { this.png = png; this.source = source; }
    }

    interface Found { void onFound(List<Candidate> list); }

    private final Context context;
    private final Stations stations;
    private final Runnable changed;
    private final File dir;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService dialogIo = Executors.newSingleThreadExecutor(); // a search on screen never waits for the automatic ones
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<String, Bitmap> memory = new HashMap<String, Bitmap>();
    private volatile boolean closed;

    Logos(Context c, Stations s, Runnable changed) {
        context = c.getApplicationContext();
        stations = s;
        this.changed = changed;
        dir = new File(context.getFilesDir(), "logos");
    }

    void close() {
        closed = true;
        io.shutdownNow();
        dialogIo.shutdownNow();
    }

    /** The station's logo, or null when it has none. */
    Bitmap get(Stations.Station s) {
        if (s.logo.isEmpty()) return null;
        if (s.logo.equals(BADGE)) return badge(s.freq);
        Bitmap b = memory.get(s.logo);
        if (b == null) {
            b = BitmapFactory.decodeFile(new File(dir, s.logo).getPath());
            if (b != null) memory.put(s.logo, b = visible(b));
        }
        return b;
    }

    void themeChanged() { memory.clear(); }

    /** White see-through logos would vanish on the light theme: put them on a dark plate. */
    static Bitmap visible(Bitmap b) {
        return !Ui.dark && b.hasAlpha() && brightness(b) > .75 ? plate(b, 0xFF23262C) : b;
    }

    private static Bitmap plate(Bitmap b, int color) {
        int m = Math.max(b.getWidth(), b.getHeight()) / 12;
        Bitmap w = Bitmap.createBitmap(b.getWidth() + 2 * m, b.getHeight() + 2 * m, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(w);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        c.drawRoundRect(0, 0, w.getWidth(), w.getHeight(), m * 1.5f, m * 1.5f, p);
        c.drawBitmap(b, m, m, null);
        return w;
    }

    /** Quietly gives every station that was never searched its best logo, or the badge when there is none. */
    void autoFind() {
        for (final Stations.Station s : new ArrayList<Stations.Station>(stations.list)) {
            if (s.searched || s.searching) continue;
            s.searching = true;
            final int freq = s.freq;
            final String name = s.name;
            io.execute(new Runnable() {
                @Override public void run() {
                    LogoDirectory d = new LogoDirectory(new File(context.getCacheDir(), "logo-lists"));
                    List<Candidate> c = find(d, name, freq, false, true);
                    final boolean done = d.reached; // offline: try again next time the app opens
                    final byte[] png = c.isEmpty() ? null : c.get(0).png;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            s.searching = false;
                            if (closed || s.searched || s.freq != freq || !s.name.equals(name)) return;
                            if (!s.logo.isEmpty() && !done) return;
                            use(s, png, done);
                        }
                    });
                }
            });
        }
    }

    /** All logos for the dialog; a typed name must match, the frequency then only orders the results. */
    void search(final String name, final int freq, final boolean typed, final Found result) {
        dialogIo.execute(new Runnable() {
            @Override public void run() {
                final List<Candidate> c = find(new LogoDirectory(new File(context.getCacheDir(), "logo-lists")), name, freq, typed, false);
                ui.post(new Runnable() {
                    @Override public void run() { if (!closed) result.onFound(c); }
                });
            }
        });
    }

    /** Stores the image for the station; null = the frequency badge. Main thread. */
    void use(Stations.Station s, byte[] png, boolean searched) {
        if (!stations.list.contains(s)) return;
        String file = png == null ? BADGE : UUID.randomUUID() + ".png";
        try {
            if (png != null) LogoDirectory.write(new File(dir, file), png);
        } catch (IOException e) {
            return; // disk full: keep what was there
        }
        s.logo = file;
        s.searched = searched;
        stations.save();
        removeUnused();
        changed.run();
    }

    void remove(Stations.Station s) {
        s.logo = "";
        s.searched = true;
        stations.save();
        removeUnused();
        changed.run();
    }

    boolean useFile(Stations.Station s, Uri uri) {
        try {
            InputStream in = context.getContentResolver().openInputStream(uri);
            byte[] png = in == null ? null : prepare(LogoDirectory.read(in, 16 << 20));
            if (png == null) return false;
            use(s, png, true);
            return true;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    void removeUnused() {
        Set<String> used = new HashSet<String>();
        for (Stations.Station s : stations.list) used.add(s.logo);
        memory.keySet().retainAll(used);
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) if (!used.contains(f.getName())) f.delete();
    }

    private List<Candidate> find(LogoDirectory d, String name, int freq, boolean typed, boolean firstOnly) {
        List<Candidate> found = new ArrayList<Candidate>();
        List<LogoText.Entry> ranked = LogoText.rank(d.stations(country(), name, typed), name, freq, typed);
        Set<String> seen = new HashSet<String>();
        for (LogoText.Entry e : ranked.subList(0, Math.min(MAX_MATCHES, ranked.size()))) {
            for (String[] link : links(d, e)) {
                if (closed) return found;
                String url = link[0].toLowerCase(Locale.ROOT);
                if (!seen.add(url) || url.contains("ui-avatars.com") || url.contains("nologo")) continue;
                try {
                    byte[] png = prepare(d.fetch(link[0], 4 << 20));
                    if (png == null) continue;
                    found.add(new Candidate(png, link[1]));
                    if (firstOnly || found.size() >= MAX_CANDIDATES) return found;
                } catch (IOException ignored) {
                    // dead link: try the next one
                }
            }
        }
        return found;
    }

    private static List<String[]> links(LogoDirectory d, LogoText.Entry e) {
        List<String[]> r = new ArrayList<String[]>();
        if (e.logoUrl != null) r.add(new String[]{e.logoUrl, e.source});
        if (e.pageUrl != null) {
            String html = page(d, e.pageUrl);
            String logo = e.source.equals(LogoText.E_RADIO) ? LogoText.eRadioLogo(html) : LogoText.live24Logo(html);
            if (logo != null) r.add(new String[]{logo, e.source});
        }
        if (e.homepage != null) {
            List<String> icons = LogoText.websiteIcons(page(d, e.homepage), e.homepage);
            for (String i : icons.subList(0, Math.min(2, icons.size()))) r.add(new String[]{i, LogoText.WEBSITE});
        }
        return r;
    }

    private static String page(LogoDirectory d, String url) {
        try {
            return d.text(url, 2 << 20);
        } catch (IOException e) {
            return "";
        }
    }

    /** Checks and shrinks an image to PNG; dark see-through logos get a white background. Null if unusable. */
    static byte[] prepare(byte[] bytes) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        if (o.outWidth < MIN_SIZE || o.outHeight < MIN_SIZE) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (Math.min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= SIZE) o.inSampleSize *= 2;
        Bitmap b = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        if (b == null) return null;
        float k = Math.min(1f, (float) SIZE / Math.max(b.getWidth(), b.getHeight()));
        if (k < 1) b = Bitmap.createScaledBitmap(b, Math.max(1, (int) (b.getWidth() * k)), Math.max(1, (int) (b.getHeight() * k)), true);
        if (b.hasAlpha() && brightness(b) < .35) {
            Bitmap w = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(w);
            c.drawColor(Color.WHITE);
            c.drawBitmap(b, 0, 0, null);
            b = w;
        }
        return png(b);
    }

    /** 0 to 1, of the parts that are not see-through. */
    private static double brightness(Bitmap b) {
        int[] px = new int[b.getWidth() * b.getHeight()];
        b.getPixels(px, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
        double sum = 0;
        int n = 0;
        for (int i = 0; i < px.length; i += Math.max(1, px.length / 4096)) {
            int p = px[i];
            if (Color.alpha(p) <= 128) continue;
            sum += (.299 * Color.red(p) + .587 * Color.green(p) + .114 * Color.blue(p)) / 255;
            n++;
        }
        return n > 0 ? sum / n : .5;
    }

    /** Generic logo: the frequency in a ring. */
    static Bitmap badge(int freq) {
        Bitmap b = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(SIZE * .045f);
        p.setColor(Ui.ACCENT);
        c.drawCircle(SIZE / 2f, SIZE / 2f, SIZE / 2f - p.getStrokeWidth(), p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.TEXT);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Ui.BOLD);
        p.setTextSize(SIZE * .36f);
        String f = Stations.format(freq);
        float w = p.measureText(f), max = SIZE * .72f;
        if (w > max) p.setTextSize(p.getTextSize() * max / w);
        c.drawText(f, SIZE / 2f, SIZE * .56f, p);
        p.setColor(Ui.MUTED);
        p.setTextSize(SIZE * .14f);
        c.drawText("FM", SIZE / 2f, SIZE * .75f, p);
        return b;
    }

    private static byte[] png(Bitmap b) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, o);
        return o.toByteArray();
    }

    /** SIM, mobile network, time zone (head units set it from GPS), then language. */
    private String country() {
        TelephonyManager t = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
        String[] phone = t == null ? new String[0] : new String[]{t.getSimCountryIso(), t.getNetworkCountryIso()};
        for (String c : phone) if (c != null && c.length() == 2) return c.toUpperCase(Locale.ROOT);
        try {
            String region = TimeZone.getRegion(java.util.TimeZone.getDefault().getID());
            if (region.length() == 2) return region;
        } catch (IllegalArgumentException ignored) {
            // custom "GMT+2" style zone
        }
        return Locale.getDefault().getCountry();
    }
}
