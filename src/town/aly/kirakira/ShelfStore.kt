package town.aly.kirakira

import android.content.SharedPreferences
import org.json.*

object ShelfStore {
    private const val KEY = "shelf.v1"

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
        val result = Shelf()
        val raw = prefs.getString(KEY, null)
        if (raw == null) return result
        try {
            val store = JSONObject(raw)
            readMap(store.getJSONObject("names"), result.names)
            readMap(store.optJSONObject("covers"), result.covers)
            readMap(store.optJSONObject("banners"), result.banners)
            val rows = store.getJSONObject("rows")
            for (name in rows.keys()) {
                val keys = rows.getJSONArray(name)
                val entries = (0 until keys.length()).asSequence().map(keys::getString)
                result.restoreOrder(decodeRow(name), entries)
            }
        } catch (e: JSONException) {
            prefs.edit().putString(KEY + ".backup", raw).apply()
            return Shelf()
        }
        return result
    }

    private fun readMap(source: JSONObject?, target: MutableMap<String, String>) {
        if (source == null) return
        for (key in source.keys()) {
            target.put(key, source.getString(key))
        }
    }

    fun save(prefs: SharedPreferences, shelf: Shelf) {
        val state =
            JSONObject(
                mapOf(
                    "names" to shelf.names,
                    "rows" to shelf.rows.mapKeys { (id, _) -> encodeRow(id) },
                    "covers" to shelf.covers,
                    "banners" to shelf.banners,
                )
            )
        prefs.edit().putString(KEY, state.toString()).apply()
    }
}
