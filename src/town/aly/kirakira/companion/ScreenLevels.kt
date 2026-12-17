package town.aly.kirakira

/** The slider is the awake level. Dimming and blanking never write to Android's setting. */
class ScreenLevels(
    private var level: Float,
    private var linked: Boolean,
    private val autoDim: Boolean,
) {
    private var idle = true

    fun level(): Float = level

    fun linked(): Boolean = linked

    fun link(enabled: Boolean, top: Float) {
        linked = enabled
        follow(top)
    }

    fun follow(top: Float) {
        if (linked) {
            level = top
        }
    }

    fun wake() {
        idle = false
    }

    fun dim() {
        idle = true
    }

    fun bottom(black: Boolean): Float {
        if (black) return .01f
        if (idle && autoDim) return minOf(level, maxOf(.01f, minOf(.12f, level * .32f)))
        return level
    }

    /** Only deliberate slider movement can request a change to the primary display. */
    fun slide(value: Float): Int {
        if (value.isNaN()) return -1
        idle = false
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
