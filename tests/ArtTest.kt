package town.aly.kirakira

import java.io.File

object ArtTest {
    private fun game(name: String): Entry {
        val e = Entry(Fixtures.ADVANCE, File(name + ".gba"), emptyMap())
        e.hero = File(name + ".png")
        return e
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val b = Browser()
        val id = b.shelf.create("Favorites")
        val first = game("A")
        val second = game("B")
        val original = Entry(id, "Favorites", null, null)
        for (e in listOf(first, second)) {
            b.index.put(e.key, e)
            b.shelf.add(id, e.key)
        }
        b.index.put(id, original)
        b.shelf.add(Shelf.TRAY, id)
        b.refreshTray()
        b.open(id)
        original.count = b.items.size
        FolderArt.select(original, b.items, null, null)
        b.beginMove()
        b.go(1)
        b.finishMove(true)
        b.open(Shelf.HOME)
        val home = checkNotNull(b.selected())
        if (
            second.hero != home.cover ||
                first.hero != home.hero ||
                !(listOf(second.hero) == home.previews)
        ) {
            throw AssertionError(
                "Expected B tile, A banner and B preview after moving A past B, got " +
                    home.cover +
                    ", " +
                    home.hero +
                    ", " +
                    home.previews
            )
        }
        if (b.tray[0] !== home || home === original || home.count != 2) {
            throw AssertionError("Home and tray must share a fresh folder for the artwork caches")
        }
    }
}
