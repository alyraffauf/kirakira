package town.aly.kirakira

import android.app.*
import android.content.*
import android.graphics.*
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import java.lang.ref.WeakReference
import java.util.concurrent.RejectedExecutionException
import kotlin.math.roundToInt
import town.aly.kirakira.Companion as GameCompanion

/** Independent task on the second display. The game keeps the primary display and controller. */
class Companion : Activity() {
    lateinit var home: CompanionHost
    lateinit var item: Entry
    var started = 0L
    private lateinit var root: FrameLayout
    private lateinit var view: CompanionView
    private var openingArt: ImageView? = null
    lateinit var light: CompanionLight
    private var visible = false
    private var sleeping = false
    private var loading = false
    private var nextCheck = 0L
    private var badges: String? = null
    private var badgeError: String? = null
    private var badgeScroll: ScrollView? = null
    private var list: TextView? = null
    private var trackerId = 0L
    private var suppressFinishOnDestroy = false
    private var infoOverlay: FrameLayout? = null
    private var infoCoverView: ImageView? = null
    private var quickOverlay: FrameLayout? = null
    private var quickSheet: QuickControlsSheet? = null
    private var quickNetwork: NetworkStatus = NetworkStatus.Offline
    private var quickDefaultNetwork: Network? = null
    private var quickNetworkRegistered = false
    private var infoTab: CompanionManual.Tab = CompanionManual.Tab.INFO
    private var manualSession: ManualSession? = null
    private var manualPageView: ManualPageView? = null
    private var manualStatusView: TextView? = null
    private var manualPrevButton: Button? = null
    private var manualNextButton: Button? = null
    private var manualZoomButton: Button? = null
    private var manualPageLabel: TextView? = null
    private val handler = Handler(Looper.getMainLooper())
    internal lateinit var hardwareMonitor: HardwareStatusMonitor
    internal var hardwareStatus = HardwareStatus()
        private set

