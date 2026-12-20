package town.aly.kirakira

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.SpannableString
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.Button
import kotlin.math.roundToInt
import town.aly.kirakira.Palette.Companion.blend
import town.aly.kirakira.Palette.Companion.withAlpha

internal object PanelStyle {
    const val LETTER_SPACING = -0.012f

    private class SquircleDrawable(
        private val fillTint: Int,
        private val strokeTint: Int,
        private val strokePx: Float,
    ) : Drawable() {
        private val path = Path()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: Canvas) {
            val b = bounds
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val r = minOf(b.width(), b.height()) * 0.5f - strokePx * 0.5f
            if (r <= 1f) return
            path.squircle(cx, cy, r)
            if (fillTint != 0) {
                paint.style = Paint.Style.FILL
                paint.color = fillTint
                canvas.drawPath(path, paint)
            }
            if (strokeTint != 0 && strokePx > 0f) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = strokePx
                paint.color = strokeTint
                canvas.drawPath(path, paint)
            }
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    internal fun applySquircleFrame(
        view: View,
        fillTint: Int,
        strokeTint: Int = 0,
        strokePx: Int = 0,
    ) {
        view.background = SquircleDrawable(fillTint, strokeTint, strokePx.toFloat())
        view.outlineProvider =
            object : ViewOutlineProvider() {
                private val path = Path()

                override fun getOutline(target: View, outline: Outline) {
                    val w = target.width
                    val h = target.height
                    val r = minOf(w, h) * 0.5f
                    if (r <= 1f) return
                    path.squircle(w * 0.5f, h * 0.5f, r)
                    outline.setPath(path)
                }
            }
        view.clipToOutline = true
    }

