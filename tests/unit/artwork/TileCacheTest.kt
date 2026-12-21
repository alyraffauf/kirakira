package town.aly.kirakira

import java.io.File

object TileCacheTest {
    private class Decoder(
        lowRam: Boolean,
        maxInFlight: Int = TileCache.defaultMaxInFlight(lowRam),
        needsDecode: (Entry, String) -> Boolean = { _, _ -> false },
        isSlow: (Entry) -> Boolean = { false },
    ) {
        val pending = ArrayDeque<Entry>()
        var peakInFlight = 0
        val tiles =
            TileCache<String>(
                lowRam = lowRam,
                maxInFlight = maxInFlight,
                needsDecode = needsDecode,
                isSlow = isSlow,
            ) {
                pending.addLast(it)
                peakInFlight = maxOf(peakInFlight, pending.size)
            }

        fun finishNext(value: (Entry) -> String = { it.key }): Boolean {
            val item = pending.removeFirst()
            return tiles.complete(item, value(item))
        }

        fun finish(item: Entry, value: String = item.key): Boolean {
            check(pending.remove(item)) { "Expected ${item.key} to be in flight" }
            return tiles.complete(item, value)
        }

        fun drain(value: (Entry) -> String = { it.key }) {
            while (pending.isNotEmpty()) finishNext(value)
        }

        fun checkLoaded(items: List<Entry>) {
            for (item in items) check(tiles[item] == item.key) { "Missing icon for ${item.key}" }
        }
    }

    private fun apps(prefix: String, count: Int) =
        List(count) { Entry.app("example.$prefix$it", "Main", "$prefix $it") }

    private fun roms(prefix: String, count: Int, ext: String = "gba") =
        List(count) { Entry(Fixtures.ADVANCE, File("$prefix$it.$ext"), emptyMap()) }

    private fun visibleIconsSurvivePrefetch(lowRam: Boolean, docked: Boolean = false) {
        val browser = Browser()
        browser.resize(wide = true, density = TileLayout.Density.COMPACT, docked = docked)
        val size = browser.capacity()
        browser.items.addAll(apps("app", 3 * size))
        browser.tray.addAll(apps("tray", Shelf.TRAY_SIZE))
        browser.go(size - 1)
        val active = browser.items.take(size) + browser.tray
        val folder = apps("folder", size)
        val all = browser.items + browser.tray + folder
        val budget = maxOf(if (lowRam) 44 else 64, size + Shelf.TRAY_SIZE)
        val expectedConcurrency = if (lowRam) 2 else 3
        val decoder = Decoder(lowRam)
        val tiles = decoder.tiles
        tiles.loadPage(browser, 1)
        check(decoder.peakInFlight == expectedConcurrency) {
            "Expected $expectedConcurrency concurrent decodes for lowRam=$lowRam, saw ${decoder.peakInFlight}"
        }
        decoder.drain()
        check(decoder.peakInFlight <= expectedConcurrency) {
            "Exceeded maxInFlight=$expectedConcurrency: peak=${decoder.peakInFlight}"
        }
        decoder.checkLoaded(active)
        check(all.count { tiles[it] != null } <= budget)

        tiles.warmFolder(folder, 0, size)
        decoder.drain()
        decoder.checkLoaded(active)
        if (active.size < budget) decoder.checkLoaded(folder.take(1))
        check(all.count { tiles[it] != null } <= budget)

        tiles.previewPage(browser, 0, 1)
        tiles.warmFolder(folder, 0, size)
        decoder.drain()
        decoder.checkLoaded(browser.items.take(2 * size) + browser.tray)
        browser.page(1)
        tiles.loadPage(browser, 1)
        decoder.checkLoaded(browser.items.take(2 * size) + browser.tray)
        tiles.finishPreview(TileCache.Preview.GRID)
        decoder.checkLoaded(browser.items.subList(size, 2 * size) + browser.tray)
        check(all.count { tiles[it] != null } <= budget)
    }

    private fun folderWarmupYieldsToNewDemand() {
        val browser = Browser()
        browser.items.addAll(apps("home", browser.capacity()))
        val decoder = Decoder(lowRam = true)
        val tiles = decoder.tiles
        tiles.loadPage(browser, 1)
        decoder.drain()
        val old = apps("old", browser.capacity())
        val next = apps("next", browser.capacity())
        tiles.warmFolder(old, 0, old.size)
        val inFlightOld = decoder.pending.toList()
        check(inFlightOld.size == 2 && inFlightOld.all { it in old })
        tiles.warmFolder(next, 0, next.size)
        // Both in-flight obsolete folder decodes must be discarded, and the first freed slot
        // immediately picks up the new folder.
        check(!decoder.finish(inFlightOld[0]))
        check(next.first() in decoder.pending)
        check(!decoder.finish(inFlightOld[1]))
        check(decoder.finish(next.first()) && tiles[next.first()] != null)
        decoder.drain()
        check(old.none { tiles[it] != null })
        decoder.checkLoaded(browser.items + next)
    }

