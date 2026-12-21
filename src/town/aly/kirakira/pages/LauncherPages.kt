package town.aly.kirakira

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.KeyEvent.*
import android.view.View
import android.widget.FrameLayout
import town.aly.kirakira.PageModel.Companion.GRID_SIZE_INDEX

/** Owns the Android windows, service calls and actions for the current page. */
internal class LauncherPages(private val home: Home) : PageModel {
    private val nav = PageNavigation()
    override val page
        get() = nav.page

    override val index
        get() = nav.index

    override val parent
        get() = nav.parent?.title ?: "Home"

    val showing
        get() = page != null

    private lateinit var panel: PanelLayout
    override val gridPanel
        get() = panel

    override val layout
        get() = TileLayout.forMenu(panel, density, page?.tileCount(items.size) ?: 0)

    override var items = emptyList<PageItem>()
        private set

    override val action
        get() = if (page == Page.CONTROLS) "Done" else items.getOrNull(index)?.action ?: "Open"

    override val palette get() = home.palette
    override val art get() = home.art
    override val density get() = home.density
    override val appearance get() = home.appearance
    override val lightTheme get() = home.lightTheme
    override val darkTheme get() = home.darkTheme
    override val buttons get() = home.buttons
    override val buttonStyle get() = home.buttonStyle
    override val reading get() = home.reading
    override val updateStatus get() = home.updateStatus
    override val appVersion get() = home.appVersion
    override val achievementStatus get() = home.achievements.status
    override fun scraperStatus() = home.scraper.summaryStatus()
    override fun screenshotFolder() = home.docs.screenshotFolder()
    override fun blocked() = home.panels.open()
    override fun hasSecondDisplay() = home.hasSecondDisplay()
    override val statusHint
        get() = if (home.isSwapped) "Press Down from the tray for status controls"
            else "Press Up from the toolbar for status controls"

    override fun previewInfo(): PreviewInfo? {
        val hero = heroPanel ?: return null
        val item = items.getOrNull(index)
        val hint = item?.hint.orEmpty()
        val section = previewPage
        val browser = home.browser
        return when (section) {
            Page.MENU -> menuPreviewInfo(item, browser)
            Page.LIBRARY ->
                SettingsPreview.library(
                    browser.scanSummary(), reading,
                    Environment.isExternalStorageManager(), LibraryRoots.summary(home.prefs),
                    screenshotFolder(), browser.sortOrder.label, hint,
                )
            Page.SCRAPER ->
                PreviewInfo(
                    "Game artwork",
                    listOf(
                        "SteamGridDB" to if (home.scraper.hasSteamGridDb()) "Connected" else "Not connected",
                        "ScreenScraper" to if (home.scraper.hasScreenScraper()) "Connected" else "Not connected",
                        "Network" to home.networkStatus.description,
                    ),
                    hint.ifEmpty { scraperStatus() },
                )
            Page.ACHIEVEMENTS ->
                SettingsPreview.achievements(
                    account, home.achievements.savedTotal(), home.achievements.recentUnlocks(),
                    achievementStatus, home.networkStatus, hint,
                )
            Page.COMPANION ->
                SettingsPreview.companion(
                    companionEnabled, dim, CompanionLight.linked(home),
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
                val grid = gridPanel
                PreviewInfo(
                    Build.MODEL,
                    listOf(
                        "Software" to "Android ${Build.VERSION.RELEASE}  ·  KiraKira ${appVersion ?: "version unknown"}",
                        "Upper display" to display(if (home.isSwapped) grid else hero, home.isSwapped),
                        "Lower display" to display(if (home.isSwapped) hero else grid, !home.isSwapped),
                        "Controller" to
                            "${buttonStyle.label}  ·  ${buttonStyle.confirmText(buttons)} select  ·  ${buttonStyle.cancelText(buttons)} back",
                    ),
                    hint.ifEmpty { updateStatus.ifEmpty { "Check for a newer version of KiraKira" } },
                )
            }
            else -> null
        }
    }

