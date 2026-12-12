package town.aly.kirakira

import android.graphics.*
import android.graphics.Shader.TileMode.CLAMP
import kotlin.math.abs

/** A small persistent row. Focus never changes the grid's remembered position. */
class QuickTray(
    private val home: Home,
    private val draw: Studio,
    width: Float,
    height: Float,
    private val colors: Palette = home.palette,
) {
    private val browser = home.browser
    val middle = width / 2
    val y = height - 76
    val step = if (width > 1400) 116f else 105f
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG)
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
        glass.setShader(
            LinearGradient(
                0f,
                y - 57,
                0f,
                y + 57,
                colors.trayRamp,
                null,
                CLAMP,
            )
        )
        sheen.setShader(
            LinearGradient(
                0f,
                y - 56,
                0f,
                y - 4,
                if (colors.dark) intArrayOf(0x22ffffff, 0x06ffffff, 0x00ffffff)
                else intArrayOf(0x66ffffff, 0x18ffffff, 0x00ffffff),
                floatArrayOf(0f, .55f, 1f),
                CLAMP,
            )
        )
        rim.style = Paint.Style.STROKE
        rim.strokeWidth = 2.5f
        rim.setShader(
            LinearGradient(
                0f,
                y - 56,
                0f,
                y + 56,
                if (colors.dark) intArrayOf(0x52ffffff, 0x1cd8dce4, 0x32ffffff)
                else intArrayOf(0xf8ffffff.toInt(), 0xa6d0ddec.toInt(), 0xeaffffff.toInt()),
                floatArrayOf(0f, .52f, 1f),
                CLAMP,
            )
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

    fun render(c: Canvas, progress: Float, previous: Int = -1, pressed: Int = -1) {
        render(c, progress, browser.quick, home.art.glass, previous, pressed)
    }

    fun render(
        c: Canvas,
        progress: Float,
        focused: Int,
        base: Bitmap?,
        previous: Int = -1,
        pressed: Int = -1,
    ) {
        val count = browser.tray.size
        if (count == 0) {
            if (browser.selected() == null) return
            draw.box(
                c,
                middle - 45,
                y - 40,
                middle + 45,
                y + 49,
                45f,
                colors.color(0x16395875, 0x4c02060e),
            )
            c.drawCircle(middle, y, 42f, glass)
            c.drawCircle(middle, y, 42f, rim)
            draw.glyphs.draw(c, "plus-bold", middle, y, 42f, colors.muted)
            return
        }
        val radius = step * (count - 1) / 2 + 68
        // Layered ambient float + contact shadow beneath the frosted pill.
        draw.box(
            c,
            middle - radius - 4,
            y - 51,
            middle + radius + 4,
            y + 66,
            60f,
            colors.color(0x12395875, 0x3a01040a),
        )
        draw.box(
            c,
            middle - radius - 1,
            y - 53,
            middle + radius + 1,
            y + 61,
            57f,
            colors.color(0x18395875, 0x4802060e),
        )
        c.drawRoundRect(middle - radius, y - 56, middle + radius, y + 56, 56f, 56f, glass)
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
        c.drawRect(middle - radius, y - 56, middle + radius, y - 4, sheen)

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
        c.drawRoundRect(middle - radius, y - 56, middle + radius, y + 56, 56f, 56f, rim)
        for (i in 0 until count) {
            val entry = browser.tray[i]
            val lift =
                when {
                    i == focused -> t
                    moving && i == previous -> 1f - t
                    else -> 0f
                }
            val x = x(i)
            val cy = if (home.glow) y - 5f * lift else y
            val r = (37f + 2f * lift) * if (i == pressed) .91f else 1f
            if (entry.folder()) {
                val edge = 1.25f * r
                draw.bitmap(c, base, x - edge, cy - edge, x + edge, cy + edge, false)
            }
            val icon = home.art.tile(entry)
            if (icon != null) {
                draw.bitmap(c, icon, x - r, cy - r, x + r, cy + r, false)
            } else {
                draw.box(c, x - r, cy - r, x + r, cy + r, 21f, colors.tile)
            }
            if (entry.favorite) draw.heart(c, x + r - 11f, cy - r + 11f, 11.5f, colors)
        }
    }

    private fun highlight(c: Canvas, x: Float, amount: Float) {
        if (amount <= 0f) return
        val alpha = (amount * 255).toInt()
        val ink = Palette.withAlpha(colors.accentInk, alpha)
        if (!home.glow) {
            draw.brackets(c, colors, x, y, 43f, ink)
            return
        }
        glow.alpha = alpha
        c.save()
        c.translate(x, y + 30f)
        c.scale(1f, 1.28f)
        c.drawCircle(0f, 0f, 76f, glow)
        c.restore()
        draw.box(c, x - 13f, y + 39f, x + 13f, y + 44f, 2.5f, ink)
    }
}
