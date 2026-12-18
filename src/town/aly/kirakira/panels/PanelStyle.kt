package town.aly.kirakira

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import kotlin.math.roundToInt
import town.aly.kirakira.Palette.Companion.blend
import town.aly.kirakira.Palette.Companion.withAlpha

internal object PanelStyle {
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
        button.typeface = type.bold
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
        states.addState(intArrayOf(), surface(tint, 999))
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

    fun badgeLabels(rows: String, colors: Palette): SpannableString {
        val labels = SpannableString(rows)
        var start = 0
        while (start < rows.length) {
            val end = rows.indexOf('\n', start)
            if (end < 0) break
            val ink = if (rows[start] == '✓') colors.accentInk else colors.ink
            labels.setSpan(ForegroundColorSpan(ink), start, end, 0)
            labels.setSpan(StyleSpan(Typeface.BOLD), start, end, 0)
            val next = rows.indexOf("\n\n", end)
            if (next < 0) break
            start = next + 2
        }
        return labels
    }
}