    private fun menuPreviewInfo(item: PageItem?, browser: Browser): PreviewInfo? {
        if (item == null) return null
        return when (item.icon) {
            "monitor-play-duotone" -> {
                val sessions = home.nowPlaying.sessions()
                val now = System.currentTimeMillis()
                val rows =
                    if (sessions.isEmpty()) {
                        listOf("Active sessions" to "None")
                    } else {
                        sessions.take(3).map { session ->
                            session.title to NowPlaying.formatSessionSubtitle(session, now).ifEmpty { "Suspended" }
                        }
                    }
                PreviewInfo("Now playing", rows, "Resume, switch, or close suspended sessions")
            }
            "sliders-horizontal" ->
                PreviewInfo(
                    "Quick controls",
                    listOf(
                        "Wi-Fi" to home.networkStatus.label,
                        "Volume" to QuickControls.volumeReadout(home.hardwareStatus),
                        "Displays" to if (home.isSwapped) "Swapped" else "Default",
                    ),
                    "Adjust volume, brightness, network, and screens",
                )
            else -> browser.menuPreview(item.icon)
        }
    }

    private fun display(panel: PanelLayout, grid: Boolean) =
        "${panel.widthPx} × ${panel.heightPx}  ·  " + if (grid) "Grid" else "Artwork"

    override fun menuDetail(item: PageItem): String =
        if (item.icon == "monitor-play-duotone") {
            NowPlaying.formatStatusPill(home.nowPlaying.sessions())
        } else {
            val hardware = home.hardwareStatus
            val battery = if (hardware.hasBattery) "${hardware.battery}%  ·  " else ""
            battery + home.networkStatus.label
        }

    override fun drawStatus(status: StatusBar, c: android.graphics.Canvas, width: Float) {
        val count = home.achievements.total()
        status.draw(
            c, width, home.networkStatus, home.date, home.clock, home.battery,
            if (count == 0) "" else count.toString(),
            hardware = home.hardwareStatus,
        )
    }

    private var attached = false
    private lateinit var controls: FrameLayout
    var artwork: FrameLayout? = null
        private set
    private var heroPanel: PanelLayout? = null
    private var content: PageView? = null
    private var settingsList: SettingsList? = null
    private var preview: PagePreview? = null
    override val companionEnabled
        get() = home.prefs.getBoolean("companion", true)

    override val dim
        get() = home.prefs.getBoolean(CompanionLight.DIM, true)

    override val customBgmLabel
        get() = AmbientBgm.customLabel(home.prefs)

    override val account
        get() = home.achievements.username()

    fun saveState(out: Bundle) {
        val stack = nav.snapshot()
        out.putStringArray(STATE_PAGES, stack.map { it.first.name }.toTypedArray())
        out.putIntArray(STATE_INDICES, stack.map { it.second }.toIntArray())
    }

    fun restoreState(state: Bundle) {
        val names = state.getStringArray(STATE_PAGES) ?: return
        val indices = state.getIntArray(STATE_INDICES) ?: IntArray(names.size)
        val restored =
            names.mapIndexedNotNull { i, name ->
                val resolved = Page.entries.firstOrNull { it.name == name } ?: return@mapIndexedNotNull null
                resolved to indices.getOrElse(i) { 0 }
            }
        nav.restore(restored)
    }

    fun attach(grid: Grid, hero: Hero?): Pair<FrameLayout, FrameLayout?> {
        panel = grid.panel
        controls = FrameLayout(grid.context).apply { addView(grid) }
        heroPanel = hero?.panel
        artwork = hero?.let { FrameLayout(it.context).apply { addView(it.frame) } }
        content = null
        settingsList = null
        preview = null
        attached = true
        if (showing) refresh()
        return controls to artwork
    }

    /** Detach page views when Home stops while preserving [nav] so onStart() restores the page. */
    fun detach() {
        attached = false
        if (::controls.isInitialized) {
            content?.let(controls::removeView)
            settingsList?.let(controls::removeView)
        }
        content = null
        settingsList = null
        artwork?.let { root -> preview?.let(root::removeView) }
        preview = null
        artwork = null
        heroPanel = null
    }

