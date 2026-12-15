package town.aly.kirakira

import android.os.Handler
import android.os.SystemClock
import android.view.KeyEvent.*
import android.view.MotionEvent
import kotlin.math.abs

/** Both Retroid controller profiles are supported. Hat axes take precedence over stick drift. */
class Pad(private val handler: Handler, private val step: (Int) -> Unit) {
    private var held = 0
    private var generation = 0
    private var triggerHeld = 0
    private var lastDigitalDir = 0
    private var lastDigitalTime = 0L
    private val repeat: Runnable =
        object : Runnable {
            override fun run() {
                if (held == 0) return
                val gen = generation
                step(held)
                if (held != 0 && generation == gen) {
                    handler.removeCallbacks(this)
                    handler.postDelayed(this, 115L)
                }
            }
        }

    private fun stopStick() {
        generation++
        held = 0
        handler.removeCallbacks(repeat)
    }

    fun stop() {
        stopStick()
        triggerHeld = 0
    }

    private fun axis(e: MotionEvent, code: Int, i: Int): Float =
        if (i == e.historySize) e.getAxisValue(code) else e.getHistoricalAxisValue(code, i)

    fun notifyDigitalTrigger(keyCode: Int) {
        val dir =
            when (keyCode) {
                KEYCODE_BUTTON_L2 -> -1
                KEYCODE_BUTTON_R2 -> 1
                else -> return
            }
        lastDigitalDir = dir
        lastDigitalTime = SystemClock.uptimeMillis()
    }

    fun trigger(event: MotionEvent, onPage: (Int) -> Unit): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_MOVE) {
            triggerHeld = 0
            return false
        }
        var fired = false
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
                val elapsed = SystemClock.uptimeMillis() - lastDigitalTime
                if (!shouldSuppressAnalog(next, lastDigitalDir, elapsed)) {
                    onPage(next)
                    fired = true
                }
            }
        }
        return fired
    }

    fun rightStickY(event: MotionEvent): Float {
        if (event.actionMasked != MotionEvent.ACTION_MOVE) return 0f
        return rightStickAxis(event.getAxisValue(MotionEvent.AXIS_RZ))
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
            step(next)
            if (held != 0 && generation == gen) {
                handler.removeCallbacks(repeat)
                handler.postDelayed(repeat, 360L)
            }
        }
    }

    companion object {
        const val TRIGGER_PRESS = 0.55f
        const val TRIGGER_RELEASE = 0.25f
        const val RIGHT_STICK_DEADZONE = 0.20f
        internal const val DIGITAL_DEDUP_MS = 150L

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

        fun rightStickAxis(rz: Float): Float {
            if (!rz.isFinite()) return 0f
            val mag = abs(rz)
            if (mag <= RIGHT_STICK_DEADZONE) return 0f
            val scaled = ((mag - RIGHT_STICK_DEADZONE) / (1f - RIGHT_STICK_DEADZONE)).coerceIn(0f, 1f)
            return if (rz < 0f) -scaled else scaled
        }

        internal fun shouldSuppressAnalog(
            dir: Int,
            lastDigitalDir: Int,
            elapsedMs: Long,
        ): Boolean = dir != 0 && dir == lastDigitalDir && elapsedMs in 0L until DIGITAL_DEDUP_MS
    }
}
