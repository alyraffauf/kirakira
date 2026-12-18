package town.aly.kirakira

import android.content.SharedPreferences

internal enum class ButtonStyle(val label: String) {
    NINTENDO("Nintendo"),
    XBOX("Xbox"),
    PLAYSTATION("PlayStation");

    fun next(delta: Int = 1): ButtonStyle =
        entries[Math.floorMod(ordinal + delta, entries.size)]

    fun faceToken(face: FaceButton): ButtonToken =
        when (this) {
            NINTENDO ->
                when (face) {
                    FaceButton.A -> ButtonToken("A", "A", ButtonShape.CIRCLE)
                    FaceButton.B -> ButtonToken("B", "B", ButtonShape.CIRCLE)
                }
            XBOX ->
                when (face) {
                    FaceButton.A -> ButtonToken("A", "A", ButtonShape.CIRCLE, accentColor = 0xff2ea043.toInt())
                    FaceButton.B -> ButtonToken("B", "B", ButtonShape.CIRCLE, accentColor = 0xffd94343.toInt())
                }
            PLAYSTATION ->
                when (face) {
                    FaceButton.A ->
                        ButtonToken(
                            "✕",
                            "Cross",
                            ButtonShape.CIRCLE,
                            ButtonGlyphKind.PS_CROSS,
                            accentColor = 0xff7aa2ff.toInt(),
                        )
                    FaceButton.B ->
                        ButtonToken(
                            "○",
                            "Circle",
                            ButtonShape.CIRCLE,
                            ButtonGlyphKind.PS_CIRCLE,
                            accentColor = 0xffff6b7a.toInt(),
                        )
                }
        }

    fun token(button: PromptButton, buttons: ControllerButtons): ButtonToken =
        when (button) {
            PromptButton.CONFIRM -> faceToken(buttons.confirm)
            PromptButton.CANCEL -> faceToken(buttons.cancel)
            PromptButton.X ->
                when (this) {
                    NINTENDO -> ButtonToken("X", "X", ButtonShape.CIRCLE)
                    XBOX -> ButtonToken("X", "X", ButtonShape.CIRCLE, accentColor = 0xff2b7de9.toInt())
                    PLAYSTATION ->
                        ButtonToken(
                            "□",
                            "Square",
                            ButtonShape.CIRCLE,
                            ButtonGlyphKind.PS_SQUARE,
                            accentColor = 0xffe07be0.toInt(),
                        )
                }
            PromptButton.Y ->
                when (this) {
                    NINTENDO -> ButtonToken("Y", "Y", ButtonShape.CIRCLE)
                    XBOX -> ButtonToken("Y", "Y", ButtonShape.CIRCLE, accentColor = 0xffd99b1e.toInt())
                    PLAYSTATION ->
                        ButtonToken(
                            "△",
                            "Triangle",
                            ButtonShape.CIRCLE,
                            ButtonGlyphKind.PS_TRIANGLE,
                            accentColor = 0xff4cd6a8.toInt(),
                        )
                }
            PromptButton.L ->
                when (this) {
                    NINTENDO -> ButtonToken("L", "L", ButtonShape.PILL)
                    XBOX -> ButtonToken("LB", "LB", ButtonShape.PILL)
                    PLAYSTATION -> ButtonToken("L1", "L1", ButtonShape.PILL)
                }
            PromptButton.R ->
                when (this) {
                    NINTENDO -> ButtonToken("R", "R", ButtonShape.PILL)
                    XBOX -> ButtonToken("RB", "RB", ButtonShape.PILL)
                    PLAYSTATION -> ButtonToken("R1", "R1", ButtonShape.PILL)
                }
            PromptButton.L_R ->
                when (this) {
                    NINTENDO -> ButtonToken("L/R", "L or R", ButtonShape.PILL)
                    XBOX -> ButtonToken("LB/RB", "LB or RB", ButtonShape.PILL)
                    PLAYSTATION -> ButtonToken("L1/R1", "L1 or R1", ButtonShape.PILL)
                }
            PromptButton.L3 ->
                when (this) {
                    NINTENDO -> ButtonToken("L3", "L3", ButtonShape.PILL)
                    XBOX -> ButtonToken("LS", "Left stick click", ButtonShape.PILL)
                    PLAYSTATION -> ButtonToken("L3", "L3", ButtonShape.PILL)
                }
            PromptButton.R3 ->
                when (this) {
                    NINTENDO -> ButtonToken("R3", "R3", ButtonShape.PILL)
                    XBOX -> ButtonToken("RS", "Right stick click", ButtonShape.PILL)
                    PLAYSTATION -> ButtonToken("R3", "R3", ButtonShape.PILL)
                }
            PromptButton.SELECT ->
                when (this) {
                    NINTENDO -> ButtonToken("Select", "Select", ButtonShape.PILL)
                    XBOX -> ButtonToken("View", "View", ButtonShape.PILL)
                    PLAYSTATION -> ButtonToken("Share", "Share", ButtonShape.PILL)
                }
            PromptButton.START ->
                when (this) {
                    NINTENDO -> ButtonToken("Start", "Start", ButtonShape.PILL)
                    XBOX -> ButtonToken("Menu", "Menu", ButtonShape.PILL)
                    PLAYSTATION -> ButtonToken("Options", "Options", ButtonShape.PILL)
                }
            PromptButton.R_STICK -> ButtonToken("R-Stick", "Right stick", ButtonShape.PILL)
            PromptButton.DPAD_UD -> ButtonToken("▲▼", "Up or Down", ButtonShape.PILL)
            PromptButton.DPAD_LR -> ButtonToken("◀▶", "Left or Right", ButtonShape.PILL)
        }

