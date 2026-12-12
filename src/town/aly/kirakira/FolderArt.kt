package town.aly.kirakira

import java.io.File

/**
 * Resolve user choices before profile defaults. Only existing local files participate, with a
 * deterministic fallback.
 */
object FolderArt {
    fun select(folder: Entry, entries: List<Entry>, tile: Entry?, banner: Entry?) {
        // System tiles use their own symbol unless the chosen game can still supply art.
        folder.cover =
            if (folder.system == null) find(entries, tile, "", null) else chosen(entries, tile)
        folder.hero =
            find(
                entries,
                banner,
                folder.system?.defaultBanner.orEmpty(),
                if (entries.size == 1) null else folder.cover,
            )
        if (folder.hero == null && entries.isNotEmpty()) {
            folder.hero = folder.cover
        }
        folder.previews.clear()
        for (e in entries) {
            if (folder.hero != null && (folder.hero == e.hero || folder.hero == e.cover)) continue
            val picture = e.hero ?: e.cover
            if (picture != null && picture != folder.hero && !folder.previews.contains(picture)) {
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
            if (e.hero == null || e.hero == avoid) continue
            if (fallback == null) {
                fallback = e.hero
            }
            if (part.isEmpty() || e.rom?.name?.contains(part, ignoreCase = true) == true)
                return e.hero
        }
        if (fallback == null) {
            for (e in items) {
                if (e.cover != null && e.cover != avoid) return e.cover
            }
        }
        return fallback
    }
}
