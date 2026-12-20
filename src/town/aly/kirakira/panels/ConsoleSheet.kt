package town.aly.kirakira

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.roundToInt

/**
 * Full-bleed or slide-over KiraKira console sheet with zero stock AlertDialog chrome.
 * Uses a floating Dialog window so dual-screen Presentation focus and joystick input routing
 * stay intact, while respecting Android's global animation setting.
 */
internal class ConsoleSheet(
    context: Context,
    val style: SheetStyle,
    private val colors: Palette,
    private val scale: Float,
    presentationType: Int = 0,
) : Dialog(
    context,
    if (colors.dark) android.R.style.Theme_Material_Dialog
    else android.R.style.Theme_Material_Light_Dialog,
) {
    private val container: BoundedFrameLayout
    private var wide = false
    private var animated = false
    private var desiredWidth = ViewGroup.LayoutParams.MATCH_PARENT
    private var desiredHeight = ViewGroup.LayoutParams.WRAP_CONTENT

    private class BoundedFrameLayout(context: Context) : FrameLayout(context) {
        var maxWidthPx = Int.MAX_VALUE
        var maxHeightPx = Int.MAX_VALUE

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val wSpec = clampSpec(widthMeasureSpec, maxWidthPx)
            val hSpec = clampSpec(heightMeasureSpec, maxHeightPx)
            super.onMeasure(wSpec, hSpec)
        }

        private fun clampSpec(spec: Int, maxPx: Int): Int {
            if (maxPx <= 0 || maxPx == Int.MAX_VALUE) return spec
            val mode = MeasureSpec.getMode(spec)
            val size = MeasureSpec.getSize(spec)
            return when (mode) {
                MeasureSpec.EXACTLY -> MeasureSpec.makeMeasureSpec(minOf(size, maxPx), MeasureSpec.EXACTLY)
                MeasureSpec.AT_MOST -> MeasureSpec.makeMeasureSpec(minOf(size, maxPx), MeasureSpec.AT_MOST)
                else -> MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.AT_MOST)
            }
        }
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setCancelable(true)
        setCanceledOnTouchOutside(true)
        if (presentationType != 0) {
            window?.setType(presentationType)
        }
        val bounds =
            context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val metricsW = bounds.width().coerceAtLeast(1)
        val metricsH = bounds.height().coerceAtLeast(1)
        wide = metricsW.toFloat() / metricsH.toFloat() >= 1.5f

        container =
            BoundedFrameLayout(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                clipToOutline = true
            }
        configureDefaultBounds(metricsW, metricsH)
        setContentView(container)

        window?.let { win ->
            win.setBackgroundDrawable(PanelStyle.sheetSurface(colors, style, scale))
            win.setDimAmount(if (style == SheetStyle.VIEWER) 0.84f else 0.44f)
            win.setWindowAnimations(0)
            win.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
            applyWindowLayout(win)
        }
    }

    private fun configureDefaultBounds(metricsW: Int, metricsH: Int) {
        when (style) {
            SheetStyle.SLIDE_OVER -> {
                if (wide) {
                    desiredWidth = minOf((980f * scale).roundToInt(), (metricsW * 0.58f).roundToInt())
                    desiredHeight = ViewGroup.LayoutParams.WRAP_CONTENT
                    container.maxWidthPx = desiredWidth
                    container.maxHeightPx = (metricsH * 0.88f).roundToInt()
                } else {
                    desiredWidth = minOf((1180f * scale).roundToInt(), (metricsW * 0.94f).roundToInt())
                    desiredHeight = ViewGroup.LayoutParams.WRAP_CONTENT
                    container.maxWidthPx = desiredWidth
                    container.maxHeightPx = (metricsH * 0.88f).roundToInt()
                }
            }
            SheetStyle.FULL_SHEET -> {
                desiredWidth = (metricsW * 0.94f).roundToInt()
                desiredHeight = (metricsH * 0.92f).roundToInt()
                container.maxWidthPx = desiredWidth
                container.maxHeightPx = desiredHeight
            }
            SheetStyle.MODAL_SHEET -> {
                desiredWidth = minOf((1080f * scale).roundToInt(), (metricsW * 0.88f).roundToInt())
                desiredHeight = ViewGroup.LayoutParams.WRAP_CONTENT
                container.maxWidthPx = desiredWidth
                container.maxHeightPx = (metricsH * 0.86f).roundToInt()
            }
            SheetStyle.VIEWER -> {
                desiredWidth = (metricsW * 0.96f).roundToInt()
                desiredHeight = (metricsH * 0.94f).roundToInt()
                container.maxWidthPx = desiredWidth
                container.maxHeightPx = desiredHeight
            }
        }
    }

    private fun applyWindowLayout(win: Window) {
        val margin = (20f * scale).roundToInt().coerceAtLeast(8)
        val params = win.attributes
        params.width = desiredWidth
        params.height = desiredHeight
        when (style) {
            SheetStyle.SLIDE_OVER -> {
                if (wide) {
                    params.gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    params.x = margin
                    params.y = 0
                } else {
                    params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    params.x = 0
                    params.y = margin
                }
            }
            else -> {
                params.gravity = Gravity.CENTER
                params.x = 0
                params.y = 0
            }
        }
        win.attributes = params
    }

    fun setSheetContent(view: View) {
        container.removeAllViews()
        val childH =
            if (desiredHeight == ViewGroup.LayoutParams.WRAP_CONTENT) {
                ViewGroup.LayoutParams.WRAP_CONTENT
            } else {
                ViewGroup.LayoutParams.MATCH_PARENT
            }
        container.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                childH,
            ),
        )
    }

    fun configureSize(
        widthPx: Int? = null,
        heightPx: Int? = null,
        maxHeightPx: Int? = null,
    ) {
        if (widthPx != null) {
            desiredWidth = widthPx
            if (widthPx > 0) container.maxWidthPx = widthPx
        }
        if (heightPx != null) {
            desiredHeight = heightPx
            if (heightPx > 0) container.maxHeightPx = heightPx
            val child = container.getChildAt(0)
            if (child != null) {
                val clp = child.layoutParams
                clp.height =
                    if (heightPx == ViewGroup.LayoutParams.WRAP_CONTENT) {
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    } else {
                        ViewGroup.LayoutParams.MATCH_PARENT
                    }
                child.layoutParams = clp
            }
        }
        if (maxHeightPx != null) {
            container.maxHeightPx = maxHeightPx
        }
        window?.let(::applyWindowLayout)
    }

    override fun show() {
        super.show()
        window?.let(::applyWindowLayout)
        if (!animated) {
            animated = true
            runEnterAnimation()
        }
    }

    private fun runEnterAnimation() {
        val enabled = ValueAnimator.areAnimatorsEnabled()
        if (!enabled) {
            container.alpha = 1f
            container.translationX = 0f
            container.translationY = 0f
            return
        }
        val (tx, ty) = SheetMotion.initialTranslation(style, wide, animatorsEnabled = true, scale)
        if (tx != 0f || ty != 0f) {
            container.alpha = 0f
            container.translationX = tx
            container.translationY = ty
            container.animate()
                .alpha(1f)
                .translationX(0f)
                .translationY(0f)
                .setDuration(SheetMotion.ENTER_MS)
                .setInterpolator(DecelerateInterpolator(1.7f))
                .start()
        }
    }
}