    fun confirmText(buttons: ControllerButtons): String = token(PromptButton.CONFIRM, buttons).text

    fun cancelText(buttons: ControllerButtons): String = token(PromptButton.CANCEL, buttons).text

    fun confirmSpoken(buttons: ControllerButtons): String = token(PromptButton.CONFIRM, buttons).spoken

    fun cancelSpoken(buttons: ControllerButtons): String = token(PromptButton.CANCEL, buttons).spoken

    companion object {
        const val PREF_KEY = "buttonStyle"

        fun read(prefs: SharedPreferences): ButtonStyle {
            val saved =
                try {
                    prefs.getString(PREF_KEY, null)
                } catch (_: ClassCastException) {
                    null
                }
            return entries.firstOrNull { it.name == saved } ?: NINTENDO
        }

        fun write(prefs: SharedPreferences, style: ButtonStyle) {
            prefs.edit().putString(PREF_KEY, style.name).apply()
        }
    }
}

internal enum class ButtonShape {
    CIRCLE,
    PILL,
}

internal enum class ButtonGlyphKind {
    TEXT,
    PS_CROSS,
    PS_CIRCLE,
    PS_SQUARE,
    PS_TRIANGLE,
}

internal data class ButtonToken(
    val text: String,
    val spoken: String,
    val shape: ButtonShape,
    val glyph: ButtonGlyphKind = ButtonGlyphKind.TEXT,
    val accentColor: Int = 0,
)

internal enum class PromptButton {
    CONFIRM,
    CANCEL,
    X,
    Y,
    L,
    R,
    L_R,
    L3,
    R3,
    SELECT,
    START,
    R_STICK,
    DPAD_UD,
    DPAD_LR,
}

internal data class PromptItem(
    val button: PromptButton,
    val label: String,
    val priority: Int = 0,
)

internal object ButtonPrompts {
    data class GridState(
        val loaded: Boolean,
        val overview: Boolean,
        val moving: Boolean,
        val inToolbar: Boolean,
        val inTray: Boolean,
        val emptyTrayFocused: Boolean,
        val hasSelection: Boolean,
        val isFolder: Boolean,
        val isRom: Boolean,
        val isSuspended: Boolean,
        val pages: Int,
        val hasSecondDisplay: Boolean,
        val canQuickJump: Boolean,
        val emptyActionLabel: String? = null,
    )

