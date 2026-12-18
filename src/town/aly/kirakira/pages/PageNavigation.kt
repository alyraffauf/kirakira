package town.aly.kirakira

internal enum class Page(val title: String) {
    MENU("Menu"),
    SETTINGS("Settings"),
    APPEARANCE("Appearance"),
    LIGHT("Light theme"),
    DARK("Dark theme"),
    COMPANION("Companion"),
    LIBRARY("Library"),
    SCRAPER("Download artwork"),
    ACHIEVEMENTS("Achievements"),
    CONTROLS("Controls"),
    SYSTEM("System"),
    ACCESS("Game management");

    val isPalette
        get() = this == LIGHT || this == DARK

    // Menu keeps its final two actions (Quick controls and Settings) in the dock.
    fun tileCount(count: Int) = if (this == MENU) maxOf(0, count - 2) else count

    val isGrid
        get() = this == SETTINGS || this == MENU
}

/** Independent of the library cursor and display arrangement. Back restores the opening tile. */
internal class PageNavigation {
    private class Location(val page: Page, var index: Int, var previous: Int = index)

    private val path = ArrayDeque<Location>()
    val page
        get() = path.lastOrNull()?.page

    val parent
        get() = path.getOrNull(path.lastIndex - 1)?.page

    val index
        get() = path.lastOrNull()?.index ?: 0

    fun push(next: Page, start: Int = 0) {
        path.addLast(Location(next, start))
    }

    fun back() {
        path.removeLastOrNull()
    }

    fun close() = path.clear()

    fun snapshot(): List<Pair<Page, Int>> = path.map { it.page to it.index }

    fun restore(entries: List<Pair<Page, Int>>) {
        path.clear()
        for ((page, idx) in entries) {
            path.addLast(Location(page, maxOf(0, idx)))
        }
    }

    fun focus(index: Int) {
        val current = path.lastOrNull() ?: return
        if (current.index != index) current.previous = current.index
        current.index = index
    }

    fun move(dx: Int, dy: Int, count: Int, layout: TileLayout) {
        val current = path.lastOrNull() ?: return
        if (count == 0) return
        if (!current.page.isGrid) {
            focus(Math.floorMod(index + dy, count))
            return
        }

        val tiles = current.page.tileCount(count)
        val dockCount = count - tiles
        val rows = layout.usedRows(tiles)
        val dock = index >= tiles
        val line = if (dock) rows else index / layout.columns
        if (dy != 0) {
            val totalRows = rows + if (dockCount > 0) 1 else 0
            val next = Math.floorMod(line + dy, totalRows)
            if (next == rows && dockCount > 0) {
                val col = index % layout.columns
                val rowSize = layout.rowSize(line, tiles)
                val target = if (dockCount > 1 && col * 2 >= rowSize) tiles + 1 else tiles
                current.previous = index
                current.index = target
            } else {
                val from =
                    if (dock) current.previous.coerceIn(0, maxOf(0, tiles - 1))
                    else index
                focus(layout.nearest(from, next, tiles))
            }
        } else if (dock && dockCount > 1) {
            current.index = tiles + Math.floorMod(index - tiles + dx, dockCount)
        } else if (!dock) {
            val first = line * layout.columns
            focus(first + Math.floorMod(index - first + dx, layout.rowSize(line, tiles)))
        }
    }
}
