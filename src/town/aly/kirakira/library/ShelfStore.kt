package town.aly.kirakira

import android.content.SharedPreferences
import org.json.*

object ShelfStore {
    private const val KEY = "shelf.v1"

    @Volatile var lastCorruptBackup: Boolean = false

    // Keep the v1 names for the built-in rows. A colon cannot occur in an ES-DE system ID.
    private fun decodeRow(name: String) =
        when (name) {
            "systems" -> Shelf.HOME
            "tray" -> Shelf.TRAY
            "system:systems", "system:tray" -> name.substringAfter(':')
            else -> name
        }

    private fun encodeRow(id: String) =
        when (id) {
            Shelf.HOME -> "systems"
            Shelf.TRAY -> "tray"
            "systems", "tray" -> "system:$id"
            else -> id
        }

    fun read(prefs: SharedPreferences): Shelf {
        lastCorruptBackup = false
        val raw =
            try {
                prefs.getString(KEY, null)
            } catch (_: ClassCastException) {
                return Shelf()
            }
        if (raw == null) return Shelf()
        return try {
            decode(JSONObject(raw))
        } catch (_: JSONException) {
            prefs.edit().putString(KEY + ".backup", raw).apply()
            lastCorruptBackup = true
            Shelf()
        }
    }

    internal fun decode(store: JSONObject): Shelf {
        val result = Shelf()
        readMap(store.getJSONObject("names"), result.names)
        if (store.has("covers")) readMap(store.getJSONObject("covers"), result.covers)
        if (store.has("banners")) readMap(store.getJSONObject("banners"), result.banners)
        if (!store.isNull("legacyPins")) {
            result.legacyPins = strings(store.getJSONArray("legacyPins")).toSet()
        }
        val rows = store.getJSONObject("rows")
        for (name in rows.keys()) {
            result.restoreOrder(decodeRow(name), strings(rows.getJSONArray(name)).asSequence())
        }
        return result
    }

    private fun strings(array: JSONArray) = List(array.length()) {
        array.opt(it) as? String ?: throw JSONException("Non-string shelf entry")
    }

    private fun readMap(source: JSONObject, target: MutableMap<String, String>) {
        for (key in source.keys()) {
            val value = source.opt(key)
            if (value !is String) throw JSONException("Non-string map value")
            target.put(key, value)
        }
    }

    fun save(prefs: SharedPreferences, shelf: Shelf) {
        val state =
            JSONObject(
                mapOf(
                    "names" to shelf.names,
                    "legacyPins" to shelf.legacyPins,
                    "rows" to shelf.rows.mapKeys { (id, _) -> encodeRow(id) },
                    "covers" to shelf.covers,
                    "banners" to shelf.banners,
                )
            )
        prefs.edit().putString(KEY, state.toString()).apply()
    }
}
