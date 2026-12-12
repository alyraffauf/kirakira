package town.aly.kirakira

/** A system in the current scan. IDs, paths, formats and players come from the library. */
class Platform
internal constructor(
    val folder: String,
    val title: String,
    val directory: String,
    formats: String,
    val commands: Map<String, String>,
    val catalog: SystemCatalog,
) {
    private val extensions =
        formats.lowercase().split(WHITESPACE).map { it.removePrefix(".") }.toSet()
    private val profile = catalog.profiles[folder]
    val consoleId = profile?.optInt("achievements") ?: 0
    val dual = profile?.optBoolean("dual") == true
    val defaultBanner = profile?.optString("banner").orEmpty()
    val portrait = catalog.portraits[folder]
    val label = portrait?.second ?: folder.uppercase()
    var preferred: String? = null

    fun playable(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || name.startsWith(".")) return false
        val ext = name.substring(dot + 1).lowercase()
        return ext.isNotEmpty() && ext in extensions
    }

    // A single ES-DE folder can mix storefront IDs with desktop shortcuts. Only
    // infer a player when the system actually declares these Android contracts.
    private val shortcuts =
        commands.entries.groupBy { (_, command) ->
            when {
                "%EXTRA_shortcut_path%=%ROM%" in command -> "DESKTOP"
                "%EXTRA_game_source%=" in command ->
                    command.substringAfter("%EXTRA_game_source%=").substringBefore(' ')
                else -> null
            }
        }

    fun player(game: Entry, installed: (String) -> Boolean = { true }): Map.Entry<String, String>? {
        val override = game.field("altemulator")
        if (override.isNotBlank()) return commands.entries.find { it.key == override }
        val preferredPlayer = commands.entries.find { it.key == preferred }
        if (!preferred.isNullOrBlank() && preferredPlayer == null) return null
        val source =
            when (val ext = game.rom?.extension?.uppercase()) {
                "STEAMAPPID" -> "STEAM"
                "PCGAME" -> "CUSTOM_GAME"
                else -> ext
            }
        val matches = source?.let(shortcuts::get)
        if (matches.isNullOrEmpty()) return preferredPlayer ?: commands.entries.firstOrNull()
        // Retain explicit system choices, including third-party players with other intent formats.
        if (
            preferredPlayer != null &&
                (preferredPlayer in matches || preferredPlayer in shortcuts[null].orEmpty())
        ) {
            return preferredPlayer
        }
        return matches.firstOrNull { installed(it.value) } ?: matches.first()
    }

    fun playerName(game: Entry): String {
        val command = player(game) ?: return "Check the emulator in ES-DE"
        return if (command.value.startsWith("%EMULATOR_RETROARCH%")) "RetroArch  ·  " + command.key
        else command.key.removeSuffix(" (Standalone)")
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")
    }
}
