package gr.s8.radio;

import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The driver's own stations, in the slots of the preset grid. Frequencies are MHz x 100, as the tuner reports them. */
final class Stations {
    static final int MIN = 8750, MAX = 10800, SLOTS = 12;

    static final class Station {
        /** Empty: the tile shows only the frequency. */
        String name;
        int slot;
        int freq;
        /** File name in filesDir/logos, or empty. */
        String logo = "";
        /** The online search for a logo is finished, or the driver chose one. */
        boolean searched;
        boolean searching;
        Station(String name, int freq) { this.name = name; this.freq = freq; }
    }

    private final SharedPreferences prefs;
    final List<Station> list = new ArrayList<Station>();

    Stations(SharedPreferences p) {
        prefs = p;
        String saved = p.getString("stations", null);
        if (saved == null) {
            add("ΜΕΝΤΑ", 8800);
            add("ΡΥΘΜΟΣ", 9490);
            add("ΣΦΑΙΡΑ", 10220);
            add("RED FM", 9630);
            add("ΔΙΕΣΗ", 10130);
            add("EASY FM", 9720);
            return;
        }
        try {
            JSONArray a = new JSONArray(saved);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Station s = new Station(o.getString("n"), o.getInt("f"));
                s.logo = o.optString("l");
                s.searched = o.optBoolean("s");
                put(o.optInt("p", i), s);
            }
        } catch (JSONException e) {
            list.clear();
        }
    }

    private void add(String n, int f) { put(list.size(), new Station(n, f)); }

    void save() {
        JSONArray a = new JSONArray();
        try {
            for (Station s : list) a.put(new JSONObject().put("n", s.name).put("f", s.freq)
                    .put("l", s.logo).put("s", s.searched).put("p", s.slot));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        prefs.edit().putString("stations", a.toString()).apply();
    }

    int indexOf(int freq) {
        for (int i = 0; i < list.size(); i++) if (list.get(i).freq == freq) return i;
        return -1;
    }

    Station at(int slot) {
        for (Station s : list) if (s.slot == slot) return s;
        return null;
    }

    /** Puts a station in a slot, replacing what was there. */
    void put(int slot, Station s) {
        list.remove(at(slot));
        s.slot = slot;
        list.add(s);
    }

    int freeSlot() {
        for (int i = 0; i < SLOTS; i++) if (at(i) == null) return i;
        return -1;
    }

    static boolean valid(int f) { return f >= MIN && f <= MAX; }

    /** "88.0", but "88.05" when the second decimal matters. */
    static String format(int f) {
        return f % 10 == 0 ? String.format(Locale.US, "%d.%d", f / 100, f % 100 / 10)
                : String.format(Locale.US, "%d.%02d", f / 100, f % 100);
    }
}
