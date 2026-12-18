package town.aly.kirakira

import android.graphics.*
import kotlin.math.abs

/** A small persistent row. Focus never changes the grid's remembered position. */
class QuickTray(
    private val browser: Browser,
    private val art: Artwork,
    private val nowPlaying: NowPlayingStore,
    private val draw: Studio,
    width: Float,
    height: Float,
    private val colors: Palette,
) {
    private val tilePainter = SystemTile(draw)
    val middle = width / 2
    val y = height - TRAY_INSET
    val step = if (width > 1400) 116f else 105f
    private val glass = Bloom(colors, TRAY_HEIGHT)
    private val empty = Bloom(colors, 76f)
    private val focus = BarFocus(draw, colors, middle, y, step)

    fun x(i: Int): Float = focus.x(i, browser.tray.size)

    fun closest(px: Float): Int {
        val count = browser.tray.size
        if (count == 0) return -1
        return maxOf(0, minOf(count - 1, Math.round((px - x(0)) / step)))
    }

    fun hit(px: Float, py: Float): Int {
        val count = browser.tray.size
        if (count == 0 || abs(py - y) > 52) return -1
        if (px < x(0) - step * .5f || px > x(count - 1) + step * .5f) return -1
        return closest(px)
    }

    fun render(
        c: Canvas,
        progress: Float,
        previous: Int = -1,
        pressed: Int = -1,
        emptyFocused: Boolean = false,
    ) {
        render(c, progress, browser.quick, art.glass, previous, pressed, emptyFocused)
    }

    fun render(
        c: Canvas,
        progress: Float,
        focused: Int,
        base: Bitmap?,
        previous: Int = -1,
        pressed: Int = -1,
        emptyFocused: Boolean = false,
    ) {
        val count = browser.tray.size
        if (count == 0) {
            if (browser.selected() == null) return
            empty.draw(c, middle, y, 76f)
            if (emptyFocused) focus.empty(c)
            draw.glyph(
                c,
                "plus-bold",
                middle,
                y,
                if (emptyFocused) 42f else 39f,
                if (emptyFocused) colors.accentInk else colors.muted,
            )
            return
        }
        val radius = step * (count - 1) / 2 + 64
        glass.draw(c, middle, y, radius * 2)
        focus.render(c, radius, count, focused, previous, progress) { i, x, cy, scale ->
            val entry = browser.shortcutAt(i)
            val r = 33f * scale * if (i == pressed) .91f else 1f
            val icon = art.tile(entry)
            if (entry.folder() || icon == null) {
                tilePainter.draw(c, x, cy, r * 2, colors, base, icon)
            } else {
                draw.bitmap(c, icon, x - r, cy - r, x + r, cy + r, false)
            }
            if (!entry.folder() && nowPlaying.isSuspended(entry.key)) {
                draw.liveBadge(c, x - r + 10f, cy - r + 10f, 10.5f, colors)
            }
            if (entry.favorite) draw.heart(c, x + r - 10f, cy - r + 10f, 10.5f, colors)
        }
    }

    companion object {
        const val TRAY_INSET = 92f
        const val TRAY_HEIGHT = 88f
    }
}