    fun forGrid(state: GridState): List<PromptItem> {
        if (!state.loaded) return emptyList()
        if (state.moving) {
            return listOf(
                PromptItem(PromptButton.CONFIRM, "Place", priority = 0),
                PromptItem(PromptButton.CANCEL, "Cancel", priority = 0),
            )
        }
        if (state.inToolbar) {
            return listOf(
                PromptItem(PromptButton.CONFIRM, "Open", priority = 0),
                PromptItem(PromptButton.CANCEL, "Back", priority = 0),
            )
        }
        if (state.emptyTrayFocused) {
            return listOf(
                PromptItem(PromptButton.CONFIRM, "Options", priority = 0),
                PromptItem(PromptButton.CANCEL, "Back", priority = 0),
            )
        }
        if (!state.hasSelection) {
            return buildList {
                state.emptyActionLabel?.let { add(PromptItem(PromptButton.CONFIRM, it, priority = 0)) }
                if (!state.overview) add(PromptItem(PromptButton.CANCEL, "Back", priority = 0))
                add(PromptItem(PromptButton.START, "Menu", priority = 1))
                if (state.hasSecondDisplay) add(PromptItem(PromptButton.SELECT, "Swap", priority = 2))
            }
        }
        return buildList {
            val primary =
                when {
                    state.isFolder -> "Open"
                    state.isSuspended -> if (state.isRom) "Resume" else "Return"
                    state.isRom -> "Play"
                    else -> "Open"
                }
            add(PromptItem(PromptButton.CONFIRM, primary, priority = 0))
            if (!state.isFolder) {
                add(PromptItem(PromptButton.X, if (state.isRom) "Details" else "Info", priority = 1))
            }
            add(PromptItem(PromptButton.Y, "Options", priority = 1))
            if (state.canQuickJump && !state.inTray) {
                add(PromptItem(PromptButton.R_STICK, "A–Z", priority = 2))
            }
            if (state.pages > 1 && !state.inTray) {
                add(PromptItem(PromptButton.L_R, "Page", priority = 2))
            }
            if (state.hasSecondDisplay) {
                add(PromptItem(PromptButton.SELECT, "Swap", priority = 3))
            }
            if (!state.overview || state.inTray) {
                add(PromptItem(PromptButton.CANCEL, "Back", priority = 1))
            }
        }
    }

    fun forDetails(
        isSuspended: Boolean,
        hasEmulatorOption: Boolean,
    ): List<PromptItem> = buildList {
        add(PromptItem(PromptButton.CONFIRM, if (isSuspended) "Resume" else "Play", priority = 0))
        add(PromptItem(PromptButton.DPAD_UD, "Scroll", priority = 2))
        if (hasEmulatorOption) {
            add(PromptItem(PromptButton.Y, "Emulator", priority = 1))
        }
        add(PromptItem(PromptButton.CANCEL, "Back", priority = 0))
    }

    fun forOptions(): List<PromptItem> =
        listOf(
            PromptItem(PromptButton.CONFIRM, "Select", priority = 0),
            PromptItem(PromptButton.CANCEL, "Back", priority = 0),
        )

    fun forNowPlaying(isRom: Boolean, enhanced: Boolean): List<PromptItem> =
        listOf(
            PromptItem(PromptButton.CONFIRM, if (isRom) "Resume" else "Return to app", priority = 0),
            PromptItem(PromptButton.X, if (enhanced) "Close" else "Manage", priority = 1),
            PromptItem(PromptButton.Y, "Options", priority = 1),
            PromptItem(PromptButton.CANCEL, "Back", priority = 0),
        )

