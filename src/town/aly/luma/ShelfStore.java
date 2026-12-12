package town.aly.luma;

import android.content.SharedPreferences;

import org.json.*;

import java.util.*;

final class ShelfStore {
    private static final String KEY = "shelf.v1";

    static Shelf read(SharedPreferences prefs) {
        Shelf result = new Shelf();
        String raw = prefs.getString(KEY, null);
        if (raw == null) return result;
        try {
            JSONObject store = new JSONObject(raw);
            JSONObject names = store.getJSONObject("names");
            for (Iterator<String> i = names.keys(); i.hasNext(); ) {
                String id = i.next();
                result.names.put(id, names.getString(id));
            }
            readMap(store.optJSONObject("covers"), result.covers);
            readMap(store.optJSONObject("banners"), result.banners);
            JSONObject rows = store.getJSONObject("rows");
            for (Iterator<String> i = rows.keys(); i.hasNext(); ) {
                String id = i.next();
                result.order(id); // Preserve a deliberately emptied tray.
                JSONArray keys = rows.getJSONArray(id);
                for (int j = 0; j < keys.length(); j++) result.add(id, keys.getString(j));
            }
        } catch (JSONException e) {
            prefs.edit().putString(KEY + ".backup", raw).apply();
            return new Shelf();
        }
        return result;
    }

    private static void readMap(JSONObject object, Map<String, String> target)
            throws JSONException {
        if (object == null) return;
        for (Iterator<String> i = object.keys(); i.hasNext(); ) {
            String key = i.next();
            target.put(key, object.getString(key));
        }
    }

    static void save(SharedPreferences prefs, Shelf shelf) {
        JSONObject state =
                new JSONObject(
                        Map.of(
                                "names",
                                shelf.names,
                                "rows",
                                shelf.rows,
                                "covers",
                                shelf.covers,
                                "banners",
                                shelf.banners));
        prefs.edit().putString(KEY, state.toString()).apply();
    }
}
