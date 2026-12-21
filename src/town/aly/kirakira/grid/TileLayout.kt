package town.aly.kirakira

import android.content.SharedPreferences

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
    val density: Density = Density.MEDIUM,
) {
    enum class Density(val label: String) {
        LARGE("Large"),
        MEDIUM("Medium"),
        COMPACT("Compact");

        fun next(delta: Int = 1): Density =
            entries[Math.floorMod(ordinal + delta, entries.size)]

        companion object {
            const val PREF_KEY = "gridDensity"
            const val LEGACY_PREF_KEY = "dense"

            fun read(prefs: SharedPreferences): Density {
                val saved =
                    try {
                        prefs.getString(PREF_KEY, null)
                    } catch (_: ClassCastException) {
                        null
                    }
                if (saved != null) {
                    entries.firstOrNull { it.name == saved }?.let { return it }
                }
                val legacyDense =
                    try {
                        prefs.getBoolean(LEGACY_PREF_KEY, false)
                    } catch (_: ClassCastException) {
                        false
                    }
                return if (legacyDense) COMPACT else MEDIUM
            }

            fun write(prefs: SharedPreferences, density: Density) {
                prefs
                    .edit()
                    .putString(PREF_KEY, density.name)
                    .putBoolean(LEGACY_PREF_KEY, density == COMPACT)
                    .apply()
            }
        }
    }

    fun capacity() = columns * rows

    fun usedRows(count: Int) = (count + columns - 1) / columns

    fun rowSize(line: Int, count: Int) = minOf(columns, count - line * columns)

    fun lineStart(line: Int, count: Int): Float {
        val size = if (centered) rowSize(line, count) else columns
        return -(size - 1) * pitch / 2
    }

    /** Horizontal offset from the panel center. */
    fun x(index: Int, count: Int) = lineStart(index / columns, count) + index % columns * pitch

    fun step(panel: PanelLayout) = row + panel.rowGap(rows)

    /**
     * Optical-area-balanced game box height for a clamped cover aspect ratio (`width / height`).
     * The matching width is `boxHeight(panel, clampedAspect) * clampedAspect`, preserving exact
     * cover proportions while keeping neighbors, toolbars, and captions clear on every grid.
     */
    fun boxHeight(panel: PanelLayout, clampedAspect: Float): Float {
        val rawWidth = tile * Math.pow(clampedAspect.toDouble(), BOX_AREA_EXPONENT).toFloat()
        val rawHeight = rawWidth / clampedAspect
        val maxWidth = minOf(tile * MAX_BOX_WIDTH_RATIO, pitch * MAX_CELL_FILL_X)
        val stepSize = step(panel)
        val maxHeight =
            if (centered) {
                tile
            } else {
                val bottomRowY = top + panel.rowGap(rows) + (rows - 1) * stepSize
                val titleSize = if (panel.wide) 49f else 46f
                val titleY = panel.height - if (panel.wide) 218f else 258f
                val titleTop = titleY - titleSize * .36f - 22f
                val tickGap = tile * (TICK_OFFSET - .5f * (1f + ZOOM))
                val clearBelow = titleTop - 2f - (bottomRowY - tile * LIFT) - tickGap - 6f
                val captionMax = maxOf(tile, (clearBelow * 2f) / (1f + ZOOM))
                minOf(tile * MAX_BOX_HEIGHT_RATIO, stepSize * MAX_CELL_FILL_Y, captionMax)
            }
        return minOf(rawHeight, maxWidth / clampedAspect, maxHeight)
    }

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
        const val MIN_BOX_ASPECT = .68f
        const val MAX_BOX_ASPECT = 1.44f
        private const val BOX_AREA_EXPONENT = .38
        private const val MAX_BOX_WIDTH_RATIO = 1.15f
        private const val MAX_BOX_HEIGHT_RATIO = 1.12f
        private const val MAX_CELL_FILL_X = .84f
        private const val MAX_CELL_FILL_Y = .83f

        fun clampBoxAspect(aspect: Float): Float =
            if (aspect.isFinite() && aspect > 0f) aspect.coerceIn(MIN_BOX_ASPECT, MAX_BOX_ASPECT)
            else 1f

        private val largeHome = TileLayout(3, 2, 236f, 354f, 292f, 284f, true, Density.LARGE)
        private val largeWideHome = TileLayout(4, 2, 280f, 406f, 356f, 314f, true, Density.LARGE)
        private val largeGames = TileLayout(4, 2, 200f, 278f, 262f, 266f, false, Density.LARGE)
        private val largeWideGames = TileLayout(5, 2, 248f, 334f, 330f, 310f, false, Density.LARGE)

        private val home = TileLayout(4, 2, 224f, 287f, 300f, 304f, true, Density.MEDIUM)
        private val wideHome = TileLayout(5, 2, 264f, 340f, 354f, 327f, true, Density.MEDIUM)
        private val games = TileLayout(5, 2, 181f, 236f, 239f, 267f, false, Density.MEDIUM)
        private val wideGames = TileLayout(7, 3, 168f, 247f, 216f, 237f, false, Density.MEDIUM)

        private val denseHome = TileLayout(6, 3, 137f, 196f, 177f, 264f, true, Density.COMPACT)
        private val denseWideHome = TileLayout(9, 4, 130f, 197f, 170f, 254f, true, Density.COMPACT)
        private val denseGames = TileLayout(6, 3, 137f, 196f, 177f, 221f, false, Density.COMPACT)
        private val denseWideGames = TileLayout(9, 4, 130f, 197f, 169f, 213f, false, Density.COMPACT)

        private val dockedLargeHome = TileLayout(6, 2, 220f, 286f, 310f, 345f, true, Density.LARGE)
        private val dockedLargeGames = TileLayout(6, 3, 172f, 278f, 228f, 249f, false, Density.LARGE)
        private val dockedMediumHome = TileLayout(7, 3, 176f, 248f, 236f, 266f, true, Density.MEDIUM)
        private val dockedMediumGames = TileLayout(8, 4, 132f, 218f, 172f, 219f, false, Density.MEDIUM)
        private val dockedCompactHome = TileLayout(10, 5, 110f, 176f, 143f, 206f, true, Density.COMPACT)
        private val dockedCompactGames = TileLayout(10, 5, 104f, 176f, 135f, 198f, false, Density.COMPACT)

        private val hub3x2Narrow = TileLayout(3, 2, 236f, 344f, 292f, 288f, true)
        private val hub3x2Wide = TileLayout(3, 2, 268f, 412f, 346f, 322f, true)
        private val hub4x2Narrow = TileLayout(4, 2, 220f, 287f, 296f, 298f, true)
        private val hub4x2Wide = TileLayout(4, 2, 256f, 368f, 344f, 322f, true)

        fun forPanel(
            wide: Boolean,
            density: Density,
            overview: Boolean,
            docked: Boolean = false,
        ): TileLayout =
            if (docked && wide) {
                when (density) {
                    Density.LARGE -> if (overview) dockedLargeHome else dockedLargeGames
                    Density.MEDIUM -> if (overview) dockedMediumHome else dockedMediumGames
                    Density.COMPACT -> if (overview) dockedCompactHome else dockedCompactGames
                }
            } else {
                when (density) {
                    Density.LARGE ->
                        if (overview) (if (wide) largeWideHome else largeHome)
                        else (if (wide) largeWideGames else largeGames)
                    Density.MEDIUM ->
                        if (overview) (if (wide) wideHome else home)
                        else (if (wide) wideGames else games)
                    Density.COMPACT ->
                        if (overview) (if (wide) denseWideHome else denseHome)
                        else (if (wide) denseWideGames else denseGames)
                }
            }

        // Fixed navigation hubs (Settings = 5..6 tiles, Menu = 7..8 tiles) keep balanced 3x2 / 4x2
        // proportions regardless of the ROM library's Large/Medium/Compact grid density.
        @Suppress("UNUSED_PARAMETER")
        fun forMenu(panel: PanelLayout, density: Density, tiles: Int): TileLayout =
            when {
                tiles <= 6 -> if (panel.wide) hub3x2Wide else hub3x2Narrow
                tiles <= 8 -> if (panel.wide) hub4x2Wide else hub4x2Narrow
                else -> forPanel(panel, Density.MEDIUM, overview = true)
            }

        fun forPanel(panel: PanelLayout, density: Density, overview: Boolean): TileLayout =
            forPanel(panel.wide, density, overview, panel.docked)

        fun forPanel(wide: Boolean, dense: Boolean, overview: Boolean): TileLayout =
            forPanel(wide, if (dense) Density.COMPACT else Density.MEDIUM, overview, docked = false)
    }
}
