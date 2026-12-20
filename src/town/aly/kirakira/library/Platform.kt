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
    internal val rawFormats: String = formats
    internal val rawTemplates: Map<String, String> = LinkedHashMap(templates)
    val topDirectory = directory.substringBefore('/')
    val commands = templates.mapValues { (label, template) -> Command(label, template) }
    private val extensions =
        formats.lowercase().split(WHITESPACE).map { it.removePrefix(".") }.filter { it.isNotEmpty() }.toSet()
    private val compoundExtensions = extensions.filter { '.' in it }

    internal fun withStreamingFallback(fallback: Platform): Platform {
        val missingExts =
            STREAMING_EXTENSIONS.filter { ext ->
                fallback.supportsExtension(ext) && !supportsExtension(ext)
            }
        val existingLaunchers = commands.values.mapTo(HashSet()) { it.launcher }
        val extraTemplates = LinkedHashMap<String, String>()
        for ((label, template) in fallback.rawTemplates) {
            val cmd = fallback.commands[label] ?: continue
            if (cmd.launcher !in STREAMING_LAUNCHERS) continue
            if (label in rawTemplates || cmd.launcher in existingLaunchers) continue
            extraTemplates[label] = template
        }
        if (missingExts.isEmpty() && extraTemplates.isEmpty()) return this
        val mergedFormats =
            buildString {
                append(rawFormats.trim())
                for (ext in missingExts) {
                    if (isNotEmpty()) append(' ')
                    append('.').append(ext)
                }
            }
        val mergedTemplates = LinkedHashMap<String, String>(rawTemplates)
        mergedTemplates.putAll(extraTemplates)
        return Platform(folder, title, directory, mergedFormats, mergedTemplates, catalog)
    }
    private val profile = catalog.profile(folder)
    val consoleId = profile?.optInt("achievements") ?: 0
    val dual = profile?.optBoolean("dual") == true
    val defaultBanner = profile?.optString("banner").orEmpty()
    val portrait = catalog.portraits[folder]
    val label = portrait?.second ?: folder.uppercase()
    val boxAspect: Float = defaultBoxAspect(folder)
    var preferred: String? = null

    fun hasPlayers() = commands.isNotEmpty()

    fun hasPlayer(label: String) = commands.containsKey(label)

    fun achievementId(fallback: (String) -> Int) = if (consoleId != 0) consoleId else fallback(folder)

    /** A standalone Azahar install can serve the other variant unless both are configured. */
    internal fun launchers(key: String): List<String> {
        val direct = catalog.launchers(key)
        val sibling =
            when (key) {
                "AZAHAR" -> "AZAHAR-RF"
                "AZAHAR-RF" -> "AZAHAR"
                else -> return direct
            }
        if (commands.values.any { it.launcher == "%EMULATOR_$sibling%" }) return direct
        return direct + catalog.launchers(sibling)
    }

    internal fun supportsExtension(ext: String): Boolean =
        ext.lowercase().removePrefix(".") in extensions

    fun playable(name: String): Boolean {
        if (name.startsWith(".")) return false
        val lower = name.lowercase(java.util.Locale.ROOT)
        val dot = lower.lastIndexOf('.')
        if (dot <= 0) return false
        val ext = lower.substring(dot + 1)
        if (ext.isNotEmpty() && ext in extensions) return true
        return compoundExtensions.any { suffix ->
            lower.length > suffix.length + 1 &&
                lower.endsWith(suffix) &&
                lower[lower.length - suffix.length - 1] == '.'
        }
    }

    class Command(val label: String, template: String) {
        val launcher: String
        val arguments: List<String>
        val shortcutSource: String?

        init {
            val words = tokenizeCommand(template)
            launcher = words.firstOrNull().orEmpty()
            arguments = words.drop(1)
            shortcutSource =
                when {
                    launcher == StreamingShortcuts.LAUNCHER_ARTEMIS -> "ARTEMIS"
                    launcher == StreamingShortcuts.LAUNCHER_MOONLIGHT -> "MOONLIGHT"
                    launcher == StreamingShortcuts.LAUNCHER_GAMEHUB -> "GAMEHUB"
                    "%EXTRA_shortcut_path%=%ROM%" in arguments -> "DESKTOP"
                    else ->
                        arguments.firstOrNull { it.startsWith("%EXTRA_game_source%=") }
                            ?.substringAfter('=')
                            ?.ifEmpty { null }
                }
        }
    }

    // A single ES-DE folder can mix storefront IDs with desktop shortcuts.
    private val shortcuts = commands.values.groupBy { it.shortcutSource }

    private fun fileShortcutSource(game: Entry): String? =
        when (val ext = game.rom?.extension?.uppercase()) {
            "STEAMAPPID" -> "STEAM"
            "PCGAME" -> "CUSTOM_GAME"
            else -> ext
        }

    private fun shortcutMatches(game: Entry): List<Command>? =
        fileShortcutSource(game)?.let(shortcuts::get)?.takeIf { it.isNotEmpty() }

    fun isCompatible(game: Entry, command: Command): Boolean {
        val required = command.shortcutSource ?: return true
        val ext = fileShortcutSource(game)
        if (ext == required) return true
        return when (required) {
            "ARTEMIS" -> ext == "MOONLIGHT"
            "MOONLIGHT" -> ext == "ARTEMIS"
            "GAMEHUB" -> ext == "STEAM"
            else -> false
        }
    }

    fun player(
        game: Entry,
        gameOverride: String? = null,
        systemOverride: String? = null,
        installed: (Command) -> Boolean = { true },
    ): Command? {
        val matches = shortcutMatches(game)
        if (!gameOverride.isNullOrBlank()) {
            commands[gameOverride]?.takeIf { isCompatible(game, it) }?.let { return it }
        }
        val systemChoice =
            if (!systemOverride.isNullOrBlank()) commands[systemOverride] else null
        if (systemChoice != null && isCompatible(game, systemChoice)) {
            return systemChoice
        }
        val override = game.field("altemulator")
        if (override.isNotBlank()) return commands[override]
        val preference = game.rootPlayer ?: preferred
        val preferredPlayer =
            if (preference.isNullOrBlank()) null else commands[preference] ?: return null
        if (matches == null) {
            val compatible = commands.values.filter { isCompatible(game, it) }
            return preferredPlayer?.takeIf { isCompatible(game, it) }
                ?: compatible.firstOrNull(installed)
                ?: compatible.firstOrNull()
        }
        // Retain explicit system choices, including third-party players with other intent formats.
        if (
            preferredPlayer != null &&
                (preferredPlayer.shortcutSource == null || preferredPlayer in matches)
        ) {
            return preferredPlayer
        }
        return matches.firstOrNull(installed) ?: matches.first()
    }

    fun systemPlayer(
        systemOverride: String? = null,
        installed: (Command) -> Boolean = { true },
    ): Command? {
        if (!systemOverride.isNullOrBlank()) {
            commands[systemOverride]?.let { return it }
        }
        val preference = preferred
        if (!preference.isNullOrBlank()) {
            return commands[preference]
        }
        return commands.values.firstOrNull(installed) ?: commands.values.firstOrNull()
    }

    fun playerName(
        game: Entry,
        gameOverride: String? = null,
        systemOverride: String? = null,
        installed: (Command) -> Boolean = { true },
    ): String {
        val command =
            player(game, gameOverride, systemOverride, installed)
                ?: return if (commands.isEmpty()) "No emulator configured" else "Choose an emulator"
        return formatCommand(command)
    }

    fun systemPlayerName(
        systemOverride: String? = null,
        installed: (Command) -> Boolean = { true },
    ): String {
        val command =
            systemPlayer(systemOverride, installed)
                ?: return if (commands.isEmpty()) "No emulator configured" else "Choose an emulator"
        return formatCommand(command)
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")
        private val STREAMING_EXTENSIONS = listOf("artemis", "moonlight", "gamehub")
        private val STREAMING_LAUNCHERS =
            setOf(
                StreamingShortcuts.LAUNCHER_ARTEMIS,
                StreamingShortcuts.LAUNCHER_MOONLIGHT,
                StreamingShortcuts.LAUNCHER_GAMEHUB,
            )

        fun formatCommand(command: Command): String =
            if (command.launcher == "%EMULATOR_RETROARCH%") "RetroArch  ·  " + command.label
            else command.label.removeSuffix(" (Standalone)")

        internal fun defaultBoxAspect(folder: String): Float =
            when (folder.lowercase(java.util.Locale.ROOT)) {
                "snes",
                "snesna",
                "n64",
                "n64dd",
                "famicom",
                "virtualboy",
                "lynx",
                "atarijaguar",
                "jaguar",
                "wonderswan" -> 1.40f
                "sfc",
                "nes",
                "gc",
                "gamecube",
                "wii",
                "wiiu",
                "switch",
                "ps2",
                "ps3",
                "ps4",
                "ps5",
                "psp",
                "psvita",
                "vita",
                "xbox",
                "xbox360",
                "genesis",
                "megadrive",
                "megadrivejp",
                "mastersystem",
                "sms",
                "gamegear",
                "gg",
                "segacd",
                "megacd",
                "megacdjp",
                "sega32x",
                "sega32xna",
                "sega32xjp",
                "saturn",
                "neogeo",
                "neogeoaes",
                "atari2600",
                "atari5200",
                "atari7800",
                "intellivision",
                "colecovision",
                "tg16",
                "pcengine",
                "steam",
                "windows",
                "pc",
                "arcade",
                "mame",
                "fbneo" -> .72f
                else -> 1f
            }

        internal fun tokenizeCommand(template: String): List<String> {
            val result = ArrayList<String>()
            val current = StringBuilder()
            var quote = '\u0000'
            var hasToken = false
            var i = 0
            while (i < template.length) {
                val c = template[i]
                when {
                    quote != '\u0000' -> {
                        if (c == quote) {
                            quote = '\u0000'
                        } else if (
                            quote == '"' &&
                                c == '\\' &&
                                i + 1 < template.length &&
                                (template[i + 1] == '"' || template[i + 1] == '\\')
                        ) {
                            i++
                            current.append(template[i])
                        } else {
                            current.append(c)
                        }
                    }
                    c == '\'' || c == '"' -> {
                        quote = c
                        hasToken = true
                    }
                    c.isWhitespace() -> {
                        if (hasToken) {
                            result.add(current.toString())
                            current.setLength(0)
                            hasToken = false
                        }
                    }
                    else -> {
                        current.append(c)
                        hasToken = true
                    }
                }
                i++
            }
            if (hasToken) {
                result.add(current.toString())
            }
            return result
        }
    }
}
