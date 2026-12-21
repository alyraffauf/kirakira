package town.aly.kirakira

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.Paint.Align.*
import android.os.SystemClock
import android.view.*
import android.widget.FrameLayout

internal class ResumeHint(
    session: SuspendedGame,
    buttons: ControllerButtons,
    val style: ButtonStyle = ButtonStyle.NINTENDO,
) {
    val token = style.token(PromptButton.CONFIRM, buttons)
    val button = token.spoken
    val action = if (session.isRom) "Resume" else "Return to app"
}

/** Artwork stays still at rest. Publish a complete scene in a single frame. */
class Hero internal constructor(
    context: Context,
    private val home: Home,
    internal val panel: PanelLayout,
) :
    SurfaceView(context), SurfaceHolder.Callback, Choreographer.FrameCallback {
    private val wide = panel.wide
    private val colors: Palette
    private val draw: Studio
    private val statusBar: StatusBar
    private val w = panel.width
    private val h = panel.height
    val frame: FrameLayout
    private val artworkView: SurfaceView
    private val videoSnap: VideoSnapPlayer
    private val ambientOverlay: AmbientOverlay
    private val touchLayer: TouchLayer
    private var transitionStart = 0L
    private var lastSwap = 0L
    private var shown = false
    private var zooming = false
    private var strip = 0
    private var artWidth = 0
    private var artHeight = 0
    private var previous: Status? = null
    private var previousSurface: Surface? = null
    private var previousOverlay: Surface? = null
    private var overlay: SurfaceControl? = null
    private var layer: Surface? = null
    private var transaction: SurfaceControl.Transaction? = null
    private val vsync: Choreographer = Choreographer.getInstance()
    @Volatile private var statusLive = false
    @Volatile private var artLive = false
    @Volatile private var pending: Snapshot? = null
    @Volatile private var visible: Entry? = null

    init {
        colors = home.palette
        draw = Studio(context)
        statusBar = StatusBar(draw, colors, wide)
        strip = (panel.heightPx * panel.statusHeight / h).toInt().coerceIn(1, panel.heightPx)
        artWidth = panel.widthPx
        artHeight = (panel.heightPx - strip).coerceAtLeast(1)
        frame =
            object : FrameLayout(context) {
                override fun onSizeChanged(newW: Int, newH: Int, oldW: Int, oldH: Int) {
                    super.onSizeChanged(newW, newH, oldW, oldH)
                    if (newW <= 0 || newH <= 0) return
                    val newStrip = (newH * panel.statusHeight / h).toInt().coerceIn(1, newH)
                    if (newStrip != strip) {
                        strip = newStrip
                        (this@Hero.layoutParams as? LayoutParams)?.let { lp ->
                            if (lp.height != newStrip) {
                                lp.height = newStrip
                                this@Hero.layoutParams = lp
                            }
                        }
                        (artworkView.layoutParams as? LayoutParams)?.let { lp ->
                            if (lp.topMargin != newStrip) {
                                lp.topMargin = newStrip
                                artworkView.layoutParams = lp
                            }
                        }
                    }
                }
            }
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        frame.addView(
            this,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                strip,
                Gravity.TOP,
            ),
        )
        artworkView =
            SurfaceView(context).apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        frame.addView(
            artworkView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ).apply {
                topMargin = strip
            },
        )
        val marginPx = Math.round((if (wide) 32f else 26f) * panel.scale)
        val topPx = Math.round((panel.statusHeight + 2f) * panel.scale)
        val cornerPx = (if (wide) 64f else 50f) * panel.scale
        val videoLp =
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ).apply {
                setMargins(marginPx, topPx, marginPx, marginPx)
            }
        ambientOverlay = AmbientOverlay(context, colors, w, h)
        frame.addView(ambientOverlay)
        touchLayer = TouchLayer(context)
        frame.addView(touchLayer)
        videoSnap =
            VideoSnapPlayer(context, frame, ambientOverlay, videoLp, cornerPx) {
                syncAmbient()
                home.syncSoundscape()
                touchLayer.invalidate()
            }
        getHolder().addCallback(this)
        artworkView.holder.addCallback(
            object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    artLive = true
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    artWidth = width
                    artHeight = height
                    if (overlay != null) {
                        releaseOverlay()
                    }
                    try {
                        val surfaceControl =
                            SurfaceControl.Builder()
                                .setName("KiraKira artwork")
                                .setParent(artworkView.surfaceControl)
                                .setBufferSize(width, height)
                                .setFormat(PixelFormat.RGBX_8888)
                                .setOpaque(true)
                                .setHidden(true)
                                .build()
                        overlay = surfaceControl
                        layer = Surface(surfaceControl)
                        val tx = SurfaceControl.Transaction()
                        transaction = tx
                        tx.setLayer(surfaceControl, 5).setPosition(surfaceControl, 0f, 0f).apply()
                    } catch (failure: RuntimeException) {
                        android.util.Log.w("KiraKira", "Direct artwork transitions unavailable", failure)
                        releaseOverlay()
                    }
                    bind()
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    artLive = false
                    pending = null
                    visible = null
                    pauseEffects()
                    releaseOverlay()
                }
            }
        )
    }

    private data class Status(
        val paper: Bitmap?,
        val progress: String,
        val earned: Int,
        val hardware: HardwareStatus,
        val clock: String,
        val date: String,
        val network: NetworkStatus,
        val collection: String,
        val nowPlaying: String,
    )

    private fun resumeHint(item: Entry?): ResumeHint? {
        if (item == null || item.folder()) return null
        val session = home.nowPlaying.findByKey(item.key) ?: return null
        return ResumeHint(session, home.buttons, home.buttonStyle)
    }

    // Keep the artwork and labels in one snapshot, never a new title over the previous game.
    private inner class Snapshot {
        val item: Entry? = home.browser.highlighted()
        val scene: Artwork.Scene? = home.art.retainScene()
        val tile: Bitmap? = if (item == null) null else home.art.tile(item)
        val subtitle: String = home.subtitle
        val hint = resumeHint(item)
        val status = run {
            val activeNowPlaying = NowPlaying.formatStatusPill(home.nowPlaying.sessions())
            val showCollection =
                item != null &&
                    !home.browser.overview() &&
                    (home.browser.customOrSearch() || activeNowPlaying.isEmpty())
            Status(
                paper = home.art.wallpaper,
                progress = home.progress,
                earned = home.achievements.total(),
                hardware = home.hardwareStatus,
                clock = home.clock,
                date = home.date,
                network = home.networkStatus,
                collection = if (showCollection) home.browser.title() else "",
                nowPlaying = activeNowPlaying,
            )
        }
        val empty: String = if (!home.browser.loaded()) "Opening library…" else home.browser.title()
        private var released = false

        fun release() {
            if (!released) {
                released = true
                scene?.release()
            }
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        statusLive = true
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        strip = height
        previous = null
        previousSurface = null
        bind()
    }

    private fun releaseOverlay() {
        vsync.removeFrameCallback(this)
        zooming = false
        shown = false
        overlay?.let { surface ->
            transaction?.let {
                it.reparent(surface, null).apply()
                it.close()
            }
            transaction = null
            surface.release()
            overlay = null
        }
        layer?.let { old ->
            layer = null
            if (home.heroRenderer.isShutdown()) {
                old.release()
            } else {
                home.heroRenderer.execute(old::release)
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        statusLive = false
        previous = null
        previousSurface = null
        if (!artLive) {
            pending = null
            visible = null
            pauseEffects()
        }
    }

    override fun onDetachedFromWindow() {
        pauseEffects()
        super.onDetachedFromWindow()
    }

    fun isVideoSnapPlaying(): Boolean = videoSnap.isPlaying()

    fun pauseEffects() {
        videoSnap.stop()
        ambientOverlay.setActive(false)
    }

    fun syncEffects() {
        val item = home.browser.highlighted()
        val videoEnabled = VideoSnap.isEnabled(home.prefs)
        val eligible =
            VideoSnap.isEligible(
                enabled = videoEnabled,
                hasVideo = item?.video != null,
                isFolder = item?.folder() != false,
                pagesShowing = home.pages.showing,
                panelsOpen = home.panels.open(),
                moving = home.browser.moving(),
                touchActive = touchLayer.active,
                windowFocused = home.isActiveForeground(),
            )
        videoSnap.schedule(if (eligible) item?.video else null)
        syncAmbient()
    }

    private fun syncAmbient() {
        val showAmbient =
            AmbientParticles.isEnabled(home.prefs) &&
                home.isActiveForeground() &&
                !home.pages.showing &&
                !home.panels.open() &&
                !videoSnap.isPlaying()
        ambientOverlay.setActive(showAmbient)
    }

    override fun doFrame(nanos: Long) {
        if (!artLive) return
        val overlay = overlay ?: return
        val transaction = transaction ?: return
        val zoom = Motion.artworkZoom(nanos / 1000000 - transitionStart)
        transaction
            .setPosition(overlay, -artWidth * zoom * .5f, 0f)
            .setScale(overlay, 1 + zoom, 1 + zoom)
            .apply()
        zooming = zoom > 0f
        if (zooming) {
            vsync.postFrameCallback(this)
        }
    }

    private fun present(snapshot: Snapshot) {
        if (!artLive || snapshot !== pending) return
        val now = SystemClock.uptimeMillis()
        val animate =
            !touchLayer.active &&
                visible !== snapshot.item &&
                now - lastSwap > 290 &&
                ValueAnimator.areAnimatorsEnabled()
        val changed = visible !== snapshot.item
        if (changed) {
            lastSwap = now
        }
        visible = snapshot.item
        refreshPreview()
        syncEffects()
        val overlay = overlay
        if (overlay == null || shown && (!changed || !animate && !zooming)) return
        vsync.removeFrameCallback(this)
        if (!shown) {
            transaction?.setVisibility(overlay, true)
        }
        shown = true
        transitionStart = if (animate) now else now - Motion.ARTWORK_MS
        doFrame(now * 1000000)
    }

    fun bind() {
        if (!statusLive && !artLive) return
        val snapshot = Snapshot()
        val item = snapshot.item
        if (
            item != null &&
                home.art.expectsScene(item) &&
                (snapshot.scene == null || snapshot.scene.item !== item)
        ) {
            snapshot.release()
            pending = null
            return
        }
        pending = snapshot
        val target = layer
        val stripHeight = strip
        val fullHeight = maxOf(stripHeight + artHeight, panel.heightPx)
        val drawStatus = statusLive
        val drawArt = artLive
        if (home.heroRenderer.isShutdown()) {
            snapshot.release()
            return
        }
        home.heroRenderer.execute {
            try {
                if ((!statusLive && !artLive) || snapshot !== pending) return@execute
                if (drawStatus && statusLive) {
                    val statusHolder = getHolder()
                    val baseSurface = statusHolder.surface
                    if (
                        snapshot.status != previous ||
                            baseSurface !== previousSurface ||
                            target !== previousOverlay
                    ) {
                        val c = statusHolder.lockCanvas()
                        if (c != null) {
                            try {
                                c.scale(c.width / w, fullHeight / h)
                                if (snapshot.status.paper == null) {
                                    c.drawColor(colors.canvas)
                                } else {
                                    draw.bitmap(c, snapshot.status.paper, 0f, 0f, w, h, true)
                                }
                                status(c, snapshot.status)
                            } finally {
                                statusHolder.unlockCanvasAndPost(c)
                            }
                            previous = snapshot.status
                            previousSurface = baseSurface
                            previousOverlay = target
                        }
                    }
                }
                if (drawArt && artLive) {
                    if (target != null) {
                        val canvas: Canvas
                        try {
                            canvas = target.lockCanvas(null)
                        } catch (failure: RuntimeException) {
                            home.main.post {
                                if (artLive && layer === target) {
                                    releaseOverlay()
                                    bind()
                                }
                            }
                            return@execute
                        }
                        try {
                            canvas.translate(0f, (-stripHeight).toFloat())
                            canvas.scale(canvas.width / w, (canvas.height + stripHeight) / h)
                            drawOverlayBackdrop(canvas, snapshot)
                            content(canvas, snapshot)
                        } finally {
                            target.unlockCanvasAndPost(canvas)
                        }
                    } else {
                        val artHolder = artworkView.holder
                        val canvas = artHolder.lockCanvas()
                        if (canvas != null) {
                            try {
                                canvas.translate(0f, (-stripHeight).toFloat())
                                canvas.scale(canvas.width / w, (canvas.height + stripHeight) / h)
                                drawOverlayBackdrop(canvas, snapshot)
                                content(canvas, snapshot)
                            } finally {
                                artHolder.unlockCanvasAndPost(canvas)
                            }
                        }
                    }
                    home.main.post { present(snapshot) }
                }
            } finally {
                snapshot.release()
            }
        }
    }

    private fun drawOverlayBackdrop(c: Canvas, data: Snapshot) {
        val paper = data.status.paper
        if (paper == null) {
            c.drawColor(colors.canvas)
            return
        }
        val bounds =
            if (data.item != null && !data.item.folder()) data.scene?.posterBounds() else null
        if (bounds == null) {
            draw.bitmap(c, paper, 0f, 0f, w, h, true)
            return
        }
        val radius = (if (wide) 64f else 50f) + 2f
        c.save()
        // Exclude the opaque interior of the rounded poster to skip ~90% of the software blit.
        c.clipOutRect(bounds.left + radius, bounds.top, bounds.right - radius, bounds.bottom)
        c.clipOutRect(bounds.left, bounds.top + radius, bounds.right, bounds.bottom - radius)
        draw.bitmap(c, paper, 0f, 0f, w, h, true)
        c.restore()
    }

    private fun content(c: Canvas, data: Snapshot) {
        content(
            c,
            draw,
            data.item,
            data.scene,
            data.tile,
            data.subtitle,
            data.empty,
            data.hint,
        )
    }

    private fun drawMetadataPill(
        c: Canvas,
        draw: Studio,
        text: String,
        baseline: Float,
        textSize: Float,
        pillHeight: Float,
        system: Platform?,
    ) {
        if (text.isEmpty()) return
        val subW = draw.measure(text, textSize, draw.bold)
        val pillHalf = subW * .5f + 34f
        val pillMid = baseline - textSize * .35f
        val pillColors = if (system == null) null else draw.systemPillColors(system.folder, colors.dark)
        val fillTint = pillColors?.get(0) ?: colors.color(0x88ffffff.toInt(), 0x42242e44)
        val rimTint = pillColors?.get(1) ?: colors.color(0xd8ffffff.toInt(), 0x38d2e6ff)
        val textTint = pillColors?.get(2) ?: colors.muted
        draw.box(c, w / 2 - pillHalf, pillMid - pillHeight, w / 2 + pillHalf, pillMid + pillHeight, pillHeight, fillTint)
        draw.edge(c, w / 2 - pillHalf, pillMid - pillHeight, w / 2 + pillHalf, pillMid + pillHeight, pillHeight, rimTint, 1.8f)
        draw.label(c, text, w / 2, baseline, textSize, textTint, draw.bold, CENTER)
    }

    private fun drawEmptyHeroStage(c: Canvas, draw: Studio, empty: String) {
        val onboarding = home.browser.loaded() && home.emptyLibrary() != null
        val stageSize = if (wide) 256f else 216f
        val cy = h * (if (onboarding) .40f else .43f)
        draw.drawStageGlass(c, w / 2, cy, stageSize, colors, home.art.litGlass, home.art.halo)
        if (onboarding) {
            draw.glyph(c, "game-controller-fill", w / 2, cy + 4f, stageSize * .50f, colors.accent)
            draw.sparkle(c, w / 2 + stageSize * .28f, cy - stageSize * .24f, stageSize * .085f, colors.starGold, 10f)
            draw.sparkle(c, w / 2 - stageSize * .27f, cy - stageSize * .20f, stageSize * .055f, colors.blue, -14f)
            val headlineY = cy + stageSize * .80f
            draw.fit(c, "KiraKira", w / 2, headlineY, if (wide) 76f else 64f, w - 160f, colors.ink, CENTER)
            val sub =
                if (home.hasSecondDisplay()) "Browse below  ·  Artwork & progress above  ·  Select to swap"
                else "Fast console library for ES-DE games and artwork"
            draw.fit(c, sub, w / 2, headlineY + (if (wide) 68f else 58f), if (wide) 36f else 31f, w - 180f, colors.muted, CENTER)
            return
        }
        val tabGlyph =
            when (home.browser.tab) {
                Browser.FAVORITES -> "heart-fill" to colors.toolbar[1]
                Browser.RECENT -> "clock-counter-clockwise-bold" to colors.toolbar[2]
                Browser.SEARCH -> "magnifying-glass-bold" to colors.toolbar[4]
                Browser.APPS -> "squares-four-fill" to colors.toolbar[5]
                else -> "folder-open-fill" to colors.accent
            }
        draw.glyph(c, tabGlyph.first, w / 2, cy, stageSize * .48f, tabGlyph.second)
        draw.fit(c, empty, w / 2, cy + stageSize * .82f, if (wide) 64f else 56f, w - 160f, colors.ink, CENTER)
    }

    private fun drawResumeHint(c: Canvas, draw: Studio, hint: ResumeHint) {
        val size = if (wide) 34f else 30f
        val keyRadius = size * .62f
        val capW = PromptBarRenderer.measureCapWidth(draw, hint.token, keyRadius)
        val keySpace = capW + 14f
        val textW = draw.measure(hint.action, size, draw.bold)
        val pillHalf = (textW + keySpace) * .5f + 22f
        val pillMid = h - if (wide) 68f else 60f
        val pillH = if (wide) 29f else 26f
        draw.box(
            c,
            w / 2 - pillHalf,
            pillMid - pillH,
            w / 2 + pillHalf,
            pillMid + pillH,
            pillH,
            Palette.withAlpha(colors.panel, 0xe4),
        )
        draw.edge(
            c,
            w / 2 - pillHalf,
            pillMid - pillH,
            w / 2 + pillHalf,
            pillMid + pillH,
            pillH,
            colors.color(0xaa00b36b.toInt(), 0x8836e89b.toInt()),
            2.2f,
        )
        val startX = w / 2 - (textW + keySpace) / 2
        PromptBarRenderer.drawCap(
            c,
            draw,
            colors,
            hint.token,
            startX + capW * .5f,
            pillMid,
            keyRadius,
            hint.style,
        )
        draw.label(c, hint.action, startX + keySpace, pillMid + size * .35f, size, colors.ink, draw.bold, LEFT)
    }

    private fun content(
        c: Canvas,
        draw: Studio,
        item: Entry?,
        scene: Artwork.Scene?,
        tile: Bitmap?,
        subtitle: String,
        empty: String,
        hint: ResumeHint?,
    ) {
        if (item == null) {
            drawEmptyHeroStage(c, draw, empty)
            return
        }
        if (item.folder()) {
            val wash = scene?.wash
            if (wash != null) {
                draw.stretchBitmap(c, wash, 0f, 0f, w, h)
            }
            val gallery = scene?.backdrop
            val hasGallery = gallery != null
            if (gallery != null) {
                c.drawBitmap(
                    gallery,
                    (w - gallery.width) / 2f,
                    (if (wide) 178f else 169f) + panel.extraHeight * .4f,
                    draw.pen,
                )
            } else {
                val stageSize = if (wide) 356f else 296f
                val cy = (if (wide) 432f else 390f) + panel.extraHeight * .42f
                draw.drawStageGlass(c, w / 2, cy, stageSize, colors, home.art.litGlass, home.art.halo)
                val sys = item.system
                if (sys?.portrait != null) {
                    c.save()
                    c.translate(w / 2, cy)
                    val pScale = stageSize / 236f
                    c.scale(pScale, pScale)
                    draw.portrait(c, sys)
                    c.restore()
                } else {
                    draw.glyph(c, "folder-open-fill", w / 2, cy, stageSize * .48f, colors.accent)
                }
            }
            val size = if (wide) 82f else 68f
            val baseline = (if (wide) 804f else 724f) + panel.extraHeight * .65f
            val name = item.title
            // Show the folder glyph only for personal folders; let console platforms stand cleanly.
            if (item.system == null && hasGallery) {
                val extent = minOf(w - 230, draw.measure(name, size, draw.bold))
                val start = (w - extent - size * 1.25f) / 2
                draw.glyph(
                    c,
                    "folder-open",
                    start + size * .5f,
                    baseline - size * .35f,
                    size * 1.08f,
                    colors.accent,
                )
                draw.fit(c, name, start + size * 1.25f, baseline, size, extent, colors.ink, LEFT)
            } else {
                draw.fit(c, name, w / 2, baseline, size, w - 180f, colors.ink, CENTER)
            }
            drawMetadataPill(
                c = c,
                draw = draw,
                text = subtitle,
                baseline = baseline + if (wide) 86f else 80f,
                textSize = if (wide) 40f else 36f,
                pillHeight = if (wide) 29f else 26f,
                system = item.system,
            )
            return
        }
        when {
            scene == null || scene.usesTile -> {
                val stageSize = if (wide) 340f else 286f
                val cy = h * .42f
                draw.drawStageGlass(c, w / 2, cy, stageSize, colors, home.art.litGlass, home.art.halo)
                val inner = stageSize * .86f
                if (item.rom != null && item.cover == null && !home.art.mayHaveEmbeddedArt(item)) {
                    draw.drawCartridgeFace(c, item.title, w / 2, cy, inner, colors, showTitle = false)
                } else {
                    val half = inner * .5f
                    draw.bitmap(c, tile, w / 2 - half, cy - half, w / 2 + half, cy + half, false)
                }
                val titleSize = if (wide) 64f else 54f
                val baseline = cy + stageSize * .78f
                draw.fit(
                    c,
                    Studio.displayFallbackTitle(item.title),
                    w / 2,
                    baseline,
                    titleSize,
                    w - 180f,
                    colors.ink,
                    CENTER,
                )
                val subLabel = item.system?.title ?: "Android app"
                drawMetadataPill(
                    c = c,
                    draw = draw,
                    text = subLabel,
                    baseline = baseline + if (wide) 74f else 66f,
                    textSize = if (wide) 35f else 31f,
                    pillHeight = if (wide) 26f else 23f,
                    system = item.system,
                )
            }
            scene.logo != null ->
                draw.bitmap(c, scene.logo, 180f, h * .23f, w - 180, h * .76f, false)
            else -> scene.drawPoster(c, draw, colors, wide)
        }
        if (hint != null) {
            drawResumeHint(c, draw, hint)
        }
    }

    private fun status(c: Canvas, data: Status) {
        val trophies =
            when {
                data.progress.isNotEmpty() -> data.progress.removeSuffix(" earned")
                data.earned > 0 -> data.earned.toString()
                else -> ""
            }
        statusBar.draw(
            c,
            w,
            data.network,
            data.date,
            data.clock,
            data.hardware.battery,
            trophies,
            data.collection,
            data.nowPlaying,
            shortcuts = true,
            hardware = data.hardware,
        )
    }

    internal val statusFocus get() = touchLayer.focusedTarget?.action

    internal fun focusStatus(target: StatusTarget?) {
        touchLayer.focusedTarget = target
        touchLayer.focusStarted = SystemClock.uptimeMillis()
        touchLayer.invalidate()
        touchLayer.access.changed()
        touchLayer.access.announceSelection()
    }

    internal fun statusTargets() = touchLayer.statusTargets()

    fun controlsChanged() {
        statusFocus?.let { action ->
            // The clock can change width, or the last session can disappear while a sheet is open.
            val targets = statusTargets()
            touchLayer.focusedTarget = targets.firstOrNull { it.action == action }
                ?: targets.first { it.action == StatusAction.QUICK_CONTROLS }
            touchLayer.invalidate()
        }
        touchLayer.access.changed()
    }

    fun selectionChanged() {
        videoSnap.stop()
        if (!touchLayer.committing) {
            touchLayer.reset()
        }
    }

    fun refreshPreview() {
        if (touchLayer.active) {
            touchLayer.invalidate()
        }
    }

    // The static artwork surface stays intact. Only touch motion draws these cached scenes on
    // the hardware canvas, without blocking the main thread on a Surface buffer or a decode.
    private inner class TouchLayer(context: Context) : View(context) {
        private val painter: Studio
        private val touch = TouchDrag()
        private val pull = Slide(0f)
        private var pager: Pager? = null
        var active = false
        var committing = false
        private var held = false
        private var caught = false
        private var longPressed = false
        private var entries: MutableList<Entry>? = null
        private var tray = false
        val access: CanvasAccess
        private val hold = Runnable { triggerLongPress() }

        init {
            painter = Studio(context)
            access = CanvasAccess(this, w, h, ::describe)
        }

        override fun getAccessibilityNodeProvider(): CanvasAccess = access

        override fun dispatchHoverEvent(event: MotionEvent): Boolean =
            access.hover(event) || super.dispatchHoverEvent(event)

        private fun currentCollectionLabel(): String {
            val b = home.browser
            val item = b.highlighted()
            val activeNowPlaying = NowPlaying.formatStatusPill(home.nowPlaying.sessions())
            return if (
                item != null &&
                    !b.overview() &&
                    (b.customOrSearch() || activeNowPlaying.isEmpty())
            ) b.title()
            else ""
        }

        private fun measureStatusLayout(): StatusBar.Layout {
            val earned = if (home.progress.isEmpty()) home.achievements.total() else 0
            val trophies =
                when {
                    home.progress.isNotEmpty() -> home.progress.removeSuffix(" earned")
                    earned > 0 -> earned.toString()
                    else -> ""
                }
            return StatusBar.measure(
                draw = painter,
                width = w,
                wide = wide,
                network = home.networkStatus,
                date = home.date,
                clock = home.clock,
                trophies = trophies,
                shortcuts = true,
                hardware = home.hardwareStatus,
            )
        }

        private fun activeNowPlayingPillLayout(
            layout: StatusBar.Layout = measureStatusLayout(),
        ): Pair<String, StatusBar.NowPlayingPillLayout>? {
            val collection = currentCollectionLabel()
            val pill = NowPlaying.formatStatusPill(home.nowPlaying.sessions())
            if (!StatusBar.showsNowPlayingPill(collection, pill)) return null
            val bounds = layout.nowPlaying(painter.measure(pill, 36f, painter.bold)) ?: return null
            return pill to bounds
        }

        var focusedTarget: StatusTarget? = null
        var focusStarted = 0L

        fun statusTargets(): List<StatusTarget> {
            val layout = measureStatusLayout()
            return layout.targets(activeNowPlayingPillLayout(layout)?.second)
        }

        private fun drawStatusFocus(c: Canvas) {
            val target = focusedTarget ?: return
            if (home.pages.showing || home.panels.open()) return
            val action = target.action
            val y = if (wide) 69f else 60f
            val r = if (wide) 41f else 36f
            val t = if (ValueAnimator.areAnimatorsEnabled()) {
                ((drawingTime - focusStarted) / 145f).coerceIn(0f, 1f)
            } else 1f
            if (t < 1f) postInvalidateOnAnimation()
            val spread = (1f - t) * 7f
            val x = target.center
            c.save()
            c.scale(width / w, height / h)
            painter.edge(
                c, target.left - spread, y - r - spread, target.right + spread,
                y + r + spread, r, Palette.withAlpha(colors.accent, 80), 12f,
            )
            painter.edge(c, target.left, y - r, target.right, y + r, r, colors.accentInk, 4f)
            painter.jellyPill(c, x - 19f, y + r - 4f, x + 19f, y + r + 4f, colors.accent, colors.accentGlow)
            val tipWidth = painter.measure(action.label, 28f, painter.bold) + 44f
            val tipX = x.coerceIn(tipWidth / 2 + 16f, w - tipWidth / 2 - 16f)
            val tipY = y + r + 40f
            painter.box(c, tipX - tipWidth / 2, tipY - 25f, tipX + tipWidth / 2, tipY + 25f, 25f, colors.panel)
            painter.center(c, action.label, tipX, tipY + 10f, 28f, colors.ink)
            c.restore()
        }

        private fun describe(out: CanvasAccess) {
            val b = home.browser
            if (home.pages.showing || home.panels.open() || !b.loaded() || b.moving()) return
            val top = panel.statusHeight
            val total = if (home.progress.isEmpty()) home.achievements.total() else 0
            val statusLayout = measureStatusLayout()
            val pillMatch = activeNowPlayingPillLayout(statusLayout)
            val rightStart = pillMatch?.second?.right ?: (w / 2)
            val leftEnd = pillMatch?.second?.left ?: (w / 2)
            out.add(
                    "home",
                    StatusBar.homeLabel(home.networkStatus, home.progress, total),
                    0f,
                    0f,
                    leftEnd,
                    top,
                    { home.tab(Shelf.HOME) },
                )
                .selected(focusedTarget?.action == StatusAction.HOME)
                .extra("Menu", home.pages::menu)
            if (pillMatch != null) {
                val (nowPlayingPill, pillBounds) = pillMatch
                out.add(
                    "nowPlaying",
                    "Now playing, $nowPlayingPill",
                    pillBounds.left,
                    0f,
                    pillBounds.right,
                    top,
                    home.panels::nowPlaying,
                ).selected(focusedTarget?.action == StatusAction.NOW_PLAYING)
            }
            out.add(
                "quickControls",
                StatusBar.quickControlsLabel(home.date, home.clock, home.hardwareStatus),
                rightStart,
                0f,
                statusLayout.end,
                top,
                home.panels::quickControls,
            ).selected(focusedTarget?.action == StatusAction.QUICK_CONTROLS)
            out.add(
                "settings",
                "Open settings",
                statusLayout.end,
                0f,
                w,
                top,
                home.pages::settings,
            ).selected(focusedTarget?.action == StatusAction.SETTINGS)
            val item = b.highlighted()
            if (item == null) {
                out.add("empty", b.title(), 0f, top, w, h, null)
                return
            }
            var label = CanvasAccess.label(item)
            if (home.progress.isNotEmpty()) {
                label += ", " + home.progress.replace(" / ", " of ")
            }
            resumeHint(item)?.let { label += ", ${it.button}, ${it.action}" }
            val action =
                if (item.folder()) "Open "
                else if (item.rom == null) "App info for " else "Game details for "
            val artwork = out.add("art/" + item.key, action + label, 0f, top, w, h, home::details)
            val hasHero =
                item.hero != null ||
                    home.art.hasBackdrop(item)
            if (hasHero && item.logo != null) {
                artwork.hold(if (item.hideLogo) "Show logo" else "Hide logo", home::toggleLogo)
            }
            val titles = if (b.inTray()) b.tray else b.items
            if (titles.size > 1) {
                out.pages { step ->
                    if (b.inTray()) {
                        home.focusTray(Math.floorMod(b.quick + step, titles.size))
                    } else {
                        home.tool = -1
                        b.go(Math.floorMod(b.cursor + step, titles.size))
                        home.changed()
                    }
                }
            }
        }

        private fun cancelHold() {
            removeCallbacks(hold)
        }

        private fun triggerLongPress() {
            if (
                !held ||
                    !isAttachedToWindow ||
                    home.pages.showing ||
                    home.panels.open() ||
                    home.browser.moving() ||
                    !home.browser.loaded()
            )
                return
            val item = visible
            if (item == null || item !== home.browser.highlighted()) return
            longPressed = true
            val hasHero =
                item.hero != null ||
                    home.art.hasBackdrop(item)
            if (hasHero && item.logo != null) {
                home.soundscape.longPress(this)
                home.toggleLogo()
            }
        }

        override fun onDetachedFromWindow() {
            cancelHold()
            super.onDetachedFromWindow()
        }

        fun reset() {
            cancelHold()
            touch.stop()
            held = false
            longPressed = false
            pager = null
            entries = null
            pull.snapTo(0f)
            if (active) {
                home.art.finishHeroPreview()
                active = false
                invalidate()
            }
        }

        override fun onDraw(c: Canvas) {
            drawStatusFocus(c)
            if (!active) {
                if (videoSnap.isPlaying()) {
                    resumeHint(home.browser.highlighted())?.let { liveHint ->
                        c.save()
                        c.scale(width / w, height / h)
                        drawResumeHint(c, painter, liveHint)
                        c.restore()
                    }
                }
                return
            }
            val enabled = ValueAnimator.areAnimatorsEnabled()
            val pager = pager
            val entries = entries
            var moving = pull.animate(drawingTime, enabled)
            if (pager != null) {
                moving = moving or pager.animate(drawingTime, enabled)
            }
            if (!moving && !held && visible === home.browser.highlighted()) {
                reset()
                return
            }
            if (moving) {
                postInvalidateOnAnimation()
            }
            c.scale(width / w, height / h)
            val top = panel.statusHeight
            c.clipRect(0f, top, w, h)
            val paper = home.art.wallpaperForDraw(hardware = true)
            if (paper == null) {
                c.drawColor(colors.canvas)
            } else {
                painter.bitmap(c, paper, 0f, 0f, w, h, true)
            }
            if (pull.position != 0f) {
                painter.pullHint(c, colors, w, top, h, pull.position, "Library")
                c.translate(0f, pull.position)
            }
            if (pager == null || entries == null) {
                scene(c, home.browser.highlighted(), 0f)
            } else {
                val dx = pager.offset()
                scene(c, entries[pager.page()], dx)
                if (dx != 0f) {
                    val step = if (dx < 0) 1 else -1
                    scene(c, entries[pager.relative(step)], dx + step * w)
                }
            }
        }

        private fun scene(c: Canvas, item: Entry?, dx: Float) {
            c.save()
            c.translate(dx, 0f)
            c.clipRect(0f, 0f, w, h)
            if (item == null) {
                painter.fit(
                    c,
                    home.browser.title(),
                    w / 2,
                    h * .52f,
                    68f,
                    w - 160,
                    colors.ink,
                    CENTER,
                )
            } else {
                val subtitle =
                    if (item.folder())
                        item.countLabel()
                    else ""
                content(
                    c,
                    painter,
                    item,
                    home.art.preview(item),
                    home.art.tile(item),
                    subtitle,
                    "",
                    resumeHint(item),
                )
            }
            c.restore()
        }

        private fun swipe() {
            val b = home.browser
            val pager =
                pager
                    ?: run {
                        tray = b.inTray()
                        val items = if (tray) b.tray else b.items
                        if (items.size < 2) return
                        entries = items
                        Pager(items.size, if (tray) b.quick else b.cursor, w).also { pager = it }
                    }
            pager.dragBy(touch.stepX)
            if (touch.ended) {
                val target = pager.finish(touch.cancelled, touch.speedX, touch.time)
                val current = if (tray) b.quick else b.cursor
                if (target != current) {
                    home.soundscape.focus(pager.lastStep, this)
                    committing = true
                    if (tray) {
                        home.focusTray(target)
                    } else {
                        home.tool = -1
                        b.go(target)
                        home.changed()
                    }
                    committing = false
                }
            }
            active = true
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (home.pages.showing || home.panels.open() || home.browser.moving() || !home.browser.loaded()) {
                reset()
                return true
            }
            if (!touch.read(this, event, w, h)) return true
            held = !touch.ended
            if (touch.down) {
                home.clearStatusFocus()
                videoSnap.stop()
                cancelHold()
                longPressed = false
                caught = pager?.grab() == true
                if (pull.grab()) {
                    caught = true
                }
                if (!caught && touch.startY >= panel.statusHeight) {
                    postDelayed(hold, LONG_PRESS_MS)
                }
                return true
            }
            if (touch.ended || touch.horizontal || touch.vertical) {
                cancelHold()
            }
            if (longPressed) {
                if (touch.ended) {
                    longPressed = false
                }
                return true
            }
            if (touch.horizontal || caught && pager != null) {
                if (pull.position != 0f) {
                    pull.settle(0f, touch.time)
                }
                swipe()
            } else if (touch.vertical || caught) {
                pull.drag(touch.stepY, -h, 0f)
                active = true
                if (touch.ended) {
                    pull.settle(0f, touch.time)
                    if (!touch.cancelled && pull.position < -115) {
                        home.pages.menu()
                    }
                }
                invalidate()
            } else if (touch.ended && !touch.cancelled) {
                // Status controls work even when the collection is empty or its artwork is loading.
                if (touch.startY < panel.statusHeight) {
                    val statusLayout = measureStatusLayout()
                    val pillBounds = activeNowPlayingPillLayout(statusLayout)?.second
                    when {
                        pillBounds != null && touch.startX in pillBounds.left..pillBounds.right ->
                            home.panels.nowPlaying()
                        touch.startX < w / 2 -> home.tab(Shelf.HOME)
                        touch.startX >= statusLayout.end -> home.pages.settings()
                        else -> home.panels.quickControls()
                    }
                } else if (visible != null && visible === home.browser.highlighted()) {
                    home.details()
                }
            }
            return true
        }
    }

    companion object {
        private const val LONG_PRESS_MS = 500L
    }
}
