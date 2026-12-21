package town.aly.kirakira

/** UI-owned working set with bounded concurrent decoding and per-entry invalidation. */
internal class TileCache<Icon : Any>(
    private val lowRam: Boolean,
    private val maxInFlight: Int = defaultMaxInFlight(lowRam),
    private val needsDecode: (Entry, Icon) -> Boolean = { _, _ -> false },
    private val isSlow: (Entry) -> Boolean = { false },
    private val decode: (Entry) -> Unit,
) {
    enum class Preview { GRID, HERO, DRAWER }

    private val icons = LinkedHashMap<Entry, Icon>(64, .75f, true)
    private val visible = linkedSetOf<Entry>()
    private val requested = linkedSetOf<Entry>()
    private val trayEntries = hashSetOf<Entry>()
    private val squareDemand = hashSetOf<Entry>()
    private val transientSquares = linkedSetOf<Entry>()
    private val decoding = LinkedHashMap<Entry, Int>()
    private var generation = 0
    private var budget = 0
    private var preview: Preview? = null
    private var anchor = -1
    private var neighbor = -1

    operator fun get(item: Entry): Icon? = icons[item]

    fun isVisible(item: Entry) = item in visible || preview != null && item in requested

    fun isRequested(item: Entry): Boolean = item in requested

    fun needsSquare(item: Entry): Boolean =
        item.rom == null || item in trayEntries || item in squareDemand || item in transientSquares

    fun inFlightCount(): Int = decoding.size

    fun requestSquare(item: Entry): Entry? {
        if (item.rom == null) return null
        if (item in requested) {
            val added = squareDemand.add(item)
            if (!added && item in decoding) return null
            schedule()
            return null
        }
        // Keep off-page square requests bounded and separate from the page/tray working set so
        // scrolling through search results cannot grow the retained cache past `budget`.
        if (item in transientSquares && item in decoding) return null
        transientSquares.remove(item)
        var dropped: Entry? = null
        while (transientSquares.size >= MAX_TRANSIENT_SQUARES) {
            val oldest = transientSquares.iterator()
            if (!oldest.hasNext()) break
            val candidate = oldest.next()
            oldest.remove()
            dropped = candidate
            if (candidate in decoding && candidate !in requested) {
                decoding[candidate] = STALE_GENERATION
            }
        }
        transientSquares.add(item)
        schedule()
        return dropped
    }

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
        trayEntries.clear()
        trayEntries.addAll(browser.tray)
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
        trayEntries.clear()
        trayEntries.addAll(browser.tray)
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
        trayEntries.clear()
        trayEntries.add(item)
        trayEntries.addAll(tray)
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

    fun clear(): List<Icon> {
        generation++
        val removed = ArrayList(icons.values)
        visible.clear()
        trayEntries.clear()
        squareDemand.clear()
        transientSquares.clear()
        beginRequests()
        icons.clear()
        budget = 0
        return removed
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
        squareDemand.retainAll(keep)
        transientSquares.clear()
        for (entry in decoding.entries) {
            if (entry.key !in keep) {
                entry.setValue(STALE_GENERATION)
            }
        }
        return removed
    }

    fun invalidate(item: Entry) {
        icons.remove(item)
        squareDemand.remove(item)
        transientSquares.remove(item)
        if (item in decoding) {
            decoding[item] = STALE_GENERATION
        }
    }

    private fun beginRequests(preview: Preview? = null) {
        this.preview = preview
        requested.clear()
        requested.addAll(visible)
        squareDemand.retainAll(visible)
        transientSquares.removeAll(requested)
    }

    fun complete(item: Entry, icon: Icon): Boolean {
        val startedGen = decoding.remove(item)
        check(startedGen != null) { "Unexpected tile completion for ${item.key}" }
        val inWorkingSet = item in requested
        // Only consume a transient request when a fresh decode completes; a stale completion must
        // preserve any renewed transient request so schedule() retries it immediately.
        val keep = startedGen == generation && (inWorkingSet || transientSquares.remove(item))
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
            while (icons.size > limit && entries.hasNext()) {
                val candidate = entries.next()
                if (candidate !in requested) {
                    entries.remove()
                    squareDemand.remove(candidate)
                }
            }
        }
        val cap = maxInFlight.coerceAtLeast(1)
        if (decoding.size >= cap) return
        var slowInFlight = 0
        for (entry in decoding.keys) {
            if (isSlow(entry)) slowInFlight++
        }
        fun dispatchFrom(source: Iterable<Entry>) {
            for (candidate in source) {
                if (decoding.size >= cap) break
                if (candidate in decoding) continue
                val existing = icons[candidate]
                if (existing != null && !needsDecode(candidate, existing)) continue
                val slow = isSlow(candidate)
                if (slow && slowInFlight >= MAX_SLOW_IN_FLIGHT) continue
                decoding[candidate] = generation
                if (slow) slowInFlight++
                decode(candidate)
            }
        }
        dispatchFrom(requested)
        if (decoding.size < cap && transientSquares.isNotEmpty()) {
            dispatchFrom(transientSquares)
        }
    }

    companion object {
        private const val STALE_GENERATION = -1
        private const val MAX_SLOW_IN_FLIGHT = 1
        internal const val MAX_TRANSIENT_SQUARES = 8

        internal fun defaultMaxInFlight(lowRam: Boolean): Int = if (lowRam) 2 else 3
    }
}
