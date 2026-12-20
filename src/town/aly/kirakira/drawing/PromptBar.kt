package town.aly.kirakira

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import town.aly.kirakira.Palette.Companion.blend
import town.aly.kirakira.Palette.Companion.withAlpha

internal object PromptBarRenderer {
    private val trianglePath = Path()

    fun measureCapWidth(draw: Studio, token: ButtonToken, radius: Float): Float {
        if (token.shape == ButtonShape.CIRCLE) return radius * 2f
        val textW = draw.measure(token.text, radius * 1.05f, draw.heavy)
        return maxOf(radius * 2.15f, textW + radius * 1.25f)
    }

    fun drawCap(
        c: Canvas,
        draw: Studio,
        colors: Palette,
        token: ButtonToken,
        cx: Float,
        cy: Float,
        radius: Float,
        style: ButtonStyle,
    ) {
        val w = measureCapWidth(draw, token, radius)
        val halfW = w * .5f
        val shadowColor = withAlpha(colors.ink, if (colors.dark) 92 else 28)
        val baseFill =
            when {
                token.shape == ButtonShape.CIRCLE && style == ButtonStyle.XBOX && token.accentColor != 0 ->
                    blend(colors.color(0xff46556b.toInt(), 0xff283244.toInt()), token.accentColor, if (colors.dark) .74f else .84f)
                token.shape == ButtonShape.CIRCLE && style == ButtonStyle.PLAYSTATION ->
                    colors.color(0xff39465b.toInt(), 0xff273144.toInt())
                else ->
                    colors.color(0xff586b84.toInt(), 0xff36435c.toInt())
            }
        val rimColor =
            when {
                token.shape == ButtonShape.CIRCLE && token.accentColor != 0 && style == ButtonStyle.PLAYSTATION ->
                    withAlpha(token.accentColor, if (colors.dark) 170 else 190)
                token.shape == ButtonShape.CIRCLE && token.accentColor != 0 && style == ButtonStyle.XBOX ->
                    withAlpha(Color.WHITE, if (colors.dark) 88 else 140)
                else ->
                    colors.color(0x88ffffff.toInt(), 0x44d8e4ff)
            }
        if (token.shape == ButtonShape.CIRCLE) {
            c.drawCircle(cx, cy + radius * .10f, radius * 1.03f, draw.fill(shadowColor))
            c.drawCircle(cx, cy, radius, draw.fill(baseFill))
            c.drawCircle(cx, cy, radius - 0.8f, draw.stroke(rimColor, maxOf(1.4f, radius * .09f)))
        } else {
            val l = cx - halfW
            val r = cx + halfW
            val t = cy - radius * .88f
            val b = cy + radius * .88f
            val cr = radius * .72f
            draw.box(c, l, t + radius * .10f, r, b + radius * .10f, cr, shadowColor)
            draw.box(c, l, t, r, b, cr, baseFill)
            draw.edge(c, l, t, r, b, cr, rimColor, maxOf(1.3f, radius * .08f))
        }
        when (token.glyph) {
            ButtonGlyphKind.PS_CROSS -> {
                val d = radius * .44f
                val stroke = draw.stroke(token.accentColor, maxOf(2.1f, radius * .16f))
                c.drawLine(cx - d, cy - d, cx + d, cy + d, stroke)
                c.drawLine(cx + d, cy - d, cx - d, cy + d, stroke)
            }
            ButtonGlyphKind.PS_CIRCLE -> {
                val stroke = draw.stroke(token.accentColor, maxOf(2.1f, radius * .16f))
                c.drawCircle(cx, cy, radius * .48f, stroke)
            }
            ButtonGlyphKind.PS_SQUARE -> {
                val d = radius * .43f
                val stroke = draw.stroke(token.accentColor, maxOf(2.1f, radius * .16f))
                c.drawRect(cx - d, cy - d, cx + d, cy + d, stroke)
            }
            ButtonGlyphKind.PS_TRIANGLE -> {
                val d = radius * .48f
                trianglePath.rewind()
                trianglePath.moveTo(cx, cy - d * .98f)
                trianglePath.lineTo(cx + d * .96f, cy + d * .76f)
                trianglePath.lineTo(cx - d * .96f, cy + d * .76f)
                trianglePath.close()
                val stroke = draw.stroke(token.accentColor, maxOf(2.0f, radius * .15f))
                c.drawPath(trianglePath, stroke)
            }
            ButtonGlyphKind.TEXT -> {
                val fontSize =
                    if (token.shape == ButtonShape.CIRCLE) radius * 1.18f else radius * 1.02f
                draw.label(
                    c,
                    token.text,
                    cx,
                    cy + fontSize * .35f,
                    fontSize,
                    Studio.WHITE,
                    draw.heavy,
                    Paint.Align.CENTER,
                )
            }
        }
    }
}
