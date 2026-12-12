package town.aly.kirakira

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

object Motion {
    const val ARTWORK_MS = 374

    fun progress(elapsed: Long, duration: Int): Float {
        if (duration <= 0) return if (elapsed >= 0L) 1f else 0f
        return (elapsed / duration.toFloat()).coerceIn(0f, 1f)
    }

    fun artworkZoom(elapsed: Long): Float {
        val remaining = 1 - progress(elapsed, ARTWORK_MS)
        return .039f * remaining * remaining * remaining * remaining
    }

    fun spring(t: Float, bounce: Float): Float {
        val v = t - 1
        return 1 + v * v * ((1 + bounce) * v + bounce)
    }

    fun smooth(t: Float) = t * t * (3 - 2 * t)

    fun peak(t: Float) = 4 * t * (1 - t)

    /** Damped jelly wobble: starts at 0, swings cleanly once, and settles at exact 0 when t >= 1. */
    fun wobble(t: Float): Float {
        if (!(t > 0f && t < 1f)) return 0f
        val damp = (1f - t) * (1f - t)
        return (sin(t * PI * 2.5) * damp).toFloat()
    }

    fun wave(x: Float, y: Float, originX: Float, originY: Float): Float {
        val a = x - originX
        val b = y - originY
        val d = sqrt(a * a + b * b) * .077f
        return if (d.isNaN()) 0f else minOf(80f, d)
    }
}
