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

    // Menu keeps eight library tiles followed by the actions displayed above them.
    fun tileCount(count: Int) = if (this == MENU) minOf(count, MENU_TILES) else count

    fun tileY(layout: TileLayout, index: Int, count: Int, panel: PanelLayout) =
        layout.y(index, count, panel) + if (this == MENU) 120f else 0f

    companion object {
        const val MENU_TILES = 8
        const val MENU_ACTION_Y = PanelLayout.BAR_INSET + 140f
    }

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
        val actions = count - tiles
        val rows = layout.usedRows(tiles)
        val inActions = index >= tiles
        val line = if (inActions) rows else index / layout.columns
        if (dy != 0) {
            val next = Math.floorMod(line + dy, rows + if (actions > 0) 1 else 0)
            when {
                next == rows -> {
                    val right = layout.x(index, tiles) >= 0f
                    focus(if (actions == 2 && right) tiles + 1 else tiles)
                }
                inActions -> {
                    // Restore the originating column when possible, otherwise align with the action.
                    val previous = current.previous
                    val size = layout.rowSize(next, tiles)
                    val column = when {
                        actions == 1 -> size / 2
                        index == tiles -> size / 4
                        else -> size - 1 - size / 4
                    }
                    val aligned = previous in 0 until tiles &&
                        (actions == 1 || (layout.x(previous, tiles) >= 0f) == (index > tiles))
                    focus(if (aligned) layout.nearest(previous, next, tiles) else next * layout.columns + column)
                }
                else -> focus(layout.nearest(index, next, tiles))
            }
        } else if (inActions) {
            current.index = tiles + Math.floorMod(index - tiles + dx, actions)
        } else {
            val first = line * layout.columns
            focus(first + Math.floorMod(index - first + dx, layout.rowSize(line, tiles)))
        }
    }
}
