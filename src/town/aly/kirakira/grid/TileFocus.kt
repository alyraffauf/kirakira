package town.aly.kirakira

import android.animation.ValueAnimator
import android.graphics.*
import kotlin.math.abs

/** One focus transition for Home, Menu and Settings. Callers supply just the tile contents. */
internal class TileFocus(private val draw: Studio, private val colors: Palette) {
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

    private var started = 0L
    private val shineBox = Path()
    private val lightTransform = Matrix()
    private val light =
        LinearGradient(
            -.65f,
            -.22f,
            .65f,
            .42f,
            intArrayOf(0x00ffffff, 0x1cffffff, 0x76ffffff, 0x22ffffff, 0x00ffffff),
            floatArrayOf(0f, .28f, .50f, .74f, 1f),
            Shader.TileMode.CLAMP,
        )
    private val gleam = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = light }

    fun move(index: Int, x: Float, y: Float, now: Long, jump: Boolean, animate: Boolean = true) {
        // Begin the next hop where the cursor actually was, even during a fast reversal.
        val elapsed = now - started
        motion.move(index, elapsed, jump || !animate)
        val fraction = TileMotion.spring(elapsed)
        fromX = if (jump) x else fromX + (toX - fromX) * fraction
        fromY = if (jump) y else fromY + (toY - fromY) * fraction
        toX = x
        toY = y
        started = if (animate) now else now - DURATION
    }

    fun elapsed(frame: Long, dragging: Boolean = false) =
        if (!dragging && ValueAnimator.areAnimatorsEnabled()) maxOf(0L, frame - started)
        else DURATION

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
        paint: (Float) -> Unit,
    ) {
        val time = Motion.progress(elapsed, TileMotion.HOP)
        val spring = TileMotion.spring(elapsed)
        val x = fromX + (toX - fromX) * spring
        val y = fromY + (toY - fromY) * spring
        val scale = (1f + motion.zoom(elapsed, spring)) * press
        c.save()
        c.translate(0f, -tile * TileLayout.LIFT * motion.lift(spring))
        // The glow has an opaque core. Keep it under the glass while the tick travels.
        tiles.glow(c, toX, toY, tile * scale, halo)
        paint(scale)
        val shine = Motion.progress(elapsed - 65, 357)
        if (shine > 0 && shine < 1) {
            val r = tile * .5f * scale
            lightTransform.setScale(r, r)
            lightTransform.postTranslate(toX + r * (3.9f * Motion.smooth(shine) - 1.95f), toY)
            light.setLocalMatrix(lightTransform)
            shineBox.squircle(toX, toY, r)
            c.drawPath(shineBox, gleam)
        }
        val radius = tile * .5f * scale
        sparkles(c, toX, toY, radius, radius, tile, elapsed)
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
        tiles.tick(c, x, y, tile, colors, stretch, moving)
        c.restore()
    }

    fun sparkles(c: Canvas, x: Float, y: Float, rx: Float, ry: Float, tile: Float, elapsed: Long) {
        // KiraKira starlight sparkles twinkle around the lifted tile and vanish cleanly at rest.
        if (elapsed in 15L..410L) {
            val p1 = Motion.progress(elapsed - 15, 325)
            if (p1 > 0f && p1 < 1f) {
                val s = Motion.peak(p1)
                val drift = p1 * 9f
                draw.sparkle(
                    c,
                    x + rx * .92f + drift * .6f,
                    y - ry * .86f - drift * .7f,
                    tile * .096f * s,
                    colors.starGold,
                    16f * p1,
                )
            }
            val p2 = Motion.progress(elapsed - 55, 315)
            if (p2 > 0f && p2 < 1f) {
                val s = Motion.peak(p2)
                val drift = p2 * 8f
                draw.sparkle(
                    c,
                    x - rx * .95f - drift * .6f,
                    y - ry * .72f - drift * .5f,
                    tile * .082f * s,
                    colors.accent,
                    -18f * p2,
                )
            }
            val p3 = Motion.progress(elapsed - 90, 295)
            if (p3 > 0f && p3 < 1f) {
                val s = Motion.peak(p3)
                val drift = p3 * 7f
                draw.sparkle(
                    c,
                    x + rx * .94f + drift * .5f,
                    y + ry * .68f + drift * .4f,
                    tile * .068f * s,
                    colors.accentSoft,
                    24f * p3,
                )
            }
        }
    }

    companion object {
        const val DURATION = 422L
    }
}
