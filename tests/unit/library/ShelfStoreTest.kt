package town.aly.kirakira

import java.io.File
import org.json.JSONException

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

    private fun rejectInvalidBackupBeforeAnyWrites() {
        val prefs = Preferences.create()
        prefs.edit().putBoolean("swap", false).apply()
        ShelfStore.save(prefs, Shelf().apply { add(Shelf.TRAY, "old") })
        val original = prefs.all
        val validPrefs = """"prefs":{"swap":{"type":"boolean","value":true}}"""
        val validShelf = """"shelf":{"names":{},"rows":{"tray":["new"]}}"""
        for (backup in listOf(
            """{$validShelf,"prefs":{"swap":{"type":"string","value":"true"}}}""",
            """{$validShelf,"prefs":{"swap":{"type":"boolean","value":"true"}}}""",
            """{$validShelf,"prefs":{"plays/game":{"type":"long","value":1.5}}}""",
            """{$validPrefs,"shelf":{"names":{},"rows":{"tray":[42]}}}""",
            """{$validPrefs,"shelf":{"names":{},"rows":{},"covers":[]}}""",
            """{$validPrefs,"version":2}""",
            """{$validPrefs}trailing""",
        )) {
            val failure = runCatching { LauncherBackup.decode(backup).restore(prefs) }.exceptionOrNull()
            check(failure is JSONException) { "Accepted invalid backup $backup" }
            check(prefs.all == original)
        }
    }

    private fun backupRestoresTypedPrefsAndLayout() {
        val source = Preferences.create()
        source.edit()
            .putBoolean("swap", true)
            .putBoolean("dense", true)
            .putString("romRoot", "/新しい")
            .putString(ButtonStyle.PREF_KEY, ButtonStyle.PLAYSTATION.name)
            .putString("ra.token", "private")
            .putLong("playtime/gba/Secret.gba", 4242L)
            .putLong("plays/game", Long.MAX_VALUE)
            .putInt("manualPage/game", 7)
            .apply()
        ShelfStore.save(source, Shelf().apply { add(Shelf.TRAY, "game") })
        val encoded = LauncherBackup.export(source.all)
        check("private" !in encoded.decodeToString())
        val target = Preferences.create()
        target.edit().putString("gridDensity", "LARGE").apply()
        LauncherBackup.read(encoded.inputStream()).restore(target)
        check(target.getBoolean("swap", false))
        check(TileLayout.Density.read(target) == TileLayout.Density.COMPACT)
        check(target.getString("romRoot", null) == "/新しい")
        check(ButtonStyle.read(target) == ButtonStyle.PLAYSTATION)
        check(target.getLong("playtime/gba/Secret.gba", 0L) == 4242L)
        check(target.getLong("plays/game", 0L) == Long.MAX_VALUE)
        check(target.getInt("manualPage/game", 0) == 7)
        check(ShelfStore.read(target).order(Shelf.TRAY) == listOf("game"))
    }

    @JvmStatic
    fun main(args: Array<String>) {
        rejectInvalidBackupBeforeAnyWrites()
        backupRestoresTypedPrefsAndLayout()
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
