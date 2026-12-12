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
                    intArrayOf(0xd83b485d.toInt(), 0xe8212938.toInt(), 0xf0273142.toInt())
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
                if (colors.dark) intArrayOf(0x2cd8ecff, 0x08c4dcf8, 0x00ffffff)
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
                if (colors.dark) intArrayOf(0x62e2f2ff, 0x24a8c4e4, 0x3ed0e6ff)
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

    fun render(c: Canvas, progress: Float, previous: Int = -1) {
        render(c, progress, browser.quick, home.art.glass, previous)
    }

    fun render(
        c: Canvas,
        progress: Float,
        focused: Int,
        base: Bitmap?,
        previous: Int = -1,
    ) {
        val count = browser.tray.size
        if (count == 0) {
            if (browser.selected() == null) return
            draw.box(
                c,
                middle - 44,
                y - 40,
                middle + 44,
                y + 48,
                44f,
                colors.color(0x14395875, 0x4802060e),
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
            colors.color(0x10395875, 0x3801040a),
        )
        draw.box(
            c,
            middle - radius - 1,
            y - 53,
            middle + radius + 1,
            y + 61,
            57f,
            colors.color(0x16395875, 0x4602060e),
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

        val spring = Motion.spring(progress, 1.25f)
        val hasGlide = focused in 0 until count && previous in 0 until count && previous != focused
        if (focused in 0 until count) {
            val targetX = x(focused)
            val fromX = if (hasGlide) x(previous) else targetX
            val glideX = fromX + (targetX - fromX) * spring
            val barHalf = 14f + (if (hasGlide) 12f * Motion.peak(progress) else 0f)
            // Flowing mint bloom + underline pill gliding smoothly between tray slots.
            draw.bitmap(
                c,
                home.art.halo,
                glideX - 66,
                y - 13 * spring - 66,
                glideX + 66,
                y - 13 * spring + 66,
                false,
            )
            draw.box(
                c,
                glideX - barHalf - 6,
                y + 40,
                glideX + barHalf + 6,
                y + 53,
                7f,
                colors.color(0x2801877b, 0x3a60ffe2),
            )
            draw.box(
                c,
                glideX - barHalf,
                y + 43,
                glideX + barHalf,
                y + 50,
                4f,
                colors.color(0xff01877b.toInt(), 0xff60ffe2.toInt()),
            )
        }
        val settle = 1f - Motion.smooth(minOf(1f, progress * 1.45f))
        for (i in 0 until count) {
            val entry = browser.tray[i]
            val picked = i == focused
            val departing = hasGlide && i == previous && settle > 0.01f
            val t = if (picked) spring else if (departing) settle else 0f
            val x = x(i)
            val cy = y - 13 * t
            val r = 37 + 10 * t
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
                draw.box(c, x - r, cy - r, x + r, cy + r, 19f, colors.tile)
            }
            if (entry.favorite) {
                draw.heart(c, x + r - 5, cy - r + 6, 14f, colors)
            }
        }
    }
}
