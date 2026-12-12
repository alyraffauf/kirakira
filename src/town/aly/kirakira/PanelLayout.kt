package town.aly.kirakira

import android.content.Context
import android.view.WindowManager

/**
 * Design units are shared by drawing, gestures and accessibility. Fit on both axes so short windows
 * never push the bottom row into the title or tray.
 */
internal data class PanelLayout(val wide: Boolean, val widthPx: Int, val heightPx: Int) {
    private val contentWidth = if (wide) 1920f else 1280f
    private val contentHeight = if (wide) 1080f else 960f
    val scale = minOf(widthPx / contentWidth, heightPx / contentHeight)
    val width = maxOf(contentWidth, widthPx / scale)
    val height = maxOf(contentHeight, heightPx / scale)
    val toolStep = if (wide) 205f else 144f
    val toolbarHalf = 3 * toolStep + 92f
    val statusHeight = if (wide) 128f else 114f
    val inset = (width - contentWidth) / 2
    val extraHeight = height - contentHeight

    fun rowGap(rows: Int) = extraHeight / (rows + 1)

    fun contentX(x: Float) = x / scale - inset

    companion object {
        const val BAR_HEIGHT = 112f
        const val BAR_INSET = 76f

        fun forWindow(context: Context, wide: Boolean): PanelLayout {
            val bounds =
                context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
            return PanelLayout(
                wide,
                bounds.width().coerceAtLeast(1),
                bounds.height().coerceAtLeast(1),
            )
        }
    }
}
