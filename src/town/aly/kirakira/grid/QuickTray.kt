package town.aly.kirakira

import android.graphics.*
import android.graphics.Shader.TileMode.CLAMP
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
    val y = height - PanelLayout.BAR_INSET
    val step = if (width > 1400) 116f else 105f
    private val glass = Bloom(colors, PanelLayout.BAR_HEIGHT)
    private val empty = Bloom(colors, 84f)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillClip = Path()

    init {
        glow.shader =
            RadialGradient(
                0f,
                0f,
                76f,
                intArrayOf(
                    Palette.withAlpha(colors.accent, if (colors.dark) 148 else 102),
                    Palette.withAlpha(colors.accent, if (colors.dark) 76 else 52),
                    Palette.withAlpha(colors.accent, 0),
                ),
                floatArrayOf(0f, .52f, 1f),
                CLAMP,
            )
    }

    fun x(i: Int): Float = middle + (i - (browser.tray.size - 1) * .5f) * step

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
            if (emptyFocused) {
                val r = 42f
                pillClip.rewind()
                pillClip.addCircle(middle, y, r, Path.Direction.CW)
                c.save()
                c.clipPath(pillClip)
                glow.alpha = 255
                c.translate(middle, y + 22f)
                c.drawCircle(0f, 0f, 76f, glow)
                c.restore()
                draw.box(c, middle - r, y - r, middle + r, y + r, r, colors.selection)
                draw.edge(
                    c,
                    middle - r,
                    y - r,
                    middle + r,
                    y + r,
                    r,
                    Palette.withAlpha(colors.accent, if (colors.dark) 0xd8 else 0xc0),
                    3.5f,
                )
            }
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
        pillClip.rewind()
        pillClip.addRoundRect(
            middle - radius,
            y - 56,
            middle + radius,
            y + 56,
            56f,
            56f,
            Path.Direction.CW,
        )
        c.save()
        c.clipPath(pillClip)

        val t = Motion.spring(progress, 0f)
        val active = focused in 0 until count
        val moving = active && previous in 0 until count && previous != focused && t < 1f
        if (active) {
            // Glide between neighbors. Wrapping must never highlight the slots in between.
            if (moving && abs(focused - previous) == 1) {
                highlight(c, x(previous) + (focused - previous) * step * t, 1f)
            } else {
                if (moving) highlight(c, x(previous), 1f - t)
                highlight(c, x(focused), t)
            }
        }
        c.restore()
        for (i in 0 until count) {
            val entry = browser.shortcutAt(i)
            val lift =
                when {
                    i == focused -> t
                    moving && i == previous -> 1f - t
                    else -> 0f
                }
            val x = x(i)
            val cy = y - 5f * lift
            val r = (37f + 2f * lift) * if (i == pressed) .91f else 1f
            val icon = art.tile(entry)
            if (entry.folder() || icon == null) {
                tilePainter.draw(c, x, cy, r * 2, colors, base, icon)
            } else {
                draw.bitmap(c, icon, x - r, cy - r, x + r, cy + r, false)
            }
            if (!entry.folder() && nowPlaying.isSuspended(entry.key)) {
                draw.liveBadge(c, x - r + 11f, cy - r + 11f, 11.5f, colors)
            }
            if (entry.favorite) draw.heart(c, x + r - 11f, cy - r + 11f, 11.5f, colors)
        }
    }

    private fun highlight(c: Canvas, x: Float, amount: Float) {
        if (amount <= 0f) return
        val alpha = (amount * 255).toInt()
        val ink = Palette.withAlpha(colors.accentInk, alpha)
        glow.alpha = alpha
        c.save()
        c.translate(x, y + 30f)
        c.scale(1f, 1.28f)
        c.drawCircle(0f, 0f, 76f, glow)
        c.restore()
        draw.box(c, x - 13f, y + 39f, x + 13f, y + 44f, 2.5f, ink)
    }
}
