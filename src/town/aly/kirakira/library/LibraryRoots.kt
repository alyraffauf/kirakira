package town.aly.kirakira

import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException

/** Multi-root ROM folder configuration and guided setup discovery (SD card + internal storage). */
object LibraryRoots {
    const val PREF_PRIMARY = "romRoot"
    const val PREF_EXTRA = "romExtraRoots"
    const val PREF_SETUP_SEEN = "library.setupSeen"
    const val MAX_EXTRA_ROOTS = 8

    data class DetectedRoot(
        val dir: File,
        val label: String,
        val removable: Boolean,
    )

    fun readPrimary(prefs: SharedPreferences): String? =
        try {
            prefs.getString(PREF_PRIMARY, null)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: ClassCastException) {
            null
        }

    fun setPrimary(prefs: SharedPreferences, path: String?) {
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(PREF_PRIMARY).apply()
        } else {
            prefs.edit().putString(PREF_PRIMARY, trimmed).apply()
        }
    }

    fun readExtra(prefs: SharedPreferences): List<String> {
        val raw =
            try {
                prefs.getString(PREF_EXTRA, null)
            } catch (_: ClassCastException) {
                null
            } ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val p = arr.optString(i, "").trim()
                if (p.isNotEmpty() && seen.add(p)) {
                    out.add(p)
                    if (out.size >= MAX_EXTRA_ROOTS) break
                }
            }
        } catch (_: JSONException) {
            return emptyList()
        }
        return out
    }

    fun writeExtra(prefs: SharedPreferences, paths: List<String>) {
        val seen = HashSet<String>()
        val arr = JSONArray()
        for (raw in paths) {
            val p = raw.trim()
            if (p.isNotEmpty() && seen.add(p)) {
                arr.put(p)
                if (arr.length() >= MAX_EXTRA_ROOTS) break
            }
        }
        if (arr.length() == 0) {
            prefs.edit().remove(PREF_EXTRA).apply()
        } else {
            prefs.edit().putString(PREF_EXTRA, arr.toString()).apply()
        }
    }

    fun addExtra(prefs: SharedPreferences, path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return false
        val primary = readPrimary(prefs)
        if (primary != null && samePath(primary, trimmed)) return false
        val current = readExtra(prefs).toMutableList()
        if (current.any { samePath(it, trimmed) }) return false
        if (current.size >= MAX_EXTRA_ROOTS) return false
        current.add(trimmed)
        writeExtra(prefs, current)
        return true
    }

    fun removeExtra(prefs: SharedPreferences, path: String): Boolean {
        val current = readExtra(prefs)
        val filtered = current.filterNot { samePath(it, path) }
        if (filtered.size == current.size) return false
        writeExtra(prefs, filtered)
        return true
    }

    fun wasSetupSeen(prefs: SharedPreferences): Boolean =
        try {
            prefs.getBoolean(PREF_SETUP_SEEN, false)
        } catch (_: ClassCastException) {
            false
        }

    fun markSetupSeen(prefs: SharedPreferences) {
        prefs.edit().putBoolean(PREF_SETUP_SEEN, true).apply()
    }

    private fun canonicalKey(file: File): String =
        try {
            file.canonicalPath
        } catch (_: IOException) {
            file.toPath().normalize().toFile().absolutePath
        }

    private fun samePath(a: String, b: String): Boolean =
        canonicalKey(File(a)) == canonicalKey(File(b))

    private fun File.childInsensitive(name: String): File? {
        val children = listFiles() ?: return null
        return children.firstOrNull { it.name == name }
            ?: children.firstOrNull { it.name.equals(name, true) }
    }

    /** Auto-detect candidate ROM folders across mounted volumes (SD card before internal). */
    fun detectCandidates(volumes: List<Pair<File, Boolean>>): List<DetectedRoot> {
        val out = ArrayList<DetectedRoot>()
        val seen = HashSet<String>()
        fun offer(dir: File?, volumeLabel: String, relLabel: String, removable: Boolean) {
            if (dir == null || !dir.isDirectory) return
            if (!seen.add(canonicalKey(dir))) return
            out.add(DetectedRoot(dir, "$volumeLabel · $relLabel", removable))
        }
        for ((volume, removable) in volumes) {
            if (!volume.isDirectory) continue
            val volLabel = if (removable) "SD card" else "Internal"
            val roms = volume.childInsensitive("ROMs")
            val nested = roms?.childInsensitive("roms")
            offer(nested, volLabel, "${roms?.name}/${nested?.name}", removable)
            if (nested == null) {
                offer(roms, volLabel, roms?.name ?: "ROMs", removable)
            }
            val emu = volume.childInsensitive("Emulation")?.childInsensitive("roms")
            offer(emu, volLabel, "Emulation/roms", removable)
            val games = volume.childInsensitive("Games")
            offer(games, volLabel, games?.name ?: "Games", removable)
        }
        return out
    }

    /**
     * Resolve all active ROM roots in scan priority order:
     * 1. Configured primary root (or auto-detected primary root if unset/missing)
     * 2. Configured extra roots (e.g. splitting systems across SD card + internal storage)
     */
    fun resolveAll(
        volumes: List<File>,
        primaryCustom: String? = null,
        extraCustom: List<String> = emptyList(),
    ): List<File> {
        val out = ArrayList<File>(1 + extraCustom.size)
        val seen = HashSet<String>()
        fun addIfDir(dir: File?) {
            if (dir == null || !dir.isDirectory) return
            if (seen.add(canonicalKey(dir))) out.add(dir)
        }
        val primary = Library.resolveLibrary(volumes, primaryCustom)
        addIfDir(primary)
        for (raw in extraCustom) {
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) addIfDir(File(trimmed))
        }
        return out
    }

    fun storageVolumes(context: Context): List<Pair<File, Boolean>> {
        val out = ArrayList<Pair<File, Boolean>>()
        val seen = HashSet<String>()
        val sm = context.getSystemService(StorageManager::class.java)
        val removable = sm?.storageVolumes.orEmpty().filter { it.isRemovable }
        for (vol in removable) {
            val dir = vol.directory ?: continue
            if (seen.add(canonicalKey(dir))) out.add(dir to true)
        }
        val internal = Environment.getExternalStorageDirectory()
        if (seen.add(canonicalKey(internal))) out.add(internal to false)
        return out
    }

    fun findAll(context: Context, prefs: SharedPreferences): List<File> {
        val volumes = storageVolumes(context).map { it.first }
        return resolveAll(volumes, readPrimary(prefs), readExtra(prefs))
    }

    fun summary(prefs: SharedPreferences): String {
        val primary = readPrimary(prefs)
        val extraCount = readExtra(prefs).size
        return when {
            primary == null && extraCount == 0 -> "Auto"
            primary != null && extraCount == 0 -> Screenshots.shortFolderLabel(primary)
            primary == null -> "Auto + $extraCount extra"
            else -> "${Screenshots.shortFolderLabel(primary)} + $extraCount"
        }
    }
}
