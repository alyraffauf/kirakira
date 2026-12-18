package town.aly.kirakira

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint.Align.*
import android.graphics.Path
import android.view.View

/**
 * Lightweight, zero-idle-frame volume HUD pill shown briefly when adjusting media volume inside
 * the launcher with hardware buttons.
 */
internal class VolumeHud(
    context: Context,
    private val colors: Palette,
    private val panel: PanelLayout,
) : View(context) {
    private val draw = Studio(context)
    private val iconPath = Path()
    private val glass = Bloom(colors, 96f)
    private var visibleHud = false
    private var percent = 0
    private var muted = false

    private val hide = Runnable {
        visibleHud = false
        contentDescription = null
        visibility = GONE
        invalidate()
    }

    private val announce = Runnable {
        if (visibleHud) {
            contentDescription = announcement(percent, muted)
        }
    }

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        isScreenReaderFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    fun show(hardware: HardwareStatus) {
        percent = hardware.volumePercent
        muted = hardware.muted
        visibleHud = true
        visibility = VISIBLE
        removeCallbacks(hide)
        removeCallbacks(announce)
        postDelayed(hide, HIDE_DELAY_MS)
        postDelayed(announce, ANNOUNCE_DELAY_MS)
        invalidate()
    }

    fun dismiss() {
        removeCallbacks(hide)
        removeCallbacks(announce)
        if (visibleHud) {
            visibleHud = false
            contentDescription = null
            visibility = GONE
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hide)
        removeCallbacks(announce)
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        if (!visibleHud || width <= 0 || height <= 0) return
        c.save()
        c.scale(width / panel.width, height / panel.height)
        val cx = panel.width / 2f
        val cy = if (panel.wide) 186f else 174f
        val pillWidth = 510f
        glass.draw(c, cx, cy, pillWidth)
        val left = cx - pillWidth / 2f
        val iconX = left + 54f
        val accent =
            if (muted) colors.color(0xffe23557.toInt(), 0xffff7694.toInt())
            else colors.accent
        if (muted) {
            StatusBar.drawMutedSpeaker(c, iconX, cy, 1.05f, accent, draw, iconPath)
        } else {
            drawSpeaker(c, iconX, cy, accent)
        }
        val trackLeft = left + 98f
        val trackRight = left + pillWidth - 152f
        val trackHalfH = 8f
        draw.box(c, trackLeft, cy - trackHalfH, trackRight, cy + trackHalfH, trackHalfH, colors.hairline)
        val fillFraction = if (muted) 0f else percent / 100f
        if (fillFraction > 0f) {
            val fillRight = trackLeft + maxOf(trackHalfH * 2f, (trackRight - trackLeft) * fillFraction)
            draw.jellyPill(
                c,
                trackLeft,
                cy - trackHalfH,
                minOf(trackRight, fillRight),
                cy + trackHalfH,
                colors.accent,
                colors.accentGlow,
            )
        }
        val label = if (muted) "Muted" else "$percent%"
        draw.label(c, label, left + pillWidth - 32f, cy + 12f, 34f, colors.ink, draw.bold, RIGHT)
        c.restore()
    }

    private fun drawSpeaker(c: Canvas, cx: Float, cy: Float, tint: Int) {
        iconPath.rewind()
        iconPath.moveTo(cx - 14f, cy - 6f)
        iconPath.lineTo(cx - 7f, cy - 6f)
        iconPath.lineTo(cx + 2f, cy - 14f)
        iconPath.lineTo(cx + 2f, cy + 14f)
        iconPath.lineTo(cx - 7f, cy + 6f)
        iconPath.lineTo(cx - 14f, cy + 6f)
        iconPath.close()
        c.drawPath(iconPath, draw.fill(tint))
        if (percent > 0) {
            c.drawArc(cx + 2f, cy - 9f, cx + 14f, cy + 9f, -45f, 90f, false, draw.stroke(tint, 3.2f))
        }
        if (percent >= 50) {
            c.drawArc(cx + 4f, cy - 15f, cx + 22f, cy + 15f, -45f, 90f, false, draw.stroke(tint, 3.2f))
        }
    }

    companion object {
        private const val HIDE_DELAY_MS = 1800L
        private const val ANNOUNCE_DELAY_MS = 250L

        internal fun announcement(percent: Int, muted: Boolean): String =
            if (muted) "Media volume muted" else "Media volume ${percent.coerceIn(0, 100)}%"
    }
}
