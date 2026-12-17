package town.aly.kirakira

import java.util.*

/** References only. Missing items keep their places until the SD card or app is back. */
class Shelf {
    fun initializeTray(apps: List<Entry>) {
        if (rows.containsKey(TRAY)) return
        order(TRAY)
        for (pkg in STARTERS) {
            for (app in apps) {
                if (app.app?.packageName == pkg) {
                    add(TRAY, app.key)
                    break
                }
            }
        }
    }

    // Only pre-namespace pins can be legacy apps. Keep unresolved keys for apps that
    // are temporarily uninstalled, but never reconsider a known ROM when its card is out.
    internal var legacyPins: Set<String>? = null

    fun migrateAppKeys(apps: List<Entry>, romKeys: Set<String>): Boolean {
        if (legacyPins?.isEmpty() == true) return false
        val pending =
            legacyPins ?: rows.values.flatten().filterTo(hashSetOf()) {
                '/' in it && !it.startsWith(Entry.APP_PREFIX)
            }
        val legacyToNew = hashMapOf<String, String>()
        for (app in apps) {
            val legacy = app.app?.legacyKey ?: continue
            if (legacy in pending && legacy !in romKeys) legacyToNew[legacy] = app.key
        }
        val remaining = pending.filterTo(hashSetOf()) { it !in romKeys && it !in legacyToNew }
        val changed = remaining != legacyPins
        legacyPins = remaining
        if (legacyToNew.isEmpty()) return changed
        for (folder in rows.keys.toList()) {
            val list = rows[folder] ?: continue
            var rowChanged = false
            for (i in list.indices) {
                val migrated = legacyToNew[list[i]] ?: continue
                list[i] = migrated
                rowChanged = true
            }
            if (rowChanged) {
                restoreOrder(folder, list.asSequence())
            }
        }
        return changed
    }

    val rows = linkedMapOf<String, MutableList<String>>()
    val covers = hashMapOf<String, String>()
    val banners = hashMapOf<String, String>()
    val names = linkedMapOf<String, String>()

    fun setArtwork(folder: String, key: String?, banner: Boolean = false) {
        when {
            key == null -> {
                covers.remove(folder)
                banners.remove(folder)
            }
            banner -> banners[folder] = key
            else -> covers[folder] = key
        }
    }

    fun order(folder: String): MutableList<String> {
        return rows.getOrPut(folder) { ArrayList() }
    }

    internal fun restoreOrder(folder: String, keys: Sequence<String>) {
        val unique = keys.distinct()
        rows[folder] = (if (folder == TRAY) unique.take(TRAY_SIZE) else unique).toMutableList()
    }

    fun includeSystems(systems: List<Entry>) {
        val keys = order(HOME)
        val existing = keys.toHashSet()
        for (e in systems) {
            if (existing.add(e.key)) {
                keys.add(e.key)
            }
        }
    }

    fun add(folder: String, key: String): Boolean {
        val keys = order(folder)
        if (keys.contains(key) || TRAY == folder && keys.size >= TRAY_SIZE) return false
        keys.add(key)
        return true
    }

    fun custom(id: String): Boolean = id.startsWith("folder:") && names.containsKey(id)

    fun create(name: String): String {
        val id = "folder:" + UUID.randomUUID()
        names.put(id, name)
        add(HOME, id)
        return id
    }

    fun delete(id: String) {
        if (!custom(id)) return
        covers.remove(id)
        banners.remove(id)
        names.remove(id)
        rows.remove(id)
        order(HOME).remove(id)
        if (rows.containsKey(TRAY)) {
            order(TRAY).remove(id)
        }
    }

    fun reorder(id: String, visible: List<Entry>) {
        // Only reorder visible slots. An absent game should recover its position after a rescan.
        val keys = order(id)
        val present: MutableSet<String> = HashSet()
        for (e in visible) {
            present.add(e.key)
        }
        var index = 0
        for (i in 0 until keys.size) {
            if (present.contains(keys[i])) {
                keys.set(i, visible[index++].key)
            }
        }
        while (index < visible.size) {
            keys.add(visible[index++].key)
        }
    }

    fun resolve(folder: String, index: Map<String, Entry>): MutableList<Entry> {
        val entries = mutableListOf<Entry>()
        for (key in order(folder)) {
            val e = index[key]
            if (e != null && (HOME == folder || TRAY == folder || !e.folder())) {
                entries.add(e)
            }
        }
        return entries
    }

    companion object {
        const val HOME = ":home"
        const val TRAY = ":tray"
        const val TRAY_SIZE = 8
        private val STARTERS =
            listOf(
                "com.android.chrome",
                "psplay.grill.com",
                "com.nvidia.geforcenow",
                "com.pokedaisy.app",
            )
    }
}
