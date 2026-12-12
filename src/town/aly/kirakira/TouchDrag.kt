package town.aly.kirakira

import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/** Axis lock, distances and release velocity all use the drawing canvas's coordinate space. */
class TouchDrag {
    private var tracker: VelocityTracker? = null
    private var lastX = 0f
    private var lastY = 0f
    private var slop = 0f
    private var lastMove = 0L
    private var started = 0L
    var startX = 0f
    var startY = 0f
    var dx = 0f
    var dy = 0f
    var stepX = 0f
    var stepY = 0f
    var speedX = 0f
    var speedY = 0f
    var horizontal = false
    var vertical = false
    var cancelled = false
    var ended = false
    var down = false
    var time = 0L

    fun read(view: View, event: MotionEvent, width: Float, height: Float): Boolean {
        val action = event.actionMasked
        val sx = width / view.width
        val sy = height / view.height
        val x = event.x * sx
        val y = event.y * sy
        down = action == MotionEvent.ACTION_DOWN
        time = event.eventTime
        if (down) {
            stop()
            tracker = VelocityTracker.obtain()
            slop = ViewConfiguration.get(view.context).getScaledTouchSlop() * sx
            lastX = x
            startX = lastX
            lastY = y
            startY = lastY
            lastMove = time
            started = lastMove
            speedY = 0f
            speedX = speedY
            vertical = false
            horizontal = vertical
        }
        val tracker = tracker ?: return false
        cancelled = action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN
        ended = cancelled || action == MotionEvent.ACTION_UP
        stepY = 0f
        stepX = stepY
        if (!cancelled) {
            tracker.addMovement(event)
            dx = x - startX
            dy = y - startY
            if (!horizontal && !vertical && maxOf(abs(dx), abs(dy)) > slop) {
                horizontal = abs(dx) > abs(dy)
                vertical = !horizontal
            }
            if (horizontal || vertical) {
                // Include the entire distance on the first move, even across the tap threshold.
                stepX = x - lastX
                stepY = y - lastY
                lastX = x
                lastY = y
                if (!ended) {
                    lastMove = time
                } else if (time - lastMove <= 90) {
                    tracker.computeCurrentVelocity(1000)
                    speedX = tracker.xVelocity * sx
                    speedY = tracker.yVelocity * sy
                }
            }
        }
        if (ended) {
            stop()
        }
        return true
    }

    fun held(): Boolean =
        ended && !cancelled && !horizontal && !vertical && time - started >= HOLD_MS

    fun stop() {
        tracker?.recycle()
        tracker = null
    }

    companion object {
        const val HOLD_MS = 420
    }
}
