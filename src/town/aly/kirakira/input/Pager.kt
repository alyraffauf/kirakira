package town.aly.kirakira

import kotlin.math.abs

/** Clamp the length before adding so a partial last page cannot wrap past Int.MAX_VALUE. */
internal fun pageEnd(start: Int, size: Int, count: Int): Int = start + minOf(size, count - start)

/** Wraparound pages in logical display pixels. Offset always refers to the current anchor. */
open class Pager(val pages: Int, page: Int, val width: Float) {
    var selectedPage = page
        private set
    var lastStep = 0
        private set
    private var crossed = 0
    private var offset = 0f
    private var releaseOffset = 0f
    private var released = 0L
    private var duration = 0

    fun page(): Int = relative(0)

    fun relative(step: Int): Int =
        if (pages <= 1) 0 else Math.floorMod(selectedPage.toLong() + crossed + step, pages)

    fun offset(): Float = offset

    // Change which page we measure from without moving anything on screen.
    private fun anchor(step: Int) {
        offset += step * width
        crossed += step
    }

    fun grab(): Boolean {
        duration = 0
        if (abs(offset) > width / 2) {
            anchor(if (offset < 0) 1 else -1)
        }
        return offset != 0f || crossed != 0
    }

    fun dragBy(dx: Float) {
        if (pages <= 1) return
        offset += dx
        if (abs(offset) >= width) anchor(-(offset / width).toInt())
    }

    // Dragging past an edge changes the drawing anchor, not the start of this gesture.
    fun finish(cancelled: Boolean, velocity: Float, now: Long): Int {
        if (cancelled) settle(0, now) else release(velocity, now)
        return selectedPage
    }

    fun release(velocity: Float, now: Long) {
        // Prefer the nearest page on a slow drag. A short flick may cross the midpoint,
        // but a reversal toward the starting page must not advance from stale distance.
        val flick = abs(velocity) >= 900 && abs(offset) >= 32
        val advance = if (flick) velocity * offset > 0 else abs(offset) >= width / 2
        val step = if (!advance) 0 else if (offset < 0) 1 else -1
        settle(crossed + step, now)
    }

    // Commands compose from the requested page even while an earlier turn is still drawing.
    fun settle(step: Int, now: Long) {
        if (!advance(step)) return
        lastStep = step
        released = now
        // Remove full laps before converting to pixels so large steps retain the visible offset.
        val steps = (step.toLong() - crossed) % pages
        var distance = offset + steps * width
        val lap = pages * width
        if (lap > 0f && abs(distance) >= lap) {
            distance %= lap
        }
        releaseOffset = distance
        duration = if (releaseOffset == 0f) 0 else 110 + Math.round(abs(releaseOffset) * 150 / width)
        drawFromSelection(releaseOffset)
    }

    // Repeated cancellations can span several screens. Draw only the anchor and its neighbor
    // while retaining the full distance in releaseOffset.
    private fun drawFromSelection(distance: Float) {
        crossed = 0
        offset = distance
        if (abs(offset) > width) anchor(-(offset / width).toInt())
    }

    fun animate(now: Long, enabled: Boolean): Boolean {
        if (duration == 0) return false
        val t = if (enabled) Motion.progress(now - released, duration) else 1f
        val remaining = 1 - t
        drawFromSelection(releaseOffset * remaining * remaining * remaining)
        if (t == 1f) {
            duration = 0
        }
        return duration != 0
    }

    private fun advance(direction: Int): Boolean {
        if (pages <= 1) return false
        selectedPage = Math.floorMod(selectedPage.toLong() + direction, pages)
        return true
    }

    fun move(direction: Int): Boolean {
        if (!advance(direction)) return false
        lastStep = direction
        offset = 0f
        crossed = 0
        releaseOffset = 0f
        duration = 0
        return true
    }
}
