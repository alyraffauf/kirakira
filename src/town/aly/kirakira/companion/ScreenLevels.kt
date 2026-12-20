package town.aly.kirakira

/** The slider is the awake level. Dimming and blanking never write to Android's setting. */
class ScreenLevels(
    private var level: Float,
    private var linked: Boolean,
    private val autoDim: Boolean,
) {
    private var idle = true
    private var overriding = linked

    // Android applies a window brightness override to the whole display, including
    // controls another app may present over the companion.
    fun windowLevel(resumed: Boolean): Float? = if (resumed && overriding) level else null

    fun useSystemLevel(value: Float) {
        level = value
        overriding = false
    }

    fun usePrimaryFallback(value: Float): Boolean {
        if (overriding) return false
        useSystemLevel(value)
        return true
    }

    fun level(): Float = level

    fun linked(): Boolean = linked

    fun link(enabled: Boolean, top: Float) {
        linked = enabled
        follow(top)
    }

    fun follow(top: Float) {
        if (linked) {
            level = top
            overriding = true
        }
    }

    fun wake() {
        idle = false
    }

    fun dim() {
        idle = true
    }

    // Draw black over the companion only. At idle, leave 32% of the artwork visible.
    fun shadeAlpha(blank: Boolean): Int =
        when {
            blank -> 255
            idle && autoDim -> 173
            else -> 0
        }

    /** Only deliberate slider movement can request a change to the primary display. */
    fun slide(value: Float): Int {
        if (value.isNaN()) return -1
        wake()
        overriding = true
        level = maxOf(MIN_PERCENT / 100f, minOf(1f, value))
        if (!linked) return -1
        val brightness = 1 + Math.round(level * 254)
        level = primaryLevel(brightness)
        return brightness
    }

    companion object {
        const val MIN_PERCENT = 2

        // Android's primary setting spans 1..255. Window brightness spans 0..1.
        fun primaryLevel(brightness: Int): Float =
            minOf(1f, maxOf(.01f, (brightness.coerceIn(1, 255) - 1) / 254f))
    }
}
