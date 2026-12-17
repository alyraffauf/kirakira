package town.aly.kirakira

import android.os.Build
import android.os.Environment
import android.provider.Settings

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
        library: Library?, reading: Boolean, access: Boolean, folder: String, screenshots: String,
        sort: String, hint: String,
    ): PreviewInfo {
        val games = library?.games?.size
        val systems = library?.systems.orEmpty()
        val headline = when {
            reading -> "Scanning library…"
            !access -> "File access required"
            games == null -> "Library unavailable"
            games == 0 -> "No games found"
            games == 1 -> "1 game"
            else -> "$games games"
        }
        val folders = library?.scannedFolders.orEmpty()
        return PreviewInfo(
            headline,
            listOf(
                "Systems (${systems.size})" to systems.map { it.title }.summary("None scanned"),
                "ROM folders" to folders.summary("Setup  ·  $folder"),
                "Screenshots" to screenshots.ifEmpty { "No custom folder" },
                "Game order" to sort,
            ),
            when {
                !access -> hint.ifEmpty { "Allow file access to scan ROM folders" }
                hint.isNotEmpty() -> hint
                games == 0 -> "Choose a ROM folder under ROM folders & setup"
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

    fun forSelection(home: Home, pages: PageModel, hero: PanelLayout): PreviewInfo? {
        val item = pages.items.getOrNull(pages.index)
        val hint = item?.hint.orEmpty()
        val section = pages.previewPage
        val browser = home.browser
        return when (section) {
            Page.LIBRARY ->
                library(
                    if (browser.loaded()) browser.library else null, pages.reading,
                    Environment.isExternalStorageManager(), LibraryRoots.summary(home.prefs),
                    pages.screenshotFolder(), browser.sortOrder.label, hint,
                )
            Page.SCRAPER ->
                PreviewInfo(
                    "Game artwork",
                    listOf(
                        "SteamGridDB" to if (home.scraper.hasSteamGridDb()) "Connected" else "Not connected",
                        "ScreenScraper" to if (home.scraper.hasScreenScraper()) "Connected" else "Not connected",
                        "Network" to home.networkStatus.description,
                    ),
                    hint.ifEmpty { pages.scraperStatus() },
                )
            Page.ACHIEVEMENTS ->
                achievements(
                    pages.account, home.achievements.savedTotal(), home.achievements.recentUnlocks(),
                    pages.achievementStatus, home.networkStatus, hint,
                )
            Page.COMPANION ->
                companion(
                    pages.companionEnabled, pages.dim, CompanionLight.linked(home),
                    Settings.System.canWrite(home), hint,
                )
            Page.ACCESS -> {
                val status = ShizukuBridge.cachedStatus()
                val ready = status == ShizukuBridge.Status.READY
                fun capability(enabled: Boolean) = when {
                    !enabled -> "Off"
                    !ready -> "On  ·  Needs access"
                    else -> "On"
                }
                PreviewInfo(
                    ShizukuBridge.statusLabel(status),
                    listOf(
                        "Games opened elsewhere" to if (ready) "Track and close" else "Needs access",
                        "Close companion apps" to capability(NowPlaying.closeCompanionOnQuit(home.prefs)),
                        "Auto-close games" to capability(NowPlaying.autoClosePrevious(home.prefs)),
                        "Now playing" to home.nowPlaying.count().toString(),
                    ),
                    hint.ifEmpty { "Manage games from Now playing" },
                )
            }
            Page.SYSTEM -> {
                val grid = pages.gridPanel
                PreviewInfo(
                    Build.MODEL,
                    listOf(
                        "Software" to "Android ${Build.VERSION.RELEASE}  ·  KiraKira ${pages.appVersion ?: "version unknown"}",
                        "Upper display" to display(if (home.isSwapped) grid else hero, home.isSwapped),
                        "Lower display" to display(if (home.isSwapped) hero else grid, !home.isSwapped),
                        "Controller" to "${pages.buttons.confirm} to select  ·  ${pages.buttons.cancel} to go back",
                    ),
                    hint.ifEmpty { pages.updateStatus.ifEmpty { "Check for a newer version of KiraKira" } },
                )
            }
            else -> null
        }
    }

    private fun display(panel: PanelLayout, grid: Boolean) =
        "${panel.widthPx} × ${panel.heightPx}  ·  " + if (grid) "Grid" else "Artwork"
}