    internal fun inputBackground(
        colors: Palette,
        radius: Int,
        scale: Float = 1f,
    ): StateListDrawable {
        val s = scale.coerceAtLeast(0.55f)
        val focusStroke = (3f * s).roundToInt().coerceAtLeast(2)
        val restStroke = (2f * s).roundToInt().coerceAtLeast(1)
        return StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_focused),
                surface(colors.tile, radius).apply { setStroke(focusStroke, colors.accent) },
            )
            addState(
                intArrayOf(),
                surface(colors.tile, radius).apply { setStroke(restStroke, colors.hairline) },
            )
        }
    }
    internal fun surface(tint: Int, radius: Int): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(tint)
        shape.setCornerRadius(radius.toFloat())
        return shape
    }

    internal fun sheetSurface(
        colors: Palette,
        style: SheetStyle,
        scale: Float = 1f,
    ): GradientDrawable {
        val s = scale.coerceAtLeast(0.55f)
        if (style == SheetStyle.VIEWER) {
            val radius = (34f * s).roundToInt().coerceAtLeast(18)
            return surface(0xf60b0e15.toInt(), radius).apply {
                setStroke((2f * s).roundToInt().coerceAtLeast(2), 0x38ffffff)
            }
        }
        val radius =
            when (style) {
                SheetStyle.FULL_SHEET -> (44f * s).roundToInt().coerceAtLeast(22)
                SheetStyle.SLIDE_OVER -> (46f * s).roundToInt().coerceAtLeast(24)
                SheetStyle.MODAL_SHEET -> (48f * s).roundToInt().coerceAtLeast(24)
                SheetStyle.VIEWER -> (34f * s).roundToInt().coerceAtLeast(18)
            }
        val topTint =
            if (colors.dark) blend(colors.panel, colors.tile, .32f)
            else blend(colors.panel, Color.WHITE, .45f)
        val bottomTint =
            if (colors.dark) blend(colors.panel, colors.accent, .08f)
            else blend(colors.panel, colors.accent, .045f)
        val strokeColor =
            if (colors.dark) withAlpha(blend(Color.WHITE, colors.accent, .45f), 84)
            else withAlpha(blend(Color.WHITE, colors.accent, .36f), 210)
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(topTint, colors.panel, bottomTint),
        ).apply {
            cornerRadius = radius.toFloat()
            setStroke((3f * s).roundToInt().coerceAtLeast(2), strokeColor)
        }
    }

    internal fun listSelector(colors: Palette, radius: Int, strokeWidth: Int = 2): GradientDrawable =
        surface(colors.selection, radius).apply {
            setStroke(strokeWidth.coerceAtLeast(1), withAlpha(colors.accent, if (colors.dark) 185 else 155))
        }

    internal fun focusablePill(
        tint: Int,
        colors: Palette,
        radius: Int,
        scale: Float = 1f,
        active: Boolean = false,
    ): StateListDrawable {
        val s = scale.coerceAtLeast(0.55f)
        val strokePx = (3f * s).roundToInt().coerceAtLeast(2)
        val states = StateListDrawable()
        states.addState(
            intArrayOf(android.R.attr.state_pressed),
            surface(colors.buttonPress, radius).apply {
                setStroke(strokePx, withAlpha(colors.accent, 210))
            },
        )
        states.addState(
            intArrayOf(android.R.attr.state_focused),
            surface(colors.buttonFocus, radius).apply {
                setStroke(strokePx, colors.accent)
            },
        )
        val rest =
            surface(if (active) colors.selection else tint, radius).apply {
                if (active) {
                    setStroke(maxOf(2, strokePx - 1), withAlpha(colors.accent, 180))
                } else {
                    setStroke(maxOf(1, (1.5f * s).roundToInt()), colors.hairline)
                }
            }
        states.addState(intArrayOf(), rest)
        return states
    }

    internal fun style(
        button: Button?,
        tint: Int,
        colors: Palette,
        type: Studio,
        scale: Float = 1f,
    ) {
        if (button == null) return
        val s = scale.coerceAtLeast(0.55f)
        val strokePx = (3f * s).roundToInt().coerceAtLeast(2)
        val restStrokePx = maxOf(1, (1.5f * s).roundToInt())
        button.typeface = type.bold
        button.letterSpacing = LETTER_SPACING
        button.stateListAnimator = null
        button.setTextColor(colors.ink)
        button.setAllCaps(false)
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, 33f * s)
        val states = StateListDrawable()
        states.addState(
            intArrayOf(android.R.attr.state_pressed),
            surface(colors.buttonPress, 999).apply {
                setStroke(strokePx, withAlpha(colors.accent, 200))
            },
        )
        states.addState(
            intArrayOf(android.R.attr.state_focused),
            surface(colors.buttonFocus, 999).apply {
                setStroke(strokePx, colors.accent)
            },
        )
        val restStrokeTint =
            if (tint == colors.buttonPrimary) withAlpha(colors.accent, if (colors.dark) 130 else 108)
            else colors.hairline
        states.addState(
            intArrayOf(),
            surface(tint, 999).apply { setStroke(restStrokePx, restStrokeTint) },
        )
        button.background = states
        val hPad = (44 * s).roundToInt().coerceAtLeast(16)
        val vPad = (16 * s).roundToInt().coerceAtLeast(8)
        button.setPadding(hPad, vPad, hPad, vPad)
        button.minimumWidth = (176 * s).roundToInt().coerceAtLeast(96)
        val hMargin = (10 * s).roundToInt().coerceAtLeast(4)
        val vMargin = (4 * s).roundToInt().coerceAtLeast(2)
        (button.layoutParams as? ViewGroup.MarginLayoutParams)?.setMargins(
            hMargin,
            vMargin,
            hMargin,
            vMargin,
        )
        (button.parent as? View)?.setDefaultFocusHighlightEnabled(false)
        button.setDefaultFocusHighlightEnabled(false)
    }

    private class WeightSpan(private val face: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(tp: TextPaint) {
            tp.typeface = face
            tp.letterSpacing = LETTER_SPACING
        }

        override fun updateMeasureState(tp: TextPaint) {
            tp.typeface = face
            tp.letterSpacing = LETTER_SPACING
        }
    }

    fun badgeLabels(rows: String, colors: Palette, boldFace: Typeface? = null): SpannableString {
        val labels = SpannableString(rows)
        var start = 0
        while (start < rows.length) {
            val end = rows.indexOf('\n', start)
            if (end < 0) break
            val ink = if (rows[start] == '✓') colors.accentInk else colors.ink
            labels.setSpan(ForegroundColorSpan(ink), start, end, 0)
            if (boldFace != null) {
                labels.setSpan(WeightSpan(boldFace), start, end, 0)
            } else {
                labels.setSpan(StyleSpan(Typeface.BOLD), start, end, 0)
            }
            val next = rows.indexOf("\n\n", end)
            if (next < 0) break
            start = next + 2
        }
        return labels
    }
}
