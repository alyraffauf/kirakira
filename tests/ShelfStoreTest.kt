package town.aly.kirakira

object ShelfStoreTest {
    @JvmStatic
    fun main(args: Array<String>) {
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

        val wrongType = Preferences.create()
        wrongType.edit().putBoolean("shelf.v1", true).apply()
        check(ShelfStore.read(wrongType).rows.isEmpty())
    }
}
