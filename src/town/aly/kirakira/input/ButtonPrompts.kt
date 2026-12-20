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
    R3,
    SELECT,
    START,
    R_STICK,
}

internal object ButtonPrompts {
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
}
