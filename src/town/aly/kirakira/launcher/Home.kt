package town.aly.kirakira

import android.app.*
import android.content.*
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.net.*
import android.os.*
import android.provider.Settings
import android.view.*
import android.view.KeyEvent.*
import android.widget.Toast
import java.io.File
import java.util.*
import java.util.concurrent.*
import kotlin.math.abs
import town.aly.kirakira.Companion as GameCompanion

class Home : CompanionHost(), DisplayManager.DisplayListener {
    private val updateWorker: ExecutorService =
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "KiraKira-Updates") }
    val heroRenderer: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(
                {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
                    runnable.run()
                },
                "KiraKira-Hero",
            )
        }
    val pad =
        Pad(
            main,
            { code, repeating ->
                val now = SystemClock.uptimeMillis()
                val press = KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, if (repeating) 1 else 0).also {
                    it.source = InputDevice.SOURCE_DPAD
                }
                if (this@Home.panels.open()) {
                    this@Home.panels.forward(press)
                    if (this@Home.panels.open()) {
                        this@Home.panels.forward(
                            KeyEvent(KeyEvent.ACTION_UP, code).also {
                                it.source = InputDevice.SOURCE_DPAD
                            }
                        )
                    }
                } else {
                    dispatchKeyEvent(press)
                }
            },
        )
    lateinit var appearance: Palette.Mode
    var lightTheme: Palette.Theme = Palette.Theme.KIRAKIRA_LIGHT
    internal val pages = LauncherPages(this)
    internal val docs =
        HomeDocuments(
            activity = this,
            prefsProvider = { prefs },
            loader = loader,
            main = main,
            callbacks =
                object : HomeDocuments.Callbacks {
                    override val isVisible: Boolean
                        get() = visible

                    override val interactionToken: Long
                        get() = uiInteractionToken

                    override fun message(text: String) = this@Home.message(text)

                    override fun reloadWallpapersAndPages() {
                        art.reloadWallpapers()
                        pages.refresh()
                    }

                    override fun customArtworkChanged(key: String) = onCustomArtworkChanged(key)

                    override fun screenshotFolderChanged(rescan: Boolean) {
                        pages.statusChanged(Page.LIBRARY)
                        if (rescan) scan()
                    }

                    override fun romFoldersChanged(rescan: Boolean) {
                        pages.statusChanged(Page.LIBRARY)
                        if (pages.showing) pages.refresh()
                        if (rescan) scan()
                    }

                    override fun showLibrarySetup(detected: List<LibraryRoots.DetectedRoot>) =
                        panels.librarySetup(detected)

                    override fun customBgmChanged(imported: Boolean) {
                        soundscape.invalidateCustomBgm()
                        syncSoundscape()
                        pages.refresh()
                        if (imported) {
                            val label = AmbientBgm.customLabel(prefs) ?: "Custom"
                            message("Home music: $label")
                        }
                    }

                    override fun exportSnapshot(): Map<String, *> {
                        ShelfStore.save(prefs, browser.shelf)
                        return HashMap(prefs.all)
                    }

                    override fun backupRestored(backup: LauncherBackup) = onBackupRestored(backup)
                },
        )
    lateinit var scraper: Scraper
    lateinit var panels: Panels
    var subtitle = ""
    var progress = ""
    internal lateinit var hardware: HomeControls
    val clock: String
        get() = if (::hardware.isInitialized) hardware.clock else ""
    val date: String
        get() = if (::hardware.isInitialized) hardware.date else ""
    val battery: Int
        get() = hardwareStatus.battery
    internal val hardwareStatus: HardwareStatus
        get() = if (::hardware.isInitialized) hardware.status else HardwareStatus()
    internal val networkStatus: NetworkStatus
        get() = if (::hardware.isInitialized) hardware.network else NetworkStatus.Offline

    private lateinit var displays: DisplayManager
    private var second: Presentation? = null
    private var singleAmbient: AmbientOverlay? = null
    internal val games = GameSessions(this)
    private val gameTransition = GameTransition()
    internal lateinit var soundscape: SoundscapeController
    private var launchingGame = false

    private fun activeView(): View? = if (::grid.isInitialized) grid else null

    override fun performHaptic(cue: HapticCue, view: View?) {
        if (::soundscape.isInitialized) soundscape.hapticOnly(cue, view ?: activeView())
    }

    override fun soundFocus(direction: Int, view: View?) {
        if (::soundscape.isInitialized && visible) {
            soundscape.focus(direction, view ?: activeView())
        }
    }

    override fun soundBump(view: View?) {
        if (::soundscape.isInitialized && visible) {
            soundscape.bump(view ?: activeView())
        }
    }

    override fun soundPage(direction: Int, view: View?) {
        if (::soundscape.isInitialized && visible) {
            soundscape.page(direction, view ?: activeView())
        }
    }

    override fun soundConfirm(view: View?) {
        if (::soundscape.isInitialized && visible) {
            soundscape.confirm(view ?: activeView())
        }
    }

    override fun soundBack(view: View?) {
        if (::soundscape.isInitialized && visible) {
            soundscape.back(view ?: activeView())
        }
    }

    private fun activeBgmTheme(): Palette.Theme =
        if (
            pages.showing &&
                (pages.page == Page.APPEARANCE || pages.page?.isPalette == true)
        ) {
            pages.selectedTheme
        } else if (hasPalette()) {
            palette.theme
        } else {
            activeTheme()
        }

    internal fun syncSoundscape(forceRelease: Boolean = false) {
        if (!::soundscape.isInitialized) return
        soundscape.syncBgm(
            theme = activeBgmTheme(),
            foreground = isActiveForeground(),
            launchingGame = launchingGame,
            videoSnapPlaying = hero?.isVideoSnapPlaying() == true,
            forceRelease = forceRelease,
        )
    }

    internal fun beginLaunch(item: Entry?) {
        launchingGame = true
        if (::soundscape.isInitialized) {
            soundscape.gameLaunch(activeView())
        }
        syncSoundscape()
        gameTransition.launch(art, grid, hero, item)
    }

    internal fun cancelLaunch() {
        launchingGame = false
        gameTransition.cancel()
        syncSoundscape()
    }

    internal fun beforeGameStart() {
        launchingGame = true
        remember()
        hero?.pauseEffects()
        singleAmbient?.setActive(false)
        syncSoundscape()
    }

    internal fun entryEdited(item: Entry) {
        if (reading || refreshingApps && item.app != null) pendingEdits.add(item.key)
    }

    override fun quickKill(session: SuspendedGame, onComplete: (() -> Unit)?) =
        games.quickKill(session, onComplete)

    override fun launchPoster(item: Entry) = gameTransition.posterFor(item)

    private lateinit var grid: Grid
    private var hero: Hero? = null
    internal val sessionPreviewHost get() = pages.artwork
    internal val sessionPreviewPanel get() = hero?.panel
    private var swapped = false
    val isSwapped: Boolean
        get() = swapped

    var singleScreen = false
        private set
    var swapAB = false
        private set
    internal var buttonStyle: ButtonStyle = ButtonStyle.NINTENDO
        private set
    var emptyTrayFocused: Boolean = false
    internal var visible = false
        private set
    private var resumed = false
    fun isActiveForeground(): Boolean = visible && resumed && !isDestroyed()
    internal var uiInteractionToken: Long = 0L
        private set

    internal fun bumpUiInteraction() {
        uiInteractionToken++
    }
    private var restoredTab: String? = null
    private var restoredFocus: String? = null
    private var attachedSecondaryId = Display.INVALID_DISPLAY
    private var attachedSecondaryWidth = 0
    private var attachedSecondaryHeight = 0
    private var cachedAppVersion: String? = null
    val appVersion: String?
        get() =
            cachedAppVersion
                ?: UpdateCheck.installedVersion(this)?.also { cachedAppVersion = it }
    internal var reading = false
        private set
    internal var checkingUpdates = false
        private set
    internal var updateStatus = ""
        private set
    private var updateGeneration = 0
    private var fileAccess = false
    private var filePromptPending = false
    private var gridWindowBackgroundCleared = false
    internal var density: TileLayout.Density = TileLayout.Density.MEDIUM
    var tool = -1
    private var lastMove = 0L
    private var scannedAt = 0L
    private val pendingEdits: MutableSet<String> = HashSet()
    private val pendingScraped: MutableMap<String, Scraper.GameScrapeResult> = LinkedHashMap()
    private var stride = 1

    private val displaySync = Runnable {
        if (!visible) return@Runnable
        val target = chooseSecondaryDisplay()
        val targetId = target?.displayId ?: Display.INVALID_DISPLAY
        val targetW = target?.mode?.physicalWidth ?: 0
        val targetH = target?.mode?.physicalHeight ?: 0
        if (
            targetId != attachedSecondaryId ||
                targetW != attachedSecondaryWidth ||
                targetH != attachedSecondaryHeight
        ) {
            attach()
        }
    }

    private val prepareSoundscapeAfterFirstFrame =
        Choreographer.FrameCallback {
            if (visible && !isDestroyed()) {
                soundscape.prepareAfterFirstFrame()
            }
        }

    private var refreshingApps = false
    private val libraryChanges = LibraryChanges()
    private val libraryObserver = LibraryObserver(main, libraryChanges, ::refreshLibraryChanges)

    private val shizukuListener: () -> Unit = {
        if (!isDestroyed()) {
            if (visible) {
                pages.statusChanged(Page.SYSTEM)
                if (pages.showing) pages.refresh()
                if (::panels.isInitialized) panels.hardwareChanged()
                games.probeRunningGames()
                games.probeSystemGames()
            }
        }
    }

    // Warm just the page the user is likely to enter. Cancel on another directional press.
    private val warmFolder: Runnable = Runnable {
        val entry = browser.selected()
        if (
            !visible ||
                tool >= 0 ||
                emptyTrayFocused ||
                browser.moving() ||
                entry == null ||
                !entry.folder()
        )
            return@Runnable
        val games = browser.contents(entry.key)
        val gridPanel = if (::grid.isInitialized) grid.panel else panelFor(this, hasSecondDisplay())
        val size = TileLayout.forPanel(gridPanel, density, overview = false).capacity()
        val position = browser.positionFor(entry.key)
        val start = position / size * size
        art.warmFolder(games, start, size)
    }
    private val tick: Runnable =
        object : Runnable {
            override fun run() {
                updateStatus()
                redrawStatus()
                main.postDelayed(this, 60000 - System.currentTimeMillis() % 60000)
            }
        }

    private fun restoreSettings(query: String) {
        swapped = prefs.getBoolean("swap", false)
        density = TileLayout.Density.read(prefs)
        singleScreen = prefs.getBoolean("singleScreen", false)
        swapAB = prefs.getBoolean("swapAB", false)
        buttonStyle = ButtonStyle.read(prefs)
        browser.restore(prefs, query)
        appearance =
            Palette.Mode.entries.firstOrNull {
                it.name == prefs.getString("appearance", "SYSTEM")
            } ?: Palette.Mode.SYSTEM
        lightTheme =
            Palette.Theme.byName(
                prefs.getString("lightTheme", null),
                Palette.Theme.KIRAKIRA_LIGHT,
            )
        darkTheme =
            Palette.Theme.byName(
                prefs.getString("darkTheme", null),
                Palette.Theme.KIRAKIRA_DARK,
            )
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
        }
        prefs = getSharedPreferences("kirakira", MODE_PRIVATE)
        volumeControlStream = AudioManager.STREAM_MUSIC
        soundscape = SoundscapeController(this, prefs)
        hardware = HomeControls(
            this, main, loader, { visible }, ::isDestroyed,
            { ::panels.isInitialized && panels.isQuickControlsOpen() },
            { listOfNotNull(window, second?.window) }, ::message,
            ::onHardwareChanged, ::onConnectionChanged,
        )
        nowPlaying = NowPlayingStore(prefs, NowPlaying.readBootCount(this))
        libraryObserver.register(this)
        ShizukuBridge.addListener(shizukuListener)
        games.refreshShizukuStatus()
        restoreSettings(state?.getString(STATE_QUERY).orEmpty())
        if (ShelfStore.lastCorruptBackup) {
            main.post {
                if (!isDestroyed()) {
                    message("Your layout was corrupted; a backup was saved before resetting.")
                }
            }
        }
        displays = getSystemService(DisplayManager::class.java)
        if (state != null) {
            restoredTab = state.getString(STATE_TAB)
            restoredFocus = state.getString(STATE_FOCUS)
            docs.restoreState(state)
            pages.restoreState(state)
            restoreSession(state)
        }
        prepareUi()
        achievements = Achievements(this, browser, main, ::updateProgress, ::message)
        scraper = Scraper(this, main, ::message) { pages.statusChanged(Page.SCRAPER) }
        immersive(window)
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, ::back)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TAB, browser.tab)
        outState.putString(STATE_FOCUS, browser.selected()?.key.orEmpty())
        outState.putString(STATE_QUERY, browser.query)
        docs.saveState(outState)
        pages.saveState(outState)
        saveSession(outState)
    }

    fun hasSecondDisplay(): Boolean = second != null

    fun hasPhysicalSecondDisplay(): Boolean =
        ::displays.isInitialized &&
            displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).isNotEmpty()

    fun secondContext(): Context? = second?.context

    internal fun secondaryDisplay(): Display? = second?.display

    fun setSingleScreen(enabled: Boolean) {
        if (singleScreen == enabled) return
        singleScreen = enabled
        prefs.edit().putBoolean("singleScreen", enabled).apply()
        attach()
    }

    fun setSwapAB(enabled: Boolean) {
        if (swapAB == enabled) return
        swapAB = enabled
        prefs.edit().putBoolean("swapAB", enabled).apply()
        if (::grid.isInitialized) grid.invalidate()
        hero?.bind()
        pages.refresh()
    }

    internal fun setButtonStyle(next: ButtonStyle) {
        if (buttonStyle == next) return
        buttonStyle = next
        ButtonStyle.write(prefs, next)
        if (::grid.isInitialized) grid.invalidate()
        hero?.bind()
        pages.refresh()
    }

    internal fun cycleButtonStyle(delta: Int = 1) {
        setButtonStyle(buttonStyle.next(delta))
    }

    fun setSortOrder(next: Browser.SortOrder) {
        if (browser.sortOrder == next) return
        browser.sortBy(next)
        prefs.edit().putString("sortOrder", next.name).apply()
        if (browser.loaded()) changed()
        pages.refresh()
    }

    fun toggleSortOrder(delta: Int = 1) {
        val orders = Browser.SortOrder.entries
        val next = orders[Math.floorMod(browser.sortOrder.ordinal + delta, orders.size)]
        val changed = browser.sortOrder != next
        setSortOrder(next)
        if (changed && ::soundscape.isInitialized && visible) soundscape.toggle(true, activeView())
    }

    internal val buttons
        get() = ControllerButtons.forSwap(swapAB)

    fun isConfirm(keyCode: Int) = buttons.isConfirm(keyCode)

    fun isCancel(keyCode: Int) = buttons.isCancel(keyCode)

    fun checkForUpdates() {
        if (checkingUpdates) {
            message("Checking for updates…")
            return
        }
        if (!hardware.hasActiveNetwork()) {
            val offline = "You’re offline. Connect to the internet to check for updates."
            updateStatus = offline
            pages.statusChanged(Page.SYSTEM)
            message(offline)
            return
        }
        val ticket = ++updateGeneration
        checkingUpdates = true
        updateStatus = "Checking for updates…"
        pages.statusChanged(Page.SYSTEM)
        message("Checking for updates…")
        val version = appVersion.orEmpty()
        try {
            updateWorker.execute {
                val outcome = UpdateCheck.check(version)
                main.post {
                    if (isDestroyed() || ticket != updateGeneration) return@post
                    checkingUpdates = false
                    when (outcome) {
                        is UpdateCheck.Outcome.UpdateAvailable -> {
                            updateStatus =
                                "Update available: ${outcome.current} → ${outcome.release.version}"
                            pages.statusChanged(Page.SYSTEM)
                            if (visible && !panels.open()) {
                                panels.updateAvailable(outcome.current, outcome.release)
                            } else {
                                message("KiraKira ${outcome.release.version} is available")
                            }
                        }
                        is UpdateCheck.Outcome.UpToDate -> {
                            val msg = "KiraKira ${outcome.current} is up to date"
                            updateStatus = msg
                            pages.statusChanged(Page.SYSTEM)
                            message(msg)
                        }
                        is UpdateCheck.Outcome.AheadOfRelease -> {
                            val msg =
                                "Development build (${outcome.current}) is ahead of latest release"
                            updateStatus = msg
                            pages.statusChanged(Page.SYSTEM)
                            message(msg)
                        }
                        is UpdateCheck.Outcome.Error -> {
                            updateStatus = outcome.message
                            pages.statusChanged(Page.SYSTEM)
                            message(outcome.message)
                        }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            checkingUpdates = false
            updateStatus = ""
            pages.statusChanged(Page.SYSTEM)
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        docs.handleResult(requestCode, resultCode, data)
    }

    internal fun onCustomArtworkChanged(key: String) {
        if (reading || refreshingApps) {
            pendingEdits.add(key)
        }
        val item = browser.find(key) ?: return
        CustomArt.apply(item, prefs, CustomArt.dir(this))
        art.forget(item)
        browser.refreshFoldersFor(item, force = true)
        changed()
        companion?.refreshLibrary()
    }

    internal fun onBackupRestored(backup: LauncherBackup) {
        backup.restore(prefs)
        restoreSettings(browser.query)
        soundscape.onSfxPreferenceChanged(Soundscape.isSfxEnabled(prefs))
        soundscape.onHapticsPreferenceChanged(Haptics.isEnabled(prefs))
        soundscape.invalidateCustomBgm()
        prepareUi()
        if (visible) attach()
        syncSoundscape()
        scan()
        message("Backup imported.")
    }

    private fun night(): Boolean = appearance.night(resources.configuration.uiMode)

    private fun activeTheme(): Palette.Theme = if (night()) darkTheme else lightTheme

    private fun prepareUi() {
        if (hasArtwork()) {
            art.close()
        }
        palette = Palette(activeTheme())
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.canvas))
        panels = Panels(this)
        art =
            Artwork(
                this,
                palette,
                ::paint,
                {
                    if (visible) {
                        grid.assetsReady()
                        hero?.refreshPreview()
                    }
                    companion?.refresh()
                },
                {
                    if (visible) {
                        hero?.bind()
                        hero?.controlsChanged()
                    }
                },
                { paper ->
                    if (heroRenderer.isShutdown) {
                        paper.recycle()
                    } else {
                        heroRenderer.execute(paper::recycle)
                    }
                },
            )
    }

    fun appearance(mode: Palette.Mode) {
        appearance = mode
        prefs.edit().putString("appearance", mode.name).apply()
        main.post(::refreshAppearance)
    }

    fun selectTheme(theme: Palette.Theme) {
        if (theme.dark) darkTheme = theme else lightTheme = theme
        val key = if (theme.dark) "darkTheme" else "lightTheme"
        prefs.edit().putString(key, theme.name).apply()
        main.post(::refreshAppearance)
    }

    fun refreshAppearance() {
        // Preserve an in-progress edit. The dialog dismissal callback applies a pending change.
        if (
            isDestroyed() ||
                companion != null ||
                !hasPalette() ||
                palette.theme == activeTheme() ||
                panels.open()
        )
            return
        prepareUi()
        if (visible) {
            attach()
        }
        syncSoundscape()
    }

    override fun onConfigurationChanged(change: Configuration) {
        super.onConfigurationChanged(change)
        refreshAppearance()
        resizeIfNeeded()
    }

    internal override fun onSessionRecorded(session: ActivityLog.Session) {
        if (reading || refreshingApps) {
            pendingEdits.add(session.key)
        }
        if (browser.loaded() && browser.sortOrder == Browser.SortOrder.PLAYTIME) {
            browser.refreshCollection(browser.tab)
            if (visible) changed()
        }
    }

    private fun finishActiveSession(requirePaused: Boolean) {
        val recorded =
            sessionTracker.finish(
                id = null,
                prefs = prefs,
                nowUptimeMs = SystemClock.uptimeMillis(),
                nowWallMs = System.currentTimeMillis(),
                requirePaused = requirePaused,
            ) { key ->
                if (browser.loaded()) browser.find(key) else null
            }
        if (recorded != null) {
            onSessionRecorded(recorded)
        }
    }

    override fun onStart() {
        super.onStart()
        soundscape.onStart()
        games.onStart()
        refreshAppearance()
        visible = true
        hardware.start()
        displays.registerDisplayListener(this, main)
        attach()
        Choreographer.getInstance().postFrameCallback(prepareSoundscapeAfterFirstFrame)
        tick.run()
        if (
            !browser.loaded() ||
                libraryChanges.needsScan ||
                fileAccess != Environment.isExternalStorageManager() ||
                SystemClock.elapsedRealtime() - scannedAt > 300000
        ) {
            scan()
        } else {
            refreshLibraryChanges()
            achievements.refresh(false)
        }
        games.refreshShizukuStatus()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        launchingGame = false
        gameTransition.cancel()
        val session = sessionTracker.active
        val returningKey = session?.key
        if (session?.paused == true && browser.loaded()) {
            val entry = browser.find(session.key)
            val banner = companion?.takeIf { it.item.key == session.key }?.transitionBanner()
            if (entry != null) gameTransition.returnHome(grid, hero, entry, banner ?: art.tile(entry))
        }
        GameCompanion.close(this)
        finishActiveSession(requirePaused = true)
        if (returningKey != null && nowPlaying.markSuspended(returningKey, System.currentTimeMillis())) {
            if (visible) {
                changed()
                if (pages.showing) pages.refresh()
            }
        }
        hero?.syncEffects()
        syncSingleAmbient()
        syncSoundscape()
        games.probeRunningGames()
        games.probeSystemGames()
    }

    override fun onPause() {
        resumed = false
        games.onPause()
        hero?.pauseEffects()
        singleAmbient?.setActive(false)
        syncSoundscape()
        sessionTracker.markHomePaused()
        super.onPause()
    }

    private var rescanPending = false

    internal fun requestFileAccess() {
        filePromptPending = false
        panels.permission()
    }

    private fun offerFileAccess() {
        if (!filePromptPending || !visible || pages.showing || panels.open() || isFinishing) return
        filePromptPending = false
        if (!Environment.isExternalStorageManager()) panels.permission()
    }

    private fun refreshLibraryChanges() {
        if (!visible || isDestroyed() || reading || refreshingApps || browser.moving()) return
        if (libraryChanges.needsScan) {
            scan()
            return
        }
        if (!browser.loaded()) return
        val packages = libraryChanges.drain()
        if (packages.isEmpty()) return
        Players.invalidateAvailabilityCache()
        games.refreshShizukuStatus()
        refreshingApps = true
        val library = browser.library
        loader.execute {
            val apps =
                try {
                    packages.flatMap { library.readApps(this, prefs, it) }
                } catch (_: Exception) {
                    null
                }
            main.post {
                refreshingApps = false
                if (isDestroyed() || browser.library !== library) return@post
                if (apps == null || browser.moving() || reading) {
                    // A new storage or ES-DE event still takes priority if the query failed.
                    libraryChanges.packagesChanged(packages)
                    if (libraryChanges.needsScan) refreshLibraryChanges()
                    return@post
                }
                for (app in apps) {
                    if (app.key in pendingEdits) {
                        Library.readPreferences(app, prefs, customArtDir = CustomArt.dir(this))
                    }
                }
                pendingEdits.clear()
                if (browser.replaceApps(packages, apps)) ShelfStore.save(prefs, browser.shelf)
                changed()
                companion?.refreshLibrary()
                games.probeSystemGames()
                refreshLibraryChanges()
            }
        }
    }

    internal fun emptyLibrary() = browser.emptyLibrary(fileAccess, reading)

    internal fun rescanLibrary() {
        if (reading) return
        if (Environment.isExternalStorageManager()) scan() else requestFileAccess()
    }

    private fun refreshEmptyLibrary() {
        if (::grid.isInitialized && emptyLibrary() != null) {
            grid.invalidate()
            grid.describeFocus()
        }
    }

    fun scan() {
        if (reading) {
            rescanPending = true
            return
        }
        val coveredPackages = libraryChanges.drain()
        Players.invalidateAvailabilityCache()
        reading = true
        pages.statusChanged(Page.LIBRARY)
        rescanPending = false
        fileAccess = Environment.isExternalStorageManager()
        refreshEmptyLibrary()
        loader.execute {
            val library =
                try {
                    Library(this, prefs)
                } catch (_: Exception) {
                    null
                }
            main.post {
                reading = false
                if (isDestroyed()) return@post
                if (library == null) {
                    pages.statusChanged(Page.LIBRARY)
                    refreshEmptyLibrary()
                    message("Could not scan library.")
                    libraryChanges.packagesChanged(coveredPackages)
                    if (rescanPending) scan()
                    return@post
                }
                scannedAt = SystemClock.elapsedRealtime()
                val firstLoad = !browser.loaded()
                val tab =
                    if (firstLoad) restoredTab ?: Shelf.HOME
                    else browser.tab
                val key =
                    if (firstLoad) restoredFocus ?: prefs.getString("homeFocus", "").orEmpty()
                    else browser.selected()?.key.orEmpty()
                if (firstLoad) {
                    restoredTab = null
                    restoredFocus = null
                }
                val firstTray = !browser.hasSavedTray()
                // Replay edits made while the worker was scanning before building folder art once.
                if (pendingEdits.isNotEmpty() || pendingScraped.isNotEmpty()) {
                    val customDir = CustomArt.dir(this)
                    for (entry in library.games) {
                        pendingScraped[entry.key]?.let { scraped ->
                            applyScrapeToEntry(entry, scraped, customDir)
                        }
                        if (entry.key in pendingEdits) {
                            Library.readPreferences(entry, prefs, customArtDir = customDir)
                        }
                    }
                    for (entry in library.apps) {
                        if (entry.key in pendingEdits) {
                            Library.readPreferences(entry, prefs, customArtDir = customDir)
                        }
                    }
                    pendingEdits.clear()
                    pendingScraped.clear()
                }
                val migrated = browser.rebuild(library)
                pages.statusChanged(Page.LIBRARY)
                if (firstTray || migrated) {
                    ShelfStore.save(prefs, browser.shelf)
                }
                browser.open(tab)
                browser.focus(key)
                changed()
                companion?.refreshLibrary()
                if (!fileAccess && visible) {
                    filePromptPending = true
                    offerFileAccess()
                } else if (
                    fileAccess &&
                        visible &&
                        library.games.isEmpty() &&
                        !LibraryRoots.wasSetupSeen(prefs) &&
                        !pages.showing &&
                        !panels.open()
                ) {
                    LibraryRoots.markSetupSeen(prefs)
                    docs.openLibrarySetup()
                } else if (library.warnings.isNotEmpty()) {
                    message(library.warnings[0])
                }
                achievements.refresh(false)
                games.probeSystemGames()
                if (rescanPending) scan() else refreshLibraryChanges()
            }
        }
    }

    private fun isWideDisplay(context: Context): Boolean {
        val bounds =
            context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val w = bounds.width().coerceAtLeast(1)
        val h = bounds.height().coerceAtLeast(1)
        return w.toFloat() / h.toFloat() >= 1.5f
    }

    private fun panelFor(context: Context, dualScreen: Boolean): PanelLayout {
        val wide = isWideDisplay(context)
        val isNonDefaultDisplay = context.display.displayId != Display.DEFAULT_DISPLAY
        val externalDisplay = !dualScreen && isNonDefaultDisplay
        return PanelLayout.forWindow(
            context,
            wide,
            dualScreen = dualScreen,
            externalDisplay = externalDisplay,
        )
    }

    private fun chooseSecondaryDisplay(): Display? {
        if (singleScreen) return null
        val screens = displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        // Prefer the handheld panel when a larger external presentation is connected.
        return screens.minByOrNull { it.mode.physicalWidth * it.mode.physicalHeight }
    }

    private fun scheduleDisplaySync() {
        main.removeCallbacks(displaySync)
        main.postDelayed(displaySync, 60L)
    }

    private fun attach() {
        if (!visible) return
        gameTransition.cancel()
        if (::grid.isInitialized) grid.cancelGesture()
        art.finishPreview()
        second?.dismiss()
        second = null
        val target = chooseSecondaryDisplay()
        if (target != null) {
            val presentation =
                object :
                    Presentation(
                        this,
                        target,
                        android.R.style.Theme_Material_NoActionBar_Fullscreen,
                    ) {
                    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                        if (panels.open()) return panels.forward(event)
                        return this@Home.dispatchKeyEvent(event)
                    }

                    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
                        this@Home.dispatchGenericMotionEvent(event)
                }
            second = presentation
            presentation.setCancelable(false)
            presentation.window?.setBackgroundDrawable(
                android.graphics.drawable.ColorDrawable(palette.canvas)
            )
            presentation.window?.setTitle("town.aly.kirakira/Touch")
            presentation.window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        }
        val presentation = second
        gridWindowBackgroundCleared = false
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.canvas))
        if (presentation != null) {
            try {
                val other = presentation.context
                val gridContext = if (swapped) this else other
                val heroContext = if (swapped) other else this
                val gridPanel = panelFor(gridContext, dualScreen = true)
                val heroPanel = panelFor(heroContext, dualScreen = true)
                grid = Grid(gridContext, this, gridPanel)
                val preview = Hero(heroContext, this, heroPanel)
                hero = preview
                browser.resize(gridPanel, density)
                val (controls, artwork) = pages.attach(grid, preview)
                checkNotNull(artwork)
                hardware.attachHud(controls, palette, gridPanel)
                setContentView(if (swapped) controls else artwork)
                presentation.setContentView(if (swapped) artwork else controls)
                presentation.show()
                presentation.window?.let(::immersive)
            } catch (_: WindowManager.InvalidDisplayException) {
                second = null
            }
        }
        if (second == null) {
            val gridPanel = panelFor(this, dualScreen = false)
            hero = null
            browser.resize(gridPanel, density)
            grid = Grid(this, this, gridPanel)
            val controls = pages.attach(grid, null).first
            val overlay = AmbientOverlay(this, palette, gridPanel.width, gridPanel.height, count = 14)
            singleAmbient = overlay
            controls.addView(overlay)
            hardware.attachHud(controls, palette, gridPanel)
            setContentView(controls)
            syncSingleAmbient()
        } else {
            singleAmbient?.setActive(false)
            singleAmbient = null
        }
        val attachedDisplay = second?.display
        attachedSecondaryId = attachedDisplay?.displayId ?: Display.INVALID_DISPLAY
        attachedSecondaryWidth = attachedDisplay?.mode?.physicalWidth ?: 0
        attachedSecondaryHeight = attachedDisplay?.mode?.physicalHeight ?: 0
        immersive(window)
        hardware.syncWindowBrightness()
        art.prepare(grid.panel, hero?.panel, swapped = swapped)
        changed()
    }

    fun clearGridWindowBackground() {
        if (gridWindowBackgroundCleared) return
        gridWindowBackgroundCleared = true
        val gridOnPrimary = swapped || second == null
        val target = if (gridOnPrimary) window else second?.window
        target?.setBackgroundDrawable(null)
    }

    override fun onDisplayAdded(id: Int) {
        scheduleDisplaySync()
    }

    override fun onDisplayRemoved(id: Int) {
        scheduleDisplaySync()
    }

    override fun onDisplayChanged(id: Int) {
        if (id == display.displayId || id == second?.display?.displayId) resizeIfNeeded()
    }

    private fun resizeIfNeeded() {
        if (!visible || !::grid.isInitialized) return
        val preview = hero
        val dual = hasSecondDisplay()
        if (
            grid.panel != panelFor(grid.context, dual) ||
                preview != null && preview.panel != panelFor(preview.context, dual)
        ) {
            attach()
        }
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused) {
            immersive(window)
        } else {
            pad.stop()
        }
    }

    override fun onStop() {
        companion?.settleArtwork()
        gameTransition.cancel()
        bumpUiInteraction()
        pad.stop()
        if (::panels.isInitialized) {
            panels.dismiss()
        }
        if (browser.moving()) {
            browser.finishMove(false)
        }
        grid.cancelGesture()
        hero?.pauseEffects()
        singleAmbient?.setActive(false)
        hardware.stop()
        visible = false
        launchingGame = false
        Choreographer.getInstance().removeFrameCallback(prepareSoundscapeAfterFirstFrame)
        soundscape.onStop()
        remember()
        main.removeCallbacks(tick)
        main.removeCallbacks(warmFolder)
        main.removeCallbacks(displaySync)
        displays.unregisterDisplayListener(this)
        pages.detach()
        second?.dismiss()
        second = null
        hero = null
        singleAmbient = null
        findViewById<ViewGroup>(android.R.id.content)?.removeAllViews()
        attachedSecondaryId = Display.INVALID_DISPLAY
        attachedSecondaryWidth = 0
        attachedSecondaryHeight = 0
        art.stopHome(companion != null || games.launchingCompanion)
        companion?.let { art.loadCompanion(it.item, browser.tray) }
        super.onStop()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            Glyphs.trimPortraits()
            Bloom.trimCache()
            if (::soundscape.isInitialized) {
                soundscape.trimMemory()
            }
            if (!visible && hasArtwork()) {
                art.stopHome(companion != null || games.launchingCompanion)
            }
        } else if (visible && level >= TRIM_MEMORY_RUNNING_LOW && hasArtwork()) {
            art.trimVisible()
        }
    }

    override fun onDestroy() {
        libraryObserver.unregister(this)
        ShizukuBridge.removeListener(shizukuListener)
        if (::panels.isInitialized) panels.dismiss()
        if (!isChangingConfigurations()) {
            GameCompanion.close(this)
        } else {
            GameCompanion.detachForRecreation(this)
        }
        main.removeCallbacksAndMessages(null)
        updateGeneration++
        updateWorker.shutdownNow()
        games.close()
        loader.shutdown()
        achievements.close()
        if (::scraper.isInitialized) scraper.close()
        if (::soundscape.isInitialized) soundscape.close()
        art.close()
        heroRenderer.shutdown()
        super.onDestroy()
    }

    fun swap() {
        if (!hasSecondDisplay()) {
            soundBump()
            return
        }
        tool = -1
        swapped = !swapped
        prefs.edit().putBoolean("swap", swapped).apply()
        soundscape.toggle(swapped, activeView())
        attach()
    }

    private fun updateStatus() {
        hardware.refresh()
    }

    private fun onHardwareChanged() {
        if (::panels.isInitialized) panels.hardwareChanged()
        if (visible) redrawStatus()
    }

    private fun onConnectionChanged() {
        pages.connectionChanged()
        if (::panels.isInitialized) panels.connectionChanged()
        redrawStatus()
    }

    private fun redrawStatus() {
        if (pages.page == Page.MENU) pages.statusChanged(Page.MENU)
        hero?.controlsChanged()
        pages.invalidate()
        hero?.bind()
    }

    private fun remember() {
        val item = browser.selected()
        if (item == null) return
        if (browser.overview() || browser.isFolder()) {
            prefs
                .edit()
                .putString("homeFocus", if (browser.overview()) item.key else browser.tab)
                .apply()
        }
    }

    fun paint() {
        companion?.refresh()
        if (!visible) return
        grid.assetsReady()
        pages.invalidate()
        hero?.bind()
    }

    fun updateProgress() {
        progress = achievements.progress(browser.highlighted())
        if (visible) {
            pages.statusChanged(Page.ACHIEVEMENTS)
            hero?.controlsChanged()
        }
        paint()
    }

    fun changed() {
        if (!browser.loaded() || !visible) return
        val gridPanel = if (::grid.isInitialized) grid.panel else panelFor(this, hasSecondDisplay())
        browser.resize(gridPanel, density)
        val item = browser.highlighted()
        subtitle = ""
        // Changing display dimensions clears the previous page before the new tiles load.
        val next =
            if (
                hero != null &&
                    !browser.inTray() &&
                    item != null &&
                    (item.rom != null || item.folder())
            )
                browser.predicted(stride)
            else null
        hero?.let { preview ->
            preview.selectionChanged()
            art.select(item, next, preview.panel)
        }
        if (item != null && item.folder()) {
            subtitle = item.countLabel()
        }
        art.loadPage(browser, stride)
        main.removeCallbacks(warmFolder)
        if (browser.overview() && !browser.inTray() && !emptyTrayFocused) {
            main.postDelayed(warmFolder, 165L)
        }
        grid.selected()
        progress = achievements.progress(browser.highlighted())
        hero?.controlsChanged()
        hero?.bind()
    }

    fun focusTray(index: Int) {
        clearStatusFocus()
        tool = -1
        emptyTrayFocused = false
        browser.focusTray(index)
        changed()
    }

    fun saveTray() {
        browser.refreshTray()
        if (browser.hasShortcuts()) emptyTrayFocused = false
        ShelfStore.save(prefs, browser.shelf)
        changed()
    }

    fun shiftTray(delta: Int) {
        browser.shiftTray(delta)
        saveTray()
    }

    internal fun leaveGrid() {
        grid.cancelGesture()
        hero?.selectionChanged()
    }

    fun controlsChanged() {
        if (!visible) return
        if (panels.open()) grid.cancelGesture()
        grid.invalidate()
        grid.getAccessibilityNodeProvider().changed()
        pages.controlsChanged()
        hero?.controlsChanged()
        refreshVisualEffects()
        // A menu selection can open a dialog in the same input event.
        if (filePromptPending && !pages.showing && !panels.open()) main.post(::offerFileAccess)
    }

    private fun syncSingleAmbient() {
        singleAmbient?.setActive(
            AmbientParticles.isEnabled(prefs) &&
                isActiveForeground() &&
                !pages.showing &&
                !panels.open()
        )
    }

    fun refreshVisualEffects() {
        hero?.syncEffects()
        syncSingleAmbient()
        syncSoundscape()
    }

    fun toolbar(index: Int) {
        clearStatusFocus()
        if (index >= 0) emptyTrayFocused = false
        val previous = tool
        tool = index
        grid.toolbarMoved(previous, index)
        grid.describeFocus()
        grid.assetsReady()
    }

    internal fun setDensity(next: TileLayout.Density, announce: Boolean = false) {
        if (density == next) return
        density = next
        TileLayout.Density.write(prefs, next)
        changed()
        if (pages.showing) pages.refresh()
        if (announce) {
            val text = "Grid size: ${next.label}"
            message(text)
            if (::grid.isInitialized) grid.announceDensity(text)
        }
    }

    fun shortcut(index: Int) {
        emptyTrayFocused = false
        if (browser.inTray()) {
            focusTray(-1)
        }
        toolbar(-1)
        when (index) {
            0 -> {
                if (browser.overview()) {
                    pages.settings()
                } else {
                    back()
                }
            }
            1 -> {
                soundConfirm()
                tab(Browser.FAVORITES)
            }
            2 -> {
                soundConfirm()
                tab(Browser.RECENT)
            }
            3 -> {
                soundConfirm()
                tab(Browser.ALL)
            }
            4 -> {
                soundConfirm()
                panels.search()
            }
            5 -> {
                soundConfirm()
                tab(Browser.APPS)
            }
            6 -> {
                setDensity(density.next(), announce = true)
                soundscape.toggle(true, activeView())
            }
        }
    }

    fun tab(name: String) {
        bumpUiInteraction()
        emptyTrayFocused = false
        toolbar(-1)
        if (!browser.loaded() || browser.moving()) return
        browser.open(name)
        changed()
    }

    fun updateShelf(tab: String, key: String) {
        ShelfStore.save(prefs, browser.shelf)
        browser.rebuild()
        browser.open(tab)
        browser.focus(key)
        changed()
    }

    fun arrange() {
        emptyTrayFocused = false
        tool = -1
        browser.beginMove()
        changed()
    }

    fun drop(commit: Boolean) {
        val wasMoving = browser.moving()
        browser.finishMove(commit)
        if (commit) {
            ShelfStore.save(prefs, browser.shelf)
        }
        if (wasMoving) {
            if (commit) soundConfirm() else soundBack()
        }
        changed()
        refreshLibraryChanges()
    }

    fun pick(index: Int) {
        if (browser.inTray() || tool >= 0 || emptyTrayFocused) {
            emptyTrayFocused = false
            browser.go(index)
            focusTray(-1)
            soundFocus()
            return
        }
        if (index < 0 || index >= browser.items.size) return
        if (browser.moving()) {
            browser.go(index)
            drop(true)
        } else if (browser.cursor == index) {
            launch()
        } else {
            val dir = index - browser.cursor
            browser.go(index)
            changed()
            soundFocus(dir)
        }
    }

    private fun applyQuickJump(index: QuickJumpIndex, result: QuickJump.StepResult, forward: Boolean) {
        bumpUiInteraction()
        if (emptyTrayFocused) emptyTrayFocused = false
        if (browser.inTray()) browser.focusTray(-1)
        if (tool >= 0) toolbar(-1)
        val before = browser.cursor
        browser.go(result.itemIndex)
        val dir = if (forward) 1 else -1
        if (before != browser.cursor) {
            grid.turnDirection = dir
            changed()
            soundFocus(dir)
        } else {
            soundBump()
        }
        grid.showQuickJump(index, result.bucket)
    }

    internal fun quickJumpStep(delta: Int) {
        if (!QuickJump.isAvailable(browser)) return
        val index = QuickJump.indexFor(browser)
        val result = index.stepFromItem(browser.selected(), delta)
        if (result == null) {
            soundBump()
            return
        }
        applyQuickJump(index, result, forward = delta >= 0)
    }

    internal fun quickJumpToBucket(bucket: Int) {
        if (!QuickJump.isAvailable(browser)) return
        val index = QuickJump.indexFor(browser)
        val result = index.jumpToBucket(bucket)
        if (result == null) {
            soundBump()
            return
        }
        applyQuickJump(index, result, forward = result.itemIndex >= browser.cursor)
    }

    fun page(direction: Int) {
        clearStatusFocus()
        bumpUiInteraction()
        var movedFocus = false
        if (emptyTrayFocused) {
            emptyTrayFocused = false
            movedFocus = true
            changed()
        }
        if (browser.inTray()) {
            focusTray(-1)
            movedFocus = true
        }
        if (tool >= 0) {
            toolbar(-1)
            movedFocus = true
        }
        if (browser.pages() <= 1) {
            if (movedFocus) soundFocus(direction) else soundBump()
            return
        }
        browser.page(direction)
        changed()
        soundPage(direction)
    }

    internal val statusFocused get() = hero?.statusFocus != null

    internal fun clearStatusFocus() {
        if (!statusFocused) return
        hero?.focusStatus(null)
        grid.assetsReady()
        grid.describeFocus()
    }

    private fun moveStatus(delta: Int, repeated: Boolean): Boolean {
        val display = hero ?: return false
        val current = display.statusFocus
        val vertical = abs(delta) > 1
        val towardStatus = if (swapped) delta > 1 else delta < -1
        if (current == null) {
            val atEdge = if (swapped) {
                browser.inTray() || emptyTrayFocused ||
                    (tool < 0 && browser.selected() == null && !browser.hasShortcuts())
            } else tool >= 0
            if (!atEdge || !towardStatus || browser.moving()) return false
            // Auto-repeat can reach the edge, but crossing displays takes a fresh press.
            if (repeated) return true
            val x = grid.statusOrigin() * display.panel.width
            display.focusStatus(display.statusTargets().minBy { abs(it.center - x) })
            grid.assetsReady()
            grid.getAccessibilityNodeProvider().changed()
        } else if (!vertical) {
            val targets = display.statusTargets()
            val index = targets.indexOfFirst { it.action == current }
            display.focusStatus(targets[Math.floorMod(index + delta, targets.size)])
        } else if (!towardStatus) {
            clearStatusFocus()
        } else {
            if (!repeated) soundBump()
            return true
        }
        soundFocus(delta)
        return true
    }

    fun move(delta: Int, repeated: Boolean = false) {
        bumpUiInteraction()
        if (moveStatus(delta, repeated)) return
        if (emptyTrayFocused) {
            if (delta < -1) {
                emptyTrayFocused = false
                changed()
                soundFocus(-1)
            } else {
                soundBump()
            }
            return
        }
        if (browser.inTray()) {
            if (delta < -1) {
                focusTray(-1)
                soundFocus(-1)
            } else if (abs(delta) == 1 && browser.tray.size > 1) {
                focusTray(Math.floorMod(browser.quick + delta, browser.tray.size))
                soundFocus(delta)
            } else {
                soundBump()
            }
            return
        }
        if (tool >= 0) {
            if (delta > 1) {
                toolbar(-1)
                soundFocus(1)
            } else if (abs(delta) == 1) {
                toolbar(Math.floorMod(tool + delta, 7))
                soundFocus(delta)
            } else {
                soundBump()
            }
            return
        }
        if (delta < -1 && browser.cursor - browser.start() < browser.columns && !browser.moving()) {
            toolbar(grid.nearestTool())
            soundFocus(-1)
            return
        }
        if (delta > 1 && browser.bottomRow() && !browser.moving()) {
            if (browser.hasShortcuts()) {
                focusTray(grid.nearestShortcut())
                soundFocus(1)
                return
            } else if (browser.selected() != null) {
                tool = -1
                emptyTrayFocused = true
                changed()
                soundFocus(1)
                return
            }
        }
        val before = browser.cursor
        val tab = browser.tab
        stride = delta
        browser.move(delta)
        if (before != browser.cursor || tab != browser.tab) {
            if (abs(delta) == 1) {
                grid.turnDirection = delta
            }
            changed()
            val dir = if (delta < 0) -1 else 1
            if (tab != browser.tab) soundPage(dir) else soundFocus(dir)
        } else {
            soundBump()
        }
    }

    fun back() {
        if (pages.showing) {
            pages.back()
            return
        }
        if (statusFocused) {
            focusTray(-1)
            soundBack()
            return
        }
        if (emptyTrayFocused) {
            emptyTrayFocused = false
            changed()
            soundBack()
            return
        }
        if (browser.inTray()) {
            focusTray(-1)
            soundBack()
            return
        }
        if (tool >= 0) {
            toolbar(-1)
            soundBack()
            return
        }
        if (browser.moving()) {
            drop(false)
            return
        }
        if (!browser.loaded()) return
        if (!browser.overview()) {
            val previous = browser.tab
            browser.open(Shelf.HOME)
            browser.focus(previous)
            changed()
            soundBack()
        } else if (!isTaskRoot() || !isHome()) {
            soundBack()
            finish()
        } else {
            soundBump()
        }
    }

    private fun isHome(): Boolean =
        getSystemService(android.app.role.RoleManager::class.java)
            .isRoleHeld(android.app.role.RoleManager.ROLE_HOME)

    fun toggleLogo() {
        val item = browser.highlighted()
        val hasHero =
            item != null &&
                (item.hero != null || art.hasBackdrop(item))
        if (item == null || !hasHero || item.logo == null) return
        item.toggleLogo(prefs)
        entryEdited(item)
        art.forget(item, includeTile = false)
        changed()
        message(if (item.hideLogo) "Logo hidden for this game" else "Logo restored")
    }

    override fun star(target: Entry) {
        val item = browser.find(target.key)
        if (item == null || item.folder()) return
        Library.setFavorite(item, prefs, !item.favorite)
        if (::soundscape.isInitialized) {
            soundscape.favorite(item.favorite, playSound = visible, view = activeView())
        }
        browser.refreshFoldersFor(item)
        entryEdited(item)
        browser.refreshCollection(Browser.FAVORITES)
        changed()
        companion?.refreshLibrary()
    }

    fun launch() {
        hero?.statusFocus?.let { action ->
            when (action) {
                StatusAction.HOME -> {
                    soundConfirm()
                    tab(Shelf.HOME)
                }
                StatusAction.NOW_PLAYING -> {
                    soundConfirm()
                    panels.nowPlaying()
                }
                StatusAction.QUICK_CONTROLS -> {
                    soundConfirm()
                    panels.quickControls()
                }
                StatusAction.SETTINGS -> pages.settings()
            }
            return
        }
        if (tool >= 0) {
            shortcut(tool)
            return
        }
        if (emptyTrayFocused) {
            emptyTrayFocused = false
            changed()
            panels.organize()
            return
        }
        if (browser.moving()) {
            drop(true)
            return
        }
        if (browser.empty() && !browser.inTray()) {
            when (emptyLibrary()) {
                Browser.EmptyLibrary.SCANNING -> soundBump()
                Browser.EmptyLibrary.ACCESS -> {
                    soundConfirm()
                    requestFileAccess()
                }
                Browser.EmptyLibrary.CHOOSE -> {
                    soundConfirm()
                    if (Environment.isExternalStorageManager()) docs.pickPrimaryRomFolder()
                    else requestFileAccess()
                }
                Browser.EmptyLibrary.RESCAN -> {
                    soundConfirm()
                    rescanLibrary()
                }
                null ->
                    if (browser.tab == Browser.SEARCH) {
                        soundConfirm()
                        panels.search()
                    } else {
                        pages.menu()
                    }
            }
            return
        }
        val item = browser.highlighted()
        if (item == null) {
            soundBump()
            return
        }
        if (item.folder()) {
            soundscape.folderOpen(activeView())
            tab(item.key)
            return
        }
        val suspended = nowPlaying.findByKey(item.key)
        if (suspended != null) {
            games.resumeSuspended(suspended)
            return
        }
        games.launchFresh(item)
    }

    override fun openAppSettingsForPackage(packageName: String) {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName"),
                )
            )
        } catch (_: ActivityNotFoundException) {
            openFallbackSettings("Could not open app settings.")
        } catch (_: SecurityException) {
            openFallbackSettings("Android blocked access to app settings.")
        }
    }

    fun details() {
        if (tool >= 0) {
            toolbar(-1)
        }
        val item = browser.highlighted()
        if (item == null || browser.moving()) {
            soundBump()
            return
        }
        if (item.rom != null) {
            soundConfirm()
            panels.details(item)
        } else if (item.app != null) {
            soundConfirm()
            openAppSettingsForPackage(item.app.packageName)
        } else {
            soundscape.folderOpen(activeView())
            tab(item.key)
        }
    }

    private fun openFallbackSettings(errorMessage: String) {
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            message(errorMessage)
        } catch (_: SecurityException) {
            message(errorMessage)
        }
    }

    fun scrapeGame(target: Entry) {
        val item = browser.find(target.key) ?: target
        scraper.scrapeSingle(item) { entry, result ->
            applyScrapeResult(entry, result, showFeedback = true)
        }
    }

    fun scrapeMissingArtwork() {
        if (!browser.loaded()) {
            message("Scan your library first.")
            return
        }
        scraper.scrapeMissing(
            browser.library.games,
            onGameUpdated = { entry, result ->
                applyScrapeResult(entry, result, showFeedback = false)
            },
            onFinished = { summary ->
                changed()
                companion?.refreshLibrary()
                message(summary)
            },
        )
    }

    private fun applyScrapeToEntry(
        target: Entry,
        result: Scraper.GameScrapeResult,
        customDir: File,
    ) {
        val changed = target.mergeArtwork(
            result.cover.takeIf { result.coverUpdated },
            result.hero.takeIf { result.heroUpdated },
            result.logo.takeIf { result.logoUpdated },
            scraper::canReplace,
        )
        if (changed) CustomArt.apply(target, prefs, customDir)
        if (result.metadataUpdated) {
            target.mergeMetadata(result.metadata)
            LibraryFilter.invalidateCache()
        }
    }

    private fun applyScrapeResult(
        entry: Entry,
        result: Scraper.GameScrapeResult,
        showFeedback: Boolean,
    ) {
        val customDir = CustomArt.dir(this)
        val live = browser.find(entry.key) ?: entry
        applyScrapeToEntry(live, result, customDir)
        if (reading && result.anyUpdated) {
            val prev = pendingScraped[entry.key]
            pendingScraped[entry.key] = if (prev != null) prev.merge(result) else result
        }
        if (result.anyArtworkUpdated) {
            art.forget(live)
            for (folder in browser.refreshFoldersFor(live, force = true)) {
                art.forget(folder)
            }
            changed()
            companion?.refreshLibrary()
        }
        if (showFeedback) {
            val base =
                when {
                    result.anyArtworkUpdated && result.metadataUpdated ->
                        "Updated artwork and game details for ${entry.title}"
                    result.anyArtworkUpdated -> "Updated artwork for ${entry.title}"
                    result.metadataUpdated -> "Updated game details for ${entry.title}"
                    result.error != null -> result.error
                    else -> "No new artwork found for ${entry.title}"
                }
            val feedback =
                if (result.anyUpdated && !result.fatalErrorMessage.isNullOrEmpty()) {
                    "$base (${result.fatalErrorMessage})"
                } else {
                    base
                }
            message(feedback)
        }
    }

    override fun message(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KEYCODE_VOLUME_UP || code == KEYCODE_VOLUME_DOWN || code == KEYCODE_VOLUME_MUTE) {
            if (hardware.handleVolumeKey(code, event.action)) return true
            return super.dispatchKeyEvent(event)
        }
        if (panels.open()) return panels.forward(event)
        if (event.action != KeyEvent.ACTION_DOWN || !browser.loaded()) return true
        if (
            event.repeatCount > 0 &&
                (code < KEYCODE_DPAD_UP ||
                    code > KEYCODE_DPAD_RIGHT ||
                    event.eventTime - lastMove < 90)
        )
            return true
        lastMove = event.eventTime
        if (code == KEYCODE_SETTINGS || code == KEYCODE_GUIDE) {
            panels.quickControls()
            return true
        }
        if (pages.showing) {
            return pages.key(code) || super.dispatchKeyEvent(event)
        }
        when {
            code == KEYCODE_DPAD_LEFT -> move(-1)
            code == KEYCODE_DPAD_RIGHT -> move(1)
            code == KEYCODE_DPAD_UP -> move(-grid.navColumns(), event.repeatCount > 0)
            code == KEYCODE_DPAD_DOWN -> move(grid.navColumns(), event.repeatCount > 0)
            isConfirm(code) -> launch()
            isCancel(code) -> back()
            code == KEYCODE_BUTTON_L1 -> page(-1)
            code == KEYCODE_BUTTON_R1 -> page(1)
            code == KEYCODE_BUTTON_L2 || code == KEYCODE_BUTTON_R2 ->
                pad.digitalTrigger(event, ::page)
            code == KEYCODE_BUTTON_X -> {
                if (tool < 0 && !statusFocused) {
                    details()
                }
            }
            code == KEYCODE_BUTTON_Y -> if (!statusFocused) panels.organize()
            code == KEYCODE_BUTTON_START || code == KEYCODE_MENU -> pages.menu()
            code == KEYCODE_BUTTON_SELECT -> swap()
            code == KEYCODE_BUTTON_THUMBL ->
                if (!browser.moving()) {
                    soundConfirm()
                    tab(Browser.APPS)
                } else {
                    soundBump()
                }
            code == KEYCODE_BUTTON_THUMBR || code == KEYCODE_SEARCH ->
                if (!browser.moving()) {
                    soundConfirm()
                    panels.search()
                } else {
                    soundBump()
                }
            else -> {
                val quickBucket =
                    if (!statusFocused && tool < 0 && !browser.inTray() && !emptyTrayFocused && QuickJump.isAvailable(browser)) {
                        QuickJump.bucketForKeyCode(code)
                    } else -1
                if (quickBucket >= 0) {
                    quickJumpToBucket(quickBucket)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (
            !event.isFromSource(InputDevice.SOURCE_JOYSTICK) &&
                !event.isFromSource(InputDevice.SOURCE_GAMEPAD)
        )
            return super.dispatchGenericMotionEvent(event)
        if (!panels.open() && !pages.showing && browser.loaded()) {
            pad.trigger(event) { page(it) }
            if (!statusFocused && tool < 0 && !browser.inTray() && !emptyTrayFocused && QuickJump.isAvailable(browser)) {
                pad.rightStick(event) { quickJumpStep(it) }
            }
        }
        pad.motion(event)
        return true
    }

    companion object {
        private const val STATE_TAB = "home.tab"
        private const val STATE_FOCUS = "home.focus"
        private const val STATE_QUERY = "home.query"

        internal fun isExcludedBackupPref(key: String): Boolean = LauncherBackup.excludes(key)
    }
}
