package town.aly.kirakira

import android.graphics.*
import kotlin.math.abs

/** A small persistent row. Focus never changes the grid's remembered position. */
class QuickTray internal constructor(
    private val browser: Browser,
    private val art: Artwork,
    private val nowPlaying: NowPlayingStore,
    private val draw: Studio,
    width: Float,
    height: Float,
    private val colors: Palette,
    private val glass: Bloom = Bloom(colors, PanelLayout.BAR_HEIGHT),
    private val empty: Bloom = Bloom(colors, 84f),
) {
    private val tilePainter = SystemTile(draw)
    private val folderSrc = Rect()
    private val folderDst = RectF()
    private val folderClip = Path()

    private fun drawFolderShortcut(
        c: Canvas,
        entry: Entry,
        x: Float,
        cy: Float,
        r: Float,
        base: Bitmap?,
        icon: Bitmap?,
    ) {
        tilePainter.draw(c, x, cy, r * 2, colors, base, null)
        val system = entry.system
        if (entry.cover == null && system?.portrait != null) {
            c.save()
            c.translate(x, cy)
            val pScale = r / 118f
            c.scale(pScale, pScale)
            draw.portrait(c, system)
            c.restore()
            return
        }
        if (entry.cover != null && icon != null) {
            // Sample the cropped cover artwork from SystemTile.face without its bottom text label.
            val inset = r * .08f
            val half = r - inset
            folderClip.squircle(x, cy, half)
            val leftPx = (icon.width * 76f / 320f).toInt()
            val topPx = (icon.height * 35f / 320f).toInt()
            val rightPx = (icon.width * 244f / 320f).toInt()
            val botPx = (icon.height * 203f / 320f).toInt()
            folderSrc.set(leftPx, topPx, rightPx, botPx)
            folderDst.set(x - half, cy - half, x + half, cy + half)
            c.save()
            c.clipPath(folderClip)
            c.drawBitmap(icon, folderSrc, folderDst, draw.fill(Color.WHITE))
            c.restore()
            val badgeR = maxOf(10f, r * .28f)
            val bx = x + r - badgeR * .75f
            val by = cy + r - badgeR * .75f
            c.drawCircle(bx, by, badgeR, draw.fill(colors.color(0xf4fffcff.toInt(), 0xf2202430.toInt())))
            draw.glyph(c, "folder-open-fill", bx, by, badgeR * 1.28f, colors.accent)
            return
        }
        draw.glyph(c, "folder-open-fill", x, cy, r * 1.08f, colors.accent)
    }
    val middle = width / 2
    val y = height - PanelLayout.BAR_INSET
    val step = if (width > 1400) 116f else 105f
    private val focus = BarFocus(draw, colors, middle, y, step)

    fun x(i: Int): Float = focus.x(i, browser.tray.size)

    fun closest(px: Float): Int {
        val count = browser.tray.size
        if (count == 0) return -1
        return maxOf(0, minOf(count - 1, Math.round((px - x(0)) / step)))
    }

    fun hit(px: Float, py: Float): Int {
        val count = browser.tray.size
        if (count == 0 || abs(py - y) > 69) return -1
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
            empty.draw(c, middle, y, 84f)
            if (emptyFocused) focus.empty(c)
            draw.glyph(
                c,
                "plus-bold",
                middle,
                y,
                if (emptyFocused) 45f else 42f,
                if (emptyFocused) colors.accentInk else colors.muted,
            )
            return
        }
        val radius = step * (count - 1) / 2 + 68
        glass.draw(c, middle, y, radius * 2)
        focus.render(c, radius, count, focused, previous, progress) { i, x, cy, scale ->
            val entry = browser.shortcutAt(i)
            val r = 37f * scale * if (i == pressed) .91f else 1f
            val icon = art.tile(entry)
            if (entry.folder()) {
                drawFolderShortcut(c, entry, x, cy, r, base, icon)
            } else {
                tilePainter.draw(c, x, cy, r * 2, colors, base, icon, r * .072f)
            }
            if (!entry.folder() && nowPlaying.isSuspended(entry.key)) {
                draw.liveBadge(c, x - r + 11f, cy - r + 11f, 11.5f, colors)
            }
            if (entry.favorite) draw.heart(c, x + r - 11f, cy - r + 11f, 11.5f, colors)
        }
    }
}