    private fun lateResultsFollowTheCurrentPage() {
        val browser = Browser()
        val size = browser.capacity()
        browser.items.addAll(apps("app", 4 * size))
        val decoder = Decoder(lowRam = false)
        val tiles = decoder.tiles
        tiles.loadPage(browser, 1)
        val page0InFlight = decoder.pending.toList()
        check(page0InFlight.size == 3)
        browser.page(2)
        tiles.loadPage(browser, 1)
        for (stale in page0InFlight) {
            check(!decoder.finish(stale)) { "Accepted an obsolete page" }
        }
        val page2First = decoder.pending.first()
        browser.page(1)
        tiles.loadPage(browser, 1)
        browser.page(-1)
        tiles.loadPage(browser, 1)
        check(decoder.finish(page2First)) { "Discarded an icon requested again during decode" }
        decoder.drain()
        decoder.checkLoaded(browser.items.subList(2 * size, 3 * size))

        tiles.previewPage(browser, 2, 1)
        val previewInFlight = decoder.pending.toList()
        tiles.clear()
        for (stale in previewInFlight) {
            check(!decoder.finish(stale)) { "A late preview repopulated stopped Home" }
        }
        check(browser.items.none { tiles[it] != null })

        // Multiple in-flight decodes started before clear() must all be discarded even if the same
        // items are requested again after clear(), then re-decoded cleanly for the new session.
        tiles.loadPage(browser, 1)
        val preClearInFlight = decoder.pending.toList()
        check(preClearInFlight.size == 3)
        tiles.clear()
        tiles.loadPage(browser, 1)
        for (stale in preClearInFlight) {
            check(!decoder.finish(stale)) { "Accepted stale pre-clear decode after reload" }
        }
        decoder.drain()
        decoder.checkLoaded(browser.items.subList(2 * size, 3 * size))
    }

    private fun perEntryInvalidationAndOutOfOrderCompletion() {
        val browser = Browser()
        browser.items.addAll(apps("item", browser.capacity()))
        val decoder = Decoder(lowRam = false)
        val tiles = decoder.tiles
        tiles.loadPage(browser, 1)
        check(decoder.pending.size == 3 && tiles.inFlightCount() == 3)
        val first = decoder.pending[0]
        val second = decoder.pending[1]
        val third = decoder.pending[2]

        // Invalidating only `first` must NOT discard `second` or `third`.
        tiles.invalidate(first)
        // Complete out of order: third, then first (stale), then second (valid).
        check(decoder.finish(third)) { "Valid sibling decode was discarded by unrelated invalidate" }
        check(tiles[third] == third.key)
        check(!decoder.finish(first)) { "Invalidated in-flight entry was accepted" }
        // `first` should immediately be re-queued because it is still visible.
        check(first in decoder.pending) { "Invalidated visible entry was not rescheduled" }
        check(decoder.finish(second)) { "Second valid sibling decode was discarded" }
        decoder.drain()
        decoder.checkLoaded(browser.items)
        check(tiles.inFlightCount() == 0)
    }

    private fun slowEmbeddedEntriesDoNotStarveFastCovers() {
        val browser = Browser()
        val slow = roms("slow", 4, ext = "zip")
        val fast = roms("fast", 4, ext = "gba")
        browser.items.addAll(slow)
        browser.items.addAll(fast)
        val slowSet = slow.toSet()
        val decoder = Decoder(lowRam = false, isSlow = { it in slowSet })
        val tiles = decoder.tiles
        tiles.loadPage(browser, 1)

        // With maxInFlight = 3, at most 1 slow item may occupy a slot while 2 fast items run.
        check(decoder.pending.size == 3) { "Expected 3 in-flight items, got ${decoder.pending.size}" }
        check(decoder.pending.count { it in slowSet } == 1) {
            "Expected at most 1 slow item in flight, got ${decoder.pending.map { it.key }}"
        }
        check(decoder.pending.count { it !in slowSet } == 2) {
            "Fast covers were starved by slow embedded extractions"
        }

        // Finish all fast items while the first slow item is still running.
        val firstSlow = decoder.pending.first { it in slowSet }
        while (decoder.pending.any { it !in slowSet }) {
            val nextFast = decoder.pending.first { it !in slowSet }
            check(decoder.finish(nextFast))
            check(decoder.pending.count { it in slowSet } <= 1)
        }
        decoder.checkLoaded(fast)
        check(firstSlow in decoder.pending)

        // Now finish remaining slow items one by one.
        decoder.drain()
        decoder.checkLoaded(slow + fast)
    }

