package town.aly.kirakira

import java.io.File

/**
 * Resolve folder tile, center cover, ambient wash, and flanking previews.
 *
 * Center cover priority: manual banner override, most recently played game, first favorite,
 * system default banner match, then folder order. All 5 gallery cards prefer uniform box covers
 * (`cover ?: hero`), while `folder.ambient` prefers the lead game's widescreen `hero ?: cover`.
 */
object FolderArt {
    fun select(folder: Entry, entries: List<Entry>, tile: Entry?, banner: Entry?) {
        // System tiles keep their hardware portrait unless the user picked a custom tile game.
        val tileEntry = if (folder.system == null) pickTileEntry(entries, tile) else chosenEntry(entries, tile)
        folder.cover = boxArt(tileEntry)
        folder.originalCover = originalBoxArt(tileEntry)

        val lead = pickLead(folder, entries, banner)
        folder.hero = boxArt(lead)
        folder.originalHero = originalBoxArt(lead)
        folder.ambient = washArt(lead)
        folder.originalAmbient = originalWashArt(lead)

        folder.previews.clear()
        folder.previewFallbacks.clear()
        val main = folder.hero
        val candidates = rankedFlanks(folder, entries, lead, main)
        val usedSeries = hashSetOf<String>()
        lead?.let { usedSeries.add(seriesKey(it.title)) }

        // Pass 1: prefer distinct series so twin editions (e.g. Dark/Light) don't crowd the strip.
        for (e in candidates) {
            val picture = boxArt(e) ?: continue
            if (picture == main || folder.previews.contains(picture)) continue
            val series = seriesKey(e.title)
            if (series.isNotEmpty() && !usedSeries.add(series)) continue
            folder.previews.add(picture)
            folder.previewFallbacks.add(originalBoxArt(e))
            if (folder.previews.size == 4) return
        }
        // Pass 2: fill any remaining slots if the folder has fewer than 4 distinct series.
        for (e in candidates) {
            val picture = boxArt(e) ?: continue
            if (picture == main || folder.previews.contains(picture)) continue
            folder.previews.add(picture)
            folder.previewFallbacks.add(originalBoxArt(e))
            if (folder.previews.size == 4) return
        }
    }

    private fun boxArt(e: Entry?): File? = e?.cover ?: e?.hero

    private fun originalBoxArt(e: Entry?): File? = e?.originalCover ?: e?.originalHero

    private fun washArt(e: Entry?): File? = e?.hero ?: e?.cover

    private fun originalWashArt(e: Entry?): File? = e?.originalHero ?: e?.originalCover

    private fun chosenEntry(items: List<Entry>, choice: Entry?): Entry? {
        if (choice == null || !items.contains(choice)) return null
        return choice.takeIf { boxArt(it) != null }
    }

    private fun pickTileEntry(items: List<Entry>, choice: Entry?): Entry? {
        chosenEntry(items, choice)?.let { return it }
        for (e in items) {
            if (boxArt(e) != null) return e
        }
        return null
    }

    private fun pickLead(folder: Entry, entries: List<Entry>, banner: Entry?): Entry? {
        if (banner != null && entries.contains(banner) && boxArt(banner) != null) return banner

        var recent: Entry? = null
        for (e in entries) {
            if (e.lastPlayed > 0 && boxArt(e) != null) {
                if (recent == null || e.lastPlayed > recent.lastPlayed) recent = e
            }
        }
        if (recent != null) return recent

        for (e in entries) {
            if (e.favorite && boxArt(e) != null) return e
        }

        val avoid = if (entries.size == 1) null else folder.cover
        val part = folder.system?.defaultBanner.orEmpty()
        if (part.isNotEmpty()) {
            for (e in entries) {
                val art = boxArt(e) ?: continue
                if (art == avoid) continue
                if (e.rom?.name?.contains(part, ignoreCase = true) == true) return e
            }
        }

        var fallback: Entry? = null
        for (e in entries) {
            val art = boxArt(e) ?: continue
            if (fallback == null) fallback = e
            if (art != avoid) return e
        }
        return fallback
    }

    private fun rankedFlanks(
        folder: Entry,
        entries: List<Entry>,
        lead: Entry?,
        main: File?,
    ): List<Entry> {
        val pool = ArrayList<Entry>(entries.size)
        for (e in entries) {
            if (e === lead) continue
            val art = boxArt(e) ?: continue
            if (main != null && (art == main || e.hero == main || e.cover == main)) continue
            pool.add(e)
        }
        if (pool.size <= 1) return pool

        val result = ArrayList<Entry>(pool.size)
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Entry, Boolean>())

        // 1. Other recently played games, newest first (primitive compare avoids Long boxing).
        val recents = pool.filterTo(ArrayList()) { it.lastPlayed > 0 }
        recents.sortWith { a, b -> b.lastPlayed.compareTo(a.lastPlayed) }
        for (e in recents) {
            if (seen.add(e)) result.add(e)
        }
        // 2. Other favorites in folder order.
        for (e in pool) {
            if (e.favorite && seen.add(e)) result.add(e)
        }
        // 3. Remaining entries: preserve manual order in custom folders, spread evenly across
        //    system folders so A-D titles do not dominate large libraries.
        val rest = pool.filter { it !in seen }
        if (folder.system == null || rest.size <= 4) {
            result.addAll(rest)
        } else {
            val n = rest.size
            val buckets = 4
            val used = BooleanArray(n)
            var offset = 0
            while (result.size < pool.size) {
                var added = false
                for (b in 0 until buckets) {
                    val idx = (b * n) / buckets + offset
                    if (idx < n && !used[idx]) {
                        used[idx] = true
                        result.add(rest[idx])
                        added = true
                    }
                }
                if (!added) break
                offset++
            }
            for (i in 0 until n) {
                if (!used[i]) result.add(rest[i])
            }
        }
        return result
    }

    private fun seriesKey(title: String): String {
        var end = title.length
        for (sep in arrayOf(" - ", ": ", " (")) {
            val idx = title.indexOf(sep)
            if (idx in 2 until end) end = idx
        }
        return title.substring(0, end).trim().lowercase(java.util.Locale.ROOT)
    }
}
