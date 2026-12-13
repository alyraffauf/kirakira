package town.aly.kirakira

import android.app.*
import android.content.*
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.net.*
import android.os.*
import android.provider.Settings
import android.view.*
import android.view.KeyEvent.*
import android.widget.Toast
import java.util.*
import java.util.concurrent.*
import kotlin.math.abs
import town.aly.kirakira.Companion as GameCompanion

class Home : Activity(), DisplayManager.DisplayListener {
    val browser = Browser()
    val loader: ExecutorService = Executors.newSingleThreadExecutor()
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
    lateinit var art: Artwork
    lateinit var prefs: SharedPreferences
    lateinit var achievements: Achievements
    lateinit var panels: Panels
    var subtitle = ""
    var clock = ""
    var date = ""
    var progress = ""
    var battery = 0
    var online = false
    private lateinit var displays: DisplayManager
    private var second: Presentation? = null
    var companion: GameCompanion? = null
    private lateinit var grid: Grid
    private var hero: Hero? = null
    private var swapped = false
    private var visible = false
    internal var reading = false
        private set
    private var fileAccess = false
    private var filePromptPending = false
    private var gridWindowBackgroundCleared = false
    var dense = false
    var tool = -1
    private var lastMove = 0L
    private var scannedAt = 0L
    private val pendingEdits: MutableSet<String> = HashSet()
    private var stride = 1

