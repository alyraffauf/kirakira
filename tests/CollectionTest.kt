package town.aly.kirakira

import java.io.File
import java.util.*

object CollectionTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val b = Browser()
        val library = Library()
        val a = Entry(Fixtures.ADVANCE, File("First.gba"), emptyMap())
        val z = Entry(Fixtures.COLOR, File("Last.gbc"), emptyMap())
        val app = Entry.app("test.app", "test.app.Main", "Clock")
        library.games.addAll(listOf(a, z))
        library.apps.add(app)
        b.shelf.add(Shelf.TRAY, a.key)
        val mixed = b.shelf.create("Mixed")
        b.shelf.add(mixed, app.key)
        b.shelf.add(mixed, a.key)
        b.rebuild(library)
        b.open(mixed)
        check(b.items == listOf(app, a) && !app.folder())
        check(app.key == "app:test.app/test.app.Main")
        a.favorite = true
        app.favorite = true
        b.open(Browser.FAVORITES)
        check((b.items == listOf(app, a))) { "missing app favorite or incorrect title order" }
        b.quick = 0
        a.favorite = false
        b.refreshCollection(Browser.FAVORITES)
        check((b.items == listOf(app)) && b.selected() === app && b.highlighted() === a)
        app.favorite = false
        b.refreshCollection(Browser.FAVORITES)
        check(b.items.isEmpty() && b.selected() == null && b.highlighted() === a)
        check((b.tray == listOf(a))) { "Removing the last favorite changed the tray" }
        a.lastPlayed = 2L
        z.lastPlayed = 1L
        b.open(Browser.RECENT)
        b.focus(z.key)
        z.lastPlayed = 3L
        b.refreshCollection(Browser.RECENT)
        check((b.items == listOf(z, a)) && b.selected() === z)
        b.quick = 0
        a.lastPlayed = 4L
        b.refreshCollection(Browser.RECENT)
        check((b.items == listOf(a, z)) && b.selected() === z && b.highlighted() === a)
        val prefs = Preferences.create()
        val imported = Entry(Fixtures.ADVANCE, checkNotNull(a.rom), mapOf("favorite" to "true"))
        Library.readPreferences(imported, prefs)
        check(imported.favorite)
        prefs
            .edit()
            .putBoolean("star/" + a.key, false)
            .putBoolean("star/" + app.key, true)
            .putLong("play/" + a.key, 42L)
            .apply()
        Library.readPreferences(imported, prefs)
        Library.readPreferences(app, prefs)
        check(!imported.favorite && imported.lastPlayed == 42L)
        check(app.favorite)

        // ROM and Android app with matching folder/filename vs package/class must never collide.
        val collidingPlatform =
            Platform("com.example", "Example", "com.example", ".Main", emptyMap(), Fixtures.catalog())
        val collidingRom = Entry(collidingPlatform, File("com.example.Main"), emptyMap())
        val collidingApp = Entry.app("com.example", "com.example.Main", "Example App")
        check(collidingRom.key != collidingApp.key)
        val colLib = Library()
        colLib.games.add(collidingRom)
        colLib.systems.add(Entry(collidingPlatform.folder, collidingPlatform.title, collidingPlatform))
        colLib.apps.add(collidingApp)
        val colBrowser = Browser()
        colBrowser.shelf.add(Shelf.TRAY, collidingRom.key)
        colBrowser.shelf.add(Shelf.TRAY, collidingApp.key)
        colBrowser.rebuild(colLib)
        check(colBrowser.tray == listOf(collidingRom, collidingApp)) {
            "ROM and app keys collided in tray: ${colBrowser.tray.map { it.key }}"
        }

        val isolated = Preferences.create()
        Library.setFavorite(collidingRom, isolated, true)
        val freshRom = Entry(collidingPlatform, File("com.example.Main"), emptyMap())
        val freshApp = Entry.app("com.example", "com.example.Main", "Example App")
        Library.readPreferences(freshRom, isolated)
        Library.readPreferences(freshApp, isolated)
        check(freshRom.favorite && !freshApp.favorite) { "ROM favorite leaked to the app on rescan" }

        // An Android app's legacy "star/<pkg>/<cls>" favorite must NEVER bleed onto a ROM with the same key.
        val appLegacyPrefs = Preferences.create()
        appLegacyPrefs.edit().putBoolean("star/com.example/com.example.Main", true).apply()
        val bleedRom = Entry(collidingPlatform, File("com.example.Main"), emptyMap())
        val bleedApp = Entry.app("com.example", "com.example.Main", "Example App")
        Library.readPreferences(bleedRom, appLegacyPrefs)
        Library.readPreferences(bleedApp, appLegacyPrefs)
        check(!bleedRom.favorite) { "Legacy app favorite bled onto ROM with matching key" }
        check(bleedApp.favorite) { "Legacy app favorite failed to migrate to app" }

        // Legacy unprefixed app keys in shelf, star/, and dual/ migrate transparently.
        val migBrowser = Browser()
        migBrowser.shelf.add(Shelf.TRAY, "test.app/test.app.Main")
        migBrowser.rebuild(library)
        check(migBrowser.tray == listOf(app)) { "Legacy app tray key did not migrate" }
        val legacyPrefs = Preferences.create()
        legacyPrefs
            .edit()
            .putBoolean("star/test.app/test.app.Main", true)
            .putBoolean("dual/test.app/test.app.Main", true)
            .apply()
        val legacyApp = Entry.app("test.app", "test.app.Main", "Clock")
        Library.readPreferences(legacyApp, legacyPrefs)
        check(legacyApp.favorite) { "Legacy app favorite pref did not migrate" }
        check(Library.dualScreen(legacyApp, legacyPrefs)) { "Legacy app dual pref did not migrate" }
        println("Mixed favorites, local overrides, recent order and tray focus passed")
    }
}
