package town.aly.kirakira

import android.view.KeyEvent

/** Fast A–Z quick-jump indexing for large folders, All Games, Favorites, and Apps. */
internal object QuickJump {
    val BUCKETS: List<String> = listOf("#") + ('A'..'Z').map { it.toString() }

    data class StepResult(
        val bucket: Int,
        val itemIndex: Int,
        val count: Int,
    )

    fun isAvailable(browser: Browser): Boolean =
        browser.loaded() &&
            !browser.overview() &&
            !browser.moving() &&
            browser.tab != Browser.RECENT &&
            browser.items.size > 1

    fun bucketIndex(text: String): Int {
        val folded = Browser.foldSearch(text)
        for (i in folded.indices) {
            val ch = folded[i]
            if (ch in 'a'..'z') return 1 + (ch - 'a')
            if (ch in '0'..'9') return 0
        }
        return 0
    }

    fun bucketFor(entry: Entry): Int = bucketIndex(Browser.sortKey(entry))

    fun bucketForKeyCode(keyCode: Int): Int =
        when {
            keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> 1 + (keyCode - KeyEvent.KEYCODE_A)
            keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ||
                keyCode == KeyEvent.KEYCODE_POUND -> 0
            else -> -1
        }
}

internal class QuickJumpIndex private constructor(
    private val firstIndex: IntArray,
    private val counts: IntArray,
    val populated: IntArray,
) {
    fun indexForBucket(bucket: Int): Int =
        if (bucket in firstIndex.indices) firstIndex[bucket] else -1

    fun countForBucket(bucket: Int): Int =
        if (bucket in counts.indices) counts[bucket] else 0

    fun hasBucket(bucket: Int): Boolean = indexForBucket(bucket) >= 0

    fun stepFromItem(current: Entry?, delta: Int): QuickJump.StepResult? {
        if (populated.isEmpty()) return null
        if (delta == 0 || populated.size == 1) {
            val b = current?.let(QuickJump::bucketFor)?.takeIf(::hasBucket) ?: populated[0]
            return QuickJump.StepResult(b, firstIndex[b], counts[b])
        }
        val currentBucket = current?.let(QuickJump::bucketFor) ?: populated[0]
        val pos = populated.indexOf(currentBucket)
        val nextBucket =
            if (pos >= 0) {
                populated[Math.floorMod(pos + delta, populated.size)]
            } else if (delta > 0) {
                populated.firstOrNull { it > currentBucket } ?: populated[0]
            } else {
                populated.lastOrNull { it < currentBucket } ?: populated[populated.lastIndex]
            }
        return QuickJump.StepResult(nextBucket, firstIndex[nextBucket], counts[nextBucket])
    }

    fun jumpToBucket(requestedBucket: Int): QuickJump.StepResult? {
        if (populated.isEmpty()) return null
        val clamped = requestedBucket.coerceIn(0, QuickJump.BUCKETS.lastIndex)
        val target =
            when {
                hasBucket(clamped) -> clamped
                else ->
                    populated.firstOrNull { it > clamped }
                        ?: populated.lastOrNull { it < clamped }
                        ?: populated[0]
            }
        return QuickJump.StepResult(target, firstIndex[target], counts[target])
    }

    companion object {
        fun build(items: List<Entry>): QuickJumpIndex {
            val first = IntArray(QuickJump.BUCKETS.size) { -1 }
            val counts = IntArray(QuickJump.BUCKETS.size)
            for (i in items.indices) {
                val b = QuickJump.bucketFor(items[i])
                if (first[b] < 0) first[b] = i
                counts[b]++
            }
            var popCount = 0
            for (c in counts) if (c > 0) popCount++
            val populated = IntArray(popCount)
            var out = 0
            for (b in counts.indices) {
                if (counts[b] > 0) populated[out++] = b
            }
            return QuickJumpIndex(first, counts, populated)
        }
    }
}
