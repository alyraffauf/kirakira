package town.aly.kirakira

/** The launcher grid in design units. Home and its menus center each partially filled row. */
internal class TileLayout
private constructor(
    val columns: Int,
    val rows: Int,
    val tile: Float,
    val pitch: Float,
    private val row: Float,
    private val top: Float,
    private val centered: Boolean,
) {
    fun usedRows(count: Int) = (count + columns - 1) / columns

    fun rowSize(line: Int, count: Int) = minOf(columns, count - line * columns)

    fun lineStart(line: Int, count: Int): Float {
        val size = if (centered) rowSize(line, count) else columns
        return -(size - 1) * pitch / 2
    }

    /** Horizontal offset from the panel center. */
    fun x(index: Int, count: Int) = lineStart(index / columns, count) + index % columns * pitch

    fun step(panel: PanelLayout) = row + panel.rowGap(rows)

    fun y(index: Int, count: Int, panel: PanelLayout): Float {
        val spare = if (centered) maxOf(0, rows - usedRows(count)) else 0
        return top + panel.rowGap(rows) + (index / columns + spare * .5f) * step(panel)
    }

    /** Nearest tile in another centered row, breaking ties to the right. */
    fun nearest(index: Int, line: Int, count: Int): Int {
        val size = rowSize(line, count)
        val shift = Math.round((size - rowSize(index / columns, count)) / 2f)
        return line * columns + (index % columns + shift).coerceIn(0, size - 1)
    }

    companion object {
        const val LIFT = .042f
        const val ZOOM = .122f
        const val HALO_RADIUS = .76f
        const val TICK_OFFSET = .668f
        const val TICK_HALF = .108f

        private val home = TileLayout(4, 2, 224f, 287f, 300f, 304f, true)
        private val wideHome = TileLayout(5, 2, 264f, 340f, 354f, 327f, true)
        private val games = TileLayout(5, 2, 181f, 236f, 239f, 267f, false)
        private val wideGames = TileLayout(7, 3, 168f, 247f, 216f, 233f, false)
        private val denseHome = TileLayout(6, 3, 137f, 196f, 177f, 264f, true)
        private val denseWideHome = TileLayout(9, 4, 130f, 197f, 173f, 261f, true)
        private val denseGames = TileLayout(6, 3, 137f, 196f, 177f, 221f, false)
        private val denseWideGames = TileLayout(9, 4, 130f, 197f, 173f, 218f, false)

        fun forPanel(wide: Boolean, dense: Boolean, overview: Boolean) =
            when {
                dense && overview -> if (wide) denseWideHome else denseHome
                dense -> if (wide) denseWideGames else denseGames
                overview -> if (wide) wideHome else home
                else -> if (wide) wideGames else games
            }
    }
}