    private fun lazySquareDemandTriggersUpgradeWithoutEvictingBox() {
        val browser = Browser()
        val games = roms("game", 4)
        val pinned = games[0]
        val gridOnly = games[1]
        browser.items.addAll(games)
        browser.tray.add(pinned)

        lateinit var tilesRef: TileCache<String>
        val decoder =
            Decoder(
                lowRam = false,
                needsDecode = { entry, existing ->
                    entry.rom != null && tilesRef.needsSquare(entry) && existing == "box-only"
                },
            )
        tilesRef = decoder.tiles
        tilesRef.loadPage(browser, 1)

        check(tilesRef.needsSquare(pinned)) { "Tray ROM must eagerly request square icon" }
        check(!tilesRef.needsSquare(gridOnly)) { "Grid-only ROM should not eagerly build square" }
        decoder.drain { entry -> if (tilesRef.needsSquare(entry)) "box+square" else "box-only" }
        check(tilesRef[pinned] == "box+square")
        check(tilesRef[gridOnly] == "box-only")

        // Lazily requesting square for gridOnly (e.g. Hero tile fallback) schedules an upgrade.
        tilesRef.requestSquare(gridOnly)
        check(tilesRef.needsSquare(gridOnly))
        check(gridOnly in decoder.pending) { "Lazy square request did not schedule upgrade decode" }
        decoder.drain { "box+square" }
        check(tilesRef[gridOnly] == "box+square")
    }

    private fun drawerKeepsGameAndTray() {
        val decoder = Decoder(lowRam = true)
        val tiles = decoder.tiles
        val game = Entry(Fixtures.ADVANCE, File("Game.gba"), emptyMap())
        val tray = apps("tray", Shelf.TRAY_SIZE)
        val apps = apps("drawer", 73)
        val pages = AppPages(apps.size)
        tiles.loadCompanion(game, tray)
        check(tiles.needsSquare(game)) { "Companion active game must request square tile" }
        repeat(pages.pages) {
            tiles.loadApps(apps, pages)
            decoder.drain()
            decoder.checkLoaded(tray + game + apps.subList(pages.start(), pages.end()))
            pages.move(1)
        }
        tiles.loadCompanion(game, tray)
        decoder.checkLoaded(tray + game)
        check(apps.none { tiles[it] != null })
    }

    private fun trimToVisibleEvictsOffScreenAndCancelsOffScreenDecode() {
        val browser = Browser()
        browser.resize(wide = true, density = TileLayout.Density.MEDIUM)
        val size = browser.capacity()
        browser.items.addAll(apps("page", 3 * size))
        browser.tray.addAll(apps("tray", 2))
        val decoder = Decoder(lowRam = false)
        val tiles = decoder.tiles
        tiles.loadPage(browser, 1)
        decoder.drain()

        val visible = browser.items.take(size) + browser.tray
        val offscreen = browser.items.drop(size)
        check(offscreen.any { tiles[it] != null }) { "Expected prefetched off-screen tiles before trim" }

        val evicted = tiles.trimToVisible()
        check(evicted.isNotEmpty())
        decoder.checkLoaded(visible)
        check(offscreen.none { tiles[it] != null }) { "Off-screen tiles survived trimToVisible" }
        check(tiles.trimToVisible().isEmpty()) { "Second trimToVisible should be a no-op" }

        // In-flight decodes of off-screen tiles are cancelled by trimToVisible.
        val folder = apps("folder", 4)
        tiles.warmFolder(folder, 0, folder.size)
        val folderInFlight = decoder.pending.toList()
        check(folderInFlight.isNotEmpty())
        tiles.trimToVisible()
        for (stale in folderInFlight) {
            check(!decoder.finish(stale)) { "Accepted off-screen warmFolder tile after trimToVisible" }
        }
        check(folder.none { tiles[it] != null })

        // During a grid page preview, icons from both previewed pages survive trimToVisible.
        tiles.previewPage(browser, 0, 1)
        decoder.drain()
        check(tiles.trimToVisible().isEmpty())
        decoder.checkLoaded(browser.items.take(2 * size) + browser.tray)
    }

