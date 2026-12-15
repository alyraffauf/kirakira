package town.aly.kirakira

import java.io.File

object ShelfStoreTest {
    private fun missingRomKeepsItsTraySlot() {
        val prefs = Preferences.create()
        val system = Platform("org.game", "Game", "org.game", ".gba", emptyMap(), Fixtures.ADVANCE.catalog)
        val rom = Entry(system, File("org.game.gba"), emptyMap())
        val app = Entry.app("org.game", "org.game.gba", "App")
        val library = Library().apply {
            games.add(rom)
            apps.add(app)
        }
        val initial = Browser()
        initial.rebuild(library)
        initial.shelf.add(Shelf.TRAY, rom.key)
        initial.shelf.add(Shelf.TRAY, app.key)
        ShelfStore.save(prefs, initial.shelf)

        val browser = Browser()
        browser.shelf = ShelfStore.read(prefs)
        browser.rebuild(Library().apply { apps.add(app) })
        check(browser.tray == listOf(app))
        browser.rebuild(library)
        check(browser.tray == listOf(rom, app)) { "Returning ROM lost its pin to the app" }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        missingRomKeepsItsTraySlot()
        val prefs = Preferences.create()
        val legacy =
            """
            {"names":{"folder:one":"Mixed"},"rows":{
                "systems":["gba","tray","systems","gba","folder:one"],
                "tray":["a","a","b","c","d","e","f","g","h","i"],
                "folder:one":["b","a","b","c"],
                "gba":[]
            }}
            """
        prefs.edit().putString("shelf.v1", legacy).apply()
        val shelf = ShelfStore.read(prefs)
        check(shelf.order(Shelf.HOME) == listOf("gba", "tray", "systems", "folder:one"))
        check(shelf.order(Shelf.TRAY) == listOf("a", "b", "c", "d", "e", "f", "g", "h"))
        check(shelf.order("folder:one") == listOf("b", "a", "c"))
        check(shelf.rows["gba"] == emptyList<String>())

        shelf.add("systems", "systems/one.rom")
        shelf.add("tray", "tray/two.rom")
        ShelfStore.save(prefs, shelf)
        val restored = ShelfStore.read(prefs)
        check(restored.order("systems") == listOf("systems/one.rom"))
        check(restored.order("tray") == listOf("tray/two.rom"))
        check(restored.rows == shelf.rows)

        // Corrupt non-string JSON values must trigger backup recovery instead of phantom keys.
        val corruptPrefs = Preferences.create()
        val corrupt = """{"names":{},"rows":{"tray":[null,false,1,{},[]]}}"""
        corruptPrefs.edit().putString("shelf.v1", corrupt).apply()
        val recovered = ShelfStore.read(corruptPrefs)
        check(recovered.rows.isEmpty()) { "Corrupt tray entries were not rejected: ${recovered.rows}" }
        check(corruptPrefs.getString("shelf.v1.backup", null) == corrupt)
        check(ShelfStore.lastCorruptBackup) { "lastCorruptBackup flag was not set on corrupt backup" }

        // Subsequent clean read resets lastCorruptBackup back to false.
        ShelfStore.read(prefs)
        check(!ShelfStore.lastCorruptBackup) { "lastCorruptBackup flag did not reset on clean read" }

        val wrongType = Preferences.create()
        wrongType.edit().putBoolean("shelf.v1", true).apply()
        check(ShelfStore.read(wrongType).rows.isEmpty())
        check(!ShelfStore.lastCorruptBackup)
    }
}
