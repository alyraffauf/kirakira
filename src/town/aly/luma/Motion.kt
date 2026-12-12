package town.aly.luma

import kotlin.math.sqrt

/** All curves start at zero and land exactly at one. No per-frame allocations. */
object Motion {
    @JvmStatic
    fun progress(elapsed: Long, duration: Int): Float =
        (elapsed / duration.toFloat()).coerceIn(0f, 1f)

    @JvmStatic
    fun spring(t: Float, bounce: Float): Float {
        val v = t - 1
        return 1 + v * v * ((1 + bounce) * v + bounce)
    }

    @JvmStatic fun smooth(t: Float) = t * t * (3 - 2 * t)

    @JvmStatic fun peak(t: Float) = 4 * t * (1 - t)

    @JvmStatic
    fun wave(x: Float, y: Float, originX: Float, originY: Float): Float {
        val a = x - originX
        val b = y - originY
        return minOf(80f, sqrt(a * a + b * b) * .077f)
    }
}
