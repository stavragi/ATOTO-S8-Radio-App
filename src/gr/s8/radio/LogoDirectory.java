package gr.s8.radio;

import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Station lists from e-radio.gr, live24.gr, Wikidata and Radio Browser, cached for a week.
 * Ported from LogoDirectory.kt. Blocking: background thread only.
 */
class LogoDirectory {
    private static final long CACHE_MS = 7L * 24 * 60 * 60 * 1000;
    private static final int LIST_MAX = 8 << 20, PAGE_MAX = 2 << 20;
    private static final String[] BROWSER_HOSTS =
            {"de1.api.radio-browser.info", "fi1.api.radio-browser.info", "de2.api.radio-browser.info"};
    /** live24.gr area pages (Athens, Thessaloniki, the regions). */
    private static final int[] LIVE24_AREAS = {1, 2, 4, 5, 6, 7, 9, 10, 11, 84, 94, 99};

    private interface Source { List<LogoText.Entry> load() throws IOException, JSONException; }

    private final File cache;
    /** True when at least one source answered in the last {@link #stations} call. */
    boolean reached;

    LogoDirectory(File cache) { this.cache = cache; }

    List<LogoText.Entry> stations(final String cc, final String name, boolean byName) {
        reached = false;
        List<LogoText.Entry> all = new ArrayList<LogoText.Entry>();
        if (cc.equals("GR") || cc.equals("CY")) safely(all, "e-radio", new Source() {
            @Override public List<LogoText.Entry> load() throws IOException {
                return LogoText.parseERadioSitemap(cached("eradio.xml", "https://www.e-radio.gr/sitemap/radios.asp", LIST_MAX));
            }
        });
        if (cc.equals("GR")) for (final int area : LIVE24_AREAS) safely(all, "live24 " + area, new Source() {
            @Override public List<LogoText.Entry> load() throws IOException {
                return LogoText.parseLive24Area(cached("live24-" + area + ".html", "https://live24.gr/radio.jsp?aid=" + area, PAGE_MAX));
            }
        });
        if (!cc.isEmpty()) {
            safely(all, "wikidata", new Source() {
                @Override public List<LogoText.Entry> load() throws IOException, JSONException { return wikidata(cc); }
            });
            safely(all, "radio-browser", new Source() {
                @Override public List<LogoText.Entry> load() throws IOException, JSONException {
                    return browser("countrycode=" + cc + "&hidebroken=true&limit=10000", "radiobrowser-" + cc + ".json", null);
                }
            });
        }
        if (byName || cc.isEmpty()) safely(all, "radio-browser name", new Source() {
            @Override public List<LogoText.Entry> load() throws IOException, JSONException {
                StringBuilder q = new StringBuilder();
                for (String w : LogoText.keyWords(name)) q.append(q.length() > 0 ? " " : "").append(w);
                if (q.length() == 0) return new ArrayList<LogoText.Entry>();
                return browser("name=" + URLEncoder.encode(q.toString(), "UTF-8") + "&hidebroken=true&limit=500", null, cc);
            }
        });
        return all;
    }

    private void safely(List<LogoText.Entry> all, String what, Source s) {
        try {
            all.addAll(s.load());
            reached = true;
        } catch (IOException | JSONException e) {
            Log.w("LogoDirectory", what + ": " + e); // that source just adds nothing this time
        }
    }

    private List<LogoText.Entry> browser(String query, String file, String localCountry) throws IOException, JSONException {
        String json = null;
        IOException last = null;
        for (String host : BROWSER_HOSTS) {
            try {
                String url = "https://" + host + "/json/stations/search?" + query;
                json = file != null ? cached(file, url, LIST_MAX) : text(url, LIST_MAX);
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (json == null) throw last;
        List<LogoText.Entry> r = new ArrayList<LogoText.Entry>();
        JSONArray a = new JSONArray(json);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null || o.optString("name").trim().isEmpty()) continue;
            LogoText.Entry e = new LogoText.Entry(LogoText.RADIO_BROWSER, o.optString("name").trim());
            e.logoUrl = http(o.optString("favicon"));
            e.homepage = http(o.optString("homepage"));
            e.popularity = o.optInt("clickcount");
            e.local = localCountry == null || localCountry.isEmpty() || localCountry.equalsIgnoreCase(o.optString("countrycode"));
            r.add(e);
        }
        return r;
    }

