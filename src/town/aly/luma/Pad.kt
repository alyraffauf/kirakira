package town.aly.luma

import android.os.Handler
import android.view.KeyEvent.*
import android.view.MotionEvent
import java.util.function.IntConsumer
import kotlin.math.abs

/** Both Retroid controller profiles are supported. Hat axes take precedence over stick drift. */
class Pad(private val handler: Handler, private val step: IntConsumer) {
    private var held = 0
    private val repeat: Runnable =
        object : Runnable {
            override fun run() {
                if (held == 0) return
                step.accept(held)
                if (held != 0) {
                    handler.postDelayed(this, 115L)
                }
            }
        }

    fun stop() {
        held = 0
        handler.removeCallbacks(repeat)
    }

    private fun axis(e: MotionEvent, code: Int, i: Int): Float =
        if (i == e.historySize) e.getAxisValue(code) else e.getHistoricalAxisValue(code, i)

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
            stop()
            if (next == 0) continue
            held = next
            step.accept(next)
            if (held != 0) {
                handler.postDelayed(repeat, 360L)
            }
        }
    }

    companion object {
        @JvmStatic
        fun direction(hx: Float, hy: Float, stickX: Float, stickY: Float, held: Int): Int {
            val hat = maxOf(abs(hx), abs(hy)) >= .5f
            val x = if (hat) hx else stickX
            val y = if (hat) hy else stickY
            val threshold = if (held == 0) .66f else .44f
            if (!hat && maxOf(abs(x), abs(y)) < threshold) return 0
            if (abs(x) > abs(y)) return if (x > 0) KEYCODE_DPAD_RIGHT else KEYCODE_DPAD_LEFT
            return if (y > 0) KEYCODE_DPAD_DOWN else KEYCODE_DPAD_UP
        }
    }
}
