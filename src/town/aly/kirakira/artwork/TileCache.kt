package town.aly.kirakira

/** UI-owned working set. Only the next missing icon leaves for the single decoder. */
internal class TileCache<Icon : Any>(
    private val lowRam: Boolean,
    private val decode: (Entry) -> Unit,
) {
    enum class Preview { GRID, HERO, DRAWER }

    private val icons = LinkedHashMap<Entry, Icon>(64, .75f, true)
    private val visible = linkedSetOf<Entry>()
    private val requested = linkedSetOf<Entry>()
    private var decoding: Entry? = null
    private var generation = 0
    private var decodingGeneration = -1
    private var budget = 0
    private var preview: Preview? = null
    private var anchor = -1
    private var neighbor = -1

    operator fun get(item: Entry): Icon? = icons[item]

    fun isVisible(item: Entry) = item in visible || preview != null && item in requested

    private fun MutableSet<Entry>.addPage(items: List<Entry>, page: Int, size: Int) {
        val start = page * size
        for (i in start until pageEnd(start, size, items.size)) add(items[i])
    }

    fun loadPage(browser: Browser, stride: Int) {
        val size = browser.capacity()
        val count = browser.items.size
        val floor = size + Shelf.TRAY_SIZE
        val cap = maxOf(if (lowRam) 44 else 64, floor)
        budget = (size * 2 + 12).coerceIn(maxOf(32, floor), cap)
        visible.clear()
        browser.highlighted()?.let(visible::add)
        visible.addAll(browser.tray)
        visible.addPage(browser.items, browser.cursor / size, size)

        // Committing a swipe changes the selection before its outgoing page has settled.
        if (preview == Preview.GRID) return
        beginRequests()
        if (count > size) {
            val step = if (stride < 0) -1 else 1
            for (i in 1..size) {
                if (requested.size >= budget) break
                requested.add(browser.itemAt(Math.floorMod(browser.cursor + step * i, count)))
            }
        }
        schedule()
    }

    fun warmFolder(games: List<Entry>, start: Int, size: Int) {
        if (preview != null) return
        beginRequests()
        for (i in start until pageEnd(start, size, games.size)) {
            if (requested.size >= budget) break
            requested.add(games[i])
        }
        schedule()
    }

    fun previewPage(browser: Browser, anchor: Int, neighbor: Int) {
        if (preview == Preview.GRID && anchor == this.anchor && neighbor == this.neighbor) return
        this.anchor = anchor
        this.neighbor = neighbor
        preview = Preview.GRID
        requested.clear()
        browser.highlighted()?.let(requested::add)
        requested.addAll(browser.tray)
        requested.addPage(browser.items, anchor, browser.capacity())
        requested.addPage(browser.items, neighbor, browser.capacity())
        schedule()
    }

    fun previewItem(item: Entry) {
        if (preview == Preview.GRID) return
        beginRequests(Preview.HERO)
        requested.add(item)
        schedule()
    }

    fun finishPreview(ending: Preview) {
        if (preview != ending) return
        beginRequests()
        schedule()
    }

    fun loadCompanion(item: Entry, tray: List<Entry>) {
        visible.clear()
        visible.add(item)
        visible.addAll(tray)
        budget = visible.size
        beginRequests()
        schedule()
    }

    fun loadApps(apps: List<Entry>, pages: AppPages) {
        beginRequests(Preview.DRAWER)
        for (step in listOf(0, 1, -1)) requested.addPage(apps, pages.relative(step), AppPages.SIZE)
        schedule()
    }

    fun clear() {
        generation++
        visible.clear()
        beginRequests()
        icons.clear()
        budget = 0
    }

    /** Drop off-screen prefetched icons under memory pressure while retaining the visible set. */
    fun trimToVisible(): List<Icon> {
        val keep = if (preview != null) requested else visible
        val removed = ArrayList<Icon>()
        val entries = icons.entries.iterator()
        while (entries.hasNext()) {
            val entry = entries.next()
            if (entry.key !in keep) {
                removed.add(entry.value)
                entries.remove()
            }
        }
        requested.retainAll(keep)
        if (decoding != null && decoding !in keep) {
            generation++
        }
        return removed
    }

    fun invalidate(item: Entry) {
        icons.remove(item)
        if (decoding === item) {
            generation++
        }
    }

    private fun beginRequests(preview: Preview? = null) {
        this.preview = preview
        requested.clear()
        requested.addAll(visible)
    }

    fun complete(item: Entry, icon: Icon): Boolean {
        check(decoding === item)
        decoding = null
        val keep = decodingGeneration == generation && item in requested
        if (keep) icons[item] = icon
        schedule()
        return keep
    }

    private fun schedule() {
        // A drag exposes two pages. Permit just those extra icons until release, then evict
        // the least recently used off-screen icons without displacing the current page.
        val limit = maxOf(budget, requested.size)
        if (icons.size > limit) {
            val entries = icons.keys.iterator()
            while (icons.size > limit) {
                if (entries.next() !in requested) entries.remove()
            }
        }
        if (decoding != null) return
        val next = requested.firstOrNull { it !in icons } ?: return
        decoding = next
        decodingGeneration = generation
        decode(next)
    }
}