    private static String http(String s) { return s.trim().startsWith("http") ? s.trim() : null; }

    private List<LogoText.Entry> wikidata(String cc) throws IOException, JSONException {
        String sparql = "SELECT ?s ?sLabel ?logo ?freq ?site WHERE { ?c wdt:P297 \"" + cc + "\". "
                + "?s wdt:P17 ?c; wdt:P31/wdt:P279* wd:Q14350; wdt:P154 ?logo. "
                + "OPTIONAL { ?s wdt:P2144 ?freq } OPTIONAL { ?s wdt:P856 ?site } "
                + "SERVICE wikibase:label { bd:serviceParam wikibase:language \"en,mul," + Locale.getDefault().getLanguage() + "\". } }";
        JSONArray rows = new JSONObject(cached("wikidata-" + cc + ".json",
                "https://query.wikidata.org/sparql?format=json&query=" + URLEncoder.encode(sparql, "UTF-8"), LIST_MAX))
                .getJSONObject("results").getJSONArray("bindings");
        Map<String, LogoText.Entry> byId = new LinkedHashMap<String, LogoText.Entry>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.getJSONObject(i);
            String id = value(r, "s"), name = value(r, "sLabel"), logo = value(r, "logo");
            if (id.isEmpty() || name.isEmpty() || logo.isEmpty()) continue;
            LogoText.Entry e = byId.get(id);
            if (e == null) {
                byId.put(id, e = new LogoText.Entry(LogoText.WIKIDATA, name));
                e.freqs = new ArrayList<Integer>();
                e.logoUrl = logo + "?width=256"; // Commons makes a PNG thumbnail, also from SVG
            }
            if (e.homepage == null) e.homepage = http(value(r, "site"));
            int f = wikidataFreq(value(r, "freq"));
            if (f > 0) e.freqs.add(f);
        }
        return new ArrayList<LogoText.Entry>(byId.values());
    }

    private static String value(JSONObject row, String key) {
        JSONObject o = row.optJSONObject(key);
        return o == null ? "" : o.optString("value");
    }

    /** Wikidata mixes MHz, kHz and Hz. */
    private static int wikidataFreq(String s) {
        try {
            double v = Double.parseDouble(s);
            for (double unit : new double[]{1, 1e3, 1e6})
                if (v / unit >= 87 && v / unit <= 108.5) return (int) Math.round(v / unit * 100);
        } catch (NumberFormatException ignored) {
            // no frequency given
        }
        return 0;
    }

    /** From the cache when under a week old; an old copy beats nothing. */
    private String cached(String name, String url, int max) throws IOException {
        File f = new File(cache, name);
        long age = System.currentTimeMillis() - f.lastModified();
        if (f.isFile() && age >= 0 && age < CACHE_MS) return new String(read(new FileInputStream(f), LIST_MAX), "UTF-8");
        try {
            byte[] b = fetch(url, max);
            write(f, b);
            return new String(b, "UTF-8");
        } catch (IOException e) {
            if (f.isFile()) return new String(read(new FileInputStream(f), LIST_MAX), "UTF-8");
            throw e;
        }
    }

    static void write(File f, byte[] b) throws IOException {
        f.getParentFile().mkdirs();
        File tmp = new File(f.getPath() + ".tmp"); // never leave a half-written file under the real name
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(b);
        }
        if (!tmp.renameTo(f)) throw new IOException("rename " + f);
    }

    String text(String url, int max) throws IOException { return new String(fetch(url, max), "UTF-8"); }

    byte[] fetch(String url, int max) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url.replaceFirst("(?i)^http://", "https://")).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "FmRadioApp");
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            return read(c.getInputStream(), max);
        } finally {
            c.disconnect();
        }
    }

    static byte[] read(InputStream in, int max) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[32768];
            for (int n; (n = i.read(b)) >= 0; ) {
                out.write(b, 0, n);
                if (out.size() > max) throw new IOException("file too big");
            }
            return out.toByteArray();
        }
    }
}
