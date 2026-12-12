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
        check(app.key == "test.app/test.app.Main")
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
        println("Mixed favorites, local overrides, recent order and tray focus passed")
    }
}
