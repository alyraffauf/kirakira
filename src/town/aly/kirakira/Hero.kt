package town.aly.kirakira

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.Paint.Align.*
import android.os.SystemClock
import android.view.*
import android.widget.FrameLayout

/** Artwork stays still at rest. Publish a complete scene in a single frame. */
class Hero(context: Context, private val home: Home, private val wide: Boolean) :
    SurfaceView(context), SurfaceHolder.Callback, Choreographer.FrameCallback {
    private val colors: Palette
    private val draw: Studio
    internal val panel = PanelLayout.forWindow(context, wide)
    private val w = panel.width
    private val h = panel.height
    val frame: FrameLayout
    private val touchLayer: TouchLayer
    private var transitionStart = 0L
    private var lastSwap = 0L
    private var shown = false
    private var zooming = false
    private var strip = 0
    @Volatile private var previous: StatusKey? = null
    private var overlay: SurfaceControl? = null
    private var layer: Surface? = null
    private var transaction: SurfaceControl.Transaction? = null
    private val vsync: Choreographer = Choreographer.getInstance()
    @Volatile private var live = false
    @Volatile private var pending: Snapshot? = null
    @Volatile private var visible: Entry? = null

    init {
        colors = home.palette
        draw = Studio(context)
        frame = FrameLayout(context)
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        frame.addView(this)
        touchLayer = TouchLayer(context)
        frame.addView(touchLayer)
        getHolder().addCallback(this)
    }

    private class StatusKey(
        val paper: Bitmap?,
        val progress: String,
        val earned: Int,
        val battery: Int,
        val clock: String,
        val online: Boolean,
        val collection: String,
    )

    // Keep the artwork and labels in one snapshot, never a new title over the previous game.
    private inner class Snapshot {
        val item: Entry? = home.browser.highlighted()
        val scene: Artwork.Scene? = home.art.current?.takeIf { it.retain() }
        val tile: Bitmap? = if (item == null) null else home.art.tile(item)
        val paper: Bitmap? = home.art.wallpaper
        val online: Boolean = home.online
        val subtitle: String = home.subtitle
        val clock: String = home.clock
        val date: String = home.date
        val progress: String = home.progress
        val earned: Int = home.achievements.total()
        val collection: String =
            if (
                item != null &&
                    (home.browser.shelf.custom(home.browser.tab) || home.browser.tab == "search")
            )
                home.browser.title()
            else ""
        val battery: Int = home.battery
        val empty: String = if (!home.browser.loaded()) "Opening library…" else home.browser.title()
        private var released = false

        fun release() {
            if (!released) {
                released = true
                scene?.release()
            }
        }

        fun statusKey() = StatusKey(paper, progress, earned, battery, clock, online, collection)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        live = true
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        strip = (height * (if (wide) 116 else 106) / h).toInt()
        if (overlay != null) {
            releaseOverlay()
        }
        if (ValueAnimator.areAnimatorsEnabled()) {
            try {
                val overlay =
                    SurfaceControl.Builder()
                        .setName("KiraKira artwork")
                        .setParent(getSurfaceControl())
                        .setBufferSize(width, height - strip)
                        .setFormat(PixelFormat.RGB_565)
                        .setOpaque(true)
                        .setHidden(true)
                        .build()
                this.overlay = overlay
                layer = Surface(overlay)
                val transaction = SurfaceControl.Transaction()
                this.transaction = transaction
                transaction.setLayer(overlay, 5).setPosition(overlay, 0f, strip.toFloat()).apply()
            } catch (failure: RuntimeException) {
                android.util.Log.w("KiraKira", "Direct artwork transitions unavailable", failure)
                releaseOverlay()
            }
        }
        bind()
    }

    private fun releaseOverlay() {
        vsync.removeFrameCallback(this)
        previous = null
        zooming = false
        shown = zooming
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
        live = false
        pending = null
        visible = null
        releaseOverlay()
    }

    override fun doFrame(nanos: Long) {
        if (!live) return
        val overlay = overlay ?: return
        val transaction = transaction ?: return
        val t = Motion.progress(nanos / 1000000 - transitionStart, 374)
        val u = 1 - t
        val zoom = .039f * u * u * u * u
        transaction
            .setPosition(
                overlay,
                -width * zoom * .5f,
                strip - (height - strip) * zoom * .35f,
            )
            .setScale(overlay, 1 + zoom, 1 + zoom)
            .apply()
        zooming = t < 1
        if (zooming) {
            vsync.postFrameCallback(this)
        }
    }

    private fun present(snapshot: Snapshot) {
        if (!live || snapshot !== pending) return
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
        val overlay = overlay
        if (overlay == null || shown && (!changed || !animate && !zooming)) return
        vsync.removeFrameCallback(this)
        if (!shown) {
            transaction?.setVisibility(overlay, true)
        }
        shown = true
        transitionStart = if (animate) now else now - 400
        doFrame(now * 1000000)
    }

    private fun statusChanged(data: Snapshot): Boolean {
        val previous = this.previous
        return previous == null ||
            previous.paper !== data.paper ||
            previous.progress != data.progress ||
            previous.earned != data.earned ||
            previous.battery != data.battery ||
            previous.clock != data.clock ||
            previous.online != data.online ||
            previous.collection != data.collection
    }

    fun bind() {
        if (!live) return
        val snapshot = Snapshot()
        val item = snapshot.item
        if (
            item != null &&
                (item.hero != null || item.logo != null) &&
                (snapshot.scene == null || snapshot.scene.item !== item)
        ) {
            snapshot.release()
            pending = null
            return
        }
        pending = snapshot
        val target = layer
        val height = strip
        if (home.heroRenderer.isShutdown()) {
            snapshot.release()
            return
        }
        home.heroRenderer.execute {
            try {
                if (!live || snapshot !== pending) return@execute
                val holder = getHolder()
                if (statusChanged(snapshot) || target == null) {
                    val c = holder.lockCanvas()
                    if (c == null) return@execute
                    try {
                        if (target != null) {
                            c.clipRect(0, 0, c.width, height)
                        }
                        c.scale(c.width / w, c.height / h)
                        if (snapshot.paper == null) {
                            c.drawColor(colors.canvas)
                        } else {
                            draw.bitmap(c, snapshot.paper, 0f, 0f, w, h, true)
                        }
                        status(c, snapshot)
                        if (target == null) {
                            content(c, snapshot)
                        }
                    } finally {
                        holder.unlockCanvasAndPost(c)
                    }
                    previous = snapshot.statusKey()
                }
                if (target != null) {
                    var canvas: Canvas
                    try {
                        canvas = target.lockCanvas(null)
                    } catch (failure: RuntimeException) {
                        home.main.post {
                            if (live && layer === target) {
                                releaseOverlay()
                                bind()
                            }
                        }
                        return@execute
                    }
                    try {
                        canvas.translate(0f, (-height).toFloat())
                        canvas.scale(canvas.width / w, (canvas.height + height) / h)
                        drawOverlayBackdrop(canvas, snapshot)
                        content(canvas, snapshot)
                    } finally {
                        target.unlockCanvasAndPost(canvas)
                    }
                }
                home.main.post { present(snapshot) }
            } finally {
                snapshot.release()
            }
        }
    }

    private fun drawOverlayBackdrop(c: Canvas, data: Snapshot) {
        val paper = data.paper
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
        content(c, draw, data.item, data.scene, data.tile, data.subtitle, data.empty)
    }

    private fun content(
        c: Canvas,
        draw: Studio,
        item: Entry?,
        scene: Artwork.Scene?,
        tile: Bitmap?,
        subtitle: String,
        empty: String,
    ) {
        if (item == null) {
            draw.fit(c, empty, w / 2, h * .52f, 68f, w - 160, colors.ink, CENTER)
            return
        }
        if (item.folder()) {
            if (scene != null && scene.backdrop != null) {
                c.drawBitmap(
                    scene.backdrop,
                    (w - scene.backdrop.width) / 2,
                    (if (wide) 178f else 169f) + panel.extraHeight * .4f,
                    null,
                )
            } else {
                draw.glyphs.draw(c, "folder-open-fill", w / 2, h * .40f, 288f, 0xff4398f4.toInt())
            }
            val size = if (wide) 84f else 70f
            val baseline = (if (wide) 804f else 724f) + panel.extraHeight * .65f
            val name = item.title
            val extent = minOf(w - 230, draw.measure(name, size, draw.bold))
            val start = (w - extent - size * 1.25f) / 2
            if (scene != null && scene.backdrop != null) {
                draw.glyphs.draw(
                    c,
                    "folder-open",
                    start + size * .5f,
                    baseline - size * .35f,
                    size * 1.08f,
                    colors.accent,
                )
                draw.fit(c, name, start + size * 1.25f, baseline, size, extent, colors.ink, LEFT)
            } else {
                draw.fit(c, name, w / 2, baseline, size, extent, colors.ink, CENTER)
            }
            if (subtitle.isNotEmpty()) {
                val subSize = if (wide) 40f else 36f
                val subBaseline = baseline + if (wide) 86f else 80f
                val subW = draw.measure(subtitle, subSize, draw.bold)
                val pillHalf = subW * .5f + 34f
                val pillMid = subBaseline - subSize * .35f
                val pillH = if (wide) 29f else 26f
                val pillColors =
                    item.system?.let { draw.systemPillColors(it.folder, colors.dark) }
                val fillTint =
                    pillColors?.get(0) ?: colors.color(0x88ffffff.toInt(), 0x42242e44)
                val rimTint =
                    pillColors?.get(1) ?: colors.color(0xd8ffffff.toInt(), 0x38d2e6ff)
                val textTint = pillColors?.get(2) ?: colors.muted
                draw.box(
                    c,
                    w / 2 - pillHalf,
                    pillMid - pillH,
                    w / 2 + pillHalf,
                    pillMid + pillH,
                    pillH,
                    fillTint,
                )
                draw.edge(
                    c,
                    w / 2 - pillHalf,
                    pillMid - pillH,
                    w / 2 + pillHalf,
                    pillMid + pillH,
                    pillH,
                    rimTint,
                    1.8f,
                )
                draw.label(c, subtitle, w / 2, subBaseline, subSize, textTint, draw.bold, CENTER)
            }
            return
        }
        if (scene != null && scene.backdrop != null) {
            scene.drawPoster(c, draw, colors, wide)
        } else if (scene != null && scene.logo != null) {
            draw.bitmap(c, scene.logo, 180f, h * .23f, w - 180, h * .76f, false)
        } else {
            draw.bitmap(c, tile, w / 2 - 218, h * .52f - 218, w / 2 + 218, h * .52f + 218, false)
        }
    }

    private fun status(c: Canvas, data: Snapshot) {
        val y = if (wide) 70f else 60f
        val pillH = 33f
        val pillBg = colors.statusPillBg
        val pillRim = colors.statusPillRim
        val pillShadow = colors.color(0x14283040, 0x40000000)

        val netLabel = if (data.online) "Internet" else "Offline"
        val count =
            if (data.progress.isEmpty()) data.earned.toString()
            else data.progress.replace(" earned", "")
        val showTrophy = data.progress.isNotEmpty() || data.earned > 0
        val leftEnd =
            if (showTrophy) 380f + draw.measure(count, 40f, draw.bold) + 34f
            else 123f + draw.measure(netLabel, 40f, draw.bold) + 34f
        draw.box(c, 40f, y - pillH + 3f, leftEnd, y + pillH + 4f, pillH, pillShadow)
        draw.box(c, 40f, y - pillH, leftEnd, y + pillH, pillH, pillBg)
        draw.edge(c, 40f, y - pillH, leftEnd, y + pillH, pillH, pillRim, 2f)

        val dateW = draw.measure(data.date, 40f, draw.regular)
        val rightStart = w - 399f - dateW - 34f
        draw.box(c, rightStart, y - pillH + 3f, w - 30f, y + pillH + 4f, pillH, pillShadow)
        draw.box(c, rightStart, y - pillH, w - 30f, y + pillH, pillH, pillBg)
        draw.edge(c, rightStart, y - pillH, w - 30f, y + pillH, pillH, pillRim, 2f)

        val netTint = if (data.online) colors.accentInk else colors.muted
        draw.glyphs.draw(c, "wifi-high-bold", 82f, y, 52f, netTint)
        draw.label(c, netLabel, 123f, y + 14, 40f, netTint, draw.bold, LEFT)
        if (showTrophy) {
            draw.glyphs.draw(c, "trophy-fill", 339f, y, 50f, colors.starGold)
            draw.label(c, count, 380f, y + 14, 40f, colors.ink, draw.bold, LEFT)
        }
        if (data.collection.isNotEmpty() && wide) {
            val colW = minOf(630f, draw.measure(data.collection, 38f, draw.bold))
            val half = colW * .5f + 34f
            draw.box(c, w / 2 - half, y - 30f + 3f, w / 2 + half, y + 30f + 4f, 30f, pillShadow)
            draw.box(c, w / 2 - half, y - 30f, w / 2 + half, y + 30f, 30f, pillBg)
            draw.edge(c, w / 2 - half, y - 30f, w / 2 + half, y + 30f, 30f, pillRim, 1.8f)
            draw.fit(c, data.collection, w / 2, y + 13, 38f, 630f, colors.muted, CENTER)
        }
        draw.label(c, data.clock, w - 164, y + 14, 40f, colors.ink, draw.bold, RIGHT)
        draw.label(c, data.date, w - 399, y + 14, 40f, colors.ink, draw.regular, RIGHT)
        // Plump glossy pill battery harmonized with the active theme.
        draw.box(
            c,
            w - 129,
            y - 19,
            w - 63,
            y + 19,
            13f,
            Palette.withAlpha(colors.ink, if (colors.dark) 0x1a else 0x14),
        )
        draw.edge(c, w - 129, y - 19, w - 63, y + 19, 13f, colors.muted, 3.2f)
        draw.box(c, w - 59, y - 7.5f, w - 52, y + 7.5f, 4f, colors.muted)
        val chargeW = maxOf(6f, data.battery * .53f)
        val chargeTint =
            when {
                data.battery < 15 -> 0xffff5a72.toInt()
                data.battery < 30 -> colors.starGold
                else -> colors.accent
            }
        draw.box(c, w - 122, y - 12, w - 122 + chargeW, y + 12, 8f, chargeTint)
        if (chargeW > 14f) {
            draw.box(
                c,
                w - 117,
                y - 9,
                w - 122 + chargeW - 5,
                y - 3,
                3f,
                0x80ffffff.toInt(),
            )
        }
    }

    fun controlsChanged() {
        touchLayer.access.changed()
    }

    fun selectionChanged() {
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
        private var entries: MutableList<Entry>? = null
        private var tray = false
        val access: CanvasAccess

        init {
            painter = Studio(context)
            access = CanvasAccess(this, w, h, ::describe)
        }

        override fun getAccessibilityNodeProvider(): CanvasAccess = access

        override fun dispatchHoverEvent(event: MotionEvent): Boolean =
            access.hover(event) || super.dispatchHoverEvent(event)

        private fun describe(out: CanvasAccess) {
            val b = home.browser
            if (home.panels.open() || !b.loaded() || b.moving()) return
            val top = if (wide) 128f else 114f
            out.add("home", "Home", 0f, 0f, w / 2, top, { home.tab(Shelf.HOME) })
                .extra("Menu", home.panels::menu)
            val total = if (home.progress.isEmpty()) home.achievements.total() else 0
            out.add(
                "settings",
                "Settings, " +
                    home.date +
                    ", " +
                    home.clock +
                    ", battery " +
                    home.battery +
                    " percent, " +
                    (if (home.online) "online" else "offline") +
                    if (total > 0) ", " + total + " achievements on account" else "",
                w / 2,
                0f,
                w,
                top,
                home.panels::settings,
            )
            val item = b.highlighted()
            if (item == null) {
                out.add("empty", b.title(), 0f, top, w, h, null)
                return
            }
            var label = CanvasAccess.label(item)
            if (home.progress.isNotEmpty()) {
                label += ", " + home.progress.replace(" / ", " of ")
            }
            val action =
                if (item.folder()) "Open "
                else if (item.rom == null) "App info for " else "Game details for "
            val artwork = out.add("art/" + item.key, action + label, 0f, top, w, h, home::details)
            if (item.hero != null && item.logo != null) {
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

        fun reset() {
            touch.stop()
            held = false
            pager = null
            entries = null
            pull.grab()
            pull.position = 0f
            if (active) {
                active = false
                invalidate()
            }
        }

        override fun onDraw(c: Canvas) {
            if (!active) return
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
            val top = if (wide) 116f else 106f
            c.clipRect(0f, top, w, h)
            val paper = home.art.wallpaper
            if (paper == null) {
                c.drawColor(colors.canvas)
            } else {
                home.art.wallpaperHardwareDrawn = true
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
                        item.count.toString() + (if (item.count == 1) " title" else " titles")
                    else ""
                content(c, painter, item, home.art.preview(item), home.art.tile(item), subtitle, "")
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
                if (target != (if (tray) b.quick else b.cursor)) {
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
            if (home.panels.open() || home.browser.moving() || !home.browser.loaded()) {
                reset()
                return true
            }
            if (!touch.read(this, event, w, h)) return true
            held = !touch.ended
            if (touch.down) {
                caught = pager?.grab() == true
                if (pull.grab()) {
                    caught = true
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
                        home.panels.menu()
                    }
                }
                invalidate()
            } else if (
                touch.ended &&
                    !touch.cancelled &&
                    visible != null &&
                    visible === home.browser.highlighted()
            ) {
                if (touch.time - event.downTime > 550) {
                    home.toggleLogo()
                } else if (touch.startY < (if (wide) 128 else 114)) {
                    home.tab(if (touch.startX < w / 2) Shelf.HOME else "settings")
                } else {
                    home.details()
                }
            }
            return true
        }
    }
}
