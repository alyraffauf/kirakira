package town.aly.luma

/** A system in the current scan. IDs, paths, formats and players come from the library. */
class Platform
internal constructor(
    @JvmField val folder: String,
    @JvmField val title: String,
    val directory: String,
    formats: String,
    val commands: Map<String, String>,
    val catalog: SystemCatalog,
) {
    private val extensions =
        formats.lowercase().split(Regex("\\s+")).map { it.removePrefix(".") }.toSet()
    private val profile = catalog.profiles[folder]
    val consoleId = profile?.optInt("achievements") ?: 0
    val dual = profile?.optBoolean("dual") == true
    val portrait = catalog.portraits[folder]
    @JvmField val label = portrait?.second ?: folder.uppercase()
    var preferred: String? = null

    fun playable(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || name.startsWith(".")) return false
        val ext = name.substring(dot + 1).lowercase()
        return ext.isNotEmpty() && ext in extensions
    }

    fun player(game: Entry): Map.Entry<String, String>? {
        val choice = game.field("altemulator").ifBlank { preferred }
        return if (choice.isNullOrBlank()) commands.entries.firstOrNull()
        else commands.entries.find { it.key == choice }
    }

    fun playerName(game: Entry): String {
        val command = player(game) ?: return "Check the emulator in ES-DE"
        return if (command.value.startsWith("%EMULATOR_RETROARCH%")) "RetroArch  ·  " + command.key
        else command.key.removeSuffix(" (Standalone)")
    }
}
