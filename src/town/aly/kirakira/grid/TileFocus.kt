package town.aly.kirakira

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import kotlin.math.abs

/** One focus transition for Home, Menu and Settings. Callers supply just the tile contents. */
internal class TileFocus(draw: Studio, private val colors: Palette) {
    private val motion = TileMotion()
    private val tiles = SystemTile(draw)

    fun finishDepartures() = motion.finishDepartures()
    fun departing(index: Int) = motion.departing(index)
    inline fun forEachDeparture(visit: (TileMotion.Departure) -> Unit) = motion.forEachDeparture(visit)

    var fromX = 0f
        private set

    var fromY = 0f
        private set

    var toX = 0f
        private set

    var toY = 0f
        private set

    private var fromH = 0f
    private var toH = 0f

    private var started = 0L

    fun move(
        index: Int,
        x: Float,
        y: Float,
        now: Long,
        jump: Boolean,
        animate: Boolean = true,
        boxHeight: Float = 0f,
    ) {
        // Begin the next hop where the cursor actually was, even during a fast reversal.
        val elapsed = now - started
        motion.move(index, elapsed, jump || !animate)
        val fraction = TileMotion.spring(elapsed)
        fromX = if (jump) x else fromX + (toX - fromX) * fraction
        fromY = if (jump) y else fromY + (toY - fromY) * fraction
        fromH =
            if (jump || toH <= 0f) boxHeight
            else fromH + (toH - fromH) * fraction
        toX = x
        toY = y
        toH = boxHeight
        started = if (animate) now else now - TileMotion.DURATION
    }

    fun elapsed(frame: Long, dragging: Boolean = false) =
        if (!dragging && ValueAnimator.areAnimatorsEnabled()) maxOf(0L, frame - started)
        else TileMotion.DURATION.toLong()

    fun finishedHop(elapsed: Long) =
        elapsed >= TileMotion.HOP && (motion.hasDepartures() || fromX != toX || fromY != toY)

    inline fun settle(
        c: Canvas,
        tile: Float,
        elapsed: Long,
        departure: TileMotion.Departure,
        paint: (Float) -> Unit,
    ) {
        // Keep painting at rest until the caller returns this tile to the static grid.
        val decay = departure.remaining(elapsed)
        if (decay == 0f) return paint(1f)
        c.save()
        c.translate(0f, -tile * TileLayout.LIFT * departure.lift * decay)
        paint(1f + departure.zoom * decay)
        c.restore()
    }

    inline fun selected(
        c: Canvas,
        tile: Float,
        elapsed: Long,
        halo: Bitmap?,
        press: Float = 1f,
        moving: Boolean = false,
        boxWidth: Float = tile,
        boxHeight: Float = tile,
        paint: (Float) -> Unit,
    ) {
        val time = Motion.progress(elapsed, TileMotion.HOP)
        val spring = TileMotion.spring(elapsed)
        val x = fromX + (toX - fromX) * spring
        val y = fromY + (toY - fromY) * spring
        val startH = if (fromH > 0f) fromH else boxHeight
        val currentH = startH + (boxHeight - startH) * spring
        val scale = (1f + motion.zoom(elapsed, spring)) * press
        c.save()
        c.translate(0f, -tile * TileLayout.LIFT * motion.lift(spring))
        // The glow has an opaque core. Keep it under the glass while the tick travels.
        tiles.glow(c, toX, toY, boxWidth * scale, boxHeight * scale, halo)
        paint(scale)
        val stretch = .115f * Motion.peak(time)
        val horizontal = abs(toX - fromX) > abs(toY - fromY)
        if (fromX != toX || fromY != toY) {
            c.scale(
                1 + if (horizontal) stretch else -stretch * .45f,
                1 + if (horizontal) -stretch * .45f else stretch,
                x,
                y,
            )
        }
        tiles.tick(c, x, y, tile, colors, stretch, moving, currentH)
        c.restore()
    }
}