    private fun transientSquareRequestsStayBoundedAndReleaseOnCompletion() {
        val browser = Browser()
        browser.resize(wide = true, density = TileLayout.Density.MEDIUM)
        val size = browser.capacity()
        val pageItems = roms("page", size)
        browser.items.addAll(pageItems)
        val budget = maxOf(64, size + Shelf.TRAY_SIZE)
        val decoder = Decoder(lowRam = false)
        val tiles = decoder.tiles
        tiles.loadPage(browser, 1)
        decoder.drain()

        // Simulate scrolling through 100 search-result ROMs outside the active page.
        val searchResults = roms("search", 100)
        for (item in searchResults) {
            tiles.requestSquare(item)
            check(!tiles.isRequested(item)) { "Transient square request leaked into retained working set" }
            if (decoder.pending.isNotEmpty()) {
                decoder.finishNext()
            }
        }
        decoder.drain()
        val all = pageItems + searchResults
        check(all.count { tiles[it] != null } <= budget) {
            "Transient square requests exceeded cache budget $budget: cached=${all.count { tiles[it] != null }}"
        }
        decoder.checkLoaded(pageItems)

        // Flooding transient requests without completing must cap queued transient entries,
        // drop the oldest entry, and allow resubscribing both before and after stale completion.
        val burst = roms("burst", TileCache.MAX_TRANSIENT_SQUARES + 5)
        var droppedFirst = false
        for (item in burst) {
            if (tiles.requestSquare(item) === burst.first()) droppedFirst = true
        }
        check(droppedFirst) { "Expected overflow to report dropped oldest transient entry" }

        // Re-requesting the dropped entry BEFORE its stale decode finishes must preserve the
        // renewed request (and needsSquare waiter state) so it completes when scheduled.
        tiles.requestSquare(burst.first())
        check(tiles.needsSquare(burst.first()))
        check(!decoder.finish(burst.first())) { "Dropped stale decode should be discarded" }
        check(tiles.needsSquare(burst.first())) { "Stale completion cleared renewed waiter demand" }
        decoder.drain()
        check(tiles[burst.first()] == burst.first().key) {
            "Renewed transient request did not complete after stale finish"
        }

        // Overflow again and resubscribe AFTER stale completion finishes.
        val burst2 = roms("burst2", TileCache.MAX_TRANSIENT_SQUARES + 5)
        for (item in burst2) tiles.requestSquare(item)
        check(!decoder.finish(burst2.first())) { "Dropped transient request should be discarded" }
        decoder.drain()
        check(tiles[burst2.first()] == null) { "Dropped entry must not remain cached" }
        tiles.requestSquare(burst2.first())
        check(burst2.first() in decoder.pending) { "Resubscribed dropped entry did not schedule" }
        check(decoder.finish(burst2.first())) { "Resubscribed dropped entry was not accepted" }
        check(tiles[burst2.first()] == burst2.first().key)
        check(
            all.count { tiles[it] != null } +
                burst.count { tiles[it] != null } +
                burst2.count { tiles[it] != null } <= budget
        )
        // Clear returns all cached icons so callers can recycle native bitmaps on stopHome().
        val cleared = tiles.clear()
        check(cleared.isNotEmpty() && tiles[all.first()] == null) {
            "clear() must return previously cached icons for deferred recycle"
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        visibleIconsSurvivePrefetch(lowRam = true, docked = false)
        visibleIconsSurvivePrefetch(lowRam = false, docked = false)
        visibleIconsSurvivePrefetch(lowRam = true, docked = true)
        visibleIconsSurvivePrefetch(lowRam = false, docked = true)
        folderWarmupYieldsToNewDemand()
        lateResultsFollowTheCurrentPage()
        perEntryInvalidationAndOutOfOrderCompletion()
        slowEmbeddedEntriesDoNotStarveFastCovers()
        lazySquareDemandTriggersUpgradeWithoutEvictingBox()
        transientSquareRequestsStayBoundedAndReleaseOnCompletion()
        drawerKeepsGameAndTray()
        trimToVisibleEvictsOffScreenAndCancelsOffScreenDecode()
        println("Visible icons survive prefetch, bounded concurrency, invalidation, slow-art isolation, lazy/transient square demand, trim and late results")
    }
}
