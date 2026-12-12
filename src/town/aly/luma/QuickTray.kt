package town.aly.luma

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
    private val pillClip = Path()

    init {
        glass.setShader(
            LinearGradient(
                0f,
                y - 57,
                0f,
                y + 57,
                if (colors.dark)
                    intArrayOf(0xe22a2c34.toInt(), 0xee16181e.toInt(), 0xf41c1e24.toInt())
                else intArrayOf(0xf2ffffff.toInt(), 0xa4f8fbff.toInt(), 0xd4ebf2fa.toInt()),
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

    fun closest(px: Float): Int =
        maxOf(0, minOf(browser.tray.size - 1, Math.round((px - x(0)) / step)))

    fun hit(px: Float, py: Float): Int {
        if (browser.tray.isEmpty() || abs(py - y) > 69) return -1
        val i = closest(px)
        return if (abs(px - x(i)) <= step * .5f) i else -1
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
        c.restore()
        c.drawRoundRect(middle - radius, y - 56, middle + radius, y + 56, 56f, 56f, rim)

        val spring = Motion.spring(progress, 1.32f)
        val wobble = Motion.wobble(progress)
        val hasGlide = focused in 0 until count && previous in 0 until count && previous != focused
        if (focused in 0 until count) {
            val targetX = x(focused)
            val fromX = if (hasGlide) x(previous) else targetX
            val glideX = fromX + (targetX - fromX) * spring
            val barHalf = 15f + (if (hasGlide) 13f * Motion.peak(progress) else 0f)
            // Flowing mint bloom + glossy jelly underline pill gliding between tray slots.
            draw.bitmap(
                c,
                home.art.halo,
                glideX - 68,
                y - 14 * spring - 68,
                glideX + 68,
                y - 14 * spring + 68,
                false,
            )
            draw.jellyPill(
                c,
                glideX - barHalf,
                y + 42.5f,
                glideX + barHalf,
                y + 50.5f,
                colors.color(0xff049c8d.toInt(), 0xff67ffe4.toInt()),
                colors.color(0x2c049c8d, 0x4067ffe4),
            )
        }
        val settle = 1f - Motion.smooth(minOf(1f, progress * 1.45f))
        val hopDir =
            if (hasGlide) (if (focused > previous) 1f else -1f)
            else if ((focused and 1) == 0) 1f else -1f
        for (i in 0 until count) {
            val entry = browser.tray[i]
            val picked = i == focused
            val departing = hasGlide && i == previous && settle > 0.01f
            val t = if (picked) spring else if (departing) settle else 0f
            val press = if (i == pressed) .91f else 1f
            val x = x(i)
            val cy = y - 14 * t
            val r = (37 + 10.5f * t) * press
            c.save()
            if (picked && wobble != 0f) {
                c.translate(x, cy)
                c.rotate(hopDir * 2.6f * wobble)
                c.scale(1f + .055f * wobble, 1f - .05f * wobble)
                c.translate(-x, -cy)
            }
            if (entry.folder()) {
                val edge = 1.25f * r
                draw.bitmap(
                    c,
                    if (picked) home.art.litGlass else base,
                    x - edge,
                    cy - edge,
                    x + edge,
                    cy + edge,
                    false,
                )
            }
            val icon = home.art.tile(entry)
            if (icon != null) {
                draw.bitmap(c, icon, x - r, cy - r, x + r, cy + r, false)
            } else {
                draw.box(c, x - r, cy - r, x + r, cy + r, 21f, colors.tile)
            }
            if (entry.favorite) {
                draw.heart(c, x + r - 5, cy - r + 6, 14f, colors)
            }
            c.restore()
            // Twin tiny Luma sparkles twinkle as a tray charm pops up.
            if (picked && progress > 0f && progress < 1f) {
                val s = Motion.peak(progress)
                draw.sparkle(
                    c,
                    x + r * .95f,
                    cy - r * .92f,
                    12f * s,
                    colors.color(0xffeeb422.toInt(), 0xffffe580.toInt()),
                    18f * progress,
                )
                draw.sparkle(
                    c,
                    x - r * .95f,
                    cy - r * .68f,
                    9.5f * s,
                    colors.color(0xff14d4b4.toInt(), 0xff6bffe6.toInt()),
                    -16f * progress,
                )
            }
        }
    }
}
