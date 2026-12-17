package town.aly.kirakira

import java.io.File

object AppRefreshTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val changes = LibraryChanges()
        changes.packagesChanged(listOf("test.player", "test.player"))
        check(!changes.needsScan)
        val inFlight = changes.drain()
        changes.packagesChanged(listOf("test.clock"))
        check(inFlight == setOf("test.player") && changes.drain() == setOf("test.clock"))
        changes.packagesChanged(listOf(SystemCatalog.ES_DE_PACKAGE))
        changes.packagesChanged(listOf("test.player"))
        check(changes.needsScan)
        changes.drain()
        check(!changes.needsScan)
        changes.storageChanged()
        check(changes.needsScan)

        val game = Entry(Fixtures.ADVANCE, File("Game.gba"), emptyMap())
        val system = Entry(Fixtures.ADVANCE.folder, "GBA", Fixtures.ADVANCE)
        val player = Entry.app("test.player", "Main", "Player")
        val old = Entry.app("test.player", "Old", "Player settings")
        val clock = Entry.app("test.clock", "Clock", "Clock")
        val library = Library().apply {
            games.add(game)
            systems.add(system)
            apps.addAll(listOf(clock, player, old))
        }
        val browser = Browser()
        val mixed = browser.shelf.create("Mixed")
        browser.shelf.add(mixed, game.key)
        browser.shelf.add(mixed, player.key)
        browser.pin(player.key)
        browser.pin(clock.key)
        browser.rebuild(library)
        val systemFolder = browser.find(system.key)
        browser.open(Browser.APPS)
        browser.focus(player.key)
        browser.focusTray(1)

        val previous = library.apps
        val renamed = Entry.app("test.player", "Main", "Audio").apply { favorite = true }
        val added = Entry.app("test.player", "New", "Radio")
        val packages = setOf("test.player")
        browser.replaceApps(packages, listOf(added, renamed))
        check(previous == listOf(clock, player, old))
        check(browser.items == listOf(renamed, clock, added))
        check(browser.selected() === renamed && browser.highlighted() === clock)
        check(browser.find(old.key) == null && browser.find(added.key) === added)
        check(browser.find(game.key) === game && browser.find(system.key) === systemFolder)
        check(browser.library === library && library.appForPackage("test.player") === renamed)
        check(browser.contents(mixed) == listOf(game, renamed))

        browser.open(mixed)
        browser.focusTray(1)
        browser.replaceApps(packages, emptyList())
        check(browser.items == listOf(game) && browser.find(mixed)?.count == 1)
        check(browser.highlighted() === clock && browser.tray == listOf(clock))
        check(browser.pinnedKeys() == listOf(player.key, clock.key))

        browser.replaceApps(packages, listOf(renamed))
        check(browser.items == listOf(game, renamed) && browser.find(mixed)?.count == 2)
        check(browser.tray == listOf(renamed, clock) && browser.highlighted() === clock)
        browser.open(Browser.FAVORITES)
        check(browser.items == listOf(renamed))
        browser.replaceApps(packages, listOf(player))
        check(browser.items.isEmpty())
        browser.search("player")
        check(browser.items == listOf(player))
        browser.replaceApps(packages, listOf(renamed))
        check(browser.items.isEmpty())

        browser.open(system.key)
        browser.replaceApps(packages, emptyList())
        check(browser.items == listOf(game) && browser.selected() === game)
        check(browser.find(system.key) === systemFolder)

        val legacy = Browser()
        legacy.pin("test.player/Main")
        legacy.rebuild(Library())
        check(legacy.replaceApps(packages, listOf(player)))
        check(legacy.tray == listOf(player))
    }
}
