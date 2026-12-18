package town.aly.kirakira

internal enum class SheetStyle {
    SLIDE_OVER,
    FULL_SHEET,
    MODAL_SHEET,
    VIEWER,
}

/** Pure sheet stack state & dismissal ordering, testable without Android windows. */
internal class SheetStack<T> {
    private val items = ArrayList<T>()

    val size: Int
        get() = items.size

    fun isEmpty(): Boolean = items.isEmpty()

    fun top(): T? = items.lastOrNull()

    fun all(): List<T> = items.toList()

    operator fun contains(item: T): Boolean = items.any { it === item }

    /**
     * Pushes [item] onto the stack. When [stackOnTop] is false, returns the existing sheets that
     * should be dismissed in LIFO order before [item] becomes the sole active sheet.
     */
    fun push(item: T, stackOnTop: Boolean): List<T> {
        val toDismiss =
            if (!stackOnTop && items.isNotEmpty()) {
                val existing = items.asReversed().toList()
                items.clear()
                existing
            } else {
                emptyList()
            }
        items.add(item)
        return toDismiss
    }

    fun remove(item: T): Boolean {
        val idx = items.indexOfLast { it === item }
        if (idx < 0) return false
        items.removeAt(idx)
        return true
    }

    fun clear(): List<T> {
        if (items.isEmpty()) return emptyList()
        val existing = items.asReversed().toList()
        items.clear()
        return existing
    }
}

internal object SheetMotion {
    const val ENTER_MS = 190L
    const val SCRIM_MS = 165L

    fun initialTranslation(
        style: SheetStyle,
        wide: Boolean,
        animatorsEnabled: Boolean,
        scale: Float,
    ): Pair<Float, Float> {
        if (!animatorsEnabled) return 0f to 0f
        val s = scale.coerceAtLeast(0.55f)
        return when (style) {
            SheetStyle.SLIDE_OVER -> if (wide) (64f * s) to 0f else 0f to (46f * s)
            SheetStyle.FULL_SHEET -> 0f to (36f * s)
            SheetStyle.MODAL_SHEET -> 0f to (28f * s)
            SheetStyle.VIEWER -> 0f to 0f
        }
    }
}
