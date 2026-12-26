package gr.s8.radio;

import java.net.MalformedURLException;
import java.net.URL;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Matching station names and frequencies against online directories.
 * Ported from LogoText.kt in stavragi/TEF6686-Android-FM-Radio. Frequencies here are MHz x 100.
 */
final class LogoText {
    static final String E_RADIO = "e-radio.gr", LIVE24 = "live24.gr", WIKIDATA = "Wikidata",
            RADIO_BROWSER = "Radio Browser", WEBSITE = "Ιστοσελίδα";
    /** Best source first, for equally good matches. */
    private static final List<String> SOURCES = Arrays.asList(E_RADIO, LIVE24, WIKIDATA, RADIO_BROWSER, WEBSITE);

    static final class Entry {
        final String source, name;
        List<Integer> freqs = Collections.emptyList(); // stated by the directory; empty = maybe in the name
        String logoUrl, pageUrl, homepage;
        int popularity;
        boolean local = true;
        Entry(String source, String name) { this.source = source; this.name = name; }
    }

    private static final String GREEK = "αβγδεζηθικλμνξοπρσςτυφχψω";
    private static final String[] LATIN = {"a", "v", "g", "d", "e", "z", "i", "th", "i", "k", "l", "m", "n", "x",
            "o", "p", "r", "s", "s", "t", "y", "f", "ch", "ps", "o"};
    private static final Set<String> GENERIC = new HashSet<String>(Arrays.asList(
            "fm", "radio", "radiofonos", "the", "live", "online", "web", "stereo", "hellas"));

    private static final Pattern LOC = Pattern.compile("<loc>([^<]+)</loc>");
    private static final Pattern ERADIO_NAME = Pattern.compile("e-radio\\.gr/([^/?#]+)-i\\d+(?:/|$)");
    private static final Pattern ERADIO_LOGO = Pattern.compile("\"logo\"\\s*:\\s*\"(https://cdn\\.e-radio\\.gr/logos/[^\"]+)\"");
    private static final Pattern ERADIO_PRELOAD = Pattern.compile("<link[^>]+as=\"image\"[^>]+href=\"(https://cdn\\.e-radio\\.gr/logos/[^\"]+)\"");
    private static final Pattern LIVE24_NAME = Pattern.compile("class=\"name\"[^>]*>([^<]*)<");
    private static final Pattern LIVE24_SID = Pattern.compile("stationinfo\\.jsp\\?sid=(\\d+)");
    private static final Pattern LIVE24_LOGO = Pattern.compile(
            "(?:https?:)?(//resources\\.live24\\.gr/resources/images/stations/(?!mini-)[0-9a-fA-F-]+\\.(?:png|jpe?g|gif|webp))");
    private static final Pattern TAG = Pattern.compile("<(?:link|meta)\\b[^>]*>", Pattern.CASE_INSENSITIVE);

    private LogoText() {}

