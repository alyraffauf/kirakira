package town.aly.luma

import kotlin.math.abs

/** Wraparound pages in logical display pixels. Offset always refers to the current anchor. */
open class Pager(@JvmField val pages: Int, private var page: Int, @JvmField val width: Float) {
    private var crossed = 0
    private var destination = 0
    private var offset = 0f
    private var releaseOffset = 0f
    private var released = 0L
    private var duration = 0

    fun page(): Int = page

    fun relative(step: Int): Int = if (pages <= 1) 0 else Math.floorMod(page + step, pages)

    fun offset(): Float = offset

    // Change which page we measure from without moving anything on screen.
    private fun anchor(step: Int) {
        if (move(step)) {
            offset += step * width
            crossed += step
        }
    }

    fun grab(): Boolean {
        duration = 0
        if (abs(offset) > width / 2) {
            anchor((if (offset < 0) 1 else -1))
        }
        return offset != 0f
    }

    fun dragBy(dx: Float) {
        if (pages <= 1) return
        offset += dx
        // A second swipe can catch a settling page and continue past its far edge.
        if (abs(offset) >= width) {
            anchor((if (offset < 0) 1 else -1))
        }
    }

    // Dragging past an edge changes the drawing anchor, not the start of this gesture.
    fun finish(cancelled: Boolean, velocity: Float, now: Long): Int {
        if (!cancelled) {
            release(velocity, now)
            return page
        }
        settle(-crossed, now)
        if (abs(offset) > width) {
            anchor((if (offset < 0) 1 else -1))
        }
        return destination
    }

    fun release(velocity: Float, now: Long) {
        // Prefer the nearest page on a slow drag. A short flick may cross the midpoint,
        // but a reversal toward the starting page must not advance from stale distance.
        val flick = abs(velocity) >= 900 && abs(offset) >= 32
        val advance = if (flick) velocity * offset > 0 else abs(offset) >= width / 2
        settle((if (advance) ((if (offset < 0) 1 else -1)) else 0), now)
    }

    fun settle(step: Int, now: Long) {
        if (step != 0) {
            anchor(step)
        }
        destination = page
        crossed = 0
        released = now
        releaseOffset = offset
        duration = if (offset == 0f) 0 else 110 + Math.round(abs(offset) * 150 / width)
    }

    fun animate(now: Long, enabled: Boolean): Boolean {
        if (duration == 0) return false
        val t = if (enabled) Motion.progress(now - released, duration) else 1f
        val remaining = 1 - t
        offset = releaseOffset * remaining * remaining * remaining
        // A cancelled drag may have more than one screen left to travel.
        page = destination
        crossed = 0
        if (abs(offset) > width) {
            anchor((if (offset < 0) 1 else -1))
        }
        if (t == 1f) {
            duration = 0
        }
        return duration != 0
    }

    fun move(direction: Int): Boolean {
        if (pages <= 1) return false
        page = relative(direction)
        return true
    }
}
