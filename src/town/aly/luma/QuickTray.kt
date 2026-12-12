package town.aly.luma

import android.graphics.*
import android.graphics.Shader.TileMode.CLAMP
import kotlin.math.abs

/** A small persistent row. Focus never changes the grid's remembered position. */
class QuickTray {
    private val browser: Browser
    private val home: Home
    private val draw: Studio
    private val colors: Palette
    @JvmField val middle: Float
    @JvmField val y: Float
    @JvmField val step: Float
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG)

    constructor(
        home: Home,
        draw: Studio,
        width: Float,
        height: Float,
    ) : this(home, draw, width, height, home.palette) {}

    constructor(home: Home, draw: Studio, width: Float, height: Float, palette: Palette) {
        this.home = home
        browser = home.browser
        this.draw = draw
        colors = palette
        middle = width / 2
        y = height - 76
        step = ((if (width > 1400) 116 else 105)).toFloat()
        glass.setShader(
            LinearGradient(
                0f,
                y - 57,
                0f,
                y + 57,
                (if (colors.dark)
                    intArrayOf(0xd0343f50.toInt(), 0xe5202734.toInt(), 0xeb262f3e.toInt())
                else intArrayOf(0xeaffffff.toInt(), 0x98f8fbff.toInt(), 0xccebf2fa.toInt())),
                null,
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

    fun render(c: Canvas, progress: Float) {
        render(c, progress, browser.quick, home.art.glass)
    }

    fun render(c: Canvas, progress: Float, focused: Int, base: Bitmap?) {
        val count = browser.tray.size
        if (count == 0) {
            if (browser.selected() == null) return
            c.drawCircle(middle, y, 42f, glass)
            draw.glyphs.draw(c, "plus-bold", middle, y, 42f, colors.muted)
            return
        }
        val radius = step * (count - 1) / 2 + 68
        draw.box(
            c,
            middle - radius - 2,
            y - 53,
            middle + radius + 2,
            y + 62,
            58f,
            colors.color(0x11395875, 0x4102060e),
        )
        c.drawRoundRect(middle - radius, y - 56, middle + radius, y + 56, 56f, 56f, glass)
        draw.edge(
            c,
            middle - radius,
            y - 56,
            middle + radius,
            y + 56,
            56f,
            colors.color(0xdfffffff.toInt(), 0x3ad1e5ff),
            2.25f,
        )
        for (i in 0 until count) {
            val entry = browser.tray[i]
            val picked = i == focused
            val t = if (picked) Motion.spring(progress, 1.4f) else 0f
            val x = x(i)
            val cy = y - 13 * t
            val r = 37 + 10 * t
            if (picked) {
                draw.bitmap(c, home.art.halo, x - 66, cy - 66, x + 66, cy + 66, false)
                draw.box(
                    c,
                    x - 14,
                    y + 43,
                    x + 14,
                    y + 50,
                    4f,
                    colors.color(0xff01877b.toInt(), 0xff60ffe2.toInt()),
                )
            }
            if (entry.folder()) {
                val edge = 1.25f * r
                draw.bitmap(
                    c,
                    (if (picked) home.art.litGlass else base),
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