    /** Lower-case Latin letters and digits, single spaces; Greek transliterated, accents dropped. */
    static String normalize(String text) {
        String plain = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{Mn}+", "");
        StringBuilder out = new StringBuilder();
        for (char c : plain.toCharArray()) {
            int g = GREEK.indexOf(c);
            if (g >= 0) out.append(LATIN[g]);
            else out.append(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' ? c : ' ');
        }
        return out.toString().trim().replaceAll("\\s+", " ");
    }

    /** 94.9 written as "94.9", "94,9", "949" or "94.90"; 102.0 also as "102". Never as part of another number. */
    static Pattern frequency(int f) {
        int mhz = f / 100, part = f % 100;
        String dec = part == 0 ? "(?:[.,]?0)?" : part % 10 == 0 ? "[.,]?" + part / 10 + "0?"
                : String.format(Locale.US, "[.,]?%02d", part);
        return Pattern.compile("(?<![0-9.,])" + mhz + dec + "(?![0-9]|[.,][0-9])");
    }

    static List<String> keyWords(String name) {
        List<String> r = new ArrayList<String>();
        for (String w : normalize(name).split(" "))
            if (w.length() >= 3 && !GENERIC.contains(w) && !w.matches("\\d+")) r.add(w);
        return r;
    }

    /** 3 for the frequency, 4 for the name, 0 for no match. */
    static int score(Entry e, String stationName, int freq) {
        boolean freqMatch = false;
        if (e.freqs.isEmpty()) freqMatch = frequency(freq).matcher(e.name.toLowerCase(Locale.ROOT)).find();
        else for (int f : e.freqs) freqMatch |= Math.abs(f - freq) <= 5;
        String name = normalize(e.name);
        List<String> words = Arrays.asList(name.split(" ")), keys = keyWords(stationName);
        StringBuilder compact = new StringBuilder();
        boolean nameMatch = false;
        for (String k : keys) {
            nameMatch |= words.contains(k);
            compact.append(k);
        }
        nameMatch |= compact.length() >= 4 && name.replace(" ", "").contains(compact);
        return (freqMatch ? 3 : 0) + (nameMatch ? 4 : 0);
    }

    static List<Entry> rank(List<Entry> all, final String name, final int freq, boolean nameRequired) {
        final java.util.IdentityHashMap<Entry, Integer> scores = new java.util.IdentityHashMap<Entry, Integer>();
        List<Entry> r = new ArrayList<Entry>();
        for (Entry e : all) {
            int s = score(e, name, freq);
            if (s < (nameRequired ? 4 : 1)) continue;
            scores.put(e, s);
            r.add(e);
        }
        Collections.sort(r, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                int c = scores.get(b).compareTo(scores.get(a));
                if (c == 0) c = Boolean.compare(b.local, a.local);
                if (c == 0) c = Integer.compare(SOURCES.indexOf(a.source), SOURCES.indexOf(b.source));
                return c != 0 ? c : Integer.compare(b.popularity, a.popularity);
            }
        });
        return r;
    }

    private static String first(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : null;
    }

    /** Station pages in the e-radio.gr sitemap, without internet-only stations. */
    static List<Entry> parseERadioSitemap(String xml) {
        List<Entry> r = new ArrayList<Entry>();
        Set<String> seen = new HashSet<String>();
        Matcher m = LOC.matcher(xml);
        while (m.find()) {
            String url = m.group(1).trim(), slug = first(ERADIO_NAME, url);
            if (slug == null || !seen.add(url)) continue;
            String name = slug.replace('-', ' ').trim();
            if (name.isEmpty() || name.toLowerCase(Locale.ROOT).contains("internet radio")) continue;
            Entry e = new Entry(E_RADIO, name);
            e.pageUrl = url;
            r.add(e);
        }
        return r;
    }

    static String eRadioLogo(String html) {
        String s = first(ERADIO_LOGO, html);
        return s != null ? s : first(ERADIO_PRELOAD, html);
    }

    static List<Entry> parseLive24Area(String html) {
        List<Entry> r = new ArrayList<Entry>();
        String[] blocks = html.split("<li class=\"stationblock");
        for (int i = 1; i < blocks.length; i++) {
            String name = first(LIVE24_NAME, blocks[i]), sid = first(LIVE24_SID, blocks[i]);
            if (name == null || sid == null || decode(name).trim().isEmpty()) continue;
            Entry e = new Entry(LIVE24, decode(name).trim());
            e.pageUrl = "https://live24.gr/stationinfo.jsp?sid=" + sid;
            r.add(e);
        }
        return r;
    }

    static String live24Logo(String html) {
        String s = first(LIVE24_LOGO, html);
        return s == null ? null : "https:" + s;
    }

    /** Icons a website declares: apple-touch-icon, then the largest icon, then og:image. */
    static List<String> websiteIcons(String html, String page) {
        List<String> touch = new ArrayList<String>(), og = new ArrayList<String>();
        List<Object[]> icons = new ArrayList<Object[]>();
        Matcher m = TAG.matcher(html);
        while (m.find()) {
            String tag = m.group(), low = tag.toLowerCase(Locale.ROOT);
            if (low.startsWith("<link")) {
                String rel = attr(tag, "rel"), href = attr(tag, "href");
                if (rel == null || href == null) continue;
                rel = rel.toLowerCase(Locale.ROOT);
                if (rel.contains("apple-touch-icon")) touch.add(href);
                else if (Arrays.asList(rel.split(" ")).contains("icon")) {
                    String sizes = attr(tag, "sizes");
                    String w = sizes == null ? "" : sizes.split("x")[0];
                    icons.add(new Object[]{w.matches("\\d{1,5}") ? Integer.parseInt(w) : 0, href});
                }
            } else if (low.contains("og:image") && !low.contains("og:image:")) {
                String c = attr(tag, "content");
                if (c != null) og.add(c);
            }
        }
        Collections.sort(icons, new Comparator<Object[]>() {
            @Override public int compare(Object[] a, Object[] b) { return ((Integer) b[0]).compareTo((Integer) a[0]); }
        });
        for (Object[] i : icons) touch.add((String) i[1]);
        touch.addAll(og);
        Set<String> r = new LinkedHashSet<String>();
        for (String h : touch) {
            try {
                r.add(new URL(new URL(page), decode(h).trim()).toString());
            } catch (MalformedURLException ignored) {
                // a broken link on their page
            }
        }
        return new ArrayList<String>(r);
    }

    private static String attr(String tag, String name) {
        Matcher m = Pattern.compile("\\s" + name + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", Pattern.CASE_INSENSITIVE).matcher(tag);
        return !m.find() ? null : m.group(1) != null ? m.group(1) : m.group(2);
    }

    private static String decode(String s) {
        return s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">");
    }
}