    fun menu() {
        if (!showing && !home.browser.moving()) {
            enter(Page.MENU, Page.MENU_TILES)
        }
    }

    fun enhancedAccess() {
        if (page != Page.ACCESS) enter(Page.ACCESS)
        home.games.refreshShizukuStatus()
    }

    fun settings() {
        if (!showing && !home.browser.moving()) enter(Page.SETTINGS)
    }

    private fun enter(next: Page, start: Int = 0) {
        home.bumpUiInteraction()
        home.pad.stop()
        if (!showing) home.leaveGrid()
        home.soundConfirm()
        nav.push(next, start)
        refresh()
    }

    override fun back() {
        home.bumpUiInteraction()
        home.pad.stop()
        home.soundBack()
        nav.back()
        refresh()
    }

    private fun leave(silent: Boolean = false, action: () -> Unit = {}) {
        home.bumpUiInteraction()
        home.pad.stop()
        if (!silent) home.soundBack()
        nav.close()
        refresh()
        action()
    }

    private fun options(page: Page): List<PageItem> =
        when (page) {
            Page.MENU ->
                buildList {
                    add(PageItem("heart-fill", "Favorites") { leave(true) { home.tab(Browser.FAVORITES) } })
                    add(
                        PageItem("clock-counter-clockwise-bold", "Recent") {
                            leave(true) { home.tab(Browser.RECENT) }
                        }
                    )
                    add(
                        PageItem("game-controller-fill", "All games") {
                            leave(true) { home.tab(Browser.ALL) }
                        }
                    )
                    add(PageItem("magnifying-glass-bold", "Search") { leave(true, home.panels::search) })
                    add(PageItem("squares-four-fill", "Apps") { leave(true) { home.tab(Browser.APPS) } })
                    add(PageItem("timer-duotone", "Activity log") { leave(true, home.panels::activityLog) })
                    add(
                        PageItem("folder-simple-plus", "New folder") {
                            leave(true) { home.panels.nameFolder(null, null) }
                        }
                    )
                    add(section("gear-six-fill", Page.SETTINGS))
                    if (!home.nowPlaying.isEmpty()) {
                        add(PageItem("monitor-play-duotone", "Now playing") { home.panels.nowPlaying() })
                    }
                    add(PageItem("sliders-horizontal", "Quick controls") { home.panels.quickControls() })
                }
            Page.SETTINGS ->
                buildList {
                    add(section("sparkle-duotone", Page.APPEARANCE))
                    if (home.hasSecondDisplay()) {
                        add(section("monitor-play-duotone", Page.COMPANION))
                    }
                    add(section("folder-open-fill", Page.LIBRARY))
                    add(section("trophy-fill", Page.ACHIEVEMENTS))
                    add(section("game-controller-fill", Page.CONTROLS))
                    add(section("gear-six-fill", Page.SYSTEM))
                }
            Page.APPEARANCE ->
                buildList {
                    add(PageItem("circle-half-duotone", "Mode", action = "Change") { cycleMode(1) })
                    add(palette("sun-duotone", Page.LIGHT, home.lightTheme))
                    add(palette("moon-stars-duotone", Page.DARK, home.darkTheme))
                    add(PageItem("arrows-out-simple-bold", "Grid size", action = "Change") { cycleDensity(1) })
                    val dual = home.hasSecondDisplay()
                    val seasonal = AmbientParticles.isEnabled(home.prefs)
                    add(
                        PageItem("sparkle-duotone", "Seasonal effects", seasonal, visual = PreviewVisual.SEASON) {
                            AmbientParticles.setEnabled(home.prefs, !seasonal)
                            home.refreshVisualEffects()
                            refresh()
                        }
                    )
                    if (dual) {
                        val videos = VideoSnap.isEnabled(home.prefs)
                        add(
                            PageItem("monitor-play-duotone", "Video snaps", videos, visual = PreviewVisual.VIDEO) {
                                VideoSnap.setEnabled(home.prefs, !videos)
                                home.refreshVisualEffects()
                                refresh()
                            }
                        )
                    }
                    val sfx = Soundscape.isSfxEnabled(home.prefs)
                    add(
                        PageItem("speaker-high-duotone", "UI sounds", sfx, visual = PreviewVisual.UI_SOUNDS) {
                            val next = !sfx
                            Soundscape.setSfxEnabled(home.prefs, next)
                            home.soundscape.onSfxPreferenceChanged(next)
                            refresh()
                        }
                    )
                    val haptics = Haptics.isEnabled(home.prefs)
                    add(
                        PageItem("vibrate-duotone", "Haptic feedback", haptics, visual = PreviewVisual.HAPTICS) {
                            val next = !haptics
                            Haptics.setEnabled(home.prefs, next)
                            home.soundscape.onHapticsPreferenceChanged(next)
                            refresh()
                        }
                    )
                    val bgm = AmbientBgm.isEnabled(home.prefs)
                    add(
                        PageItem("music-notes-duotone", "Ambient music", bgm, visual = PreviewVisual.BGM) {
                            AmbientBgm.setEnabled(home.prefs, !bgm)
                            home.syncSoundscape()
                            refresh()
                        }
                    )
                    val customTrack = AmbientBgm.customLabel(home.prefs)
                    add(
                        PageItem(
                            "music-note-bold",
                            "Music track",
                            detail = customTrack ?: "Theme",
                            visual = PreviewVisual.BGM_TRACK,
                        ) {
                            if (customTrack != null) {
                                home.panels.bgmTrackOptions()
                            } else {
                                home.docs.pickCustomBgm()
                            }
                        }
                    )
                    val lowerLabel = if (dual) "Lower screen wallpaper" else "Home wallpaper"
                    val hasLower = home.docs.hasCustomWallpaper(CustomArt.WallpaperSlot.LOWER)
                    add(
                        PageItem(
                            "grid-four-fill",
                            lowerLabel,
                            detail = if (hasLower) "Custom" else "Default",
                            visual = PreviewVisual.LOWER,
                        ) {
                            if (hasLower) {
                                home.panels.wallpaperOptions(
                                    CustomArt.WallpaperSlot.LOWER,
                                    lowerLabel,
                                )
                            } else {
                                home.docs.pickWallpaper(CustomArt.WallpaperSlot.LOWER)
                            }
                        }
                    )
                    if (dual) {
                        val hasUpper = home.docs.hasCustomWallpaper(CustomArt.WallpaperSlot.UPPER)
                        add(
                            PageItem(
                                "monitor-play-duotone",
                                "Upper screen wallpaper",
                                detail = if (hasUpper) "Custom" else "Default",
                                visual = PreviewVisual.UPPER,
                            ) {
                                if (hasUpper) {
                                    home.panels.wallpaperOptions(
                                        CustomArt.WallpaperSlot.UPPER,
                                        "Upper screen wallpaper",
                                    )
                                } else {
                                    home.docs.pickWallpaper(CustomArt.WallpaperSlot.UPPER)
                                }
                            }
                        )
                    }
                    if (home.docs.hasAnyCustomWallpaper()) {
                        add(
                            PageItem(
                                "arrows-clockwise",
                                "Reset wallpapers",
                                action = "Reset",
                                visual = PreviewVisual.RESET,
                                select = home.panels::confirmResetWallpapers,
                            )
                        )
                    }
                }
            Page.LIGHT,
            Page.DARK ->
                themes(page).map { theme ->
                    PageItem(
                        if (theme.dark) "moon-stars-duotone" else "sun-duotone",
                        theme.label,
                        theme = theme,
                        action = "Select",
                    ) {
                        home.selectTheme(theme)
                        home.bumpUiInteraction()
                        home.pad.stop()
                        nav.back()
                        refresh()
                    }
                }
            Page.COMPANION ->
                listOf(
                    PageItem(
                        "monitor-play-duotone",
                        "Show companion",
                        companionEnabled,
                        hint = "Show game controls on the lower screen during play",
                    ) {
                        toggle("companion", companionEnabled)
                    },
                    PageItem(
                        "moon-stars-duotone",
                        "Dim when idle",
                        dim,
                        hint = "Dimming leaves the game screen brightness unchanged",
                    ) {
                        toggle(CompanionLight.DIM, dim)
                    },
                    PageItem("link-bold", "Link brightness", CompanionLight.linked(home)) {
                        CompanionLight.toggle(home)
                        refresh()
                    },
                )
            Page.LIBRARY ->
                listOf(
                    PageItem(
                        "arrows-clockwise",
                        "Rescan library",
                        action = "Rescan",
                        hint = "Look for new games and ES-DE artwork",
                        select = home::rescanLibrary,
                    ),
                    PageItem(
                        "clock-counter-clockwise-bold",
                        "Sort games",
                        value = home.browser.sortOrder.label,
                        action = "Change",
                        hint = "Use left or right to change the order within systems",
                    ) {
                        home.toggleSortOrder()
                    },
                    PageItem(
                        "folder-open-fill",
                        "ROM folders",
                        detail = LibraryRoots.summary(home.prefs),
                        hint = "Choose a primary ROM folder or add extra folders",
                    ) {
                        home.docs.openLibrarySetup()
                    },
                    PageItem(
                        "folder-open",
                        "Screenshots folder",
                        hint = "Choose where KiraKira looks for screenshots",
                    ) {
                        home.panels.screenshotFolder()
                    },
                    section("download-simple-bold", Page.SCRAPER),
                )
            Page.SCRAPER ->
                listOf(
                    if (home.scraper.batchRunning) {
                        PageItem("x-bold", "Cancel downloads", action = "Cancel") { home.scraper.cancelBatch() }
                    } else {
                        PageItem("download-simple-bold", "Find missing artwork", action = "Find") {
                            home.scrapeMissingArtwork()
                        }
                    },
                    if (home.scraper.hasSteamGridDb()) {
                        PageItem(
                            "check-fat-duotone",
                            "SteamGridDB  ·  Connected",
                            hint = "Manage your SteamGridDB connection",
                            select = home.panels::steamGridDbManage,
                        )
                    } else {
                        PageItem(
                            "link-bold",
                            "Connect SteamGridDB",
                            action = "Connect",
                            hint = "Connect SteamGridDB to download missing artwork",
                            select = home.panels::steamGridDbSignin,
                        )
                    },
                    if (home.scraper.hasScreenScraper()) {
                        PageItem(
                            "check-fat-duotone",
                            "ScreenScraper  ·  ${home.scraper.screenScraperUsername()}",
                            hint = "Manage your ScreenScraper connection",
                            select = home.panels::screenScraperManage,
                        )
                    } else {
                        PageItem(
                            "link-bold",
                            "Connect ScreenScraper",
                            action = "Connect",
                            hint = "Connect ScreenScraper to download missing artwork",
                            select = home.panels::screenScraperSignin,
                        )
                    },
                )
            Page.ACHIEVEMENTS ->
                if (account.isEmpty())
                    listOf(
                        PageItem("trophy-fill", "RetroAchievements", action = "Connect", select = home.panels::signin)
                    )
                else
                    listOf(
                        PageItem("arrows-clockwise", "Sync achievements", action = "Sync") {
                            home.achievements.refresh(true)
                            refresh()
                        },
                        PageItem(
                            "pencil-simple",
                            "Change account",
                            action = "Change",
                            hint = "Sign in with another RetroAchievements account",
                            select = home.panels::signin,
                        ),
                        PageItem(
                            "minus-circle",
                            "Disconnect",
                            action = "Disconnect",
                            hint = "Remove the account and its saved progress from this device",
                            select = home.panels::disconnect,
                        ),
                    )
            Page.SYSTEM ->
                buildList {
                    if (home.hasSecondDisplay()) {
                        add(PageItem(
                            "swap",
                            "Swap screens",
                            action = "Swap",
                            hint = "Exchange the grid and artwork displays",
                            select = home::swap,
                        ))
                    }
                    if (home.hasPhysicalSecondDisplay()) {
                        add(
                            PageItem(
                                "monitor-play-duotone",
                                "Use second screen",
                                !home.singleScreen,
                                hint = "Turn off the second display to use the grid alone",
                            ) {
                                home.setSingleScreen(!home.singleScreen)
                            }
                        )
                    }
                    add(
                        PageItem(
                            "swap",
                            "Swap A / B buttons",
                            home.swapAB,
                            hint = "Switch the select and back buttons",
                        ) {
                            home.setSwapAB(!home.swapAB)
                        }
                    )
                    add(
                        PageItem(
                            "game-controller",
                            "Button style",
                            value = home.buttonStyle.label,
                            action = "Change",
                            hint = "Use left or right to choose Nintendo, Xbox, or PlayStation glyphs",
                        ) {
                            home.cycleButtonStyle(1)
                        }
                    )
                    add(
                        PageItem(
                            "key-bold",
                            Page.ACCESS.title,
                            detail = ShizukuBridge.statusLabel(ShizukuBridge.cachedStatus()),
                            destination = Page.ACCESS,
                            select = ::enhancedAccess,
                        )
                    )
                    add(PageItem(
                        "folder-open",
                        "Export backup",
                        action = "Export",
                        hint = "Save the Home layout and settings to a file",
                        select = home.docs::exportBackup,
                    ))
                    add(PageItem(
                        "folder-open-fill",
                        "Import backup",
                        action = "Import",
                        hint = "Restore the Home layout and settings from a file",
                        select = home.docs::importBackup,
                    ))
                    add(
                        PageItem(
                            "arrows-clockwise",
                            "Check for updates",
                            action = "Check",
                            select = home::checkForUpdates,
                        )
                    )
                    add(
                        PageItem(
                            "house-simple",
                            "Choose Home app",
                            navigates = true,
                            hint = "Set the launcher Android opens when you press Home",
                        ) {
                            androidSettings(Settings.ACTION_HOME_SETTINGS)
                        }
                    )
                    add(
                        PageItem(
                            "sliders-horizontal",
                            "Android settings",
                            navigates = true,
                            hint = "Open this device’s Android settings",
                        ) {
                            androidSettings(Settings.ACTION_SETTINGS)
                        }
                    )
                }
            Page.ACCESS ->
                buildList {
                    when (ShizukuBridge.cachedStatus()) {
                        ShizukuBridge.Status.READY -> Unit
                        ShizukuBridge.Status.PERMISSION_REQUIRED ->
                            add(PageItem(
                                "link-bold",
                                "Grant Shizuku access",
                                action = "Grant",
                                hint = "Approve KiraKira’s request in Shizuku",
                                select = home.games::requestShizukuPermission,
                            ))
                        ShizukuBridge.Status.NOT_RUNNING ->
                            add(PageItem(
                                "arrows-clockwise",
                                "Open Shizuku",
                                navigates = true,
                                hint = "Start the service in Shizuku",
                                select = home.games::openShizukuManager,
                            ))
                        ShizukuBridge.Status.NOT_INSTALLED ->
                            add(PageItem(
                                "question",
                                "How to connect",
                                hint = "Learn how to set up Shizuku",
                                select = home.panels::aboutAccess,
                            ))
                    }
                    val closeApps = NowPlaying.closeCompanionOnQuit(home.prefs)
                    val autoClose = NowPlaying.autoClosePrevious(home.prefs)
                    add(PageItem(
                        "monitor-play-duotone",
                        "Close companion apps on quit",
                        closeApps,
                        hint = "Choose what happens to companion apps when you quit a game",
                    ) {
                        NowPlaying.setCloseCompanionOnQuit(home.prefs, !closeApps)
                        refresh()
                    })
                    add(PageItem(
                        "swap",
                        "Auto-close previous game",
                        autoClose,
                        hint = "Choose what happens when you start another game",
                    ) {
                        NowPlaying.setAutoClosePrevious(home.prefs, !autoClose)
                        refresh()
                    })
                    if (!home.nowPlaying.isEmpty()) {
                        add(PageItem(
                            "game-controller",
                            "Now playing",
                            detail = home.nowPlaying.count().toString(),
                            hint = "Return to a game or remove it from Now playing",
                        ) {
                            leave(true, home.panels::nowPlaying)
                        })
                    }
                }
            Page.CONTROLS -> emptyList()
        }

