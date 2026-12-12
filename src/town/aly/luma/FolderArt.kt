package town.aly.luma

import java.io.File
import java.util.Locale

/** Pairs for this library. Only existing local files participate, with a deterministic fallback. */
object FolderArt {
    @JvmStatic
    fun select(folder: Entry, entries: List<Entry>, tile: Entry?, banner: Entry?) {
        val pair =
            when (folder.key) {
                "n3ds" -> arrayOf("link between worlds", "ultra sun")
                "nds" -> arrayOf("heartgold", "chrono trigger")
                "gba" -> arrayOf("metroid fusion", "mother 3")
                "gbc" -> arrayOf("silver version", "gold version")
                "gb" -> arrayOf("kirby's dream land.", "dream land 2")
                "n64" -> arrayOf("super mario 64", "ocarina of time")
                "snes" -> arrayOf("donkey kong country", "yoshi's island")
                else -> arrayOf("", "")
            }
        // System tiles use their own symbol unless the chosen game can still supply art.
        folder.cover =
            if (folder.system == null) find(entries, tile, pair[0], null) else chosen(entries, tile)
        folder.hero =
            find(entries, banner, pair[1], (if (entries.size == 1) null else folder.cover))
        if (folder.hero == null && !entries.isEmpty()) {
            folder.hero = folder.cover
        }
        folder.previews.clear()
        for (e in entries) {
            if (folder.hero != null && ((folder.hero == e.hero) || (folder.hero == e.cover)))
                continue
            val picture = e.hero ?: e.cover
            if (
                picture != null && !(picture == folder.hero) && !folder.previews.contains(picture)
            ) {
                folder.previews.add(picture)
            }
            if (folder.previews.size == 4) break
        }
    }

    private fun chosen(items: List<Entry>, choice: Entry?): File? {
        if (choice == null || !items.contains(choice)) return null
        return choice.hero ?: choice.cover
    }

    private fun find(items: List<Entry>, choice: Entry?, part: String, avoid: File?): File? {
        val selected = chosen(items, choice)
        if (selected != null) return selected
        var fallback: File? = null
        for (e in items) {
            if (e.hero == null || (e.hero == avoid)) continue
            if (fallback == null) {
                fallback = e.hero
            }
            if (e.rom != null && e.rom.name.lowercase(Locale.ROOT).contains(part)) return e.hero
        }
        if (fallback == null) {
            for (e in items) {
                if (e.cover != null && !(e.cover == avoid)) return e.cover
            }
        }
        return fallback
    }
}
