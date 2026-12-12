package town.aly.kirakira

import java.io.File

object RemovedTileTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val system = Entry("gba", "Game Boy Advance", Fixtures.ADVANCE, null)
        val local = Entry(Fixtures.ADVANCE, File("Local.gba"), emptyMap())
        local.hero = File("local.png")
        val shortcut = Entry(Fixtures.DS, File("Other.nds"), emptyMap())
        shortcut.hero = File("other.png")
        FolderArt.select(system, listOf(shortcut, local), shortcut, null)
        if (shortcut.hero != system.cover) {
            throw AssertionError("setup")
        }
        // After removing the shortcut, its key can still resolve elsewhere in the library.
        FolderArt.select(system, listOf(local), shortcut, null)
        val whenIndexed = system.cover
        FolderArt.select(system, listOf(local), null, null)
        if (!java.util.Objects.equals(whenIndexed, system.cover)) {
            throw AssertionError(
                "An unrelated game's availability changed the system tile: " +
                    whenIndexed +
                    " versus " +
                    system.cover
            )
        }
    }
}