    private fun section(icon: String, page: Page) =
        PageItem(icon, page.title, destination = page) {
            val start =
                when {
                    page != Page.APPEARANCE -> 0
                    home.palette.dark -> 2
                    else -> 1
                }
            enter(page, start)
        }

    private fun themes(page: Page) =
        if (page == Page.DARK) Palette.Theme.darkThemes() else Palette.Theme.lightThemes()

    private fun palette(icon: String, page: Page, selected: Palette.Theme) =
        PageItem(icon, page.title, theme = selected, destination = page) {
            enter(page, themes(page).indexOf(selected))
        }

    private fun androidSettings(action: String) {
        try {
            home.startActivity(Intent(action))
        } catch (_: ActivityNotFoundException) {
            home.message("This device doesn’t provide that settings screen.")
        } catch (_: SecurityException) {
            home.message("Android blocked access to this setting.")
        }
    }

    private fun toggle(key: String, enabled: Boolean) {
        home.prefs.edit().putBoolean(key, !enabled).apply()
        refresh()
    }

    override fun mode(mode: Palette.Mode) {
        nav.focus(0)
        val changed = home.appearance != mode
        home.appearance(mode)
        if (changed) home.soundscape.toggle(true)
        refresh()
    }

    private fun cycleMode(delta: Int) {
        val modes = Palette.Mode.entries
        mode(modes[Math.floorMod(home.appearance.ordinal + delta, modes.size)])
    }

