package town.aly.luma

import java.util.*

/** References only. Missing items keep their places until the SD card or app is back. */
class Shelf {
    fun initializeTray(apps: List<Entry>) {
        if (rows.containsKey(TRAY)) return
        order(TRAY)
        for (pkg in STARTERS) {
            for (app in apps) {
                if (app.key.startsWith(pkg + "/")) {
                    add(TRAY, app.key)
                    break
                }
            }
        }
    }

    @JvmField val rows: MutableMap<String, MutableList<String>> = LinkedHashMap()
    @JvmField val covers: MutableMap<String, String> = HashMap()
    @JvmField val banners: MutableMap<String, String> = HashMap()
    @JvmField val names: MutableMap<String, String> = LinkedHashMap()

    fun order(folder: String): MutableList<String> {
        return rows.getOrPut(folder) { ArrayList() }
    }

    fun includeSystems(systems: List<Entry>) {
        for (e in systems) {
            add(HOME, e.key)
        }
    }

    fun add(folder: String, key: String): Boolean {
        val keys = order(folder)
        if (keys.contains(key) || ((TRAY == folder) && keys.size >= TRAY_SIZE)) return false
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
        val entries: MutableList<Entry> = ArrayList()
        for (key in order(folder)) {
            val e = index[key]
            if (e != null && ((HOME == folder) || (TRAY == folder) || !e.folder())) {
                entries.add(e)
            }
        }
        return entries
    }

    companion object {
        const val HOME = "systems"
        const val TRAY = "tray"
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
