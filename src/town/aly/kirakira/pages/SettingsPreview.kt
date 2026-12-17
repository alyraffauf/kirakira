package town.aly.kirakira

internal enum class PreviewVisual { SEASON, VIDEO, LOWER, UPPER, RESET }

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
}
