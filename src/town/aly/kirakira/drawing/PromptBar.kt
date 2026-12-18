package town.aly.kirakira

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.roundToInt
import town.aly.kirakira.Palette.Companion.blend
import town.aly.kirakira.Palette.Companion.withAlpha

/** Renders cohesive Nintendo, Xbox, and PlayStation button-prompt pills on Canvas or View. */
internal object PromptBarRenderer {
    private val trianglePath = Path()

    fun measureCapWidth(draw: Studio, token: ButtonToken, radius: Float): Float {
        if (token.shape == ButtonShape.CIRCLE) return radius * 2f
        val textW = draw.measure(token.text, radius * 1.05f, draw.heavy)
        return maxOf(radius * 2.15f, textW + radius * 1.25f)
    }

    fun measureItemWidth(
        draw: Studio,
        token: ButtonToken,
        label: String,
        textSize: Float,
        radius: Float,
    ): Float {
        val capW = measureCapWidth(draw, token, radius)
        val labelW = draw.measure(label, textSize, draw.bold)
        return capW + radius * .62f + labelW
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

    fun drawBar(
        c: Canvas,
        draw: Studio,
        colors: Palette,
        items: List<PromptItem>,
        style: ButtonStyle,
        buttons: ControllerButtons,
        centerX: Float,
        centerY: Float,
        maxWidth: Float,
        textSize: Float,
        showBackdrop: Boolean = true,
    ) {
        if (items.isEmpty() || maxWidth <= 0f) return
        val radius = textSize * .56f
        val gap = textSize * 1.25f
        val hPad = if (showBackdrop) textSize * .92f else 0f
        val visible =
            ButtonPrompts.fitToWidth(items, maxOf(1f, maxWidth - hPad * 2f), gap) { item ->
                measureItemWidth(draw, style.token(item.button, buttons), item.label, textSize, radius)
            }
        if (visible.isEmpty()) return
        var contentWidth = 0f
        for ((i, item) in visible.withIndex()) {
            contentWidth +=
                measureItemWidth(draw, style.token(item.button, buttons), item.label, textSize, radius)
            if (i < visible.lastIndex) contentWidth += gap
        }
        if (showBackdrop) {
            val pillHalfW = minOf(maxWidth * .5f, contentWidth * .5f + hPad)
            val pillHalfH = radius + textSize * .24f
            val bg = colors.color(0xc8f6f9fe.toInt(), 0xc4141822.toInt())
            val rim = colors.color(0x90ffffff.toInt(), 0x2ed2e2ff)
            draw.box(
                c,
                centerX - pillHalfW,
                centerY - pillHalfH,
                centerX + pillHalfW,
                centerY + pillHalfH,
                pillHalfH,
                bg,
            )
            draw.edge(
                c,
                centerX - pillHalfW,
                centerY - pillHalfH,
                centerX + pillHalfW,
                centerY + pillHalfH,
                pillHalfH,
                rim,
                maxOf(1.2f, textSize * .06f),
            )
        }
        var x = centerX - contentWidth * .5f
        val labelColor = colors.color(colors.ink, withAlpha(colors.ink, 232))
        for ((i, item) in visible.withIndex()) {
            val token = style.token(item.button, buttons)
            val capW = measureCapWidth(draw, token, radius)
            drawCap(c, draw, colors, token, x + capW * .5f, centerY, radius, style)
            val labelX = x + capW + radius * .62f
            draw.label(
                c,
                item.label,
                labelX,
                centerY + textSize * .35f,
                textSize,
                labelColor,
                draw.bold,
                Paint.Align.LEFT,
            )
            x += capW + radius * .62f + draw.measure(item.label, textSize, draw.bold)
            if (i < visible.lastIndex) x += gap
        }
    }
}

/** Lightweight Android View displaying a styled console button-prompt footer bar inside sheets. */
internal class PromptBarView(
    context: Context,
    private val colors: Palette,
    private val draw: Studio,
    private val scale: Float,
    private val showBackdrop: Boolean = false,
) : View(context) {
    private var items: List<PromptItem> = emptyList()
    private var style: ButtonStyle = ButtonStyle.NINTENDO
    private var buttons: ControllerButtons = ControllerButtons.STANDARD

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
        isFocusableInTouchMode = false
    }

    fun setPrompts(
        items: List<PromptItem>,
        style: ButtonStyle,
        buttons: ControllerButtons,
    ) {
        if (this.items == items && this.style == style && this.buttons == buttons) return
        this.items = items
        this.style = style
        this.buttons = buttons
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredH = (64f * scale).roundToInt().coerceAtLeast(36)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = resolveSize(desiredH, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        if (items.isEmpty() || width <= 0 || height <= 0) return
        val textSize = (28f * scale).coerceIn(16f, 34f)
        PromptBarRenderer.drawBar(
            c = canvas,
            draw = draw,
            colors = colors,
            items = items,
            style = style,
            buttons = buttons,
            centerX = width * .5f,
            centerY = height * .5f,
            maxWidth = (width - 28f * scale).coerceAtLeast(1f),
            textSize = textSize,
            showBackdrop = showBackdrop,
        )
    }
}
