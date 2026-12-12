package town.aly.kirakira

/** A system in the current scan. IDs, paths, formats and players come from the library. */
class Platform
internal constructor(
    val folder: String,
    val title: String,
    val directory: String,
    formats: String,
    templates: Map<String, String>,
    val catalog: SystemCatalog,
) {
    val topDirectory = directory.substringBefore('/')
    val commands = templates.mapValues { (label, template) -> Command(label, template) }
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

    class Command(val label: String, template: String) {
        val launcher: String
        val arguments: List<String>
        val shortcutSource: String?

        init {
            val words = template.trim().split(WHITESPACE)
            launcher = words.first()
            arguments = words.drop(1)
            shortcutSource =
                if ("%EXTRA_shortcut_path%=%ROM%" in arguments) "DESKTOP"
                else
                    arguments.firstOrNull { it.startsWith("%EXTRA_game_source%=") }
                        ?.substringAfter('=')
                        ?.ifEmpty { null }
        }
    }

    // A single ES-DE folder can mix storefront IDs with desktop shortcuts.
    private val shortcuts = commands.values.groupBy { it.shortcutSource }

    fun player(game: Entry, installed: (Command) -> Boolean = { true }): Command? {
        val override = game.field("altemulator")
        if (override.isNotBlank()) return commands[override]
        val preference = preferred
        val preferredPlayer =
            if (preference.isNullOrBlank()) null else commands[preference] ?: return null
        val source =
            when (val ext = game.rom?.extension?.uppercase()) {
                "STEAMAPPID" -> "STEAM"
                "PCGAME" -> "CUSTOM_GAME"
                else -> ext
            }
        val matches = source?.let(shortcuts::get)
        if (matches.isNullOrEmpty()) return preferredPlayer ?: commands.values.firstOrNull()
        // Retain explicit system choices, including third-party players with other intent formats.
        if (
            preferredPlayer != null &&
                (preferredPlayer.shortcutSource == null || preferredPlayer in matches)
        ) {
            return preferredPlayer
        }
        return matches.firstOrNull(installed) ?: matches.first()
    }

    fun playerName(game: Entry, installed: (Command) -> Boolean = { true }): String {
        val command = player(game, installed) ?: return "Check the emulator in ES-DE"
        return if (command.launcher == "%EMULATOR_RETROARCH%") "RetroArch  ·  " + command.label
        else command.label.removeSuffix(" (Standalone)")
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")
    }
}
