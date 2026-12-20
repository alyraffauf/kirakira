package town.aly.kirakira

/** Pure controller-navigable on-screen keyboard layout and text editing logic. */
internal object ControllerKeyboard {
    enum class KeyAction {
        CHAR,
        SPACE,
        BACKSPACE,
        DONE,
    }

    data class Key(
        val label: String,
        val spoken: String,
        val action: KeyAction = KeyAction.CHAR,
        val value: String = label.lowercase(),
    )

    const val COLUMNS = 10

    val ROWS: List<List<Key>> =
        listOf(
            "1234567890".map { ch -> Key(ch.toString(), ch.toString()) },
            "QWERTYUIOP".map { ch -> Key(ch.toString(), ch.toString()) },
            listOf(
                Key("A", "A"),
                Key("S", "S"),
                Key("D", "D"),
                Key("F", "F"),
                Key("G", "G"),
                Key("H", "H"),
                Key("J", "J"),
                Key("K", "K"),
                Key("L", "L"),
                Key("-", "Hyphen", KeyAction.CHAR, "-"),
            ),
            listOf(
                Key("Z", "Z"),
                Key("X", "X"),
                Key("C", "C"),
                Key("V", "V"),
                Key("B", "B"),
                Key("N", "N"),
                Key("M", "M"),
                Key("␣", "Space", KeyAction.SPACE, " "),
                Key("⌫", "Backspace", KeyAction.BACKSPACE, ""),
                Key("Apply", "Apply filters and view in grid", KeyAction.DONE, ""),
            ),
        )

    fun keyAt(row: Int, col: Int): Key? =
        ROWS.getOrNull(row)?.getOrNull(col)

    fun applyKey(current: String, key: Key, maxLength: Int = 64): String =
        when (key.action) {
            KeyAction.CHAR ->
                if (current.length < maxLength) current + key.value else current
            KeyAction.SPACE ->
                if (current.isNotEmpty() && !current.endsWith(' ') && current.length < maxLength) {
                    "$current "
                } else {
                    current
                }
            KeyAction.BACKSPACE ->
                if (current.isNotEmpty()) current.dropLast(1) else current
            KeyAction.DONE -> current
        }

    fun stepHorizontal(row: Int, col: Int, delta: Int): Pair<Int, Int> {
        val r = row.coerceIn(ROWS.indices)
        val size = ROWS[r].size
        return r to Math.floorMod(col + delta, size)
    }

    /** Returns null when stepping vertically past the top or bottom edge so focus moves to an adjacent section. */
    fun stepVertical(row: Int, col: Int, delta: Int): Pair<Int, Int>? {
        val nextRow = row + delta
        if (nextRow !in ROWS.indices) return null
        return nextRow to col.coerceIn(0, ROWS[nextRow].lastIndex)
    }
}
