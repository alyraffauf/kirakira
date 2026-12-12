package town.aly.luma

import android.content.Context
import android.view.WindowManager

/**
 * Both panels use the same scale on both axes. A taller display spends the additional height
 * between rows and above the tray. Touch and accessibility use these same units.
 */
internal class PanelLayout(wide: Boolean, widthPx: Int, heightPx: Int) {
    val width = if (wide) 1920f else 1280f
    val height = width * heightPx / widthPx
    val extraHeight = height - if (wide) 1080f else 960f

    fun rowGap(rows: Int): Float = extraHeight / (rows + 1)

    companion object {
        fun forWindow(context: Context, wide: Boolean): PanelLayout {
            val bounds =
                context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            return PanelLayout(wide, bounds.width(), bounds.height())
        }
    }
}
