package town.aly.kirakira

import android.app.AlertDialog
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
import android.widget.TextView

internal object PanelStyle {
    internal fun surface(tint: Int, radius: Int): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(tint)
        shape.setCornerRadius(radius.toFloat())
        return shape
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
        button.typeface = type.bold
        button.setTextColor(colors.ink)
        button.setAllCaps(false)
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, 33f * s)
        val states = StateListDrawable()
        states.addState(
            intArrayOf(android.R.attr.state_pressed),
            surface(colors.buttonPress, 999),
        )
        states.addState(
            intArrayOf(android.R.attr.state_focused),
            surface(colors.buttonFocus, 999),
        )
        states.addState(intArrayOf(), surface(tint, 999))
        button.background = states
        val hPad = Math.round(44 * s).coerceAtLeast(16)
        val vPad = Math.round(16 * s).coerceAtLeast(8)
        button.setPadding(hPad, vPad, hPad, vPad)
        button.minimumWidth = Math.round(176 * s).coerceAtLeast(96)
        val hMargin = Math.round(10 * s).coerceAtLeast(4)
        val vMargin = Math.round(4 * s).coerceAtLeast(2)
        (button.layoutParams as? ViewGroup.MarginLayoutParams)?.setMargins(
            hMargin,
            vMargin,
            hMargin,
            vMargin,
        )
        (button.parent as? View)?.setDefaultFocusHighlightEnabled(false)
        button.setDefaultFocusHighlightEnabled(false)
    }

    fun decorate(
        dialog: AlertDialog,
        colors: Palette,
        type: Studio,
        scale: Float = 1f,
    ) {
        val window = dialog.window ?: return
        val s = scale.coerceAtLeast(0.55f)
        val panel = surface(colors.panel, Math.round(54 * s).coerceAtLeast(24))
        panel.setStroke(Math.round(3 * s).coerceAtLeast(2), colors.color(Color.WHITE, 0x34ffffff))
        val hPad = Math.round(28 * s).coerceAtLeast(12)
        val topPad = Math.round(20 * s).coerceAtLeast(10)
        val botPad = Math.round(22 * s).coerceAtLeast(10)
        panel.setPadding(hPad, topPad, hPad, botPad)
        window.setBackgroundDrawable(panel)
        window.setDimAmount(.38f)
        style(dialog.getButton(-1), colors.buttonPrimary, colors, type, s)
        style(dialog.getButton(-2), colors.buttonSecondary, colors, type, s)
        style(dialog.getButton(-3), colors.buttonSecondary, colors, type, s)
        val description = dialog.findViewById<TextView>(android.R.id.message)
        if (description != null) {
            description.setTextColor(colors.ink)
            description.setLineSpacing(3f * s, 1.07f)
            description.typeface = type.regular
            description.setTextSize(TypedValue.COMPLEX_UNIT_PX, 33f * s)
        }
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
