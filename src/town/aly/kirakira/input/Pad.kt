package town.aly.kirakira

import android.os.Handler
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.MotionEvent
import kotlin.math.abs

internal enum class FaceButton(val code: Int) {
    A(KEYCODE_BUTTON_A),
    B(KEYCODE_BUTTON_B),
}

internal enum class ControllerButtons(val confirm: FaceButton, val cancel: FaceButton) {
    STANDARD(FaceButton.A, FaceButton.B),
    SWAPPED(FaceButton.B, FaceButton.A);

    fun isConfirm(code: Int) =
        code == confirm.code || code == KEYCODE_DPAD_CENTER || code == KEYCODE_ENTER

    fun isCancel(code: Int) =
        code == cancel.code || code == KEYCODE_BACK || code == KEYCODE_ESCAPE

    companion object {
        fun forSwap(swapped: Boolean) = if (swapped) SWAPPED else STANDARD
    }
}

/** Some controllers report one press as both an axis edge and a key down, in either order. */
internal class TriggerPress {
    enum class Source { AXIS, KEY }

    private var pending: Source? = null
    private var timeMs = 0L
    private var device = 0

    fun reset() {
        pending = null
    }

    fun accept(source: Source, deviceId: Int, eventTimeMs: Long): Boolean {
        // Historical axis samples may arrive after a newer key event. Consume a pair only once.
        if (
            pending != null &&
                source != pending &&
                device == deviceId &&
                abs(eventTimeMs - timeMs) < PAIR_WINDOW_MS
        ) {
            reset()
            return false
        }
        pending = source
        timeMs = eventTimeMs
        device = deviceId
        return true
    }

    private companion object {
        const val PAIR_WINDOW_MS = 150L
    }
}

/** Both Retroid controller profiles are supported. Hat axes take precedence over stick drift. */
class Pad(private val handler: Handler, private val step: (Int, Boolean) -> Unit) {
    private var held = 0
    private var generation = 0
    private var rightHeld = 0
    private var rightGeneration = 0
    private var rightStepCallback: ((Int) -> Unit)? = null
    private var triggerHeld = 0
    private val leftTrigger = TriggerPress()
    private val rightTrigger = TriggerPress()
    private val repeat: Runnable =
        object : Runnable {
            override fun run() {
                if (held == 0) return
                val gen = generation
                step(held, true)
                if (held != 0 && generation == gen) {
                    handler.removeCallbacks(this)
                    handler.postDelayed(this, 115L)
                }
            }
        }
    private val rightRepeat: Runnable =
        object : Runnable {
            override fun run() {
                if (rightHeld == 0) return
                val gen = rightGeneration
                rightStepCallback?.invoke(rightHeld)
                if (rightHeld != 0 && rightGeneration == gen) {
                    handler.removeCallbacks(this)
                    handler.postDelayed(this, 125L)
                }
            }
        }

    private fun stopStick() {
        generation++
        held = 0
        handler.removeCallbacks(repeat)
    }

    private fun stopRightStick() {
        rightGeneration++
        rightHeld = 0
        handler.removeCallbacks(rightRepeat)
    }

    fun stop() {
        stopStick()
        stopRightStick()
        triggerHeld = 0
        leftTrigger.reset()
        rightTrigger.reset()
    }

    private fun axis(e: MotionEvent, code: Int, i: Int): Float =
        if (i == e.historySize) e.getAxisValue(code) else e.getHistoricalAxisValue(code, i)

    private fun triggerFor(direction: Int) = if (direction < 0) leftTrigger else rightTrigger

    fun digitalTrigger(event: KeyEvent, onPage: (Int) -> Unit) {
        val direction =
            when (event.keyCode) {
                KEYCODE_BUTTON_L2 -> -1
                KEYCODE_BUTTON_R2 -> 1
                else -> return
            }
        if (triggerFor(direction).accept(TriggerPress.Source.KEY, event.deviceId, event.eventTime)) {
            onPage(direction)
        }
    }

    fun trigger(event: MotionEvent, onPage: (Int) -> Unit) {
        if (event.actionMasked != MotionEvent.ACTION_MOVE) {
            triggerHeld = 0
            return
        }
        for (i in 0..event.historySize) {
            val left =
                maxOf(
                    axis(event, MotionEvent.AXIS_LTRIGGER, i),
                    axis(event, MotionEvent.AXIS_BRAKE, i),
                )
            val right =
                maxOf(
                    axis(event, MotionEvent.AXIS_RTRIGGER, i),
                    axis(event, MotionEvent.AXIS_GAS, i),
                )
            val next = triggerDirection(left, right, triggerHeld)
            if (next == triggerHeld) continue
            triggerHeld = next
            if (next != 0) {
                val time =
                    if (i == event.historySize) event.eventTime else event.getHistoricalEventTime(i)
                if (triggerFor(next).accept(TriggerPress.Source.AXIS, event.deviceId, time)) {
                    onPage(next)
                }
            }
        }
    }

