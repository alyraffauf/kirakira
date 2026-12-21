package town.aly.kirakira

import android.graphics.*
import android.graphics.Shader.TileMode.CLAMP
import kotlin.math.abs

/** Shared focus animation for the toolbar and shortcut tray. */
internal class BarFocus(
    private val draw: Studio,
    private val colors: Palette,
    private val middle: Float,
    private val y: Float,
    private val step: Float,
) {
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val emptyClip = Path().apply { addCircle(middle, y, 42f, Path.Direction.CW) }
    private val pillClip = Path()
    private var cachedHalfWidth = Float.NaN

    private fun clipFor(halfWidth: Float): Path {
        if (halfWidth != cachedHalfWidth) {
            val r = PanelLayout.BAR_HEIGHT / 2
            pillClip.rewind()
            pillClip.addRoundRect(middle - halfWidth, y - r, middle + halfWidth, y + r, r, r, Path.Direction.CW)
            cachedHalfWidth = halfWidth
        }
        return pillClip
    }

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

    fun x(index: Int, count: Int) = middle + (index - (count - 1) * .5f) * step

    fun empty(c: Canvas) {
        val r = 42f
        c.save()
        c.clipPath(emptyClip)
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

    inline fun render(
        c: Canvas,
        halfWidth: Float,
        count: Int,
        focused: Int,
        previous: Int,
        progress: Float,
        icon: (index: Int, x: Float, y: Float, scale: Float) -> Unit,
    ) {
        val t = Motion.spring(progress, 0f)
        val active = focused in 0 until count
        val moving = active && previous in 0 until count && previous != focused && t < 1f
        if (active) {
            c.save()
            c.clipPath(clipFor(halfWidth))
            // Glide between neighbors. Wrapping must never highlight the slots in between.
            if (moving && abs(focused - previous) == 1) {
                highlight(c, x(previous, count) + (focused - previous) * step * t, 1f)
            } else {
                if (moving) highlight(c, x(previous, count), 1f - t)
                highlight(c, x(focused, count), t)
            }
            c.restore()
        }
        for (i in 0 until count) {
            val lift =
                when {
                    i == focused -> t
                    moving && i == previous -> 1f - t
                    else -> 0f
                }
            icon(i, x(i, count), y - 5f * lift, 1f + (2f / 37f) * lift)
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
