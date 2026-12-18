package town.aly.kirakira

internal enum class PreviewVisual {
    SEASON,
    VIDEO,
    UI_SOUNDS,
    HAPTICS,
    BGM,
    BGM_TRACK,
    LOWER,
    UPPER,
    RESET,
}

/** One snapshot drives the drawing and its spoken description. */
internal data class PreviewInfo(
    val headline: String,
    val rows: List<Pair<String, String>>,
    val hint: String,
) {
    fun describe() = buildList {
        add(headline)
        for ((label, value) in rows) add("$label, $value")
        add(hint)
    }.joinToString(". ")
}

internal object SettingsPreview {
    private fun List<String>.summary(empty: String): String {
        if (isEmpty()) return empty
        return take(3).joinToString("  ·  ") + if (size > 3) "  +${size - 3}" else ""
    }

    fun library(
        library: Library.ScanSummary?, reading: Boolean, access: Boolean, folder: String, screenshots: String,
        sort: String, hint: String,
    ): PreviewInfo {
        val games = library?.games
        val systems = library?.systems.orEmpty()
        val headline = when {
            reading -> "Scanning library…"
            !access -> "File access required"
            games == null -> "Library unavailable"
            games == 0 -> "No games found"
            games == 1 -> "1 game"
            else -> "$games games"
        }
        val folders = library?.folders.orEmpty()
        return PreviewInfo(
            headline,
            listOf(
                "Systems (${systems.size})" to systems.summary("None scanned"),
                "ROM folders" to folders.summary("Setup  ·  $folder"),
                "Screenshots" to screenshots.ifEmpty { "No custom folder" },
                "Game order" to sort,
            ),
            when {
                !access -> hint.ifEmpty { "Allow file access to scan ROM folders" }
                hint.isNotEmpty() -> hint
                games == 0 -> "Open ROM folders to choose where to look for games"
                else -> "Rescan after adding games or artwork"
            },
        )
    }

    fun achievements(
        account: String, total: Int?, recent: List<String>, status: String,
        network: NetworkStatus, hint: String,
    ): PreviewInfo {
        val connected = account.isNotEmpty()
        return PreviewInfo(
            if (connected) account else "RetroAchievements",
            buildList {
                if (!connected) add("Account" to "Signed out")
                add("Network" to network.description)
                if (connected) {
                    add("Saved progress" to (total?.let { "$it earned" } ?: "No sync yet"))
                    add("Latest unlock" to (recent.firstOrNull() ?: "No saved dates"))
                    recent.getOrNull(1)?.let { add("Previous game" to it) }
                }
            },
            when {
                !connected -> "Connect your account to sync progress and see recent unlocks"
                hint.isNotEmpty() -> hint
                network.access != NetworkStatus.Access.ONLINE -> "Connect to the internet to sync progress"
                else -> status
            },
        )
    }

    fun companion(enabled: Boolean, dim: Boolean, linked: Boolean, canWrite: Boolean, hint: String) =
        PreviewInfo(
            if (enabled) "During play" else "Companion off",
            listOf(
                "Game controls" to if (enabled) "On the lower screen" else "Hidden",
                "After 12 seconds" to if (dim) "Dim the companion" else "Keep the current brightness",
                "Brightness slider" to if (linked) "Both screens" else "Companion only",
            ),
            when {
                hint.isNotEmpty() -> hint
                !enabled -> "Turn on the companion to use these settings in game"
                !canWrite -> "Allow Modify system settings to link both screens"
                linked -> "The companion follows Android brightness"
                else -> "Adjust the companion without changing the game screen"
            },
        )

    fun appearanceAudio(
        visual: PreviewVisual,
        enabled: Boolean,
        theme: Palette.Theme,
        customTrack: String?,
        ringerMuted: Boolean,
    ): Pair<String, String> =
        when (visual) {
            PreviewVisual.UI_SOUNDS ->
                when {
                    !enabled -> "UI sounds off" to "Silent navigation across Home and menus"
                    ringerMuted -> "UI sounds on" to "Muted while Android is on silent or vibrate"
                    else -> "UI sounds on" to "Console chimes for focus, pages, folders and launches"
                }
            PreviewVisual.HAPTICS ->
                if (enabled) {
                    "Haptic feedback on" to "Tactile micro-ticks on steps, switches and edges"
                } else {
                    "Haptic feedback off" to "Disable launcher vibration"
                }
            PreviewVisual.BGM ->
                when {
                    !enabled -> "Ambient music off" to "Play gentle background music on Home"
                    ringerMuted ->
                        "Ambient music on" to "Muted while Android is on silent or vibrate"
                    customTrack != null -> "Ambient music on" to "Playing $customTrack on Home"
                    else ->
                        "Ambient music on" to "${theme.shortName}  ·  ${SoundSynth.themeMood(theme)}"
                }
            PreviewVisual.BGM_TRACK ->
                if (customTrack != null) {
                    customTrack to "Custom Home music  ·  Select to change or use theme music"
                } else {
                    SoundSynth.themeMood(theme) to
                        "Matched to ${theme.shortName}  ·  Select to choose an audio file"
                }
            else -> theme.shortName to ""
        }
}
