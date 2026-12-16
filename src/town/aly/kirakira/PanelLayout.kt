package town.aly.kirakira

import android.content.Context
import android.content.res.Configuration
import android.view.WindowManager

/**
 * Design units are shared by drawing, gestures and accessibility. Fit on both axes so short windows
 * never push the bottom row into the title or tray.
 */
internal data class PanelLayout(
    val wide: Boolean,
    val widthPx: Int,
    val heightPx: Int,
    val docked: Boolean = false,
) {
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

        /**
         * Detect a large external/docked display (monitor, TV, or large landscape display) while
         * preserving exact proportions on handheld dual-screen panels (e.g. 1280×960 / 1920×1080).
         */
        internal fun isDockedDisplay(
            wide: Boolean,
            widthPx: Int,
            heightPx: Int,
            densityDpi: Int,
            uiModeType: Int = Configuration.UI_MODE_TYPE_NORMAL,
            dualScreen: Boolean = false,
            externalDisplay: Boolean = false,
            xdpi: Float = 0f,
            ydpi: Float = 0f,
        ): Boolean {
            if (!wide) return false
            if (widthPx < 1920 || heightPx < 1080) return false
            if (
                uiModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
                    uiModeType == Configuration.UI_MODE_TYPE_DESK
            ) {
                return true
            }
            if (externalDisplay) return true
            if (xdpi in 50f..1000f && ydpi in 50f..1000f) {
                val widthIn = widthPx / xdpi
                val heightIn = heightPx / ydpi
                val diagSq = widthIn * widthIn + heightIn * heightIn
                // Credible physical size takes precedence over logical DPI heuristics.
                if (diagSq >= 100f && diagSq <= 14_400f) return true
                if (diagSq in 9f..72.25f) return false
            }
            if (widthPx >= 2560 && heightPx >= 1440) return true
            if (dualScreen) return false
            if (densityDpi > 0) {
                val density = densityDpi / 160f
                val widthDp = widthPx / density
                val heightDp = heightPx / density
                if (widthDp >= 1200f && heightDp >= 675f) return true
            }
            return false
        }

        fun forWindow(
            context: Context,
            wide: Boolean,
            dualScreen: Boolean = false,
            externalDisplay: Boolean = false,
        ): PanelLayout {
            val bounds =
                context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
            val widthPx = bounds.width().coerceAtLeast(1)
            val heightPx = bounds.height().coerceAtLeast(1)
            val dm = context.resources.displayMetrics
            val uiModeType =
                context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
            val docked =
                isDockedDisplay(
                    wide = wide,
                    widthPx = widthPx,
                    heightPx = heightPx,
                    densityDpi = dm.densityDpi,
                    uiModeType = uiModeType,
                    dualScreen = dualScreen,
                    externalDisplay = externalDisplay,
                    xdpi = dm.xdpi,
                    ydpi = dm.ydpi,
                )
            return PanelLayout(wide, widthPx, heightPx, docked)
        }
    }
}
