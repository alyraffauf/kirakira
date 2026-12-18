package town.aly.kirakira

import android.content.SharedPreferences
import java.io.InputStream
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Decode the complete backup before opening an editor. Unknown keys never reach launcher storage. */
internal class LauncherBackup private constructor(
    private val shelf: String?,
    private val values: Map<String, Any>,
) {
    fun restore(prefs: SharedPreferences) {
        val editor = prefs.edit()
        if (shelf != null) editor.putString("shelf.v1", shelf)
        for ((key, value) in values) {
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
            }
        }
        if (TileLayout.Density.LEGACY_PREF_KEY in values && TileLayout.Density.PREF_KEY !in values) {
            editor.remove(TileLayout.Density.PREF_KEY)
        }
        editor.apply()
        if (LibraryRoots.PREF_PRIMARY in values || LibraryRoots.PREF_EXTRA in values) {
            RomProvider.clearCache()
        }
    }

    companion object {
        private enum class Kind { BOOLEAN, STRING, INT, LONG }

        private fun kind(key: String): Kind? =
            when (key) {
                "swap", "swapAB", "singleScreen", "companion", "linkBrightness", CompanionLight.DIM,
                TileLayout.Density.LEGACY_PREF_KEY, NowPlaying.PREF_AUTO_CLOSE_PREVIOUS,
                NowPlaying.PREF_CLOSE_COMPANION_ON_QUIT, VideoSnap.PREF_ENABLED,
                AmbientParticles.PREF_ENABLED, Soundscape.PREF_SFX_ENABLED,
                Haptics.PREF_ENABLED, AmbientBgm.PREF_ENABLED -> Kind.BOOLEAN
                "appearance", "lightTheme", "darkTheme", "sortOrder", "homeFocus",
                ButtonStyle.PREF_KEY,
                LibraryRoots.PREF_PRIMARY, LibraryRoots.PREF_EXTRA, Screenshots.PREF_DIR,
                TileLayout.Density.PREF_KEY, ActivityLog.LOG_KEY,
                AmbientBgm.PREF_CUSTOM_PATH, AmbientBgm.PREF_CUSTOM_LABEL,
                AmbientBgm.PREF_CUSTOM_SHA256 -> Kind.STRING
                else -> when {
                    key.startsWith("star/") || key.startsWith("dual/") ||
                        key.startsWith("hideLogo/") -> Kind.BOOLEAN
                    key.startsWith("dualMode/") || key.startsWith(Players.PREF_PREFIX) -> Kind.STRING
                    key.startsWith("manualPage/") -> Kind.INT
                    key.startsWith("play/") || key.startsWith(ActivityLog.PLAYTIME_PREFIX) ||
                        key.startsWith(ActivityLog.PLAYS_PREFIX) -> Kind.LONG
                    else -> null
                }
            }

        fun excludes(key: String): Boolean = kind(key) == null

        fun encode(snapshot: Map<String, *>): String {
            val root = JSONObject().put("version", 1)
            (snapshot["shelf.v1"] as? String)?.let { root.put("shelf", JSONObject(it)) }
            val entries = JSONObject()
            for ((key, value) in snapshot) {
                val type = kind(key) ?: continue
                val entry = JSONObject().put("type", type.name.lowercase()).put("value", value)
                decodeValue(key, type, entry)
                entries.put(key, entry)
            }
            return root.put("prefs", entries).toString(2)
        }

        private const val MAX_BACKUP_BYTES = 8 * 1024 * 1024

        fun export(snapshot: Map<String, *>): ByteArray {
            val bytes = encode(snapshot).encodeToByteArray()
            if (bytes.size > MAX_BACKUP_BYTES) throw IOException("Backup file too large")
            return bytes
        }

        fun read(stream: InputStream): LauncherBackup {
            val bytes = stream.readNBytes(MAX_BACKUP_BYTES + 1)
            if (bytes.size > MAX_BACKUP_BYTES) throw IOException("Backup file too large")
            return decode(bytes.decodeToString(throwOnInvalidSequence = true))
        }

        fun decode(text: String): LauncherBackup {
            val input = JSONTokener(text)
            val root = input.nextValue()
            if (root !is JSONObject || input.nextClean() != '\u0000') {
                throw JSONException("Expected a single backup object")
            }
            if (root.has("version") && root.get("version") != 1) throw JSONException("Invalid version")
            if (!root.has("shelf") && !root.has("prefs")) throw JSONException("Missing backup sections")
            val shelf = if (root.has("shelf")) root.getJSONObject("shelf") else null
            if (shelf != null) ShelfStore.decode(shelf)
            val values = linkedMapOf<String, Any>()
            if (root.has("prefs")) {
                val entries = root.getJSONObject("prefs")
                for (key in entries.keys()) {
                    val type = kind(key) ?: continue
                    values[key] = decodeValue(key, type, entries.getJSONObject(key))
                }
            }
            return LauncherBackup(shelf?.toString(), values)
        }

        private fun decodeValue(key: String, type: Kind, entry: JSONObject): Any {
            if (entry.get("type") != type.name.lowercase()) throw JSONException("Invalid type for $key")
            val value = entry.get("value")
            return when (type) {
                Kind.BOOLEAN -> value as? Boolean
                Kind.INT -> value as? Int
                Kind.LONG -> if (value is Int) value.toLong() else value as? Long
                Kind.STRING -> (value as? String)?.also { validateString(key, it) }
            } ?: throw JSONException("Invalid value for $key")
        }

        private fun validateString(key: String, value: String) {
            when (key) {
                LibraryRoots.PREF_EXTRA -> {
                    val paths = JSONArray(value)
                    if (paths.length() > LibraryRoots.MAX_EXTRA_ROOTS) throw JSONException("Too many ROM roots")
                    for (index in 0 until paths.length()) {
                        if (paths.get(index) !is String) throw JSONException("Invalid ROM root")
                    }
                }
                ActivityLog.LOG_KEY -> {
                    if (JSONArray(value).length() != ActivityLog.parseSessions(value).size) {
                        throw JSONException("Invalid session history")
                    }
                }
                AmbientBgm.PREF_CUSTOM_PATH,
                AmbientBgm.PREF_CUSTOM_LABEL,
                AmbientBgm.PREF_CUSTOM_SHA256 -> {
                    if (!AmbientBgm.isValidBackupString(key, value)) {
                        throw JSONException("Invalid ambient music setting")
                    }
                }
            }
        }
    }
}