    override fun density(density: TileLayout.Density) {
        nav.focus(GRID_SIZE_INDEX)
        if (home.density == density) {
            refresh()
        } else {
            home.setDensity(density)
            home.soundscape.toggle(true)
        }
    }

    private fun cycleDensity(delta: Int) {
        density(home.density.next(delta))
    }

    fun key(code: Int): Boolean {
        when {
            home.isCancel(code) -> back()
            code == KEYCODE_BUTTON_START || code == KEYCODE_MENU -> leave()
            code == KEYCODE_BUTTON_SELECT ->
                if (home.hasSecondDisplay()) home.swap() else home.soundBump()
            home.isConfirm(code) -> activate(index)
            code == KEYCODE_DPAD_LEFT ||
                code == KEYCODE_DPAD_RIGHT ||
                code == KEYCODE_DPAD_UP ||
                code == KEYCODE_DPAD_DOWN -> {
                val dx =
                    when (code) {
                        KEYCODE_DPAD_LEFT -> -1
                        KEYCODE_DPAD_RIGHT -> 1
                        else -> 0
                    }
                val dy =
                    when (code) {
                        KEYCODE_DPAD_UP -> -1
                        KEYCODE_DPAD_DOWN -> 1
                        else -> 0
                    }
                val list = settingsList
                if (list != null && (dy != 0 || page?.isPalette == true)) {
                    val before = index
                    list.move(if (dx + dy < 0) KEYCODE_DPAD_UP else KEYCODE_DPAD_DOWN)
                    if (index != before) {
                        home.soundFocus(if (dx + dy < 0) -1 else 1)
                    } else {
                        home.soundBump()
                    }
                } else if (page == Page.APPEARANCE && index == 0 && dx != 0) {
                    cycleMode(dx)
                } else if (page == Page.APPEARANCE && index == GRID_SIZE_INDEX && dx != 0) {
                    cycleDensity(dx)
                } else if (page == Page.LIBRARY && items.getOrNull(index)?.value != null && dx != 0) {
                    home.toggleSortOrder(dx)
                } else if (page == Page.SYSTEM && items.getOrNull(index)?.label == "Button style" && dx != 0) {
                    home.cycleButtonStyle(dx)
                } else {
                    val previous = index
                    nav.move(dx, if (page?.isPalette == true) dx + dy else dy, items.size, layout)
                    if (previous != index) {
                        home.soundFocus(dx + dy)
                        updateSelection()
                    } else {
                        home.soundBump()
                    }
                }
            }
            else -> return false
        }
        return true
    }