    private val quickNetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) {
                if (quickOverlay == null) return
                quickDefaultNetwork = net
                val next = NetworkStatus.from(caps)
                if (next != quickNetwork) {
                    quickNetwork = next
                    refreshQuickControls()
                }
            }

            override fun onLost(net: Network) {
                if (quickOverlay == null || net != quickDefaultNetwork) return
                quickDefaultNetwork = null
                if (quickNetwork != NetworkStatus.Offline) {
                    quickNetwork = NetworkStatus.Offline
                    refreshQuickControls()
                }
            }
        }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val launcher = owner.get()
        val entry = launcher?.browser?.index?.get(intent.getStringExtra("key"))
        if (
            launcher == null ||
                launcher.isDestroyed ||
                display.displayId == Display.DEFAULT_DISPLAY ||
                serial != intent.getLongExtra("session", 0L) ||
                entry == null
        ) {
            finishAndRemoveTask()
            return
        }
        home = launcher
        item = entry
        home.companion = this
        started = intent.getLongExtra("started", SystemClock.uptimeMillis())
        trackerId = intent.getLongExtra("trackerId", 0L)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        window.setBackgroundDrawable(null)
        volumeControlStream = AudioManager.STREAM_MUSIC
        hardwareMonitor = HardwareStatusMonitor(this, handler, ::onHardwareChanged)
        root = FrameLayout(this)
        light = CompanionLight(this, root)
        setContentView(root)
        immersive(window)
        showArt()
    }

    internal fun settleArtwork() {
        val art = openingArt ?: return
        openingArt = null
        art.animate().scaleX(.9f).scaleY(.9f).alpha(0f).setDuration(420L)
            .withEndAction { root.overlay.remove(art) }
    }

    private var ownsField = false
    private var ownsGlass = false
    private var artworkGeneration = 0
    private var artworkLoading = false
    private var transitionHandedOff = false

    internal fun transitionBanner(): Bitmap? {
        val art = view.banner ?: view.cover
        if (art != null) transitionHandedOff = true
        return art
    }

    private fun releaseOwnedArtwork() {
        artworkGeneration++
        artworkLoading = false
        infoCoverView?.setImageDrawable(null)
        if (!::view.isInitialized) return
        val stale = ArrayList<Bitmap>(4)
        val banner = view.banner
        val cover = view.cover
        val handoff = if (transitionHandedOff) (banner ?: cover) else null
        if (banner != null && banner !== handoff) stale.add(banner)
        if (cover != null && cover !== handoff) stale.add(cover)
        if (ownsField) view.field?.let(stale::add)
        if (ownsGlass) view.glass?.let(stale::add)
        view.banner = null
        view.cover = null
        if (ownsField) view.field = null
        if (ownsGlass) view.glass = null
        ownsField = false
        ownsGlass = false
        if (stale.isNotEmpty()) {
            handler.postDelayed(
                {
                    for (bmp in stale) {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                },
                96L,
            )
        }
    }

    private fun loadCompanionArtwork() {
        if (artworkLoading) return
        val gen = ++artworkGeneration
        if (home.palette.dark) {
            if (home.art.fieldSlot == CustomArt.WallpaperSlot.LOWER && view.field == null) {
                view.field = home.art.field
                ownsField = false
            }
            if (view.glass == null) {
                view.glass = home.art.glass
                ownsGlass = false
            }
        }
        val needsField = view.field == null
        val needsGlass = view.glass == null
        val needsBanner =
            view.banner == null &&
                (item.hero != null || item.originalHero != null || home.art.mayHaveEmbeddedHero(item))
        val needsCover =
            view.cover == null &&
                (item.cover != null || item.originalCover != null || home.art.mayHaveEmbeddedArt(item))
        if (!needsField && !needsGlass && !needsBanner && !needsCover) return
        artworkLoading = true
        home.loader.execute {
            val material = Porcelain(view.colors)
            val field =
                if (needsField) {
                    val lowerFile =
                        CustomArt.resolveWallpaper(
                            CustomArt.WallpaperSlot.LOWER,
                            home.prefs,
                            CustomArt.dir(this),
                        )
                    CustomArt.renderWallpaper(
                        lowerFile,
                        view.panel.widthPx,
                        view.panel.heightPx,
                        false,
                        view.colors,
                    ) ?: material.backdrop(view.panel.widthPx, view.panel.heightPx, false)
                } else null
            val glass = if (needsGlass) material.glass(false) else null
            val banner =
                if (needsBanner) {
                    Artwork.decodeEntryHero(item, 1280, 774, true)
                        ?: ImageFiles.decodeCover(home.art.heroFile(item), 1280, 774, true)
                } else null
            val cover =
                if (needsCover) {
                    Artwork.decodeEntryCover(item, 280, true)
                        ?: ImageFiles.decode(home.art.coverFile(item), 280, true)
                } else null
            banner?.prepareToDraw()
            cover?.prepareToDraw()
            handler.post {
                if (gen == artworkGeneration) {
                    artworkLoading = false
                }
                if (isDestroyed() || isFinishing() || gen != artworkGeneration) {
                    field?.recycle()
                    glass?.recycle()
                    banner?.recycle()
                    cover?.recycle()
                    return@post
                }
                if (field != null) {
                    view.field = field
                    ownsField = true
                }
                if (glass != null) {
                    view.glass = glass
                    ownsGlass = true
                }
                if (banner != null) view.banner = banner
                if (cover != null) {
                    view.cover = cover
                    val infoCover = infoCoverView
                    if (infoCover != null) {
                        infoCover.setImageBitmap(cover)
                    } else if (infoOverlay != null && infoTab == CompanionManual.Tab.INFO) {
                        renderInfoContent()
                    }
                }
                refresh()
            }
        }
    }

    private fun showArt() {
        view = CompanionView(this)
        root.addView(view)
        view.attachBrightness(root)
        home.launchPoster(item)?.let {
            openingArt = transitionOverlay(root, it, view.panel)
            // A translucent player can leave Home paused without stopping it.
            handler.postDelayed(::settleArtwork, 800L)
        }
        home.art.loadCompanion(item, home.browser.tray)
        loadCompanionArtwork()
    }

    override fun onStart() {
        super.onStart()
        if (!::view.isInitialized) return
        // Android may surface an older lower-display task after an unrelated app opens.
        if (home.companion !== this || (trackerId > 0 && home.sessionTracker.active?.id != trackerId)) {
            finishAndRemoveTask()
            return
        }
        visible = true
        if (!sleeping) {
            loadCompanionArtwork()
        }
        hardwareStatus = hardwareMonitor.start()
        if (quickOverlay != null) {
            startQuickNetworkMonitor()
        }
        light.start()
        if (
            infoOverlay != null &&
                infoTab == CompanionManual.Tab.MANUAL &&
                manualSession == null &&
                CompanionManual.hasManual(item)
        ) {
            openManualSession()
        }
        controlsChanged()
        immersive(window)
        tick.run()
    }

    private fun flushPlaytime() {
        if (!::home.isInitialized || !::item.isInitialized || trackerId <= 0L) return
        home.sessionTracker.flush(
            trackerId,
            home.prefs,
            SystemClock.uptimeMillis(),
            System.currentTimeMillis(),
            item,
        )
    }

    internal fun finishSession() {
        if (!::home.isInitialized || !::item.isInitialized || trackerId <= 0L) return
        val recorded =
            home.sessionTracker.finish(
                id = trackerId,
                prefs = home.prefs,
                nowUptimeMs = SystemClock.uptimeMillis(),
                nowWallMs = System.currentTimeMillis(),
                requirePaused = false,
            ) { key ->
                if (home.browser.loaded()) home.browser.find(key) else null
            }
        if (recorded != null) {
            home.onSessionRecorded(recorded)
        }
    }

    override fun onStop() {
        visible = false
        if (isFinishing() && !isChangingConfigurations() && !suppressFinishOnDestroy) {
            finishSession()
        } else if (!suppressFinishOnDestroy) {
            flushPlaytime()
        }
        closeManualSession()
        dismissFavorite()
        dismissQuit()
        if (::hardwareMonitor.isInitialized) {
            hardwareMonitor.stop()
        }
        stopQuickNetworkMonitor()
        if (::light.isInitialized) {
            light.stop()
        }
        handler.removeCallbacks(tick)
        super.onStop()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!visible && level >= TRIM_MEMORY_UI_HIDDEN || sleeping && level >= TRIM_MEMORY_RUNNING_LOW) {
            releaseOwnedArtwork()
        }
    }

    override fun onDestroy() {
        if (isFinishing() && !isChangingConfigurations() && !suppressFinishOnDestroy) {
            finishSession()
        } else if (!suppressFinishOnDestroy) {
            flushPlaytime()
        }
        closeManualSession()
        loading = false
        releaseOwnedArtwork()
        handler.removeCallbacksAndMessages(null)
        badgeScroll = null
        list = null
        infoOverlay = null
        infoCoverView = null
        quickOverlay = null
        quickSheet = null
        clearManualViews()
        if (::view.isInitialized) {
            view.banner = null
            view.cover = null
            view.field = null
            view.glass = null
        }
        if (::home.isInitialized && home.companion === this) {
            home.companion = null
        }
        super.onDestroy()
    }

    fun controlsChanged() {
        if (::view.isInitialized) {
            view.controlsChanged()
        }
        refreshQuickControls()
    }

    private fun onHardwareChanged(next: HardwareStatus) {
        hardwareStatus = next
        refreshQuickControls()
        if (::view.isInitialized) {
            view.invalidateStatus()
            view.controlsChanged()
        }
    }

    fun refresh() {
        if (visible && !sleeping && ::view.isInitialized) {
            view.invalidate()
        }
    }

    fun refreshLibrary() {
        if (!::view.isInitialized || isDestroyed() || isFinishing()) return
        home.art.loadCompanion(item, home.browser.tray)
        view.drawer?.refreshApps()
        controlsChanged()
    }

    private val tick: Runnable =
        object : Runnable {
            override fun run() {
                if (!visible || sleeping || isFinishing()) return
                val now = SystemClock.uptimeMillis()
                if (now >= nextCheck && !loading && home.achievements.score(item) != null) {
                    loading = true
                    home.achievements.listChecked(item) { ok, text ->
                        loading = false
                        if (isDestroyed() || isFinishing()) return@listChecked
                        nextCheck = SystemClock.uptimeMillis() + 60_000
                        if (ok) {
                            val changed = text != badges || badgeError != null
                            badges = text
                            badgeError = null
                            if (changed) {
                                controlsChanged()
                                list?.setText(PanelStyle.badgeLabels(text, view.colors, view.draw.bold))
                                refresh()
                            }
                        } else if (badges.isNullOrEmpty() && text.isNotEmpty()) {
                            val changed = text != badgeError
                            badgeError = text
                            if (changed) {
                                list?.setText(PanelStyle.badgeLabels(text, view.colors, view.draw.bold))
                                refresh()
                            }
                        }
                    }
                }
                if (!reading() && ::view.isInitialized) {
                    view.tickTimer()
                }
                handler.postDelayed(this, (1000 - Math.floorMod(now - started, 1000)).toLong())
            }
        }

    fun toggleBlack() {
        sleeping = !sleeping
        val overlayVisibility = if (sleeping) View.GONE else View.VISIBLE
        badgeScroll?.visibility = overlayVisibility
        infoOverlay?.visibility = overlayVisibility
        quickOverlay?.visibility = overlayVisibility
        if (sleeping) {
            closeManualSession()
            stopQuickNetworkMonitor()
        } else {
            loadCompanionArtwork()
            if (quickOverlay != null) {
                startQuickNetworkMonitor()
            }
            if (
                infoOverlay != null &&
                    infoTab == CompanionManual.Tab.MANUAL &&
                    manualSession == null &&
                    CompanionManual.hasManual(item)
            ) {
                openManualSession()
            }
        }
        light.apply()
        handler.removeCallbacks(tick)
        if (!sleeping) {
            tick.run()
        }
        view.invalidate()
    }

    fun sleeping(): Boolean = sleeping

    fun reading(): Boolean =
        isReading(
            badgesOpen = list != null,
            infoOpen = infoOverlay != null,
            drawerOpen = view.drawer != null,
            promptOpen = promptOpen(),
            quickOpen = quickOverlay != null,
        )

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (::light.isInitialized && action == MotionEvent.ACTION_DOWN) {
            light.touch(false)
        }
        val consumed = super.dispatchTouchEvent(event)
        if (
            ::light.isInitialized &&
                (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
        ) {
            light.touch(true)
        }
        return consumed
    }

    private fun px(units: Int) = (units * view.panel.scale).roundToInt()

    fun closeBadges() {
        val scroll = badgeScroll ?: return
        root.removeView(scroll)
        badgeScroll = null
        list = null
        view.badgesOpen = false
        controlsChanged()
        if (visible) light.touch(true)
    }

    fun toggleBadges() {
        if (badgeScroll != null) {
            closeBadges()
            return
        }
        closeInfo()
        closeQuickControls()
        view.closeDrawerImmediate()
        val scroll =
            ScrollView(this).apply {
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(px(38))
                isFocusable = false
                isFocusableInTouchMode = false
            }
        val list = TextView(this).apply {
            isFocusable = false
            isFocusableInTouchMode = false
        }
        this.badgeScroll = scroll
        this.list = list
        list.typeface = view.draw.regular
        list.letterSpacing = PanelStyle.LETTER_SPACING
        list.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 34 * view.panel.scale)
        list.setTextColor(view.colors.muted)
        list.setLineSpacing(4 * view.panel.scale, 1.12f)
        val displayed =
            when {
                !badges.isNullOrEmpty() -> badges
                !badgeError.isNullOrEmpty() -> badgeError
                else -> badges
            }
        list.text =
            displayed?.let { PanelStyle.badgeLabels(it, view.colors, view.draw.bold) }
                ?: "Loading achievements…"
        scroll.addView(list)
        val margins = FrameLayout.LayoutParams(-1, -1)
        val side = ((view.panel.inset + 68) * view.panel.scale).roundToInt()
        margins.setMargins(side, px(155), side, px(46))
        root.addView(scroll, margins)
        view.badgesOpen = true
        controlsChanged()
        if (visible) light.touch(true)
    }

    fun toggleInfo() {
        if (infoOverlay != null) {
            closeInfo()
        } else {
            openInfo(CompanionManual.defaultTab(item))
        }
    }

    fun selectInfoTab(tab: CompanionManual.Tab) {
        if (infoOverlay == null) return
        val resolved =
            if (tab == CompanionManual.Tab.MANUAL && CompanionManual.hasManual(item)) {
                CompanionManual.Tab.MANUAL
            } else {
                CompanionManual.Tab.INFO
            }
        if (resolved == infoTab) return
        closeManualSession()
        infoTab = resolved
        view.infoTab = resolved
        renderInfoContent()
        controlsChanged()
        if (visible) light.touch(true)
    }

    fun closeInfo() {
        closeManualSession()
        val overlay = infoOverlay ?: return
        root.removeView(overlay)
        infoOverlay = null
        infoCoverView = null
        clearManualViews()
        view.infoOpen = false
        controlsChanged()
        if (visible) light.touch(true)
    }

    private fun openInfo(tab: CompanionManual.Tab) {
        closeBadges()
        closeQuickControls()
        view.closeDrawerImmediate()
        val resolved =
            if (tab == CompanionManual.Tab.MANUAL && CompanionManual.hasManual(item)) {
                CompanionManual.Tab.MANUAL
            } else {
                CompanionManual.Tab.INFO
            }
        infoTab = resolved
        val container =
            FrameLayout(this).apply {
                isClickable = true
                isFocusable = false
                isFocusableInTouchMode = false
            }
        infoOverlay = container
        val params = FrameLayout.LayoutParams(-1, -1)
        params.setMargins(0, px(132), 0, 0)
        root.addView(container, params)
        view.infoOpen = true
        view.infoTab = resolved
        renderInfoContent()
        controlsChanged()
        if (visible) light.touch(true)
    }

    private fun clearManualViews() {
        manualPageView?.setPageBitmap(null)
        manualPageView = null
        manualStatusView = null
        manualPrevButton = null
        manualNextButton = null
        manualZoomButton = null
        manualPageLabel = null
    }

    private fun closeManualSession() {
        manualSession?.close()
        manualSession = null
        manualPageView?.setPageBitmap(null)
    }

    fun onPanelResized() {
        infoOverlay?.let { container ->
            val params =
                (container.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(-1, -1)
            params.setMargins(0, px(132), 0, 0)
            container.layoutParams = params
            renderInfoContent()
        }
        quickOverlay?.let { container ->
            val params =
                (container.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(-1, -1)
            params.setMargins(0, px(132), 0, 0)
            container.layoutParams = params
            renderQuickControlsContent()
        }
    }

    fun toggleQuickControls() {
        if (quickOverlay != null) {
            closeQuickControls()
        } else {
            openQuickControls()
        }
    }

    fun closeQuickControls() {
        val overlay = quickOverlay ?: return
        stopQuickNetworkMonitor()
        root.removeView(overlay)
        quickOverlay = null
        quickSheet = null
        view.quickOpen = false
        controlsChanged()
        if (visible) light.touch(true)
    }

    private fun startQuickNetworkMonitor() {
        val cm = getSystemService(ConnectivityManager::class.java)
        try {
            val active = cm?.activeNetwork
            quickDefaultNetwork = active
            quickNetwork = NetworkStatus.from(cm?.getNetworkCapabilities(active))
            if (!quickNetworkRegistered && cm != null) {
                cm.registerDefaultNetworkCallback(quickNetworkCallback, handler)
                quickNetworkRegistered = true
            }
        } catch (_: RuntimeException) {
            quickDefaultNetwork = null
            quickNetwork = NetworkStatus.Offline
        }
    }

    private fun stopQuickNetworkMonitor() {
        if (!quickNetworkRegistered) return
        quickNetworkRegistered = false
        quickDefaultNetwork = null
        try {
            getSystemService(ConnectivityManager::class.java)
                ?.unregisterNetworkCallback(quickNetworkCallback)
        } catch (_: RuntimeException) {}
    }

    private fun openQuickControls() {
        closeBadges()
        closeInfo()
        view.closeDrawerImmediate()
        hardwareStatus = hardwareMonitor.refresh()
        startQuickNetworkMonitor()
        val container =
            FrameLayout(this).apply {
                isClickable = true
                isFocusable = false
                isFocusableInTouchMode = false
            }
        quickOverlay = container
        val params = FrameLayout.LayoutParams(-1, -1)
        params.setMargins(0, px(132), 0, 0)
        root.addView(container, params)
        view.quickOpen = true
        renderQuickControlsContent()
        controlsChanged()
        if (visible) light.touch(true)
    }

    private fun quickControlsState(): QuickControls.State {
        val levelPercent =
            (light.levels.level() * 100f).roundToInt().coerceIn(ScreenLevels.MIN_PERCENT, 100)
        return QuickControls.State(
            hardware = hardwareStatus,
            network = quickNetwork,
            brightnessPercent = levelPercent,
            linkedBrightness = light.levels.linked(),
            canWriteBrightness = Settings.System.canWrite(this),
            hasSecondDisplay = true,
            hasPhysicalSecondDisplay = true,
            singleScreen = false,
            swapped = false,
            enhancedAccess = ShizukuBridge.isReadyCached(),
            inCompanion = true,
        )
    }

    private fun refreshQuickControls() {
        val sheet = quickSheet ?: return
        if (quickOverlay == null) return
        sheet.update(quickControlsState())
    }

    private fun renderQuickControlsContent() {
        val container = quickOverlay ?: return
        container.removeAllViews()
        val sheet =
            QuickControlsSheet(
                ctx = this,
                hostContext = this,
                colors = view.colors,
                type = view.draw,
                scale = view.panel.scale,
                focusableForController = false,
                buttons = ControllerButtons.forSwap(home.prefs.getBoolean("swapAB", false)),
                callbacks =
                    object : QuickControlsSheet.Callbacks {
                        override fun onVolumePercent(percent: Int) {
                            hardwareMonitor.setVolumePercent(percent)
                            refreshQuickControls()
                        }

                        override fun onVolumeStep(delta: Int) {
                            hardwareMonitor.stepVolume(delta)
                            refreshQuickControls()
                        }

                        override fun onToggleMute() {
                            hardwareMonitor.toggleMute()
                            refreshQuickControls()
                        }

                        override fun onBrightnessPercent(percent: Int, finished: Boolean) {
                            light.slide(percent / 100f)
                            if (finished) {
                                light.finishSlide()
                                light.touch(true)
                            }
                            refreshQuickControls()
                        }

                        override fun onBrightnessStep(deltaSteps: Int) {
                            val current =
                                (light.levels.level() * 100f)
                                    .roundToInt()
                                    .coerceIn(ScreenLevels.MIN_PERCENT, 100)
                            val next = QuickControls.stepBrightness(current, deltaSteps)
                            light.slide(next / 100f)
                            light.finishSlide()
                            light.touch(true)
                            refreshQuickControls()
                        }

                        override fun onToggleBrightnessLink() {
                            light.toggle()
                            refreshQuickControls()
                        }

                        override fun onAction(action: QuickControls.Action) {
                            when (action) {
                                QuickControls.Action.WIFI ->
                                    QuickControls.openWifiPanel(this@Companion) { text ->
                                        Toast.makeText(this@Companion, text, Toast.LENGTH_SHORT).show()
                                    }
                                QuickControls.Action.BLUETOOTH ->
                                    QuickControls.openBluetoothSettings(this@Companion) { text ->
                                        Toast.makeText(this@Companion, text, Toast.LENGTH_SHORT).show()
                                    }
                                QuickControls.Action.BLANK_LOWER -> {
                                    closeQuickControls()
                                    toggleBlack()
                                }
                                QuickControls.Action.SCREENSHOT -> runPrivilegedCompanionAction(action)
                                QuickControls.Action.SLEEP -> {
                                    closeQuickControls()
                                    runPrivilegedCompanionAction(action)
                                }
                                QuickControls.Action.SWAP_SCREENS,
                                QuickControls.Action.DUAL_SCREEN -> Unit
                            }
                        }
                    },
            )
        quickSheet = sheet
        val side = (view.panel.inset * view.panel.scale).roundToInt()
        val params = FrameLayout.LayoutParams(-1, -1).apply { setMargins(side, 0, side, 0) }
        container.addView(sheet.build(quickControlsState()), params)
    }

    private fun runPrivilegedCompanionAction(action: QuickControls.Action) {
        if (!ShizukuBridge.isReadyCached()) return
        try {
            home.loader.execute {
                val ok =
                    when (action) {
                        QuickControls.Action.SCREENSHOT -> ShizukuBridge.takeScreenshot()
                        QuickControls.Action.SLEEP -> ShizukuBridge.sleepDevice()
                        else -> false
                    }
                if (!ok) {
                    handler.post {
                        if (!isDestroyed && !isFinishing) {
                            val msg =
                                if (action == QuickControls.Action.SCREENSHOT) {
                                    "Could not capture screenshot."
                                } else {
                                    "Could not put device to sleep."
                                }
                            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {}
    }

    private fun renderInfoContent() {
        val container = infoOverlay ?: return
        container.removeAllViews()
        infoCoverView = null
        clearManualViews()
        if (infoTab == CompanionManual.Tab.MANUAL && CompanionManual.hasManual(item)) {
            container.addView(buildManualView(), FrameLayout.LayoutParams(-1, -1))
            openManualSession()
        } else {
            container.addView(buildGameInfoView(), FrameLayout.LayoutParams(-1, -1))
        }
    }

    private fun buildGameInfoView(): View {
        val scale = view.panel.scale
        val colors = view.colors
        val type = view.draw
        val side = ((view.panel.inset + 68) * scale).roundToInt()
        val sessionElapsed = maxOf(0L, SystemClock.uptimeMillis() - started)
        val flushed = home.sessionTracker.flushedMs(trackerId)
        val pendingDelta = maxOf(0L, sessionElapsed - flushed)
        val totalPlaytimeMs = PlaySession.playtime(item, home.prefs) + pendingDelta
        val emulatorName = if (item.rom != null) Players.playerName(home, item) else ""
        val info = CompanionManual.buildGameInfo(item, emulatorName, totalPlaytimeMs)

        fun label(text: String, sizePx: Float, color: Int, face: Typeface): TextView =
            TextView(this).apply {
                this.text = text
                typeface = face
                setTextColor(color)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sizePx)
                setLineSpacing(4f * scale, 1.14f)
                isFocusable = false
                isFocusableInTouchMode = false
            }

        val body =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(side, px(30), side, px(48))
                isFocusable = false
                isFocusableInTouchMode = false
            }

        val heroRow =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = false
                isFocusableInTouchMode = false
            }
        val coverBitmap = view.cover ?: home.art.tile(item)
        if (coverBitmap != null) {
            val coverView =
                ImageView(this).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    adjustViewBounds = true
                    maxHeight = px(208)
                    background = PanelStyle.surface(colors.tile, px(22))
                    clipToOutline = true
                    setImageBitmap(coverBitmap)
                    isFocusable = false
                    isFocusableInTouchMode = false
                }
            val coverParams = LinearLayout.LayoutParams(px(164), -2)
            coverParams.marginEnd = px(32)
            infoCoverView = coverView
            heroRow.addView(coverView, coverParams)
        }

        val headerColumn =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = false
                isFocusableInTouchMode = false
            }
        headerColumn.addView(
            label(info.title, 44f * scale, colors.ink, type.heavy).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                isAccessibilityHeading = true
            }
        )
        if (info.subtitle.isNotEmpty()) {
            headerColumn.addView(
                label(info.subtitle, 30f * scale, colors.accentSoft, type.bold).apply {
                    setPadding(0, px(8), 0, 0)
                }
            )
        }
        if (info.metaLine.isNotEmpty()) {
            headerColumn.addView(
                label(info.metaLine, 28f * scale, colors.muted, type.bold).apply {
                    setPadding(0, px(10), 0, 0)
                }
            )
        }
        heroRow.addView(headerColumn, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(heroRow, LinearLayout.LayoutParams(-1, -2))

        val divider =
            View(this).apply {
                setBackgroundColor(colors.hairline)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        val dividerParams = LinearLayout.LayoutParams(-1, maxOf(1, px(2)))
        dividerParams.setMargins(0, px(26), 0, px(24))
        body.addView(divider, dividerParams)

        val descText = info.description.ifEmpty { "No game description available." }
        val descColor = if (info.description.isNotEmpty()) colors.ink else colors.muted
        body.addView(label(descText, 33f * scale, descColor, type.regular))

        if (info.developer.isNotEmpty() || info.publisher.isNotEmpty()) {
            val credits =
                LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, px(26), 0, 0)
                    isFocusable = false
                    isFocusableInTouchMode = false
                }
            if (info.developer.isNotEmpty()) {
                credits.addView(
                    label("Developed by " + info.developer, 28f * scale, colors.muted, type.bold)
                )
            }
            if (info.publisher.isNotEmpty()) {
                credits.addView(
                    label("Published by " + info.publisher, 28f * scale, colors.muted, type.bold)
                        .apply { setPadding(0, px(6), 0, 0) }
                )
            }
            body.addView(credits)
        }

        return ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            isFocusable = false
            isFocusableInTouchMode = false
            addView(body, FrameLayout.LayoutParams(-1, -2))
        }
    }

    private fun buildManualView(): View {
        val scale = view.panel.scale
        val colors = view.colors
        val type = view.draw
        val side = ((view.panel.inset + 40) * scale).roundToInt()

        val rootCol =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = false
                isFocusableInTouchMode = false
            }

        val stage =
            FrameLayout(this).apply {
                isFocusable = false
                isFocusableInTouchMode = false
            }
        val pageView =
            ManualPageView(
                    this,
                    onFlipPage = { delta -> stepManualPage(delta) },
                    onZoomChanged = { zoom -> updateManualZoomButton(zoom) },
                )
                .apply {
                    setPadding(px(24), px(14), px(24), px(14))
                    contentDescription = "Manual page"
                }
        val status =
            TextView(this).apply {
                text = "Loading manual…"
                typeface = type.bold
                setTextColor(colors.muted)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 34f * scale)
                gravity = Gravity.CENTER
                setPadding(side, px(24), side, px(24))
                isFocusable = false
                isFocusableInTouchMode = false
            }
        stage.addView(pageView, FrameLayout.LayoutParams(-1, -1))
        stage.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        rootCol.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        val barDivider =
            View(this).apply {
                setBackgroundColor(colors.hairline)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        rootCol.addView(barDivider, LinearLayout.LayoutParams(-1, maxOf(1, px(2))))

        val bar =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(colors.panel)
                setPadding(side, px(14), side, px(16))
                isFocusable = false
                isFocusableInTouchMode = false
            }

        fun controlButton(
            text: String,
            description: String,
            icon: android.graphics.drawable.Drawable,
            glyphStart: Boolean,
            action: () -> Unit,
        ): Button {
            val button = Button(this)
            bar.addView(button)
            PanelStyle.style(button, colors.buttonSecondary, colors, type, scale)
            button.text = text
            button.contentDescription = description
            button.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 30f * scale)
            button.setPadding(px(28), px(14), px(28), px(14))
            button.minimumWidth = px(146)
            button.isFocusable = false
            button.isFocusableInTouchMode = false
            if (glyphStart) {
                button.setCompoundDrawablesRelative(icon, null, null, null)
            } else {
                button.setCompoundDrawablesRelative(null, null, icon, null)
            }
            button.compoundDrawablePadding = px(12)
            button.setOnClickListener { action() }
            return button
        }

        val prev =
            controlButton(
                "Prev",
                "Previous page",
                type.drawable(this, "caret-left-bold", colors.ink, px(34)),
                true,
            ) {
                stepManualPage(-1)
            }
        val pageLabel =
            TextView(this).apply {
                text = ""
                typeface = type.bold
                setTextColor(colors.ink)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 32f * scale)
                gravity = Gravity.CENTER
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                isFocusable = false
                isFocusableInTouchMode = false
            }
        bar.addView(pageLabel, LinearLayout.LayoutParams(0, -2, 1f))
        val zoomButton =
            controlButton(
                "2×",
                "Zoom in",
                type.drawable(this, "magnifying-glass", colors.ink, px(34)),
                true,
            ) {
                manualPageView?.toggleZoom()
            }
        val next =
            controlButton(
                "Next",
                "Next page",
                type.drawable(this, "caret-right-bold", colors.ink, px(34)),
                false,
            ) {
                stepManualPage(1)
            }

        rootCol.addView(bar, LinearLayout.LayoutParams(-1, -2))

        manualPageView = pageView
        manualStatusView = status
        manualPrevButton = prev
        manualNextButton = next
        manualZoomButton = zoomButton
        manualPageLabel = pageLabel
        updateManualControls(0, 0)
        return rootCol
    }

    private fun manualViewportWidth(): Int {
        val measured = manualPageView?.width ?: 0
        return if (measured > 0) measured else view.panel.widthPx.coerceAtLeast(1024)
    }

    private fun stepManualPage(delta: Int) {
        val session = manualSession ?: return
        val count = session.pageCount
        if (count <= 1) {
            home.performHaptic(HapticCue.BUMP, manualPageView)
            return
        }
        val before = session.currentPage
        val target = session.step(delta, manualViewportWidth())
        if (target != before) {
            home.performHaptic(HapticCue.PAGE, manualPageView)
            updateManualControls(target, count)
        } else {
            home.performHaptic(HapticCue.BUMP, manualPageView)
        }
    }

    private fun openManualSession() {
        closeManualSession()
        val file = item.manual ?: return
        manualStatusView?.apply {
            text = "Loading manual…"
            visibility = View.VISIBLE
        }
        val session =
            ManualSession(
                file = file,
                prefs = home.prefs,
                item = item,
                onPageRendered = { page, pageCount, bitmap ->
                    if (isDestroyed() || isFinishing() || infoOverlay == null) {
                        bitmap.recycle()
                        return@ManualSession
                    }
                    manualStatusView?.visibility = View.GONE
                    manualPageView?.setPageBitmap(bitmap)
                    manualPageView?.contentDescription =
                        if (pageCount > 1) "Manual, Page ${page + 1} of $pageCount"
                        else "Manual page"
                    updateManualControls(page, pageCount)
                },
                onError = { message, page, pageCount, recoverable ->
                    if (isDestroyed() || isFinishing() || infoOverlay == null) return@ManualSession
                    manualPageView?.setPageBitmap(null)
                    manualPageView?.contentDescription = message
                    manualStatusView?.apply {
                        text = message
                        visibility = View.VISIBLE
                    }
                    if (recoverable && pageCount > 0) {
                        updateManualControls(page, pageCount, zoomable = false)
                    } else {
                        updateManualControls(0, 0, zoomable = false)
                    }
                },
            )
        manualSession = session
        session.open(manualViewportWidth())
    }

    private fun updateManualControls(page: Int, pageCount: Int, zoomable: Boolean = pageCount > 0) {
        val multiPage = pageCount > 1
        manualPageLabel?.text = CompanionManual.pageLabel(page, pageCount)
        manualPrevButton?.apply {
            visibility = if (multiPage) View.VISIBLE else View.GONE
            isEnabled = multiPage && page > 0
            alpha = if (isEnabled) 1f else 0.42f
        }
        manualNextButton?.apply {
            visibility = if (multiPage) View.VISIBLE else View.GONE
            isEnabled = multiPage && page < pageCount - 1
            alpha = if (isEnabled) 1f else 0.42f
        }
        manualZoomButton?.apply {
            isEnabled = zoomable
            alpha = if (zoomable) 1f else 0.42f
        }
    }

    private fun updateManualZoomButton(zoom: Float) {
        val zoomed = zoom > 1.05f
        manualZoomButton?.apply {
            text = if (zoomed) "Fit" else "2×"
            contentDescription = if (zoomed) "Reset zoom" else "Zoom in"
        }
    }

    fun goHome(target: Entry?) {
        if (target != null) {
            if (target.folder()) {
                home.browser.open(target.key)
            } else {
                home.browser.open(if (target.app == null) Browser.ALL else Browser.APPS)
                home.browser.focus(target.key)
            }
        }
        val intent =
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setComponent(home.componentName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent, options(Display.DEFAULT_DISPLAY))
    }

    // Keep the prompt inside the companion window. Some Android 13 builds omit
    // a second non-focusable dialog from the accessibility tree on this display.
    private var favoritePrompt: View? = null
    private var quitPrompt: View? = null

    fun promptOpen() = favoritePrompt != null || quitPrompt != null

    private fun dismissFavorite() {
        val prompt = favoritePrompt ?: return
        root.removeView(prompt)
        favoritePrompt = null
        if (!promptOpen()) {
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        controlsChanged()
        if (visible) light.touch(true)
    }

    private fun dismissQuit() {
        val prompt = quitPrompt ?: return
        root.removeView(prompt)
        quitPrompt = null
        if (!promptOpen()) {
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        controlsChanged()
        if (visible) light.touch(true)
    }

    fun askQuitGame() {
        if (promptOpen() || !visible) return
        val scale = view.panel.scale
        val colors = view.colors
        val type = view.draw
        val enhanced = ShizukuBridge.isReadyCached()
        val runningPkg = intent.getStringExtra("running").orEmpty()
        val overlay =
            FrameLayout(this).apply {
                setBackgroundColor(0x50000000)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setOnClickListener { dismissQuit() }
            }
        val card =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = PanelStyle.sheetSurface(colors, SheetStyle.MODAL_SHEET, scale)
                setPadding(px(44), px(38), px(44), px(34))
            }
        card.addView(
            TextView(this).apply {
                text = item.title
                typeface = type.heavy
                letterSpacing = PanelStyle.LETTER_SPACING
                setTextColor(colors.ink)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 46f * scale)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                isAccessibilityHeading = true
                setPadding(0, 0, 0, px(12))
            }
        )
        card.addView(
            TextView(this).apply {
                text =
                    if (enhanced) {
                        "Suspend keeps your game in Now playing, or quit closes the emulator and companion apps."
                    } else {
                        "Suspend keeps your game in Now playing. Enable Game management in Settings → System for one-tap Quit."
                    }
                typeface = type.regular
                letterSpacing = PanelStyle.LETTER_SPACING
                setTextColor(colors.muted)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 32f * scale)
                setLineSpacing(3f * scale, 1.12f)
                setPadding(0, 0, 0, px(26))
            }
        )
        val actions = LinearLayout(this).apply { gravity = Gravity.END }
        fun button(label: String, tint: Int, action: () -> Unit) {
            val button = Button(this)
            actions.addView(button)
            PanelStyle.style(button, tint, colors, type, scale)
            button.text = label
            button.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 33f * scale)
            button.setPadding(px(34), px(18), px(34), px(18))
            button.minimumWidth = px(156)
            button.setOnClickListener {
                if (quitPrompt === overlay) {
                    dismissQuit()
                    action()
                }
            }
        }
        button("Cancel", colors.buttonSecondary) {}
        button("Suspend", colors.buttonPrimary) { goHome(null) }
        if (enhanced) {
            button("Quit game", colors.color(0xffe04868.toInt(), 0xffa6344d.toInt())) {
                quitActiveGame()
            }
        } else if (NowPlaying.isValidPackageName(runningPkg)) {
            button("App info", colors.buttonSecondary) {
                goHome(null)
                home.main.post { home.openAppSettingsForPackage(runningPkg) }
            }
        }
        card.addView(actions)
        overlay.addView(card, FrameLayout.LayoutParams(px(980), -2, Gravity.CENTER))
        quitPrompt = overlay
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        root.addView(overlay)
        overlay.accessibilityPaneTitle = "Close or suspend ${item.title}"
        controlsChanged()
    }

    private fun quitActiveGame() {
        val runningPkg = intent.getStringExtra("running").orEmpty()
        val session =
            home.nowPlaying.findByKey(item.key)
                ?: runningPkg
                    .takeIf { NowPlaying.isValidPackageName(it) }
                    ?.let { pkg ->
                        SuspendedGame(
                            entryKey = item.key,
                            title = item.title,
                            systemLabel = item.systemLabel(),
                            packageName = pkg,
                            componentName = "",
                            playerName = item.title,
                            isRom = item.rom != null,
                        )
                    }
        goHome(null)
        if (session != null) {
            home.quickKill(session)
        }
    }

    fun askFavorite(entry: Entry) {
        if (entry.folder() || promptOpen() || !visible) return
        val scale = view.panel.scale
        val colors = view.colors
        val type = view.draw
        val overlay =
            FrameLayout(this).apply {
                setBackgroundColor(0x50000000)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setOnClickListener { dismissFavorite() }
            }
        val card =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = PanelStyle.sheetSurface(colors, SheetStyle.MODAL_SHEET, scale)
                setPadding(px(44), px(38), px(44), px(34))
            }
        card.addView(
            TextView(this).apply {
                text = entry.title
                typeface = type.heavy
                letterSpacing = PanelStyle.LETTER_SPACING
                setTextColor(colors.ink)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 46f * scale)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                isAccessibilityHeading = true
                setCompoundDrawablesRelative(
                    type.drawable(
                        this@Companion,
                        if (entry.favorite) "heart-fill" else "heart",
                        colors.toolbar[1],
                        px(51),
                    ),
                    null,
                    null,
                    null,
                )
                compoundDrawablePadding = px(22)
                setPadding(0, 0, 0, px(26))
            }
        )
        val actions = LinearLayout(this).apply { gravity = Gravity.END }
        fun button(label: String, tint: Int, action: () -> Unit) {
            val button = Button(this)
            actions.addView(button)
            PanelStyle.style(button, tint, colors, type, scale)
            button.text = label
            button.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 33f * scale)
            button.setPadding(px(36), px(18), px(36), px(18))
            button.minimumWidth = px(172)
            button.setOnClickListener {
                if (favoritePrompt === overlay) {
                    dismissFavorite()
                    action()
                }
            }
        }
        button("Cancel", colors.buttonSecondary) {}
        button(
            if (entry.favorite) "Remove from favorites" else "Add to favorites",
            colors.buttonPrimary,
        ) {
            home.star(entry)
            refresh()
        }
        card.addView(actions)
        overlay.addView(card, FrameLayout.LayoutParams(px(940), -2, Gravity.CENTER))
        favoritePrompt = overlay
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        root.addView(overlay)
        overlay.accessibilityPaneTitle = entry.title
        controlsChanged()
    }

    private var openingApp = false

    fun shortcut(entry: Entry) {
        when (
            PlaySession.shortcut(
                intent.getStringExtra("running"),
                entry.app?.packageName,
                PlaySession.usesBothScreens(entry, home.prefs),
            )
        ) {
            PlaySession.Destination.LIBRARY -> goHome(entry)
            PlaySession.Destination.ALREADY_RUNNING ->
                Toast.makeText(this, "Already on the top screen", Toast.LENGTH_SHORT).show()
            PlaySession.Destination.LOWER -> {
                try {
                    val app = requireNotNull(entry.app)
                    val intent =
                        Intent.makeMainActivity(app.component)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    openingApp = true
                    startActivity(intent, options(display.displayId))
                    home.nowPlaying.recordCompanionApp(item.key, app.packageName)
                } catch (e: ActivityNotFoundException) {
                    openingApp = false
                    Toast.makeText(this, "Could not open this shortcut here", Toast.LENGTH_SHORT)
                        .show()
                } catch (e: SecurityException) {
                    openingApp = false
                    Toast.makeText(this, "Could not open this shortcut here", Toast.LENGTH_SHORT)
                        .show()
                } catch (e: IllegalArgumentException) {
                    openingApp = false
                    Toast.makeText(this, "Could not open this shortcut here", Toast.LENGTH_SHORT)
                        .show()
                }
            }
        }
    }

    override fun onPause() {
        if (::light.isInitialized) light.setResumed(false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::light.isInitialized) light.setResumed(true)
        if (!openingApp || isFinishing()) return
        openingApp = false
        // After Back from an app, Android can leave the controller on a display with no
        // focusable window. Return focus without restarting the emulator or sending it a key.
        if (::home.isInitialized && home.companion === this) {
            try {
                startActivity(
                    Intent(this, ReturnFocus::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    options(Display.DEFAULT_DISPLAY),
                )
            } catch (_: ActivityNotFoundException) {
                openingApp = false
            } catch (_: SecurityException) {
                openingApp = false
            } catch (_: IllegalArgumentException) {
                openingApp = false
            }
        }
    }

    class ReturnFocus : Activity() {
        override fun onCreate(state: Bundle?) {
            super.onCreate(state)
            window.decorView.postDelayed(::finish, 300L)
        }

        override fun onWindowFocusChanged(focused: Boolean) {
            super.onWindowFocusChanged(focused)
            if (focused) {
                finish()
            }
        }
    }

    companion object {
        internal fun isReading(
            badgesOpen: Boolean,
            infoOpen: Boolean,
            drawerOpen: Boolean,
            promptOpen: Boolean,
            quickOpen: Boolean = false,
        ): Boolean = badgesOpen || infoOpen || drawerOpen || promptOpen || quickOpen

        // The activity is private and only makes sense while its launching Home still exists.
        // An intent restored after process death must never resurrect a previous game.
        private var owner: WeakReference<CompanionHost> = WeakReference(null)
        private var serial = 0L

        fun start(
            home: CompanionHost,
            item: Entry,
            running: String,
            lower: Display,
            startedUptime: Long = SystemClock.uptimeMillis(),
            trackerId: Long = 0L,
        ): Boolean {
            if (lower.displayId == Display.DEFAULT_DISPLAY || !lower.isValid()) return false
            close(home)
            owner = WeakReference(home)
            val intent =
                Intent(home, GameCompanion::class.java)
                    .addFlags(
                        (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                    .putExtra("session", ++serial)
                    .putExtra("key", item.key)
                    .putExtra("running", running)
                    .putExtra("started", startedUptime)
                    .putExtra("trackerId", trackerId)
            return try {
                home.startActivity(intent, options(lower.displayId))
                true
            } catch (e: ActivityNotFoundException) {
                close(home)
                false
            } catch (e: SecurityException) {
                close(home)
                false
            } catch (e: IllegalArgumentException) {
                close(home)
                false
            }
        }

        private fun options(display: Int): Bundle =
            ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle()

        fun close(home: CompanionHost) {
            if (owner.get() !== home) return
            owner.clear()
            val activeCompanion = home.companion
            if (activeCompanion != null) {
                activeCompanion.finishSession()
                activeCompanion.finishAndRemoveTask()
                home.companion = null
            }
        }

        fun detachForRecreation(home: CompanionHost) {
            if (owner.get() !== home) return
            owner.clear()
            val activeCompanion = home.companion
            if (activeCompanion != null) {
                activeCompanion.suppressFinishOnDestroy = true
                activeCompanion.flushPlaytime()
                home.sessionTracker.cancel()
                activeCompanion.finishAndRemoveTask()
                home.companion = null
            }
        }
    }
}
