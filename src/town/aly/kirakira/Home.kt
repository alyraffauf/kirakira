package town.aly.kirakira

import android.app.*
import android.content.*
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.net.*
import android.os.*
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.Log
import android.view.*
import android.view.KeyEvent.*
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.*
import java.util.concurrent.*
import kotlin.math.abs
import town.aly.kirakira.Companion as GameCompanion

class Home : Activity(), DisplayManager.DisplayListener {
    val browser = Browser()
    val loader: ExecutorService = Executors.newSingleThreadExecutor()
    private val updateWorker: ExecutorService =
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "KiraKira-Updates") }
    private val processWorker: ExecutorService =
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "KiraKira-Session") }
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
    val main = Handler(Looper.getMainLooper())
    val pad =
        Pad(
            main,
            { code ->
                val press = KeyEvent(KeyEvent.ACTION_DOWN, code).also {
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
    var darkTheme: Palette.Theme = Palette.Theme.KIRAKIRA_DARK
    lateinit var palette: Palette
    internal val pages = LauncherPages(this)
    internal val sessionTracker = SessionTracker()
    lateinit var nowPlaying: NowPlayingStore
    lateinit var art: Artwork
    lateinit var prefs: SharedPreferences
    lateinit var achievements: Achievements
    lateinit var scraper: Scraper
    lateinit var panels: Panels
    var subtitle = ""
    var clock = ""
    var date = ""
    var progress = ""
    var battery = 0
    internal var networkStatus = NetworkStatus.Offline
        private set
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var defaultNetwork: Network? = null
    private val networkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (!visible) return
                defaultNetwork = network
                setConnection(NetworkStatus.from(caps))
            }

            override fun onLost(network: Network) {
                if (!visible || network != defaultNetwork) return
                defaultNetwork = null
                setConnection(NetworkStatus.Offline)
            }
        }

    private lateinit var displays: DisplayManager
    private var second: Presentation? = null
    private var singleAmbient: AmbientOverlay? = null
    var companion: GameCompanion? = null
    internal val gameTransition = GameTransition()
    private lateinit var grid: Grid
    private var hero: Hero? = null
    internal val sessionPreviewHost get() = hero?.frame
    private var swapped = false
    val isSwapped: Boolean
        get() = swapped

    var singleScreen = false
        private set
    var swapAB = false
        private set
    var emptyTrayFocused: Boolean = false
    private var visible = false
    private var resumed = false
    fun isActiveForeground(): Boolean = visible && resumed && !isDestroyed()
    private var launchingCompanion = false
    private var launching = false
    internal var uiInteractionToken: Long = 0L
        private set

    internal fun bumpUiInteraction() {
        uiInteractionToken++
    }
    private var restoredTab: String? = null
    private var restoredFocus: String? = null
    private var pendingArtKey: String? = null
    private var attachedSecondaryId = Display.INVALID_DISPLAY
    private var attachedSecondaryWidth = 0
    private var attachedSecondaryHeight = 0
    private var receiversRegistered = false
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

    private val pendingScan = Runnable {
        if (visible && !isDestroyed()) scan()
    }

    private val packageReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                ShizukuBridge.refreshStatusAsync(this@Home, processWorker)
                scheduleScan()
            }
        }

    private val mediaReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                scheduleScan()
            }
        }

    private val probeQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private val systemProbeGate = ProbeGate()
    @Volatile private var systemProbeGeneration: Long = 0L

    private val shizukuListener: () -> Unit = {
        if (!isDestroyed()) {
            if (visible) {
                pages.statusChanged(Page.SYSTEM)
                if (pages.showing) pages.refresh()
                probeRunningGames()
                probeSystemGames()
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
        val position = browser.positions.getOrDefault(entry.key, 0)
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
        nowPlaying = NowPlayingStore(prefs, NowPlaying.readBootCount(this))
        ShizukuBridge.addListener(shizukuListener)
        ShizukuBridge.refreshStatusAsync(this, processWorker)
        swapped = prefs.getBoolean("swap", false)
        density = TileLayout.Density.read(prefs)
        singleScreen = prefs.getBoolean("singleScreen", false)
        swapAB = prefs.getBoolean("swapAB", false)
        browser.sortOrder =
            Browser.SortOrder.entries.firstOrNull {
                it.name == prefs.getString("sortOrder", Browser.SortOrder.TITLE.name)
            } ?: Browser.SortOrder.TITLE
        browser.shelf = ShelfStore.read(prefs)
        if (ShelfStore.lastCorruptBackup) {
            main.post {
                if (!isDestroyed()) {
                    message("Your layout was corrupted; a backup was saved before resetting.")
                }
            }
        }
        displays = getSystemService(DisplayManager::class.java)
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
        if (state != null) {
            restoredTab = state.getString(STATE_TAB)
            restoredFocus = state.getString(STATE_FOCUS)
            pendingArtKey = state.getString(STATE_PENDING_ART_KEY)
            browser.query = state.getString(STATE_QUERY, "").orEmpty()
            pages.restoreState(state)
            val pendingKey = state.getString(STATE_SESSION_KEY).orEmpty()
            val pendingUptime = state.getLong(STATE_SESSION_UPTIME, 0L)
            if (pendingKey.isNotEmpty() && pendingUptime > 0L) {
                sessionTracker.restore(
                    key = pendingKey,
                    title = state.getString(STATE_SESSION_TITLE).orEmpty(),
                    system = state.getString(STATE_SESSION_SYSTEM).orEmpty(),
                    startedUptimeMs = pendingUptime,
                    startedWallMs = state.getLong(STATE_SESSION_WALL, 0L),
                    flushedMs = state.getLong(STATE_SESSION_FLUSHED, 0L),
                    prefs = prefs,
                )
            }
        }
        prepareUi()
        achievements = Achievements(this)
        scraper = Scraper(this)
        immersive(window)
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, ::back)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TAB, browser.tab)
        outState.putString(STATE_FOCUS, browser.selected()?.key.orEmpty())
        outState.putString(STATE_QUERY, browser.query)
        pendingArtKey?.let { outState.putString(STATE_PENDING_ART_KEY, it) }
        pages.saveState(outState)
        val pending = sessionTracker.active
        if (pending != null) {
            outState.putString(STATE_SESSION_KEY, pending.key)
            outState.putString(STATE_SESSION_TITLE, pending.title)
            outState.putString(STATE_SESSION_SYSTEM, pending.system)
            outState.putLong(STATE_SESSION_UPTIME, pending.startedUptimeMs)
            outState.putLong(STATE_SESSION_WALL, pending.startedWallMs)
            outState.putLong(STATE_SESSION_FLUSHED, pending.flushedMs)
        }
    }

    fun hasSecondDisplay(): Boolean = second != null

    fun hasPhysicalSecondDisplay(): Boolean =
        ::displays.isInitialized &&
            displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).isNotEmpty()

    fun secondContext(): Context? = second?.context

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
        pages.refresh()
    }

    fun setSortOrder(next: Browser.SortOrder) {
        if (browser.sortOrder == next) return
        browser.sortOrder = next
        prefs.edit().putString("sortOrder", next.name).apply()
        if (browser.loaded()) {
            val selectedKey = browser.selected()?.key.orEmpty()
            browser.open(browser.tab)
            browser.focus(selectedKey)
            changed()
        }
        pages.refresh()
    }

    fun toggleSortOrder(delta: Int = 1) {
        val orders = Browser.SortOrder.entries
        val next = orders[Math.floorMod(browser.sortOrder.ordinal + delta, orders.size)]
        setSortOrder(next)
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
        if (connectivity.activeNetwork == null) {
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
    fun exportBackup() {
        val intent =
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "kirakira-backup.json")
            }
        try {
            startActivityForResult(intent, REQUEST_EXPORT_BACKUP)
        } catch (_: ActivityNotFoundException) {
            message("No file picker is available on this device.")
        } catch (_: SecurityException) {
            message("Android blocked file export.")
        }
    }

    @Suppress("DEPRECATION")
    fun importBackup() {
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
            }
        try {
            startActivityForResult(intent, REQUEST_IMPORT_BACKUP)
        } catch (_: ActivityNotFoundException) {
            message("No file picker is available on this device.")
        } catch (_: SecurityException) {
            message("Android blocked file import.")
        }
    }

    fun hasCustomWallpaper(slot: CustomArt.WallpaperSlot): Boolean =
        CustomArt.hasWallpaper(slot, prefs, CustomArt.dir(this))

    fun hasAnyCustomWallpaper(): Boolean =
        CustomArt.hasAnyWallpaper(prefs, CustomArt.dir(this))

    fun hasCustomArtwork(item: Entry): Boolean =
        CustomArt.hasCustomArt(item.key, prefs, CustomArt.dir(this))

    @Suppress("DEPRECATION")
    private fun launchImagePicker(requestCode: Int) {
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
        try {
            startActivityForResult(intent, requestCode)
        } catch (_: ActivityNotFoundException) {
            if (requestCode == REQUEST_CUSTOM_COVER || requestCode == REQUEST_CUSTOM_HERO) {
                pendingArtKey = null
            }
            message("No image picker is available on this device.")
        } catch (_: SecurityException) {
            if (requestCode == REQUEST_CUSTOM_COVER || requestCode == REQUEST_CUSTOM_HERO) {
                pendingArtKey = null
            }
            message("Android blocked image selection.")
        }
    }

    fun pickWallpaper(slot: CustomArt.WallpaperSlot) {
        val code =
            when (slot) {
                CustomArt.WallpaperSlot.LOWER -> REQUEST_WALLPAPER_LOWER
                CustomArt.WallpaperSlot.UPPER -> REQUEST_WALLPAPER_UPPER
            }
        launchImagePicker(code)
    }

    fun clearWallpaper(slot: CustomArt.WallpaperSlot) {
        val dir = CustomArt.dir(this)
        loader.execute {
            CustomArt.clearWallpaper(slot, prefs, dir)
            main.post {
                if (isDestroyed()) return@post
                art.reloadWallpapers()
                pages.refresh()
                message("Wallpaper cleared.")
            }
        }
    }

    fun resetWallpapers() {
        val dir = CustomArt.dir(this)
        loader.execute {
            CustomArt.clearAllWallpapers(prefs, dir)
            main.post {
                if (isDestroyed()) return@post
                art.reloadWallpapers()
                pages.refresh()
                message("Wallpapers reset.")
            }
        }
    }

    fun pickCustomArtwork(item: Entry, kind: CustomArt.Kind) {
        pendingArtKey = item.key
        val code =
            when (kind) {
                CustomArt.Kind.COVER -> REQUEST_CUSTOM_COVER
                CustomArt.Kind.HERO -> REQUEST_CUSTOM_HERO
            }
        launchImagePicker(code)
    }

    fun restoreCustomArtwork(item: Entry) {
        val key = item.key
        val dir = CustomArt.dir(this)
        loader.execute {
            CustomArt.restoreEntryArt(key, prefs, dir)
            CustomArt.pruneOrphans(prefs, dir)
            main.post {
                if (isDestroyed()) return@post
                applyCustomArtworkChange(key)
                message("Original artwork restored.")
            }
        }
    }

    private fun importWallpaper(uri: Uri, slot: CustomArt.WallpaperSlot) {
        val dir = CustomArt.dir(this)
        loader.execute {
            val saved =
                try {
                    CustomArt.saveWallpaper(contentResolver, uri, slot, prefs, dir)
                    true
                } catch (_: Exception) {
                    false
                }
            main.post {
                if (isDestroyed()) return@post
                if (!saved) {
                    message("Could not load that image.")
                    return@post
                }
                art.reloadWallpapers()
                pages.refresh()
                message("Wallpaper updated.")
            }
        }
    }

    private fun importEntryArt(uri: Uri, key: String, kind: CustomArt.Kind) {
        val dir = CustomArt.dir(this)
        loader.execute {
            val saved =
                try {
                    CustomArt.saveEntryArt(contentResolver, uri, key, kind, prefs, dir)
                    true
                } catch (_: Exception) {
                    false
                }
            main.post {
                if (isDestroyed()) return@post
                if (!saved) {
                    message("Could not load that image.")
                    return@post
                }
                applyCustomArtworkChange(key)
                message(
                    if (kind == CustomArt.Kind.COVER) "Custom cover updated."
                    else "Custom hero updated."
                )
            }
        }
    }

    private fun applyCustomArtworkChange(key: String) {
        if (reading) {
            pendingEdits.add(key)
        }
        val item = browser.index[key] ?: return
        CustomArt.apply(item, prefs, CustomArt.dir(this))
        art.forget(item)
        browser.refreshFoldersFor(item, force = true)
        changed()
        companion?.refreshLibrary()
    }

    fun screenshotFolder(): String = prefs.getString(Screenshots.PREF_DIR, "").orEmpty().trim()

    fun defaultScreenshotFolder(): File =
        File(Environment.getExternalStorageDirectory(), "Pictures/Screenshots")

    @Suppress("DEPRECATION")
    fun pickScreenshotFolder() {
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        try {
            startActivityForResult(intent, REQUEST_SCREENSHOT_FOLDER)
        } catch (_: ActivityNotFoundException) {
            message("No folder picker is available on this device.")
        } catch (_: SecurityException) {
            message("Android blocked folder selection.")
        }
    }

    fun setScreenshotFolder(path: String?) {
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(Screenshots.PREF_DIR).apply()
            pages.statusChanged(Page.LIBRARY)
            message("Screenshots folder cleared.")
            if (Environment.isExternalStorageManager()) scan()
            return
        }
        val dir = File(trimmed)
        if (!dir.isDirectory) {
            message("Folder not found: $trimmed")
            return
        }
        prefs.edit().putString(Screenshots.PREF_DIR, dir.absolutePath).apply()
        pages.statusChanged(Page.LIBRARY)
        message("Screenshots folder set to ${Screenshots.shortFolderLabel(dir.absolutePath)}.")
        if (Environment.isExternalStorageManager()) scan()
    }

    @Suppress("DEPRECATION")
    fun pickPrimaryRomFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        try {
            startActivityForResult(intent, REQUEST_PRIMARY_ROM_FOLDER)
        } catch (_: ActivityNotFoundException) {
            message("No folder picker is available on this device.")
        } catch (_: SecurityException) {
            message("Android blocked folder selection.")
        }
    }

    @Suppress("DEPRECATION")
    fun pickExtraRomFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        try {
            startActivityForResult(intent, REQUEST_EXTRA_ROM_FOLDER)
        } catch (_: ActivityNotFoundException) {
            message("No folder picker is available on this device.")
        } catch (_: SecurityException) {
            message("Android blocked folder selection.")
        }
    }

    fun openLibrarySetup() {
        val originToken = uiInteractionToken
        try {
            loader.execute {
                val detected = LibraryRoots.detectCandidates(LibraryRoots.storageVolumes(this))
                main.post {
                    if (isDestroyed() || !visible || uiInteractionToken != originToken) return@post
                    panels.librarySetup(detected)
                }
            }
        } catch (_: RejectedExecutionException) {}
    }

    fun setPrimaryRomFolder(path: String?) {
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            LibraryRoots.setPrimary(prefs, null)
            RomProvider.clearCache()
            pages.statusChanged(Page.LIBRARY)
            if (pages.showing) pages.refresh()
            message("Primary ROM folder reset to Auto.")
            if (Environment.isExternalStorageManager()) scan()
            return
        }
        val dir = File(trimmed)
        if (!dir.isDirectory) {
            message("Folder not found: $trimmed")
            return
        }
        LibraryRoots.setPrimary(prefs, dir.absolutePath)
        RomProvider.clearCache()
        LibraryRoots.markSetupSeen(prefs)
        pages.statusChanged(Page.LIBRARY)
        if (pages.showing) pages.refresh()
        message("Primary ROM folder: ${Screenshots.shortFolderLabel(dir.absolutePath)}")
        if (Environment.isExternalStorageManager()) scan()
    }

    fun addExtraRomFolder(path: String) {
        val dir = File(path.trim())
        if (!dir.isDirectory) {
            message("Folder not found: $path")
            return
        }
        if (LibraryRoots.addExtra(prefs, dir.absolutePath)) {
            RomProvider.clearCache()
            LibraryRoots.markSetupSeen(prefs)
            pages.statusChanged(Page.LIBRARY)
            if (pages.showing) pages.refresh()
            message("Added ROM folder: ${Screenshots.shortFolderLabel(dir.absolutePath)}")
            if (Environment.isExternalStorageManager()) scan()
        } else {
            message("That ROM folder is already added.")
        }
    }

    fun removeExtraRomFolder(path: String) {
        if (LibraryRoots.removeExtra(prefs, path)) {
            RomProvider.clearCache()
            pages.statusChanged(Page.LIBRARY)
            if (pages.showing) pages.refresh()
            message("Removed ROM folder.")
            if (Environment.isExternalStorageManager()) scan()
        }
    }

    private fun resolvePickedFolder(uri: Uri): File? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId =
            try {
                DocumentsContract.getTreeDocumentId(uri)
            } catch (_: IllegalArgumentException) {
                null
            }
        val volumes =
            getSystemService(StorageManager::class.java)
                ?.storageVolumes
                .orEmpty()
                .mapNotNull { volume ->
                    val uuid = volume.uuid
                    val dir = volume.directory
                    if (uuid != null && dir != null) uuid to dir else null
                }
                .toMap()
        return Screenshots.resolveTreeDocumentId(
            docId,
            volumes,
            Environment.getExternalStorageDirectory(),
        )
    }

    private fun applyScreenshotTreeUri(uri: Uri) {
        val resolved = resolvePickedFolder(uri)
        if (resolved != null) {
            setScreenshotFolder(resolved.absolutePath)
        } else {
            message("Could not resolve that folder. Enter its path manually.")
        }
    }

    private fun applyRomTreeUri(uri: Uri, extra: Boolean) {
        val resolved = resolvePickedFolder(uri)
        if (resolved != null) {
            if (extra) addExtraRomFolder(resolved.absolutePath)
            else setPrimaryRomFolder(resolved.absolutePath)
        } else {
            message("Could not resolve that folder.")
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = if (resultCode == RESULT_OK) data?.data else null
        if (uri == null) {
            if (requestCode == REQUEST_CUSTOM_COVER || requestCode == REQUEST_CUSTOM_HERO) {
                pendingArtKey = null
            }
            return
        }
        when (requestCode) {
            REQUEST_EXPORT_BACKUP -> writeBackup(uri)
            REQUEST_IMPORT_BACKUP -> readBackup(uri)
            REQUEST_WALLPAPER_LOWER -> importWallpaper(uri, CustomArt.WallpaperSlot.LOWER)
            REQUEST_WALLPAPER_UPPER -> importWallpaper(uri, CustomArt.WallpaperSlot.UPPER)
            REQUEST_CUSTOM_COVER -> {
                val key = pendingArtKey
                pendingArtKey = null
                if (key != null) importEntryArt(uri, key, CustomArt.Kind.COVER)
            }
            REQUEST_CUSTOM_HERO -> {
                val key = pendingArtKey
                pendingArtKey = null
                if (key != null) importEntryArt(uri, key, CustomArt.Kind.HERO)
            }
            REQUEST_SCREENSHOT_FOLDER -> applyScreenshotTreeUri(uri)
            REQUEST_PRIMARY_ROM_FOLDER -> applyRomTreeUri(uri, extra = false)
            REQUEST_EXTRA_ROM_FOLDER -> applyRomTreeUri(uri, extra = true)
        }
    }

    private fun writeBackup(uri: Uri) {
        ShelfStore.save(prefs, browser.shelf)
        val snapshot = HashMap(prefs.all)
        loader.execute {
            try {
                val bytes = LauncherBackup.encode(snapshot).toByteArray(StandardCharsets.UTF_8)
                if (bytes.size > MAX_BACKUP_BYTES) throw IOException("Backup file too large")
                val out =
                    contentResolver.openOutputStream(uri)
                        ?: throw IOException("Could not open destination file")
                out.use { it.write(bytes) }
                main.post {
                    if (!isDestroyed()) message("Backup exported.")
                }
            } catch (_: Exception) {
                main.post {
                    if (!isDestroyed()) message("Could not export backup.")
                }
            }
        }
    }

    private fun readBackup(uri: Uri) {
        loader.execute {
            try {
                val input =
                    contentResolver.openInputStream(uri)
                        ?: throw IOException("Could not open backup file")
                val bytes =
                    input.use { stream ->
                        val buffer = ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val read = stream.read(chunk)
                            if (read < 0) break
                            total += read
                            if (total > MAX_BACKUP_BYTES) throw IOException("Backup file too large")
                            buffer.write(chunk, 0, read)
                        }
                        buffer.toByteArray()
                    }
                val backup = LauncherBackup.decode(bytes.decodeToString(throwOnInvalidSequence = true))
                main.post {
                    if (isDestroyed()) return@post
                    backup.restore(prefs)
                    swapped = prefs.getBoolean("swap", false)
                    density = TileLayout.Density.read(prefs)
                    singleScreen = prefs.getBoolean("singleScreen", false)
                    swapAB = prefs.getBoolean("swapAB", false)
                    browser.sortOrder =
                        Browser.SortOrder.entries.firstOrNull {
                            it.name == prefs.getString("sortOrder", Browser.SortOrder.TITLE.name)
                        } ?: Browser.SortOrder.TITLE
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
                    browser.shelf = ShelfStore.read(prefs)
                    prepareUi()
                    if (visible) attach()
                    scan()
                    message("Backup imported.")
                }
            } catch (_: Exception) {
                main.post {
                    if (!isDestroyed()) message("Could not read backup file.")
                }
            }
        }
    }

    private fun night(): Boolean = appearance.night(resources.configuration.uiMode)

    private fun activeTheme(): Palette.Theme = if (night()) darkTheme else lightTheme

    private fun prepareUi() {
        if (::art.isInitialized) {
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
                !::palette.isInitialized ||
                palette.theme == activeTheme() ||
                panels.open()
        )
            return
        prepareUi()
        if (visible) {
            attach()
        }
    }

    override fun onConfigurationChanged(change: Configuration) {
        super.onConfigurationChanged(change)
        refreshAppearance()
        resizeIfNeeded()
    }

    private fun scheduleScan() {
        main.removeCallbacks(pendingScan)
        main.postDelayed(pendingScan, 300L)
    }

    private fun registerReceivers() {
        if (receiversRegistered) return
        val pkgFilter =
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
        val mediaFilter =
            IntentFilter().apply {
                addAction(Intent.ACTION_MEDIA_MOUNTED)
                addAction(Intent.ACTION_MEDIA_UNMOUNTED)
                addAction(Intent.ACTION_MEDIA_EJECT)
                addDataScheme("file")
            }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(packageReceiver, pkgFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(mediaReceiver, mediaFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION") registerReceiver(packageReceiver, pkgFilter)
            @Suppress("DEPRECATION") registerReceiver(mediaReceiver, mediaFilter)
        }
        receiversRegistered = true
    }

    private fun unregisterReceivers() {
        if (!receiversRegistered) return
        receiversRegistered = false
        try {
            unregisterReceiver(packageReceiver)
        } catch (_: IllegalArgumentException) {}
        try {
            unregisterReceiver(mediaReceiver)
        } catch (_: IllegalArgumentException) {}
    }

    internal fun onSessionRecorded(session: ActivityLog.Session) {
        if (reading) {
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
                if (browser.loaded()) browser.index[key] else null
            }
        if (recorded != null) {
            onSessionRecorded(recorded)
        }
    }

    override fun onStart() {
        super.onStart()
        launchingCompanion = false
        launching = false
        refreshAppearance()
        visible = true
        displays.registerDisplayListener(this, main)
        registerReceivers()
        connectivity.registerDefaultNetworkCallback(networkCallback, main)
        attach()
        tick.run()
        if (
            !browser.loaded() ||
                fileAccess != Environment.isExternalStorageManager() ||
                SystemClock.elapsedRealtime() - scannedAt > 300000
        ) {
            scan()
        } else {
            achievements.refresh(false)
        }
        ShizukuBridge.refreshStatusAsync(this, processWorker)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        gameTransition.cancel()
        val session = sessionTracker.active
        val returningKey = session?.key
        if (session?.paused == true && browser.loaded()) {
            val entry = browser.index[session.key]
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
        probeRunningGames()
        probeSystemGames()
    }

    override fun onPause() {
        resumed = false
        systemProbeGeneration++
        hero?.pauseEffects()
        singleAmbient?.setActive(false)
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

    fun scan() {
        if (reading) {
            rescanPending = true
            return
        }
        reading = true
        pages.statusChanged(Page.LIBRARY)
        rescanPending = false
        fileAccess = Environment.isExternalStorageManager()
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
                pages.statusChanged(Page.LIBRARY)
                if (library == null) {
                    message("Could not scan library.")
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
                val firstTray = !browser.shelf.rows.containsKey(Shelf.TRAY)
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
                    openLibrarySetup()
                } else if (library.warnings.isNotEmpty()) {
                    message(library.warnings[0])
                }
                achievements.refresh(false)
                probeSystemGames()
                if (rescanPending) scan()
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
            setContentView(controls)
        } else {
            singleAmbient?.setActive(false)
            singleAmbient = null
        }
        val attachedDisplay = second?.display
        attachedSecondaryId = attachedDisplay?.displayId ?: Display.INVALID_DISPLAY
        attachedSecondaryWidth = attachedDisplay?.mode?.physicalWidth ?: 0
        attachedSecondaryHeight = attachedDisplay?.mode?.physicalHeight ?: 0
        immersive(window)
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
        visible = false
        remember()
        main.removeCallbacks(tick)
        main.removeCallbacks(warmFolder)
        main.removeCallbacks(displaySync)
        main.removeCallbacks(pendingScan)
        displays.unregisterDisplayListener(this)
        connectivity.unregisterNetworkCallback(networkCallback)
        unregisterReceivers()
        second?.dismiss()
        second = null
        attachedSecondaryId = Display.INVALID_DISPLAY
        attachedSecondaryWidth = 0
        attachedSecondaryHeight = 0
        art.stopHome(companion != null || launchingCompanion)
        companion?.let { art.loadCompanion(it.item, browser.tray) }
        super.onStop()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::art.isInitialized) return
        if (!visible && level >= TRIM_MEMORY_BACKGROUND) {
            art.stopHome(companion != null || launchingCompanion)
        } else if (visible && level >= TRIM_MEMORY_RUNNING_LOW) {
            art.trimVisible()
        }
    }

    override fun onDestroy() {
        ShizukuBridge.removeListener(shizukuListener)
        if (::panels.isInitialized) panels.dismiss()
        unregisterReceivers()
        if (!isChangingConfigurations()) {
            GameCompanion.close(this)
        } else {
            GameCompanion.detachForRecreation(this)
        }
        main.removeCallbacksAndMessages(null)
        updateGeneration++
        updateWorker.shutdownNow()
        processWorker.shutdownNow()
        loader.shutdown()
        achievements.close()
        if (::scraper.isInitialized) scraper.close()
        art.close()
        heroRenderer.shutdown()
        super.onDestroy()
    }

    fun swap() {
        if (!hasSecondDisplay()) return
        tool = -1
        swapped = !swapped
        prefs.edit().putBoolean("swap", swapped).apply()
        attach()
    }

    private fun updateStatus() {
        val now = Date()
        clock = android.text.format.DateFormat.getTimeFormat(this).format(now)
        val pattern =
            android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEMMMd")
        date = android.text.format.DateFormat.format(pattern, now).toString()
        battery =
            maxOf(
                0,
                getSystemService(BatteryManager::class.java)
                    .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            )
        // Seed the first frame and refresh signal readings on devices that coalesce changes.
        defaultNetwork = connectivity.activeNetwork
        networkStatus = NetworkStatus.from(connectivity.getNetworkCapabilities(defaultNetwork))
    }

    private fun setConnection(status: NetworkStatus) {
        if (networkStatus == status) return
        networkStatus = status
        redrawStatus()
    }

    private fun redrawStatus() {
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
            subtitle = item.count.toString() + if (item.count == 1) " title" else " titles"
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
        tool = -1
        emptyTrayFocused = false
        browser.quick = index
        changed()
    }

    fun saveTray() {
        browser.refreshTray()
        if (browser.tray.isNotEmpty()) emptyTrayFocused = false
        ShelfStore.save(prefs, browser.shelf)
        changed()
    }

    fun shiftTray(delta: Int) {
        val previous = browser.quick
        val next = Math.floorMod(previous + delta, browser.tray.size)
        Collections.swap(browser.tray, previous, next)
        browser.quick = next
        browser.shelf.reorder(Shelf.TRAY, browser.tray)
        saveTray()
    }

    internal fun leaveGrid() {
        emptyTrayFocused = false
        grid.cancelGesture()
        hero?.selectionChanged()
        if (tool >= 0) toolbar(-1)
    }

    fun controlsChanged() {
        if (!visible) return
        if (panels.open()) grid.cancelGesture()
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
    }

    fun toolbar(index: Int) {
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
            1 -> tab(Browser.FAVORITES)
            2 -> tab(Browser.RECENT)
            3 -> tab(Browser.ALL)
            4 -> panels.search()
            5 -> tab(Browser.APPS)
            6 -> setDensity(density.next(), announce = true)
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
        browser.finishMove(commit)
        if (commit) {
            ShelfStore.save(prefs, browser.shelf)
        }
        changed()
    }

    fun pick(index: Int) {
        if (browser.inTray() || tool >= 0 || emptyTrayFocused) {
            emptyTrayFocused = false
            browser.go(index)
            focusTray(-1)
            return
        }
        if (index < 0 || index >= browser.items.size) return
        if (browser.moving()) {
            browser.go(index)
            drop(true)
        } else if (browser.cursor == index) {
            launch()
        } else {
            browser.go(index)
            changed()
        }
    }

    fun page(direction: Int) {
        bumpUiInteraction()
        if (emptyTrayFocused) {
            emptyTrayFocused = false
            changed()
        }
        if (browser.inTray()) {
            focusTray(-1)
        }
        if (tool >= 0) {
            toolbar(-1)
        }
        if (browser.pages() == 1) return
        browser.page(direction)
        changed()
    }

    fun move(delta: Int) {
        bumpUiInteraction()
        if (emptyTrayFocused) {
            if (delta < -1) {
                emptyTrayFocused = false
                changed()
            }
            return
        }
        if (browser.inTray()) {
            if (delta < -1) {
                focusTray(-1)
            } else if (abs(delta) == 1) {
                focusTray(Math.floorMod(browser.quick + delta, browser.tray.size))
            }
            return
        }
        if (tool >= 0) {
            if (delta > 1) {
                toolbar(-1)
            } else if (abs(delta) == 1) {
                toolbar(Math.floorMod(tool + delta, 7))
            }
            return
        }
        if (delta < -1 && browser.cursor - browser.start() < browser.columns && !browser.moving()) {
            toolbar(grid.nearestTool())
            return
        }
        if (delta > 1 && browser.bottomRow() && !browser.moving()) {
            if (browser.tray.isNotEmpty()) {
                focusTray(grid.nearestShortcut())
                return
            } else if (browser.selected() != null) {
                tool = -1
                emptyTrayFocused = true
                changed()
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
        }
    }

    fun back() {
        if (pages.showing) {
            pages.back()
            return
        }
        if (emptyTrayFocused) {
            emptyTrayFocused = false
            changed()
            return
        }
        if (browser.inTray()) {
            focusTray(-1)
            return
        }
        if (tool >= 0) {
            toolbar(-1)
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
        } else if (!isTaskRoot() || !isHome()) {
            finish()
        }
    }

    private fun isHome(): Boolean =
        getSystemService(android.app.role.RoleManager::class.java)
            .isRoleHeld(android.app.role.RoleManager.ROLE_HOME)

    fun toggleLogo() {
        val item = browser.highlighted()
        val hasHero =
            item != null &&
                (item.hero != null || art.current?.takeIf { it.item === item }?.backdrop != null)
        if (item == null || !hasHero || item.logo == null) return
        item.hideLogo = !item.hideLogo
        prefs.edit().putBoolean("hideLogo/" + item.key, item.hideLogo).apply()
        if (reading) {
            pendingEdits.add(item.key)
        }
        art.forget(item, includeTile = false)
        changed()
        message(if (item.hideLogo) "Logo hidden for this game" else "Logo restored")
    }

    fun star(target: Entry) {
        val item = browser.index[target.key]
        if (item == null || item.folder()) return
        Library.setFavorite(item, prefs, !item.favorite)
        browser.refreshFoldersFor(item)
        if (reading) {
            pendingEdits.add(item.key)
        }
        browser.refreshCollection(Browser.FAVORITES)
        changed()
        companion?.refreshLibrary()
    }

    private fun failLaunch(errorMessage: String) {
        gameTransition.cancel()
        launchingCompanion = false
        sessionTracker.cancel()
        GameCompanion.close(this)
        message(errorMessage)
    }

    fun launch() {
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
        if (browser.items.isEmpty() && !browser.inTray()) {
            pages.menu()
            return
        }
        val item = browser.highlighted()
        if (item == null) return
        if (item.folder()) {
            tab(item.key)
            return
        }
        val suspended = nowPlaying.findByKey(item.key)
        if (suspended != null) {
            resumeSuspended(suspended)
            return
        }
        launchFresh(item)
    }

    fun launchFresh(item: Entry) {
        if (item.folder() || launching) return
        launching = true
        gameTransition.launch(this, grid, hero, item)
        val autoClose = item.rom != null && NowPlaying.autoClosePrevious(prefs)
        val closeCompanions = NowPlaying.closeCompanionOnQuit(prefs)
        // Serialize launches with kills/probes on processWorker so an in-flight kill never races a new launch.
        try {
            processWorker.execute {
                val resolved =
                    try {
                        Result.success(Players.intent(this, item, prefs))
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                val targetPkg = resolved.getOrNull()?.component?.packageName
                if (
                    autoClose &&
                        targetPkg != null &&
                        ShizukuBridge.defaultBackend.isReady()
                ) {
                    val previous = nowPlaying.previousGamesToAutoClose(targetPkg)
                    val remaining = nowPlaying.sessions().toMutableList()
                    for (old in previous) {
                        val surviving = remaining.filter { it.entryKey != old.entryKey }
                        val result =
                            ShizukuBridge.quitSession(
                                session = old,
                                closeCompanionOnQuit = closeCompanions,
                                otherSessions = surviving,
                                protectedPackages = listOf(targetPkg),
                            )
                        if (result.usedEnhancedAccess && result.stoppedGame) {
                            nowPlaying.removeIfGeneration(old.entryKey, old.generation)
                            remaining.removeAll { it.entryKey == old.entryKey }
                        }
                    }
                }
                val done = CountDownLatch(1)
                val posted =
                    main.post {
                        try {
                            launching = false
                            if (!isDestroyed() && visible) {
                                launchResolved(item, resolved, freshStart = true)
                            }
                        } finally {
                            done.countDown()
                        }
                    }
                if (posted) {
                    try {
                        done.await(5, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                } else {
                    launching = false
                }
            }
        } catch (_: RejectedExecutionException) {
            gameTransition.cancel()
            launching = false
        }
    }

    fun resumeSuspended(session: SuspendedGame) {
        if (launching) return
        launching = true
        gameTransition.launch(this, grid, hero, browser.index[session.entryKey])
        try {
            processWorker.execute {
                val alive =
                    if (ShizukuBridge.defaultBackend.isReady()) {
                        ShizukuBridge.queryRunningPackages(listOf(session.packageName))
                    } else {
                        null
                    }
                val confirmedDead = alive != null && session.packageName !in alive
                val resumeIntent =
                    if (!confirmedDead) NowPlaying.buildResumeIntent(this, session) else null
                val done = CountDownLatch(1)
                val posted =
                    main.post {
                        try {
                            launching = false
                            if (isDestroyed() || !visible) return@post
                            val liveEntry =
                                if (browser.loaded()) browser.index[session.entryKey] else null
                            if (confirmedDead || resumeIntent == null) {
                                gameTransition.cancel()
                                nowPlaying.removeIfGeneration(session.entryKey, session.generation)
                                changed()
                                if (pages.showing) pages.refresh()
                                if (liveEntry != null) {
                                    message("Relaunching ${session.title}…")
                                    launchFresh(liveEntry)
                                } else {
                                    message("${session.title} is no longer running.")
                                }
                                return@post
                            }
                            startResumedActivity(session, liveEntry, resumeIntent)
                        } finally {
                            done.countDown()
                        }
                    }
                if (posted) {
                    try {
                        done.await(5, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                } else {
                    launching = false
                }
            }
        } catch (_: RejectedExecutionException) {
            gameTransition.cancel()
            launching = false
        }
    }

    private fun handleFailedResume(session: SuspendedGame, liveEntry: Entry?) {
        gameTransition.cancel()
        nowPlaying.removeIfGeneration(session.entryKey, session.generation)
        if (launchingCompanion) {
            launchingCompanion = false
            GameCompanion.close(this)
        }
        changed()
        if (pages.showing) pages.refresh()
        if (liveEntry != null) {
            message("Relaunching ${session.title}…")
            launchFresh(liveEntry)
        } else {
            failLaunch("Could not resume ${session.title}.")
        }
    }

    private fun startResumedActivity(
        session: SuspendedGame,
        liveEntry: Entry?,
        resumeIntent: Intent,
    ) {
        try {
            val second = second
            val nowUptime = SystemClock.uptimeMillis()
            val nowWall = System.currentTimeMillis()
            val useCompanion =
                liveEntry != null &&
                    second != null &&
                    prefs.getBoolean("companion", true) &&
                    !PlaySession.usesBothScreens(liveEntry, prefs)
            val trackerId =
                if (liveEntry != null) {
                    sessionTracker.begin(liveEntry, nowUptime, nowWall, useCompanion)
                } else {
                    0L
                }
            if (useCompanion) {
                val companionEntry = requireNotNull(liveEntry)
                launchingCompanion = true
                val started =
                    GameCompanion.start(
                        this,
                        companionEntry,
                        session.packageName,
                        second.display,
                        nowUptime,
                        trackerId,
                    )
                if (!started) {
                    launchingCompanion = false
                    sessionTracker.setCompanionManaged(trackerId, false)
                }
            }
            remember()
            hero?.pauseEffects()
            singleAmbient?.setActive(false)
            nowPlaying.markSuspended(session.entryKey, nowWall)
            if (session.external && session.taskId > 0 && ShizukuBridge.isReadyCached()) {
                val sourceDir = applicationInfo.sourceDir
                try {
                    processWorker.execute {
                        val focused =
                            ShizukuBridge.focusTask(session.taskId, sourceDir, session.packageName)
                        if (!focused) {
                            main.post {
                                if (!isDestroyed()) startResumeIntent(session, liveEntry, resumeIntent)
                            }
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    startResumeIntent(session, liveEntry, resumeIntent)
                }
                return
            }
            startResumeIntent(session, liveEntry, resumeIntent)
        } catch (_: ActivityNotFoundException) {
            handleFailedResume(session, liveEntry)
        } catch (_: SecurityException) {
            handleFailedResume(session, liveEntry)
        }
    }

    private fun startResumeIntent(
        session: SuspendedGame,
        liveEntry: Entry?,
        resumeIntent: Intent,
    ) {
        try {
            val displayId =
                if (session.external && session.displayId >= 0) {
                    val manager = getSystemService(DisplayManager::class.java)
                    if (manager?.getDisplay(session.displayId) != null) session.displayId
                    else Display.DEFAULT_DISPLAY
                } else {
                    Display.DEFAULT_DISPLAY
                }
            val options = GameTransition.options(this, session.isRom, displayId)
            startActivity(resumeIntent, options.toBundle())
            nowPlaying.markSuspended(session.entryKey, System.currentTimeMillis())
        } catch (_: ActivityNotFoundException) {
            handleFailedResume(session, liveEntry)
        } catch (_: SecurityException) {
            handleFailedResume(session, liveEntry)
        }
    }

    fun quickKill(session: SuspendedGame, onComplete: (() -> Unit)? = null) {
        systemProbeGeneration++
        if (!ShizukuBridge.isReadyCached()) {
            panels.closeGameFallback(session)
            return
        }
        val originToken = uiInteractionToken
        val originPages = pages.showing
        val closeCompanions = NowPlaying.closeCompanionOnQuit(prefs)
        try {
            processWorker.execute {
                val live = nowPlaying.findByKey(session.entryKey)
                if (live == null || live.generation != session.generation) {
                    return@execute
                }
                val others = nowPlaying.sessions().filter { it.entryKey != live.entryKey }
                val result = ShizukuBridge.quitSession(live, closeCompanions, others)
                if (result.usedEnhancedAccess && result.stoppedGame) {
                    nowPlaying.removeIfGeneration(live.entryKey, live.generation)
                }
                main.post {
                    if (isDestroyed()) return@post
                    if (visible) {
                        changed()
                        if (pages.showing) pages.refresh()
                    }
                    val sameContext =
                        visible &&
                            !panels.open() &&
                            uiInteractionToken == originToken &&
                            pages.showing == originPages
                    if (!result.usedEnhancedAccess) {
                        if (sameContext) {
                            panels.closeGameFallback(live)
                        } else {
                            message("Enhanced access is unavailable.")
                        }
                        return@post
                    }
                    val summary =
                        when {
                            !result.stoppedGame -> "Could not close ${live.title}"
                            result.stoppedCompanions == 1 ->
                                "Closed ${live.title} and 1 companion app"
                            result.stoppedCompanions > 1 ->
                                "Closed ${live.title} and ${result.stoppedCompanions} companion apps"
                            else -> "Closed ${live.title}"
                        }
                    message(summary)
                    if (result.stoppedGame && sameContext) {
                        onComplete?.invoke()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {}
    }

    fun quickKillAll(snapshot: List<SuspendedGame>, enhanced: Boolean) {
        systemProbeGeneration++
        if (snapshot.isEmpty()) return
        if (!enhanced) {
            for (session in snapshot) {
                nowPlaying.removeIfGeneration(session.entryKey, session.generation)
            }
            if (visible) {
                changed()
                if (pages.showing) pages.refresh()
            }
            message("Cleared Now Playing")
            return
        }
        val closeCompanions = NowPlaying.closeCompanionOnQuit(prefs)
        try {
            processWorker.execute {
                if (!ShizukuBridge.defaultBackend.isReady()) {
                    main.post {
                        if (!isDestroyed()) message("Enhanced access is unavailable.")
                    }
                    return@execute
                }
                val (closedGames, closedCompanions, failedGames) =
                    nowPlaying.closeAll(snapshot, closeCompanions) { ShizukuBridge.forceStopPackage(it) }
                main.post {
                    if (isDestroyed()) return@post
                    if (visible) {
                        changed()
                        if (pages.showing) pages.refresh()
                    }
                    val gameWord = if (closedGames == 1) "game" else "games"
                    val extra =
                        when (closedCompanions) {
                            0 -> ""
                            1 -> " and 1 companion app"
                            else -> " and $closedCompanions companion apps"
                        }
                    val msg =
                        when {
                            closedGames > 0 && failedGames > 0 ->
                                "Closed $closedGames $gameWord$extra ($failedGames failed)"
                            closedGames > 0 -> "Closed $closedGames $gameWord$extra"
                            failedGames > 0 -> "Could not close running games"
                            else -> "No matching sessions to close"
                        }
                    message(msg)
                }
            }
        } catch (_: RejectedExecutionException) {}
    }

    fun dismissSuspended(entryKey: String) {
        systemProbeGeneration++
        val removed = nowPlaying.dismiss(entryKey, SystemClock.elapsedRealtime()) ?: return
        if (visible) {
            changed()
            if (pages.showing) pages.refresh()
        }
        message("Dismissed ${removed.title}")
    }

    fun probeRunningGames() {
        if (!ShizukuBridge.isReadyCached() || nowPlaying.isEmpty()) return
        if (!probeQueued.compareAndSet(false, true)) return
        try {
            processWorker.execute {
                try {
                    val snapshot = nowPlaying.captureProbeSnapshot()
                    if (snapshot.packages.isEmpty()) return@execute
                    val alive = ShizukuBridge.queryRunningPackages(snapshot.packages) ?: return@execute
                    val pruned = nowPlaying.pruneDead(alive, snapshot.generations)
                    if (pruned.isNotEmpty()) {
                        main.post {
                            if (!isDestroyed() && visible) {
                                changed()
                                panels.sessionsChanged()
                                if (pages.showing) pages.refresh()
                            }
                        }
                    }
                } finally {
                    probeQueued.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            probeQueued.set(false)
        }
    }

    private data class ResolvedExternalTask(
        val task: SystemTracking.TaskSnapshot,
        val entryKey: String,
        val title: String,
        val systemLabel: String,
        val playerName: String,
        val exact: Boolean,
    )

    fun probeSystemGames() {
        if (!ShizukuBridge.isReadyCached() || !browser.loaded()) return
        systemProbeGeneration++
        if (!systemProbeGate.tryStart()) return
        startSystemProbe()
    }

    private fun startSystemProbe() {
        val generation = systemProbeGeneration
        val library = browser.library
        val tracked = nowPlaying.sessions()
        val sourceDir = applicationInfo.sourceDir
        try {
            processWorker.execute {
                try {
                    val snapshot = ShizukuBridge.queryTaskSnapshot(sourceDir) ?: return@execute
                    val resolved = resolveExternalTasks(snapshot, library)
                    val missing = snapshot.missingExternal(tracked)
                    if (resolved.isEmpty() && missing.isEmpty()) return@execute
                    main.post {
                        if (generation != systemProbeGeneration) return@post
                        if (isDestroyed() || !visible || !resumed || launching) return@post
                        if (!browser.loaded() || browser.library !== library) return@post
                        adoptExternalTasks(resolved)
                        if (missing.isNotEmpty()) {
                            main.postDelayed({ confirmMissingTasks(generation, missing) }, 750L)
                        }
                    }
                } finally {
                    val retry = systemProbeGate.finish()
                    if (retry) {
                        main.post {
                            if (isDestroyed() || !ShizukuBridge.isReadyCached() || !browser.loaded()) {
                                systemProbeGate.cancel()
                                return@post
                            }
                            systemProbeGate.clearPending()
                            systemProbeGeneration++
                            startSystemProbe()
                        }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            systemProbeGate.cancel()
        }
    }

    private fun confirmMissingTasks(generation: Long, missing: List<SuspendedGame>) {
        fun valid() = generation == systemProbeGeneration && !isDestroyed() && resumed && !launching
        if (!valid()) return
        val sourceDir = applicationInfo.sourceDir
        processWorker.execute {
            val snapshot = ShizukuBridge.queryTaskSnapshot(sourceDir) ?: return@execute
            val gone = snapshot.missingExternal(missing)
            main.post {
                if (!valid()) return@post
                var removed = false
                for (session in gone) {
                    if (nowPlaying.removeIfGeneration(session.entryKey, session.generation) != null) {
                        removed = true
                    }
                }
                if (removed) {
                    changed()
                    panels.sessionsChanged()
                    if (pages.showing) pages.refresh()
                }
            }
        }
    }

    private fun resolveExternalTasks(
        snapshot: SystemTracking.Snapshot,
        library: Library,
    ): List<ResolvedExternalTask> {
        val eligible =
            snapshot.tasks
                .asSequence()
                .filter { it.packageName != NowPlaying.SELF_PACKAGE }
                .filter { SystemTracking.isRecentTask(it, snapshot.elapsedRealtimeMs) }
                .sortedWith(
                    compareByDescending<SystemTracking.TaskSnapshot> { it.focused }
                        .thenByDescending { it.visible }
                        .thenByDescending { it.lastActiveMs }
                )
                .toList()
        if (eligible.isEmpty()) return emptyList()
        val taskPackages = eligible.mapTo(HashSet()) { it.packageName }
        val alive = ShizukuBridge.queryRunningPackages(taskPackages) ?: return emptyList()
        val candidatesByPackage = buildExternalCandidates(library, taskPackages)
        val tasksByPackage = LinkedHashMap<String, MutableList<SystemTracking.TaskSnapshot>>()
        for (task in eligible) {
            if (task.packageName !in alive) continue
            tasksByPackage.getOrPut(task.packageName) { ArrayList() }.add(task)
        }
        val labels = HashMap<String, String>()
        val out = ArrayList<ResolvedExternalTask>()
        for ((pkg, tasks) in tasksByPackage) {
            val candidates = candidatesByPackage[pkg].orEmpty()
            val appEntry = library.apps.firstOrNull { it.app?.packageName == pkg }
            if (candidates.isEmpty() && pkg !in library.supportedGamePackages) continue
            val best = SystemTracking.findBestMatch(tasks, candidates)
            val task = best?.first ?: tasks.first()
            val matched = best?.second
            val label = labels.getOrPut(pkg) { applicationLabel(pkg) }
            if (matched != null) {
                out.add(
                    ResolvedExternalTask(
                        task = task,
                        entryKey = matched.entryKey,
                        title = matched.title,
                        systemLabel = matched.systemLabel,
                        playerName = label,
                        exact = true,
                    )
                )
                continue
            }
            val systemLabels = candidates.map { it.systemLabel }.filter { it.isNotBlank() }.distinct()
            val systemLabel = if (systemLabels.size == 1) systemLabels[0] else ""
            val topClass = task.topComponent.substringAfter('/', "").ifBlank { "activity" }
            out.add(
                ResolvedExternalTask(
                    task = task,
                    entryKey = appEntry?.key ?: ("app:" + pkg + "/" + topClass),
                    title = appEntry?.title?.ifBlank { null } ?: label.ifBlank { pkg },
                    systemLabel = systemLabel,
                    playerName = label.ifBlank { pkg },
                    exact = false,
                )
            )
        }
        return out
    }

    private fun buildExternalCandidates(
        library: Library,
        packages: Set<String>,
    ): Map<String, List<SystemTracking.GameCandidate>> {
        if (packages.isEmpty()) return emptyMap()
        val out = HashMap<String, MutableList<SystemTracking.GameCandidate>>()
        val systemPackages = HashMap<String, Set<String>>()
        for (game in library.games) {
            val system = game.system ?: continue
            val supported =
                systemPackages.getOrPut(system.folder) { Players.packagesForSystem(system) }
            if (supported.isEmpty()) continue
            for (pkg in packages) {
                if (pkg !in supported) continue
                out.getOrPut(pkg) { ArrayList() }.add(
                    SystemTracking.GameCandidate(
                        entryKey = game.key,
                        title = game.title,
                        romName = game.rom?.name.orEmpty(),
                        romPath = game.rom?.absolutePath.orEmpty(),
                        systemLabel = system.label,
                    )
                )
            }
        }
        return out
    }

    private fun applicationLabel(packageName: String): String =
        try {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString().trim().take(80)
        } catch (_: Exception) {
            ""
        }

    private fun adoptExternalTasks(resolved: List<ResolvedExternalTask>) {
        val now = System.currentTimeMillis()
        var changedAny = false
        // Resolved tasks are ordered most-important first; record least-important first so the
        // most recently focused game ends up at the top of Now playing.
        for (item in resolved.asReversed()) {
            val task = item.task
            val pkg = task.packageName
            val recorded =
                nowPlaying.adoptExternal(
                    NowPlaying.ExternalAdoption(
                        entryKey = item.entryKey,
                        title = item.title,
                        systemLabel = item.systemLabel,
                        packageName = pkg,
                        componentName = task.topComponent.ifBlank { task.baseComponent },
                        playerName = item.playerName,
                        exact = item.exact,
                        taskId = task.taskId,
                        displayId = task.displayId,
                        taskLastActiveMs = task.lastActiveMs,
                        nowWallMs = now,
                    )
                )
            if (recorded != null) {
                changedAny = true
                Log.i("KiraKira-Session", "Adopted external game: ${item.title} (${pkg})")
            }
        }
        if (changedAny) {
            changed()
            panels.sessionsChanged()
            if (pages.showing) pages.refresh()
        }
    }

    fun refreshShizukuStatus(onComplete: (() -> Unit)? = null) {
        ShizukuBridge.refreshStatusAsync(this, processWorker, onComplete)
    }

    fun openAppSettingsForPackage(packageName: String) {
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

    fun openShizukuManager() {
        val launch =
            try {
                packageManager.getLaunchIntentForPackage(ShizukuBridge.MANAGER_PACKAGE)
            } catch (_: Exception) {
                null
            }
        if (launch == null) {
            message("Install Shizuku to enable Enhanced access.")
            return
        }
        try {
            startActivity(launch)
        } catch (_: ActivityNotFoundException) {
            message("Could not open Shizuku.")
        } catch (_: SecurityException) {
            message("Android blocked opening Shizuku.")
        }
    }

    fun requestShizukuPermission() {
        if (!ShizukuBridge.pingBinder()) {
            openShizukuManager()
            return
        }
        if (ShizukuBridge.hasPermission()) {
            message("Enhanced access is already connected.")
            pages.statusChanged(Page.SYSTEM)
            if (pages.showing) pages.refresh()
            return
        }
        if (!ShizukuBridge.requestPermission()) {
            message("Could not request Shizuku permission. Open Shizuku to check its status.")
        }
    }

    private fun launchResolved(item: Entry, resolved: Result<Intent>, freshStart: Boolean = false) {
        try {
            val intent = resolved.getOrThrow()
            val component =
                intent.component
                    ?: throw IllegalArgumentException("Could not resolve launch component")
            val second = second
            val player = component.packageName
            val playerLabel =
                if (item.app == null) Players.playerName(this, item, prefs) else item.title
            val nowUptime = SystemClock.uptimeMillis()
            val nowWall = System.currentTimeMillis()
            val useCompanion =
                second != null &&
                    prefs.getBoolean("companion", true) &&
                    !PlaySession.usesBothScreens(item, prefs)
            val trackerId = sessionTracker.begin(item, nowUptime, nowWall, useCompanion)
            if (useCompanion) {
                launchingCompanion = true
                val started =
                    GameCompanion.start(this, item, player, second.display, nowUptime, trackerId)
                if (!started) {
                    launchingCompanion = false
                    sessionTracker.setCompanionManaged(trackerId, false)
                }
            }
            remember()
            hero?.pauseEffects()
            singleAmbient?.setActive(false)
            val options = GameTransition.options(this, item.rom != null, Display.DEFAULT_DISPLAY)
            startActivity(intent, options.toBundle())
            nowPlaying.recordLaunch(
                entryKey = item.key,
                title = item.title,
                systemLabel = item.system?.label.orEmpty(),
                packageName = player,
                componentName = component.flattenToString(),
                playerName = playerLabel,
                nowWallMs = nowWall,
                usesCompanion = useCompanion,
                isRom = item.rom != null,
                freshStart = freshStart,
            )
            if (item.rom != null) {
                item.lastPlayed = System.currentTimeMillis()
                browser.refreshFoldersFor(item)
                if (browser.tab == Browser.RECENT) {
                    browser.refreshCollection(Browser.RECENT)
                    changed()
                } else if (browser.overview()) {
                    changed()
                }
                prefs.edit().putLong("play/" + item.key, item.lastPlayed).apply()
                if (reading) {
                    pendingEdits.add(item.key)
                }
            }
        } catch (e: IOException) {
            failLaunch(e.message ?: "Could not open this game")
        } catch (e: IllegalArgumentException) {
            failLaunch(e.message ?: "Could not open this game")
        } catch (_: ActivityNotFoundException) {
            failLaunch(
                "Could not start " +
                    (if (item.app == null) Players.playerName(this, item, prefs)
                    else item.title) +
                    ". Check the app and folder permissions."
            )
        } catch (_: SecurityException) {
            failLaunch(
                "Could not start " +
                    (if (item.app == null) Players.playerName(this, item, prefs)
                    else item.title) +
                    ". Check the app and folder permissions."
            )
        }
    }

    fun details() {
        if (tool >= 0) {
            toolbar(-1)
        }
        val item = browser.highlighted()
        if (item == null) return
        if (browser.moving()) return
        if (item.rom != null) {
            panels.details(item)
        } else if (item.app != null) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + item.app.packageName),
                    )
                )
            } catch (_: ActivityNotFoundException) {
                openFallbackSettings("Could not open app settings.")
            } catch (_: SecurityException) {
                openFallbackSettings("Android blocked access to app settings.")
            }
        } else {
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
        val item = browser.index[target.key] ?: target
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
        if (!target.originalsCaptured) {
            target.captureOriginalArtwork()
        }
        var artChanged = false
        if (
            result.coverUpdated &&
                (target.originalCover == null || scraper.store.isScrapedFile(target.originalCover))
        ) {
            target.originalCover = result.cover
            artChanged = true
        }
        if (
            result.heroUpdated &&
                (target.originalHero == null || scraper.store.isScrapedFile(target.originalHero))
        ) {
            target.originalHero = result.hero
            artChanged = true
        }
        if (artChanged) {
            CustomArt.apply(target, prefs, customDir)
        }
        if (
            result.logoUpdated &&
                (target.logo == null || scraper.store.isScrapedFile(target.logo))
        ) {
            target.logo = result.logo
        }
        if (result.metadataUpdated) target.mergeMetadata(result.metadata)
    }

    private fun applyScrapeResult(
        entry: Entry,
        result: Scraper.GameScrapeResult,
        showFeedback: Boolean,
    ) {
        val customDir = CustomArt.dir(this)
        val live = browser.index[entry.key] ?: entry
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
                        "Updated artwork and metadata for ${entry.title}"
                    result.anyArtworkUpdated -> "Updated artwork for ${entry.title}"
                    result.metadataUpdated -> "Updated metadata for ${entry.title}"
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

    fun message(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KEYCODE_VOLUME_UP || code == KEYCODE_VOLUME_DOWN || code == KEYCODE_VOLUME_MUTE)
            return super.dispatchKeyEvent(event)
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
        if (pages.showing) {
            return pages.key(code) || super.dispatchKeyEvent(event)
        }
        when {
            code == KEYCODE_DPAD_LEFT -> move(-1)
            code == KEYCODE_DPAD_RIGHT -> move(1)
            code == KEYCODE_DPAD_UP -> move(-grid.navColumns())
            code == KEYCODE_DPAD_DOWN -> move(grid.navColumns())
            isConfirm(code) -> launch()
            isCancel(code) -> back()
            code == KEYCODE_BUTTON_L1 -> page(-1)
            code == KEYCODE_BUTTON_R1 -> page(1)
            code == KEYCODE_BUTTON_L2 || code == KEYCODE_BUTTON_R2 ->
                pad.digitalTrigger(event, ::page)
            code == KEYCODE_BUTTON_X -> {
                if (tool < 0) {
                    details()
                }
            }
            code == KEYCODE_BUTTON_Y -> panels.organize()
            code == KEYCODE_BUTTON_START || code == KEYCODE_MENU -> pages.menu()
            code == KEYCODE_BUTTON_SELECT -> if (hasSecondDisplay()) swap()
            code == KEYCODE_BUTTON_THUMBL -> tab(Browser.APPS)
            code == KEYCODE_BUTTON_THUMBR || code == KEYCODE_SEARCH ->
                if (!browser.moving()) panels.search()
            else -> {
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
        }
        pad.motion(event)
        return true
    }

    companion object {
        private const val STATE_TAB = "home.tab"
        private const val STATE_FOCUS = "home.focus"
        private const val STATE_QUERY = "home.query"
        private const val STATE_PENDING_ART_KEY = "home.pendingArtKey"
        private const val STATE_SESSION_KEY = "home.session.key"
        private const val STATE_SESSION_TITLE = "home.session.title"
        private const val STATE_SESSION_SYSTEM = "home.session.system"
        private const val STATE_SESSION_UPTIME = "home.session.uptime"
        private const val STATE_SESSION_WALL = "home.session.wall"
        private const val STATE_SESSION_FLUSHED = "home.session.flushed"
        private const val REQUEST_EXPORT_BACKUP = 1001
        private const val REQUEST_IMPORT_BACKUP = 1002
        private const val REQUEST_SCREENSHOT_FOLDER = 1003
        private const val REQUEST_WALLPAPER_LOWER = 1004
        private const val REQUEST_WALLPAPER_UPPER = 1005
        private const val REQUEST_CUSTOM_COVER = 1006
        private const val REQUEST_CUSTOM_HERO = 1007
        private const val REQUEST_PRIMARY_ROM_FOLDER = 1008
        private const val REQUEST_EXTRA_ROM_FOLDER = 1009
        private const val MAX_BACKUP_BYTES = 8 * 1024 * 1024

        internal fun isExcludedBackupPref(key: String): Boolean = LauncherBackup.excludes(key)

        @Suppress("DEPRECATION")
        fun immersive(w: Window) {
            if (Build.VERSION.SDK_INT < 35) {
                w.setDecorFitsSystemWindows(false)
            }
            val controller = w.decorView.windowInsetsController
            if (controller != null) {
                controller.setSystemBarsBehavior(
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                )
                controller.hide(WindowInsets.Type.systemBars())
            }
        }
    }
}