    override fun focus(position: Int) {
        if (position in items.indices) {
            nav.focus(position)
            updateSelection()
        }
    }

    override fun activate(position: Int) {
        if (page == Page.CONTROLS) back()
        else if (position in items.indices) {
            if (position != index) focus(position)
            val item = items[position]
            when {
                item.destination != null -> item.select()
                item.toggle != null -> {
                    val next = !item.toggle
                    item.select()
                    home.soundscape.toggle(next)
                }
                item.action == "Change" -> item.select()
                else -> {
                    home.soundConfirm()
                    item.select()
                }
            }
        }
    }

    private fun updateSelection() {
        content?.update()
        preview?.update()
        home.syncSoundscape()
    }

    fun connectionChanged() {
        if (preview != null && (previewPage == Page.ACHIEVEMENTS || previewPage == Page.SCRAPER)) {
            preview?.update()
        }
    }

    fun controlsChanged() {
        preview?.syncEffects()
        content?.accessibilityNodeProvider?.changed()
        settingsList?.importantForAccessibility =
            if (home.panels.open()) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        preview?.importantForAccessibility =
            if (home.panels.open()) View.IMPORTANT_FOR_ACCESSIBILITY_NO
            else View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** A scan or sync changes the caption, not the controls under a finger. */
    fun statusChanged(section: Page) {
        if (page == section) {
            // Connecting or disconnecting changes the set of account actions.
            if (section == Page.ACHIEVEMENTS && account.isEmpty() != (items.size == 1)) {
                refresh()
                return
            }
            if (section == Page.SCRAPER) {
                val updated = options(Page.SCRAPER)
                if (updated.map { it.label } != items.map { it.label }) {
                    refresh()
                    return
                }
            }
            content?.accessibilityNodeProvider?.changed()
            settingsList?.status(content?.info(section))
            content?.invalidate()
        }
        if (preview != null && previewPage == section) {
            preview?.update()
        }
    }

    fun invalidate() {
        content?.invalidate()
        preview?.invalidate()
    }

    fun refresh() {
        if (!attached || !::controls.isInitialized) return
        while (page == Page.COMPANION && !home.hasSecondDisplay()) {
            nav.back()
        }
        val current = page
        val wasQuick = items.getOrNull(index)?.icon == "sliders-horizontal"
        items = current?.let(::options).orEmpty()
        if (current == Page.MENU && wasQuick) nav.focus(items.lastIndex)
        if (index > items.lastIndex && items.isNotEmpty()) nav.focus(0)
        if (current == null) {
            content?.let(controls::removeView)
            content = null
            controls.getChildAt(0).visibility = View.VISIBLE
        } else if (content == null) {
            controls.getChildAt(0).visibility = View.GONE
            content =
                PageView(controls.context, this, panel, artwork == null).also {
                    controls.addView(it)
                }
        }
        if (settingsList?.page != current) {
            settingsList?.let(controls::removeView)
            settingsList = null
        }
        if (current != null && !current.isGrid && current != Page.CONTROLS) {
            val frame = checkNotNull(content)
            if (settingsList == null) {
                settingsList = SettingsList(controls.context, this, panel, current, frame.paint).also {
                    controls.addView(it)
                }
            }
            settingsList?.refresh(frame.info(current))
        }
        artwork?.let { root ->
            if (current == null) {
                preview?.let(root::removeView)
                preview = null
            } else if (preview == null) {
                // Cover the SurfaceView without destroying it and waiting for a new frame on Back.
                preview =
                    PagePreview(root.context, this, checkNotNull(heroPanel), home.heroRenderer, home.main).also {
                        root.addView(it)
                    }
            }
        }
        updateSelection()
        home.controlsChanged()
    }

    companion object {
        private const val STATE_PAGES = "pages.stack"
        private const val STATE_INDICES = "pages.indices"
    }
}