    fun forSearch(keyboardVisible: Boolean): List<PromptItem> =
        listOf(
            PromptItem(PromptButton.CONFIRM, "Select", priority = 0),
            PromptItem(PromptButton.L_R, "Section", priority = 2),
            PromptItem(PromptButton.Y, if (keyboardVisible) "Hide keys" else "Keys", priority = 1),
            PromptItem(PromptButton.X, "Clear", priority = 2),
            PromptItem(PromptButton.CANCEL, "Close", priority = 0),
        )

    fun forScreenshotViewer(multiple: Boolean): List<PromptItem> = buildList {
        if (multiple) {
            add(PromptItem(PromptButton.DPAD_LR, "Switch", priority = 0))
        }
        add(PromptItem(PromptButton.CANCEL, "Close", priority = 0))
    }

    fun forActivityLog(): List<PromptItem> =
        listOf(
            PromptItem(PromptButton.DPAD_UD, "Scroll", priority = 1),
            PromptItem(PromptButton.L_R, "Page", priority = 2),
            PromptItem(PromptButton.CANCEL, "Close", priority = 0),
        )

    fun forMenu(hasSecondDisplay: Boolean): List<PromptItem> = buildList {
        add(PromptItem(PromptButton.CONFIRM, "Open", priority = 0))
        if (hasSecondDisplay) add(PromptItem(PromptButton.SELECT, "Swap", priority = 2))
        add(PromptItem(PromptButton.CANCEL, "Back", priority = 0))
    }

    fun forSettings(
        action: String,
        cyclable: Boolean,
        hasSecondDisplay: Boolean,
    ): List<PromptItem> = buildList {
        add(PromptItem(PromptButton.CANCEL, "Back", priority = 0))
        add(PromptItem(PromptButton.CONFIRM, action, priority = 0))
        if (cyclable) add(PromptItem(PromptButton.DPAD_LR, "Change", priority = 1))
        if (hasSecondDisplay) add(PromptItem(PromptButton.SELECT, "Swap", priority = 2))
    }

    fun controlsGuide(): List<Pair<PromptButton, String>> =
        listOf(
            PromptButton.CONFIRM to "Open",
            PromptButton.CANCEL to "Back",
            PromptButton.X to "Details",
            PromptButton.Y to "Options",
            PromptButton.L to "Previous page",
            PromptButton.R to "Next page",
            PromptButton.R_STICK to "Quick A–Z jump",
            PromptButton.R3 to "Search & filter",
        )

    fun formatText(
        items: List<PromptItem>,
        style: ButtonStyle,
        buttons: ControllerButtons,
        separator: String = "   ",
    ): String =
        items.joinToString(separator) { item ->
            "[${style.token(item.button, buttons).text}] ${item.label}"
        }

    /**
     * Fit prompts into [maxWidth], preserving original order while dropping lowest-priority items
     * (higher [PromptItem.priority] numbers dropped first, from the end) if space is tight.
     */
    fun fitToWidth(
        items: List<PromptItem>,
        maxWidth: Float,
        gap: Float,
        measureItem: (PromptItem) -> Float,
    ): List<PromptItem> {
        if (items.isEmpty() || maxWidth <= 0f) return emptyList()
        val widths = FloatArray(items.size) { measureItem(items[it]).coerceAtLeast(0f) }
        val kept = BooleanArray(items.size) { true }
        var keptCount = items.size
        var total = widths.sum() + gap * (keptCount - 1)
        while (total > maxWidth && keptCount > 1) {
            var dropIndex = -1
            var worstPriority = Int.MIN_VALUE
            for (i in items.indices) {
                if (!kept[i]) continue
                val p = items[i].priority
                if (p >= worstPriority) {
                    worstPriority = p
                    dropIndex = i
                }
            }
            if (dropIndex < 0) break
            kept[dropIndex] = false
            keptCount--
            total -= widths[dropIndex] + gap
        }
        return items.filterIndexed { i, _ -> kept[i] }
    }
}
