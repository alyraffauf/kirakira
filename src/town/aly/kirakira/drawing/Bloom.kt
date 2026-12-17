package town.aly.kirakira

import android.graphics.*
import android.graphics.Shader.TileMode.CLAMP
import town.aly.kirakira.Palette.Companion.blend
import town.aly.kirakira.Palette.Companion.withAlpha

/**
 * A capsule with a clear highlight and the theme color concentrated at the lower rim. Shaders are
 * local to the capsule, so moving or resizing a row doesn't allocate per frame.
 */
internal class Bloom(colors: Palette, private val height: Float) {
    private val radius = height / 2
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        val dark = colors.dark
        val accent = colors.accent
        val shade = blend(colors.color(0xff475778.toInt(), 0xff03010e.toInt()), accent, .26f)
        shadow.color = withAlpha(shade, if (dark) 70 else 13)
        shadow.setShadowLayer(
            height * .095f,
            0f,
            height * .085f,
            withAlpha(shade, if (dark) 134 else 57),
        )
        glass.shader = LinearGradient(0f, 0f, 0f, height, colors.trayRamp, null, CLAMP)
        sheen.shader =
            LinearGradient(
                0f,
                0f,
                0f,
                radius,
                if (dark) intArrayOf(0x2affffff, 0x0cffffff, 0x00ffffff)
                else intArrayOf(0x78ffffff, 0x23ffffff, 0x00ffffff),
                null,
                CLAMP,
            )
        val side = blend(colors.color(0xffced8eb.toInt(), 0xffb9bbcc.toInt()), accent, .62f)
        rim.style = Paint.Style.STROKE
        rim.strokeWidth = 2.65f
        rim.shader =
            LinearGradient(
                0f,
                0f,
                0f,
                height,
                intArrayOf(
                    colors.color(0xfaffffff.toInt(), 0x74ffffff),
                    withAlpha(side, if (dark) 78 else 142),
                    withAlpha(blend(Color.WHITE, accent, .46f), if (dark) 115 else 240),
                    colors.color(0xf4ffffff.toInt(), 0x64ffffff),
                ),
                floatArrayOf(0f, .48f, .90f, 1f),
                CLAMP,
            )
    }

    fun draw(c: Canvas, x: Float, y: Float, width: Float) {
        c.save()
        c.translate(x - width / 2, y - radius)
        c.drawRoundRect(-1f, 5f, width + 1, height + 5, radius, radius, shadow)
        c.drawRoundRect(0f, 0f, width, height, radius, radius, glass)
        c.drawRoundRect(1f, 1f, width - 1, height - 1, radius, radius, sheen)
        c.drawRoundRect(0f, 0f, width, height, radius, radius, rim)
        c.restore()
    }
}
