package town.aly.kirakira

import kotlin.math.abs

/** A single axis that moves immediately while held and eases only after release. */
class Slide(initial: Float) {
    var position = initial
        private set
    private var start = initial
    private var target = initial
    private var released = 0L
    private var duration = 0

    fun snapTo(destination: Float) {
        duration = 0
        position = destination
    }

    fun resize(max: Float, atEnd: Boolean) {
        snapTo(if (atEnd) max else position.coerceIn(0f, max))
    }

    fun grab(): Boolean {
        val moving = duration != 0
        duration = 0
        return moving
    }

    fun drag(distance: Float, min: Float, max: Float) {
        position = maxOf(min, minOf(max, position + distance))
    }

    fun settle(destination: Float, now: Long) {
        start = position
        target = destination
        released = now
        duration =
            if (position == target) 0
            else 100 + minOf(150, Math.round(abs(target - position) * .16f))
    }

    fun animate(now: Long, enabled: Boolean): Boolean {
        if (duration == 0) return false
        val t = if (enabled) Motion.progress(now - released, duration) else 1f
        val remaining = 1 - t
        position = target + (start - target) * remaining * remaining * remaining
        if (t == 1f) {
            duration = 0
        }
        return duration != 0
    }
}