    // Warm just the page the user is likely to enter. Cancel on another directional press.
    private val warmFolder: Runnable = Runnable {
        val entry = browser.selected()
        if (!visible || tool >= 0 || browser.moving() || entry == null || !entry.folder())
            return@Runnable
        val games = browser.contents(entry.key)
        val wide = swapped || second == null
        val size = if (dense) (if (wide) 36 else 18) else if (wide) 21 else 10
        val position = browser.positions.getOrDefault(entry.key, 0)
        val start = position / size * size
        art.warmFolder(games, start, size)
    }
    private val tick: Runnable =
        object : Runnable {
            override fun run() {
                updateStatus()
                hero?.controlsChanged()
                pages.invalidate()
                hero?.bind()
                main.postDelayed(this, 60000 - System.currentTimeMillis() % 60000)
            }
        }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        prefs = getSharedPreferences("kirakira", MODE_PRIVATE)
        swapped = prefs.getBoolean("swap", false)
        dense = prefs.getBoolean("dense", false)
        browser.shelf = ShelfStore.read(prefs)
        displays = getSystemService(DisplayManager::class.java)
        appearance = Palette.Mode.valueOf(prefs.getString("appearance", "SYSTEM") ?: "SYSTEM")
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
        prepareUi()
        achievements = Achievements(this)
        immersive(window)
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, ::back)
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

    override fun onStart() {
        super.onStart()
        GameCompanion.close(this)
        refreshAppearance()
        visible = true
        displays.registerDisplayListener(this, main)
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
                val tab = if (!browser.loaded()) Shelf.HOME else browser.tab
                val key =
                    if (!browser.loaded()) prefs.getString("homeFocus", "").orEmpty()
                    else browser.selected()?.key.orEmpty()
                val firstTray = !browser.shelf.rows.containsKey(Shelf.TRAY)
                // Replay edits made while the worker was scanning before building folder art once.
                if (pendingEdits.isNotEmpty()) {
                    for (entry in library.games) {
                        if (entry.key in pendingEdits) Library.readPreferences(entry, prefs)
                    }
                    for (entry in library.apps) {
                        if (entry.key in pendingEdits) Library.readPreferences(entry, prefs)
                    }
                    pendingEdits.clear()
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
                } else if (library.warnings.isNotEmpty()) {
                    message(library.warnings[0])
                }
                achievements.refresh(false)
                if (rescanPending) scan()
            }
        }
    }

    private fun attach() {
        if (!visible) return
        if (::grid.isInitialized) grid.cancelGesture()
        art.finishPreview()
        second?.dismiss()
        second = null
        val screens = displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        // Prefer the handheld panel when a larger external presentation is connected.
        val target = screens.minByOrNull { it.mode.physicalWidth * it.mode.physicalHeight }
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
                grid = Grid(if (swapped) this else other, this, swapped)
                val preview = Hero(if (swapped) other else this, this, !swapped)
                hero = preview
                browser.resize(swapped, dense)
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
            hero = null
            browser.resize(true, dense)
            grid = Grid(this, this, true)
            setContentView(pages.attach(grid, null).first)
        }
        immersive(window)
        art.prepare(grid.panel, hero?.panel)
        changed()
    }

    fun clearGridWindowBackground() {
        if (gridWindowBackgroundCleared) return
        gridWindowBackgroundCleared = true
        val wideGrid = swapped || second == null
        val target = if (wideGrid) window else second?.window
        target?.setBackgroundDrawable(null)
    }

    override fun onDisplayAdded(id: Int) {
        main.post(::attach)
    }

    override fun onDisplayRemoved(id: Int) {
        main.post(::attach)
    }

    override fun onDisplayChanged(id: Int) {
        if (id == display.displayId || id == second?.display?.displayId) resizeIfNeeded()
    }

    private fun resizeIfNeeded() {
        if (!visible || !::grid.isInitialized) return
        val preview = hero
        if (
            grid.panel != PanelLayout.forWindow(grid.context, grid.panel.wide) ||
                preview != null &&
                    preview.panel != PanelLayout.forWindow(preview.context, preview.panel.wide)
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
        pad.stop()
        if (browser.moving()) {
            browser.finishMove(false)
        }
        grid.cancelGesture()
        visible = false
        remember()
        main.removeCallbacks(tick)
        main.removeCallbacks(warmFolder)
        displays.unregisterDisplayListener(this)
        second?.dismiss()
        second = null
        art.stopHome(companion != null)
        companion?.let { art.loadCompanion(it.item, browser.tray) }
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!visible && ::art.isInitialized && level >= TRIM_MEMORY_BACKGROUND) {
            art.stopHome(companion != null)
        }
    }

    override fun onDestroy() {
        if (::panels.isInitialized) panels.dismiss()
        GameCompanion.close(this)
        main.removeCallbacksAndMessages(null)
        loader.shutdown()
        achievements.close()
        art.close()
        heroRenderer.shutdown()
        super.onDestroy()
    }

    fun swap() {
        tool = -1
        swapped = !swapped
        prefs.edit().putBoolean("swap", swapped).apply()
        attach()
    }

    private fun updateStatus() {
        val now = Date()
        clock = android.text.format.DateFormat.getTimeFormat(this).format(now)
        date = android.text.format.DateFormat.format("EEE, MMM d", now).toString()
        battery =
            maxOf(
                0,
                getSystemService(BatteryManager::class.java)
                    .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            )
        val connectivity = getSystemService(ConnectivityManager::class.java)
        online = connectivity.activeNetwork != null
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
        val large = second == null || swapped
        browser.resize(large, dense)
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
        if (browser.overview() && !browser.inTray()) {
            main.postDelayed(warmFolder, 165L)
        }
        grid.selected()
        progress = achievements.progress(browser.highlighted())
        hero?.controlsChanged()
        hero?.bind()
    }

    fun focusTray(index: Int) {
        tool = -1
        browser.quick = index
        changed()
    }

    fun saveTray() {
        browser.refreshTray()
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
        // A menu selection can open a dialog in the same input event.
        if (filePromptPending && !pages.showing && !panels.open()) main.post(::offerFileAccess)
    }

    fun toolbar(index: Int) {
        val previous = tool
        tool = index
        grid.toolbarMoved(previous, index)
        grid.describeFocus()
        grid.assetsReady()
    }

    fun shortcut(index: Int) {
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
            6 -> {
                dense = !dense
                prefs.edit().putBoolean("dense", dense).apply()
                changed()
            }
        }
    }

    fun tab(name: String) {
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
        if (browser.inTray() || tool >= 0) {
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
        if (delta > 1 && browser.bottomRow() && browser.tray.isNotEmpty() && !browser.moving()) {
            focusTray(grid.nearestShortcut())
            return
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
        if (item == null || item.hero == null || item.logo == null) return
        item.hideLogo = !item.hideLogo
        prefs.edit().putBoolean("hideLogo/" + item.key, item.hideLogo).apply()
        if (reading) {
            pendingEdits.add(item.key)
        }
        art.forget(item)
        changed()
        message(if (item.hideLogo) "Logo hidden for this game" else "Logo restored")
    }

    fun star(target: Entry) {
        val item = browser.index[target.key]
        if (item == null || item.folder()) return
        item.favorite = !item.favorite
        prefs.edit().putBoolean("star/" + item.key, item.favorite).apply()
        browser.refreshFoldersFor(item)
        if (reading) {
            pendingEdits.add(item.key)
        }
        browser.refreshCollection(Browser.FAVORITES)
        changed()
        companion?.refreshLibrary()
    }

    fun launch() {
        if (tool >= 0) {
            shortcut(tool)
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
        try {
            val intent = Players.intent(this, item)
            val second = second
            val player = requireNotNull(intent.component).packageName
            if (
                second != null &&
                    prefs.getBoolean("companion", true) &&
                    PlaySession.supported(item.system, player) &&
                    !Library.dualScreen(item, prefs)
            ) {
                GameCompanion.start(this, item, player, second.display)
            }
            remember()
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
            startActivity(intent, options.toBundle())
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
        } catch (e: java.io.IOException) {
            GameCompanion.close(this)
            message(e.message ?: "Could not open this game")
        } catch (e: ActivityNotFoundException) {
            GameCompanion.close(this)
            message(
                "Could not start " +
                    (if (item.app == null) Players.playerName(this, item)
                    else item.title) +
                    ". Check the app and folder permissions."
            )
        } catch (e: SecurityException) {
            GameCompanion.close(this)
            message(
                "Could not start " +
                    (if (item.app == null) Players.playerName(this, item)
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
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + item.app.packageName),
                )
            )
        } else {
            tab(item.key)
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
        when (code) {
            KEYCODE_DPAD_LEFT -> move(-1)
            KEYCODE_DPAD_RIGHT -> move(1)
            KEYCODE_DPAD_UP -> move(-grid.navColumns())
            KEYCODE_DPAD_DOWN -> move(grid.navColumns())
            KEYCODE_DPAD_CENTER,
            KEYCODE_ENTER,
            KEYCODE_BUTTON_A -> launch()
            KEYCODE_BACK,
            KEYCODE_ESCAPE,
            KEYCODE_BUTTON_B -> back()
            KEYCODE_BUTTON_L1,
            KEYCODE_BUTTON_L2 -> page(-1)
            KEYCODE_BUTTON_R1,
            KEYCODE_BUTTON_R2 -> page(1)
            KEYCODE_BUTTON_X -> {
                if (tool < 0) {
                    details()
                }
            }
            KEYCODE_BUTTON_Y -> panels.organize()
            KEYCODE_BUTTON_START,
            KEYCODE_MENU -> pages.menu()
            KEYCODE_BUTTON_SELECT -> swap()
            KEYCODE_BUTTON_THUMBL -> tab(Browser.APPS)
            KEYCODE_BUTTON_THUMBR,
            KEYCODE_SEARCH -> if (!browser.moving()) panels.search()
            else -> {
                return super.dispatchKeyEvent(event)
            }
        }
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK))
            return super.dispatchGenericMotionEvent(event)
        pad.motion(event)
        return true
    }

    companion object {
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
