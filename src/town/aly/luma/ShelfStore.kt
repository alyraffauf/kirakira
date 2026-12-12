package town.aly.luma

import android.content.SharedPreferences
import java.util.*
import org.json.*

object ShelfStore {
    private const val KEY = "shelf.v1"

    @JvmStatic
    fun read(prefs: SharedPreferences): Shelf {
        val result = Shelf()
        val raw = prefs.getString(KEY, null)
        if (raw == null) return result
        try {
            val store = JSONObject(raw)
            val names = store.getJSONObject("names")
            for (id in names.keys()) {
                result.names.put(id, names.getString(id))
            }
            readMap(store.optJSONObject("covers"), result.covers)
            readMap(store.optJSONObject("banners"), result.banners)
            val rows = store.getJSONObject("rows")
            for (id in rows.keys()) {
                result.order(id)
                val keys = rows.getJSONArray(id)
                for (j in 0 until keys.length()) {
                    result.add(id, keys.getString(j))
                }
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

    @JvmStatic
    fun save(prefs: SharedPreferences, shelf: Shelf) {
        val state =
            JSONObject(
                mapOf(
                    "names" to shelf.names,
                    "rows" to shelf.rows,
                    "covers" to shelf.covers,
                    "banners" to shelf.banners,
                )
            )
        prefs.edit().putString(KEY, state.toString()).apply()
    }
}