    fun rightStick(event: MotionEvent, onStep: (Int) -> Unit) {
        rightStepCallback = onStep
        if (event.actionMasked != MotionEvent.ACTION_MOVE) {
            stopRightStick()
            return
        }
        for (i in 0..event.historySize) {
            val z = axis(event, MotionEvent.AXIS_Z, i)
            val rz = axis(event, MotionEvent.AXIS_RZ, i)
            val rx = if (abs(z) >= 0.05f || abs(rz) >= 0.05f) z else axis(event, MotionEvent.AXIS_RX, i)
            val ry = if (abs(z) >= 0.05f || abs(rz) >= 0.05f) rz else axis(event, MotionEvent.AXIS_RY, i)
            val next = rightStickDirection(rx, ry, rightHeld)
            if (next == rightHeld) continue
            stopRightStick()
            if (next == 0) continue
            rightHeld = next
            val gen = rightGeneration
            onStep(next)
            if (rightHeld != 0 && rightGeneration == gen) {
                handler.removeCallbacks(rightRepeat)
                handler.postDelayed(rightRepeat, 320L)
            }
        }
    }

    fun motion(e: MotionEvent) {
        if (e.actionMasked != MotionEvent.ACTION_MOVE) {
            stop()
            return
        }
        // Android may batch a very quick tap and release into one MotionEvent.
        for (i in 0..e.historySize) {
            val next =
                direction(
                    axis(e, MotionEvent.AXIS_HAT_X, i),
                    axis(e, MotionEvent.AXIS_HAT_Y, i),
                    axis(e, MotionEvent.AXIS_X, i),
                    axis(e, MotionEvent.AXIS_Y, i),
                    held,
                )
            if (next == held) continue
            stopStick()
            if (next == 0) continue
            held = next
            val gen = generation
            step(next, false)
            if (held != 0 && generation == gen) {
                handler.removeCallbacks(repeat)
                handler.postDelayed(repeat, 360L)
            }
        }
    }

    companion object {
        const val TRIGGER_PRESS = 0.55f
        const val TRIGGER_RELEASE = 0.25f

        fun direction(hx: Float, hy: Float, stickX: Float, stickY: Float, held: Int): Int {
            val hat = hx.isFinite() && hy.isFinite() && maxOf(abs(hx), abs(hy)) >= .5f
            val x = if (hat) hx else stickX
            val y = if (hat) hy else stickY
            if (!x.isFinite() || !y.isFinite()) return 0
            val threshold = if (held == 0) .66f else .44f
            if (!hat && maxOf(abs(x), abs(y)) < threshold) return 0
            if (abs(x) > abs(y)) return if (x > 0) KEYCODE_DPAD_RIGHT else KEYCODE_DPAD_LEFT
            return if (y > 0) KEYCODE_DPAD_DOWN else KEYCODE_DPAD_UP
        }

        fun rightStickDirection(rx: Float, ry: Float, held: Int): Int {
            if (!rx.isFinite() || !ry.isFinite()) return 0
            val threshold = if (held == 0) .66f else .44f
            if (maxOf(abs(rx), abs(ry)) < threshold) return 0
            return if (abs(rx) >= abs(ry)) {
                if (rx > 0f) 1 else -1
            } else {
                if (ry > 0f) 1 else -1
            }
        }

        fun triggerDirection(left: Float, right: Float, active: Int): Int {
            val l = if (left.isFinite() && left > 0f) left else 0f
            val r = if (right.isFinite() && right > 0f) right else 0f
            return when (active) {
                -1 ->
                    when {
                        l >= TRIGGER_RELEASE -> -1
                        r >= TRIGGER_PRESS -> 1
                        else -> 0
                    }
                1 ->
                    when {
                        r >= TRIGGER_RELEASE -> 1
                        l >= TRIGGER_PRESS -> -1
                        else -> 0
                    }
                else ->
                    when {
                        l >= TRIGGER_PRESS && r >= TRIGGER_PRESS ->
                            when {
                                l > r -> -1
                                r > l -> 1
                                else -> 0
                            }
                        l >= TRIGGER_PRESS -> -1
                        r >= TRIGGER_PRESS -> 1
                        else -> 0
                    }
            }
        }
    }
}
