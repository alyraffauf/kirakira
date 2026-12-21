package town.aly.kirakira

object TileCacheTest {
    private class Decoder(lowRam: Boolean) {
        private val pending = ArrayDeque<Entry>()
        val tiles = TileCache<String>(lowRam) { pending.addLast(it) }

        fun finishNext(): Boolean {
            val item = pending.removeFirst()
            return tiles.complete(item, item.key)
        }

        fun drain() {
            while (pending.isNotEmpty()) finishNext()
        }

        fun checkLoaded(items: List<Entry>) {
            for (item in items) check(tiles[item] == item.key) { "Missing icon for ${item.key}" }
        }
    }

    private fun apps(prefix: String, count: Int) =
        List(count) { Entry.app("example.$prefix$it", "Main", "$prefix $it") }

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
        val decoder = Decoder(lowRam)
        val tiles = decoder.tiles
        tiles.loadPage(browser, 1)
        decoder.drain()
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
        tiles.warmFolder(next, 0, next.size)
        check(!decoder.finishNext())
        check(decoder.finishNext() && tiles[next.first()] != null)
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
        browser.page(2)
        tiles.loadPage(browser, 1)
        check(!decoder.finishNext()) { "Accepted an obsolete page" }

        browser.page(1)
        tiles.loadPage(browser, 1)
        browser.page(-1)
        tiles.loadPage(browser, 1)
        check(decoder.finishNext()) { "Discarded an icon requested again during decode" }
        decoder.drain()
        decoder.checkLoaded(browser.items.subList(2 * size, 3 * size))

        tiles.previewPage(browser, 2, 1)
        tiles.clear()
        check(!decoder.finishNext()) { "A late preview repopulated stopped Home" }
        check(browser.items.none { tiles[it] != null })

        // An in-flight decode started before clear() must be discarded even if the same item is
        // requested again after clear(), then re-decoded cleanly for the new session.
        tiles.loadPage(browser, 1)
        tiles.clear()
        tiles.loadPage(browser, 1)
        check(!decoder.finishNext()) { "Accepted stale pre-clear decode after reload" }
        decoder.drain()
        decoder.checkLoaded(browser.items.subList(2 * size, 3 * size))
    }

    private fun drawerKeepsGameAndTray() {
        val decoder = Decoder(lowRam = true)
        val tiles = decoder.tiles
        val game = Entry(Fixtures.ADVANCE, java.io.File("Game.gba"), emptyMap())
        val tray = apps("tray", Shelf.TRAY_SIZE)
        val apps = apps("drawer", 73)
        val pages = AppPages(apps.size)
        tiles.loadCompanion(game, tray)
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

        // An in-flight decode of an off-screen tile is cancelled by trimToVisible.
        val folder = apps("folder", 4)
        tiles.warmFolder(folder, 0, folder.size)
        tiles.trimToVisible()
        check(!decoder.finishNext()) { "Accepted off-screen warmFolder tile after trimToVisible" }
        check(folder.none { tiles[it] != null })

        // During a grid page preview, icons from both previewed pages survive trimToVisible.
        tiles.previewPage(browser, 0, 1)
        decoder.drain()
        check(tiles.trimToVisible().isEmpty())
        decoder.checkLoaded(browser.items.take(2 * size) + browser.tray)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        visibleIconsSurvivePrefetch(lowRam = true, docked = false)
        visibleIconsSurvivePrefetch(lowRam = false, docked = false)
        visibleIconsSurvivePrefetch(lowRam = true, docked = true)
        visibleIconsSurvivePrefetch(lowRam = false, docked = true)
        folderWarmupYieldsToNewDemand()
        lateResultsFollowTheCurrentPage()
        drawerKeepsGameAndTray()
        trimToVisibleEvictsOffScreenAndCancelsOffScreenDecode()
        println("Visible icons survive prefetch, cancellation, drawer paging, trim and late results")
    }
}
