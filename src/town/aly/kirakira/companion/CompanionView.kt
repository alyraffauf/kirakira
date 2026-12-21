package town.aly.kirakira

import android.content.res.ColorStateList
import android.graphics.*
import android.widget.FrameLayout
import android.widget.SeekBar
import kotlin.math.roundToInt
import android.graphics.Paint.Align.*
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.*
import java.util.Date
import kotlin.math.abs
import town.aly.kirakira.Companion as GameCompanion

/** The toolbar and tray stay pinned to the display while the app drawer moves. */
class CompanionView(private val activity: GameCompanion) : View(activity) {
    private val home: CompanionHost
    private val item: Entry
    val draw: Studio
    val colors: Palette
    private var tray: QuickTray
    private val access: CanvasAccess
    private val shade = Paint()
    var banner: Bitmap? = null
    var cover: Bitmap? = null
    var field: Bitmap? = null
    var glass: Bitmap? = null
    var drawer: AppDrawer? = null
    private val clip = Path()
    private val statusIconPath = Path()
    var badgesOpen = false
    var infoOpen = false
    var quickOpen = false
    var infoTab = CompanionManual.Tab.INFO
    private var slider = false
        set(value) {
            field = value
            syncBrightness()
        }
    internal val brightness = SeekBar(activity)
    private var trophyLeft: Float = Float.NaN
    private val drag = TouchDrag()
    private val drawerY: Slide
    internal var panel = PanelLayout.forWindow(activity, wide = false)
        private set
    private var extra = panel.extraHeight
    private var drawerHeight: Float
    private var pulling = false
    private var wasOpen = false
    private var holdCued = false
    private var statusText = ""
    private var statusMinute = Long.MIN_VALUE
    private var cachedTimeFormat: java.text.DateFormat? = null
    private var cachedTimeFormat24: Boolean? = null
    private var cachedTimeZoneId: String? = null
    private var cachedScore: Achievements.Score? = null
    private val staticLayer = RenderNode("companion-static")
    private var staticDirty = true
    private var staticStatsLeft = 0f
    private var staticStatsY = 0f
    private var timerOnlyTick = false
    private val hideSlider: Runnable = Runnable {
        slider = false
        controlsChanged()
    }
    private var homeLongPressed = false
    private val holdHome: Runnable = Runnable {
        if (down === Target.HOME && !activity.sleeping() && !activity.promptOpen() && drawer == null) {
            homeLongPressed = true
            down = Target.NONE
            home.performHaptic(HapticCue.LONG_PRESS, this)
            activity.askQuitGame()
        }
    }
    private val holdCue: Runnable = Runnable {
        if (!isAttachedToWindow() || activity.sleeping() || activity.promptOpen()) return@Runnable
        val pinHoldable =
            pressedPin?.indexIn(home.browser.tray)?.let {
                it >= 0 && !home.browser.shortcutAt(it).folder()
            } == true
        if (!pinHoldable && drawer?.hasHoldablePress() != true) return@Runnable
        holdCued = true
        home.performHaptic(HapticCue.LONG_PRESS, this)
    }

    internal enum class Target {
        NONE,
        WAKE,
        HOME,
        APPS,
        LINK,
        QUICK,
        INFO,
        SUN,
        MOON,
        TROPHY,
        PIN,
        CLOSE,
        TAB_INFO,
        TAB_MANUAL,
    }

    internal data class HeaderControl(
        val key: String,
        val label: String,
        val l: Float,
        val t: Float,
        val r: Float,
        val b: Float,
        val target: Target,
        val heading: Boolean = false,
        val selected: Boolean = false,
    )

    private var down: Target = Target.NONE
    private var pressedPin: PressedEntry? = null

    init {
        home = activity.home
        item = activity.item
        colors = Palette(home.darkTheme)
        draw = Studio(activity)
        tray = QuickTray(home.browser, home.art, home.nowPlaying, draw, 1280f, panel.height, colors)
        drawerHeight = if (!home.browser.hasShortcuts()) panel.height else panel.height - 149f
        cachedScore = home.achievements.score(item)
        drawerY = Slide(drawerHeight)
        updateShade()
        access = CanvasAccess(this, panel.width, panel.height, ::describe, panel.inset)
    }

    internal fun attachBrightness(root: FrameLayout) {
        brightness.visibility = GONE
        brightness.max = 100
        brightness.min = ScreenLevels.MIN_PERCENT
        brightness.thumbTintList = ColorStateList.valueOf(colors.ink)
        brightness.progressTintList = ColorStateList.valueOf(colors.accent)
        brightness.progressBackgroundTintList = ColorStateList.valueOf(colors.hairline)
        brightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            private var dragging = false

            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
                removeCallbacks(hideSlider)
            }

            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                activity.light.slide(progress / 100f)
                // Accessibility and keyboard adjustments have no touch-up event.
                if (!dragging) {
                    activity.light.finishSlide()
                    activity.light.touch(true)
                }
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                activity.light.finishSlide()
                if (slider && !access.exploring()) postDelayed(hideSlider, 4000L)
            }
        })
        root.addView(brightness, brightnessLayout())
    }

    private fun brightnessLayout(): FrameLayout.LayoutParams {
        val scale = panel.scale
        val pad = (44 * scale).roundToInt()
        brightness.setPadding(pad, 0, pad, 0)
        return FrameLayout.LayoutParams((434 * scale).roundToInt(), (128 * scale).roundToInt()).apply {
            leftMargin = ((478 + panel.inset) * scale).roundToInt()
        }
    }

    private fun syncBrightness() {
        val show = slider && !activity.sleeping() && !activity.promptOpen()
        brightness.visibility = if (show) VISIBLE else GONE
        if (!show) return
        val levels = activity.light.levels
        brightness.contentDescription =
            if (levels.linked()) "Brightness of both screens" else "Lower screen brightness"
        brightness.progress = (levels.level() * 100).roundToInt()
    }

    private fun heroShift(): Float = if (home.browser.hasShortcuts()) 0f else 92f

    private var lastHadShortcuts = false

    private fun updateShade() {
        val base = colors.canvas
        val hasPins = home.browser.hasShortcuts()
        lastHadShortcuts = hasPins
        val bottom = 774f + extra + if (hasPins) 0f else 92f
        shade.setShader(
            LinearGradient(
                0f,
                130f,
                0f,
                bottom,
                intArrayOf(
                    0x19061423,
                    0x00061423,
                    base and 0x00ffffff,
                    (base and 0xffffff) or 0xce000000.toInt(),
                    base,
                ),
                floatArrayOf(0f, .20f, .33f, .73f, 1f),
                Shader.TileMode.CLAMP,
            )
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val next = PanelLayout(false, w, h)
        if (next == panel) return
        val wasClosed = drawer == null || drawerY.position >= drawerHeight
        panel = next
        extra = next.extraHeight
        tray = QuickTray(home.browser, home.art, home.nowPlaying, draw, 1280f, panel.height, colors)
        drawerHeight = if (!home.browser.hasShortcuts()) panel.height else panel.height - 149f
        cachedScore = home.achievements.score(item)
        drawerY.resize(drawerHeight, atEnd = wasClosed)
        drawer?.resize(extra)
        updateShade()
        access.resize(panel.width, panel.height, panel.inset)
        brightness.layoutParams = brightnessLayout()
        activity.onPanelResized()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hideSlider)
        removeCallbacks(holdHome)
        cancelHoldCue()
        super.onDetachedFromWindow()
    }

    internal fun startHoldCue(entry: Entry?) {
        cancelHoldCue()
        if (entry != null && !entry.folder()) {
            postDelayed(holdCue, TouchDrag.holdTimeout)
        }
    }

    internal fun removeHoldCue() {
        removeCallbacks(holdCue)
    }

    internal fun cancelHoldCue() {
        removeCallbacks(holdCue)
        holdCued = false
    }

    internal fun drawHinge(c: Canvas) {
        c.save()
        c.translate(panelLeft(panel), 0f)
        draw.hinge(c, panel.width, colors)
        c.restore()
    }

    internal fun invalidateStatus() {
        statusMinute = Long.MIN_VALUE
        cachedTimeFormat = null
        staticDirty = true
    }

    internal fun tickTimer() {
        if (activity.sleeping() || quickOpen || infoOpen || badgesOpen || drawer != null || slider) {
            return
        }
        val minute = System.currentTimeMillis() / 60_000L
        if (minute != statusMinute) {
            staticDirty = true
        }
        timerOnlyTick = true
        super.invalidate()
        timerOnlyTick = false
    }

    override fun invalidate() {
        if (!timerOnlyTick) {
            staticDirty = true
            cachedScore = home.achievements.score(item)
        }
        super.invalidate()
    }

    private fun statusTime(): String {
        val wall = System.currentTimeMillis()
        val minute = wall / 60_000L
        val is24 = DateFormat.is24HourFormat(context)
        val tz = java.util.TimeZone.getDefault()
        val tzId = tz.id
        if (
            minute == statusMinute &&
                statusText.isNotEmpty() &&
                cachedTimeFormat24 == is24 &&
                cachedTimeZoneId == tzId
        ) {
            return statusText
        }
        statusMinute = minute
        val existing = cachedTimeFormat
        val formatter =
            if (existing != null && cachedTimeFormat24 == is24) {
                existing.timeZone = tz
                existing
            } else {
                DateFormat.getTimeFormat(context).also {
                    it.timeZone = tz
                    cachedTimeFormat = it
                }
            }
        cachedTimeFormat24 = is24
        cachedTimeZoneId = tzId
        statusText = formatter.format(Date(wall))
        return statusText
    }

    private fun currentHardware(): HardwareStatus = activity.hardwareStatus

    private fun statusLabel(hw: HardwareStatus): String =
        formatStatus(statusTime(), hw.battery)

    override fun getAccessibilityNodeProvider(): CanvasAccess = access

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        access.hover(event) || super.dispatchHoverEvent(event)

    fun controlsChanged() {
        cachedScore = home.achievements.score(item)
        if (home.browser.hasShortcuts() != lastHadShortcuts) {
            drawerHeight = if (!home.browser.hasShortcuts()) panel.height else panel.height - 149f
            updateShade()
        }
        syncBrightness()
        access.changed()
        invalidate()
    }

    private fun describe(out: CanvasAccess) {
        if (activity.promptOpen()) return
        val hasManual = CompanionManual.hasManual(item)
        val linked = activity.light.levels.linked()
        val infoLabel = CompanionManual.buttonLabel(item)
        val quickLabel = formatQuickControlsAccessibility(statusTime(), currentHardware())
        val controls =
            headerControls(
                sleeping = activity.sleeping(),
                badgesOpen = badgesOpen,
                infoOpen = infoOpen,
                infoTab = infoTab,
                hasManual = hasManual,
                sliderOpen = slider,
                linkedBrightness = linked,
                itemTitle = item.title,
                infoButtonLabel = infoLabel,
                panelHeight = panel.height,
                quickOpen = quickOpen,
                quickControlsLabel = quickLabel,
            )
        if (activity.sleeping() || infoOpen || badgesOpen || quickOpen) {
            emitHeaderControls(out, controls)
            return
        }
        if (drawer != null) {
            drawer?.describe(out)
        } else {
            emitHeaderControls(out, controls)
            val shift = heroShift()
            val playing = "Playing " + CanvasAccess.label(item)
            out.add("playing", playing, 0f, 135f, 1280f, 673f + extra + shift, null).liveLabel {
                playing +
                    ", elapsed " +
                    PlaySession.elapsed(SystemClock.uptimeMillis() - activity.started)
            }
            val score = home.achievements.score(item)
            if (score != null) {
                out.add(
                    "achievements",
                    "Achievements, " + score.earned + " of " + score.total + " earned",
                    0f,
                    673f + extra + shift,
                    1280f,
                    790f + extra + shift,
                    { activate(Target.TROPHY) },
                )
            }
        }
        for (i in 0 until home.browser.tray.size) {
            val x = tray.x(i)
            shortcut(
                out,
                home.browser.shortcutAt(i),
                true,
                x - tray.step / 2,
                tray.y - 69,
                x + tray.step / 2,
                tray.y + 69,
            )
        }
    }

    private fun emitHeaderControls(out: CanvasAccess, controls: List<HeaderControl>) {
        for (c in controls) {
            val click: (() -> Unit)? = if (c.target === Target.NONE) null else { { activate(c.target) } }
            val node =
                out.add(
                    key = c.key,
                    label = c.label,
                    l = c.l,
                    t = c.t,
                    r = c.r,
                    b = c.b,
                    click = click,
                    heading = c.heading,
                )
            if (c.selected) {
                node.selected(true)
            }
            if (c.target === Target.HOME) {
                node.hold("Quit or suspend game", activity::askQuitGame)
            }

        }
    }

    fun shortcut(
        out: CanvasAccess,
        entry: Entry,
        pin: Boolean,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
    ) {
        val control =
            out.add(
                (if (pin) "pin/" else "app/") + entry.key,
                (if (pin) "Tray, " else "") + CanvasAccess.label(entry),
                l,
                t,
                r,
                b,
                { open(entry) },
            )
        if (!entry.folder()) {
            control.hold(
                if (entry.favorite) "Remove from favorites" else "Add to favorites",
                { activity.askFavorite(entry) },
            )
        }
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(if (activity.sleeping()) Color.BLACK else colors.canvas)
        if (activity.sleeping()) return
        c.save()
        c.scale(panel.scale, panel.scale)
        c.translate(panel.inset, 0f)
        if (drawerY.animate(drawingTime, android.animation.ValueAnimator.areAnimatorsEnabled())) {
            postInvalidateOnAnimation()
        } else if (drawer != null && drawerY.position == drawerHeight && !pulling) {
            closeDrawer()
        }
        if (item.rom == null || banner == null || badgesOpen || infoOpen || quickOpen) {
            draw.bitmap(c, field, -panel.inset, 0f, 1280f + panel.inset, panel.height, true)
        }
        if (quickOpen) {
            drawHinge(c)
            draw.glyph(c, "sliders-horizontal", 94f, 64f, 54f, colors.accentInk)
            draw.fit(c, "Quick controls", 153f, 79f, 44f, 926f, colors.ink, LEFT)
            draw.glyph(c, "x-bold", 1180f, 64f, 54f, colors.muted)
        } else if (infoOpen) {
            drawHinge(c)
            val hasManual = CompanionManual.hasManual(item)
            draw.glyph(c, "question", 94f, 64f, 56f, colors.blue)
            draw.fit(
                c,
                item.title,
                150f,
                79f,
                42f,
                if (hasManual) 490f else 896f,
                colors.ink,
                LEFT,
            )
            if (hasManual) {
                drawOverlayTab(
                    c,
                    "Info",
                    660f,
                    22f,
                    855f,
                    106f,
                    infoTab == CompanionManual.Tab.INFO,
                )
                drawOverlayTab(
                    c,
                    "Manual",
                    865f,
                    22f,
                    1060f,
                    106f,
                    infoTab == CompanionManual.Tab.MANUAL,
                )
            }
            draw.glyph(c, "x-bold", 1180f, 64f, 54f, colors.muted)
        } else if (badgesOpen) {
            drawHinge(c)
            draw.glyph(c, "trophy-fill", 94f, 64f, 56f, colors.starGold)
            draw.fit(c, item.title, 153f, 79f, 44f, 926f, colors.ink, LEFT)
            draw.glyph(c, "x-bold", 1180f, 64f, 54f, colors.muted)
        } else {
            val useStaticLayer =
                c.isHardwareAccelerated &&
                    drawer == null &&
                    !slider &&
                    width > 0 &&
                    height > 0
            if (useStaticLayer) {
                if (staticDirty || !staticLayer.hasDisplayList()) {
                    staticLayer.setPosition(0, 0, width, height)
                    val rec = staticLayer.beginRecording(width, height)
                    rec.scale(panel.scale, panel.scale)
                    rec.translate(panel.inset, 0f)
                    if (item.rom == null || banner == null) {
                        draw.bitmap(rec, field, -panel.inset, 0f, 1280f + panel.inset, panel.height, true)
                    }
                    if (item.rom != null && banner != null) {
                        val (sl, sy) = gameStatic(rec)
                        staticStatsLeft = sl
                        staticStatsY = sy
                    } else {
                        val (sl, sy) = appStatic(rec)
                        staticStatsLeft = sl
                        staticStatsY = sy
                    }
                    header(rec)
                    if (home.browser.hasShortcuts()) {
                        tray.render(rec, 1f, -1, glass)
                    }
                    staticLayer.endRecording()
                    staticDirty = false
                }
                c.restore()
                c.drawRenderNode(staticLayer)
                c.save()
                c.scale(panel.scale, panel.scale)
                c.translate(panel.inset, 0f)
                stats(c, staticStatsLeft, staticStatsY)
            } else {
                if (drawer == null || drawerY.position > 0) {
                    if (item.rom != null && banner != null) {
                        game(c)
                    } else {
                        app(c)
                    }
                    header(c)
                }
                if (drawer != null) {
                    c.save()
                    c.translate(0f, drawerY.position)
                    c.drawRect(
                        panelLeft(panel),
                        0f,
                        panelRight(panel),
                        panel.height,
                        draw.fill(colors.canvas),
                    )
                    draw.bitmap(c, field, panelLeft(panel), 0f, panelRight(panel), panel.height, true)
                    c.clipRect(panelLeft(panel), 0f, panelRight(panel), drawerHeight - drawerY.position)
                    drawer?.render(c)
                    c.restore()
                }
                if (home.browser.hasShortcuts()) {
                    tray.render(c, 1f, -1, glass)
                }
            }
        }
        c.restore()
    }

    private fun drawOverlayTab(
        c: Canvas,
        label: String,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        active: Boolean,
    ) {
        val radius = (b - t) * 0.5f
        draw.box(c, l, t, r, b, radius, if (active) colors.selection else colors.buttonSecondary)
        draw.edge(
            c,
            l,
            t,
            r,
            b,
            radius,
            if (active) Palette.withAlpha(colors.accent, 0xb0) else colors.hairline,
            if (active) 2.5f else 2f,
        )
        draw.center(
            c,
            label,
            (l + r) * 0.5f,
            (t + b) * 0.5f + 12f,
            34f,
            if (active) colors.ink else colors.muted,
        )
    }

    private fun header(c: Canvas) {
        drawHinge(c)
        draw.glyph(c, "house-simple", 100f, 64f, 64f, colors.toolbar[3])
        c.drawRect(210f, 32f, 212f, 96f, draw.fill(colors.hairline))
        c.drawRect(1068f, 32f, 1070f, 96f, draw.fill(colors.hairline))
        draw.glyph(c, "moon-stars-duotone", 1180f, 64f, 66f, colors.toolbar[5])
        draw.glyph(c, "sun-duotone", 990f, 64f, 70f, colors.toolbar[0])
        if (!slider) {
            draw.glyph(c, "squares-four-fill", 309f, 64f, 63f, colors.toolbar[5])
            draw.label(c, "Apps", 362f, 78f, 40f, colors.ink, draw.bold, LEFT)
            drawStatusPill(c, currentHardware())
            draw.glyph(c, "question", 842f, 64f, 60f, colors.blue)
            if (CompanionManual.hasManual(item)) {
                c.drawCircle(869f, 40f, 9.5f, draw.fill(colors.canvas))
                c.drawCircle(869f, 40f, 6.5f, draw.fill(colors.accent))
            }
            return
        }
        val levels = activity.light.levels
        val linked = levels.linked()
        draw.glyph(
            c,
            if (linked) "link-bold" else "link-break-bold",
            292f,
            64f,
            54f,
            if (linked) colors.accent else colors.muted,
        )
        draw.label(c, if (linked) "Both" else "Lower", 342f, 77f, 36f, colors.ink, draw.bold, LEFT)
        draw.box(c, 486f, 24f, 904f, 104f, 40f, colors.buttonSecondary)
        draw.edge(c, 486f, 24f, 904f, 104f, 40f, colors.hairline, 2f)
    }

    private fun drawStatusPill(c: Canvas, hw: HardwareStatus) {
        val l = 484f
        val r = 766f
        val t = 24f
        val b = 104f
        val cy = 64f
        draw.box(c, l, t, r, b, 40f, colors.buttonSecondary)
        draw.edge(c, l, t, r, b, 40f, colors.hairline, 2f)
        draw.glyph(c, "sliders-horizontal", l + 30f, cy, 32f, colors.accentInk)
        var rightEdge = r - 18f
        if (hw.hasExternalController) {
            rightEdge -= 16f
            draw.glyph(c, "game-controller-fill", rightEdge, cy, 28f, colors.accentInk)
            rightEdge -= 18f
        }
        if (hw.bluetoothAudio) {
            rightEdge -= 12f
            StatusBar.drawBluetoothIcon(c, rightEdge, cy, 0.72f, colors.blue, draw, statusIconPath)
            rightEdge -= 14f
        }
        if (hw.muted) {
            rightEdge -= 14f
            val muteTint = colors.color(0xffe23557.toInt(), 0xffff7694.toInt())
            StatusBar.drawMutedSpeaker(c, rightEdge, cy, 0.72f, muteTint, draw, statusIconPath)
            rightEdge -= 16f
        }
        if (hw.charging) {
            rightEdge -= 10f
            StatusBar.drawChargingBolt(c, rightEdge, cy, 0.72f, colors, draw, statusIconPath)
            rightEdge -= 12f
        }
        val textLeft = l + 54f
        val textWidth = (rightEdge - textLeft).coerceAtLeast(60f)
        val status = statusLabel(hw)
        if (status.isNotEmpty()) {
            val tint =
                if (hw.charging) colors.color(0xff00b36b.toInt(), 0xff36e89b.toInt())
                else colors.ink
            draw.fit(c, status, (textLeft + rightEdge) / 2f, 74f, 29f, textWidth, tint, CENTER)
        }
    }

    private fun glass(c: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float) {
        draw.box(c, l, t + 5, r, b + 5, radius, 0x24000000)
        draw.box(c, l, t, r, b, radius, colors.color(0xeefbfcff.toInt(), 0xd812141a.toInt()))
        draw.edge(c, l, t, r, b, radius, colors.color(0xdfffffff.toInt(), 0x3effffff), 2f)
    }

    private fun gameStatic(c: Canvas): Pair<Float, Float> {
        val shift = heroShift()
        val bannerBottom = 774f + extra + shift
        c.save()
        c.clipRect(-panel.inset, 130f, 1280f + panel.inset, bannerBottom)
        draw.bitmap(c, banner, -panel.inset, 130f, 1280f + panel.inset, bannerBottom, true)
        c.drawPaint(shade)
        c.restore()
        val tile = if (cover == null) home.art.tile(item) else cover
        var left = 72f
        if (tile != null) {
            val aspect = tile.width / tile.height.toFloat()
            val w = minOf(280f, 212 * aspect)
            val h = w / aspect
            val top = 645 + extra + shift - h / 2
            val radius = minOf(w, h) * .12f
            glass(c, 65f, top - 6, 77 + w, top + h + 6, radius + 6)
            clip.rewind()
            clip.addRoundRect(71f, top, 71 + w, top + h, radius, radius, Path.Direction.CW)
            c.save()
            c.clipPath(clip)
            draw.bitmap(c, tile, 71f, top, 71 + w, top + h, false)
            c.restore()
            left = 111 + w
        }
        draw.label(
            c,
            item.system?.title ?: "Apps",
            left,
            586f + extra + shift,
            34f,
            colors.ink,
            draw.bold,
            LEFT,
        )
        draw.fit(c, item.title, left, 662f + extra + shift, 61f, 1210 - left, colors.ink, LEFT)
        return left to (725f + extra + shift)
    }

    private fun game(c: Canvas) {
        val (left, y) = gameStatic(c)
        stats(c, left, y)
    }

    private fun appStatic(c: Canvas): Pair<Float, Float> {
        val shift = heroShift()
        draw.icon(c, home.art, item, glass, colors, 640f, 389f + extra / 2 + shift * .45f, 143f)
        draw.fit(c, item.title, 640f, 632f + extra + shift * .65f, 66f, 1110f, colors.ink, CENTER)
        return 0f to (712f + extra + shift * .65f)
    }

    private fun app(c: Canvas) {
        val (left, y) = appStatic(c)
        stats(c, left, y)
    }

    private fun stats(c: Canvas, left: Float, y: Float) {
        var x = left
        val time = PlaySession.elapsed(SystemClock.uptimeMillis() - activity.started)
        val score = cachedScore
        val width = 58 + draw.measure(time, 37f, draw.bold)
        val space = maxOf(255f, width + 42)
        if (x == 0f) {
            x = (1280 - if (score == null) width else space + 550) / 2
        }
        draw.glyph(
            c,
            "timer-duotone",
            x + 22,
            y,
            46f,
            colors.accent,
        )
        draw.label(c, time, x + 58, y + 13, 37f, colors.ink, draw.bold, LEFT)
        trophyLeft = if (score == null) Float.NaN else x + space - 24
        if (score == null) return
        val start = x + space
        val count = score.earned.toString() + " / " + score.total
        draw.glyph(
            c,
            "trophy-fill",
            start + 20,
            y,
            46f,
            colors.color(0xffb36c00.toInt(), 0xffffbf45.toInt()),
        )
        draw.label(c, count, start + 57, y + 13, 37f, colors.ink, draw.bold, LEFT)
        val l = start + 86 + draw.measure(count, 37f, draw.bold)
        val r = start + 495
        draw.box(c, l, y - 7, r, y + 7, 7f, colors.hairline)
        if (score.earned > 0 && score.total > 0) {
            draw.jellyPill(
                c,
                l,
                y - 7.5f,
                l + (r - l) * minOf(1f, score.earned / score.total.toFloat()),
                y + 7.5f,
                colors.accent,
                colors.accentGlow,
            )
        }
        draw.glyph(c, "caret-right-bold", r + 40, y, 30f, colors.muted)
    }

    private fun hit(x: Float, y: Float): Target {
        if (activity.sleeping()) return Target.WAKE
        val hasManual = CompanionManual.hasManual(item)
        if (infoOpen || badgesOpen || quickOpen) {
            return headerTarget(x, y, badgesOpen, slider, infoOpen, hasManual, quickOpen)
        }
        val header = headerTarget(x, y, false, slider, false, hasManual, false)
        if (header !== Target.NONE) return header
        if (tray.hit(x, y) >= 0) return Target.PIN
        val shift = heroShift()
        if (
            y > 673 + extra + shift &&
                y < 790 + extra + shift &&
                x >= trophyLeft &&
                x < trophyLeft + 620
        )
            return Target.TROPHY
        return Target.NONE
    }

    fun pick(entry: Entry) {
        val cued = holdCued
        cancelHoldCue()
        if (drag.held()) {
            if (!entry.folder()) {
                if (!cued) {
                    home.performHaptic(HapticCue.LONG_PRESS, this)
                }
                activity.askFavorite(entry)
            }
            return
        }
        open(entry)
    }

    private fun open(entry: Entry) {
        home.performHaptic(HapticCue.CONFIRM, this)
        if (drawer != null) {
            closeDrawer()
        }
        activity.shortcut(entry)
    }

    private fun openDrawer() {
        slider = false
        activity.closeBadges()
        activity.closeInfo()
        activity.closeQuickControls()
        drawer = AppDrawer(this, activity, extra)
        drawerY.settle(0f, SystemClock.uptimeMillis())
    }

    fun dismissDrawer() {
        drawerY.settle(drawerHeight, SystemClock.uptimeMillis())
        invalidate()
    }

    internal fun closeDrawerImmediate() {
        if (drawer != null) {
            closeDrawer()
        }
    }

    private fun closeDrawer() {
        cancelHoldCue()
        drawerY.snapTo(drawerHeight)
        drawer = null
        activity.light.touch(true)
        home.art.loadCompanion(item, home.browser.tray)
        controlsChanged()
    }

    private fun activate(target: Target) {
        removeCallbacks(hideSlider)
        // Accessibility actions bypass the activity's touch dispatcher.
        activity.light.touch(true)
        if (target !== Target.NONE) {
            val cue =
                when (target) {
                    Target.CLOSE -> HapticCue.BACK
                    Target.LINK, Target.TAB_INFO, Target.TAB_MANUAL, Target.SUN, Target.MOON ->
                        HapticCue.TOGGLE
                    else -> HapticCue.CONFIRM
                }
            home.performHaptic(cue, this)
        }
        when (target) {
            Target.WAKE,
            Target.MOON -> {
                slider = false
                activity.toggleBlack()
            }
            Target.HOME -> activity.goHome(null)
            Target.APPS -> openDrawer()
            Target.LINK -> activity.light.toggle()
            Target.QUICK -> {
                slider = false
                activity.toggleQuickControls()
            }
            Target.INFO -> {
                slider = false
                activity.toggleInfo()
            }
            Target.TAB_INFO -> activity.selectInfoTab(CompanionManual.Tab.INFO)
            Target.TAB_MANUAL -> activity.selectInfoTab(CompanionManual.Tab.MANUAL)
            Target.TROPHY -> {
                slider = false
                activity.toggleBadges()
            }
            Target.CLOSE -> {
                slider = false
                if (quickOpen) {
                    activity.closeQuickControls()
                } else if (infoOpen) {
                    activity.closeInfo()
                } else if (badgesOpen) {
                    activity.closeBadges()
                }
            }
            Target.SUN -> slider = !slider
            Target.NONE -> slider = false
            else -> {}
        }
        controlsChanged()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = panel.contentX(e.x)
        val y = e.y / panel.scale
        val action = e.actionMasked
        if (
            action == MotionEvent.ACTION_DOWN &&
                !acceptsTouch(panel, e.x, e.y) &&
                !activity.sleeping()
        )
            return false
        if (!drag.read(this, e, panel.width, panel.height)) return true
        val tapped = pressedPin
        if (drag.ended || drag.horizontal || drag.vertical) {
            pressedPin = null
            removeCallbacks(holdHome)
            if (drag.cancelled || drag.horizontal || drag.vertical) {
                cancelHoldCue()
            } else {
                removeHoldCue()
            }
        }
        if (drag.down) {
            wasOpen = drawer != null && drawerY.position < drawerHeight / 2f
            pulling = drawerY.grab()
            if (pulling) cancelHoldCue()
        }
        if (
            drag.vertical &&
                !pulling &&
                !activity.sleeping() &&
                !badgesOpen &&
                !infoOpen &&
                !quickOpen &&
                (drawer != null || drag.startY > 135 && drag.dy < 0)
        ) {
            cancelHoldCue()
            if (drawer == null) {
                slider = false
                drawer = AppDrawer(this, activity, extra)
            } else {
                drawer?.touch(drag, x, y, tray)
            }
            pulling = true
        }
        if (pulling) {
            if (drag.vertical) {
                drawerY.drag(drag.stepY, 0f, drawerHeight)
            }
            if (drag.ended) {
                var open = drawerY.position < drawerHeight / 2f
                if (drag.cancelled) {
                    open = wasOpen
                } else if (abs(drag.speedY) >= 900 && abs(drag.dy) > 32) {
                    open = drag.speedY < 0
                }
                drawerY.settle(if (open) 0f else drawerHeight, drag.time)
                pulling = false
                down = Target.NONE
                cancelHoldCue()
                access.changed()
            }
            invalidate()
            return true
        }
        if (drawer != null) {
            drawer?.touch(drag, x, y, tray)
            return true
        }
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(hideSlider)
                removeCallbacks(holdHome)
                homeLongPressed = false
                down = hit(x, y)
                val pinHit = tray.hit(x, y)
                pressedPin = PressedEntry.capture(home.browser.tray, pinHit)
                startHoldCue(
                    if (down === Target.PIN && pinHit >= 0) home.browser.shortcutAt(pinHit) else null
                )
                if (down === Target.HOME && !activity.sleeping() && !badgesOpen && !infoOpen && !quickOpen) {
                    postDelayed(holdHome, TouchDrag.holdTimeout)
                }
            }
            MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(holdHome)
                homeLongPressed = false
                cancelHoldCue()
                down = Target.NONE
                if (slider && !access.exploring()) {
                    postDelayed(hideSlider, 4000L)
                }
                access.changed()
                return true
            }
        }
        if (action == MotionEvent.ACTION_UP) {
            removeCallbacks(holdHome)
            if (homeLongPressed) {
                homeLongPressed = false
                down = Target.NONE
                cancelHoldCue()
                invalidate()
                return true
            }
            if (!drag.horizontal && !drag.vertical && down === hit(x, y)) {
                if (down === Target.PIN) {
                    slider = false
                    val pin = tray.hit(x, y)
                    if (pin >= 0 && pin == tapped?.indexIn(home.browser.tray)) {
                        pick(home.browser.shortcutAt(pin))
                    }
                    access.changed()
                } else {
                    activate(down)
                }
            }
            down = Target.NONE
            cancelHoldCue()
            if (slider && !access.exploring()) {
                postDelayed(hideSlider, 4000L)
            }
            invalidate()
        }
        return true
    }

    companion object {
        internal fun acceptsTouch(panel: PanelLayout, rawX: Float, rawY: Float): Boolean =
            rawX in 0f..panel.widthPx.toFloat() && rawY in 0f..panel.heightPx.toFloat()

        internal fun panelLeft(panel: PanelLayout): Float = -panel.inset

        internal fun panelRight(panel: PanelLayout): Float = 1280f + panel.inset

        internal fun headerControls(
            sleeping: Boolean,
            badgesOpen: Boolean,
            infoOpen: Boolean,
            infoTab: CompanionManual.Tab,
            hasManual: Boolean,
            sliderOpen: Boolean,
            linkedBrightness: Boolean,
            itemTitle: String,
            infoButtonLabel: String,
            panelHeight: Float,
            quickOpen: Boolean = false,
            quickControlsLabel: String = "Quick controls",
        ): List<HeaderControl> {
            if (sleeping) {
                return listOf(
                    HeaderControl("wake", "Wake lower screen", 0f, 0f, 1280f, panelHeight, Target.WAKE)
                )
            }
            if (quickOpen) {
                return listOf(
                    HeaderControl(
                        "quickTitle",
                        "Quick controls",
                        0f,
                        0f,
                        1060f,
                        145f,
                        Target.NONE,
                        heading = true,
                    ),
                    HeaderControl(
                        "closeQuick",
                        "Close quick controls",
                        1060f,
                        0f,
                        1280f,
                        145f,
                        Target.CLOSE,
                    ),
                )
            }
            if (infoOpen) {
                val out = ArrayList<HeaderControl>(4)
                out.add(
                    HeaderControl(
                        "infoTitle",
                        itemTitle,
                        0f,
                        0f,
                        if (hasManual) 650f else 1060f,
                        135f,
                        Target.NONE,
                        heading = true,
                    )
                )
                if (hasManual) {
                    out.add(
                        HeaderControl(
                            "tabInfo",
                            "Game info",
                            660f,
                            20f,
                            855f,
                            110f,
                            Target.TAB_INFO,
                            selected = infoTab == CompanionManual.Tab.INFO,
                        )
                    )
                    out.add(
                        HeaderControl(
                            "tabManual",
                            "Manual",
                            865f,
                            20f,
                            1060f,
                            110f,
                            Target.TAB_MANUAL,
                            selected = infoTab == CompanionManual.Tab.MANUAL,
                        )
                    )
                }
                out.add(
                    HeaderControl(
                        "closeInfo",
                        if (hasManual && infoTab == CompanionManual.Tab.MANUAL) "Close manual"
                        else "Close game info",
                        1060f,
                        0f,
                        1280f,
                        135f,
                        Target.CLOSE,
                    )
                )
                return out
            }
            if (badgesOpen) {
                return listOf(
                    HeaderControl(
                        "title",
                        "$itemTitle achievements",
                        0f,
                        0f,
                        1060f,
                        145f,
                        Target.NONE,
                        heading = true,
                    ),
                    HeaderControl(
                        "close",
                        "Close achievements",
                        1060f,
                        0f,
                        1280f,
                        145f,
                        Target.CLOSE,
                    ),
                )
            }
            val out = ArrayList<HeaderControl>(6)
            out.add(HeaderControl("home", "Home", 0f, 0f, 211f, 135f, Target.HOME))
            if (sliderOpen) {
                out.add(
                    HeaderControl(
                        "link",
                        if (linkedBrightness) "Both screens, unlink brightness"
                        else "Lower screen, link brightness",
                        211f,
                        0f,
                        478f,
                        135f,
                        Target.LINK,
                    )
                )
            } else {
                out.add(HeaderControl("apps", "Apps", 211f, 0f, 478f, 135f, Target.APPS))
                out.add(HeaderControl("quick", quickControlsLabel, 478f, 0f, 772f, 135f, Target.QUICK))
                out.add(HeaderControl("info", infoButtonLabel, 772f, 0f, 912f, 135f, Target.INFO))
            }
            out.add(
                HeaderControl(
                    "sun",
                    if (sliderOpen) "Hide brightness" else "Brightness",
                    912f,
                    0f,
                    1069f,
                    135f,
                    Target.SUN,
                )
            )
            out.add(HeaderControl("moon", "Blank lower screen", 1069f, 0f, 1280f, 135f, Target.MOON))
            return out
        }

        internal fun headerTarget(
            x: Float,
            y: Float,
            badgesOpen: Boolean,
            sliderOpen: Boolean,
            infoOpen: Boolean = false,
            hasManual: Boolean = false,
            quickOpen: Boolean = false,
        ): Target {
            if (quickOpen) return if (y < 145f && x > 1060f) Target.CLOSE else Target.NONE
            if (infoOpen) {
                if (y >= 145f) return Target.NONE
                if (x > 1060f) return Target.CLOSE
                if (hasManual) {
                    if (x in 660f..855f) return Target.TAB_INFO
                    if (x in 865f..1060f) return Target.TAB_MANUAL
                }
                return Target.NONE
            }
            if (badgesOpen) return if (y < 145f && x > 1060f) Target.CLOSE else Target.NONE
            if (y < 135f) {
                if (x < 211f) return Target.HOME
                if (x > 1069f) return Target.MOON
                if (x >= 912f) return Target.SUN
                if (!sliderOpen && x >= 772f) return Target.INFO
                if (!sliderOpen && x >= 478f) return Target.QUICK
                if (x < 478f) return if (sliderOpen) Target.LINK else Target.APPS
            }
            return Target.NONE
        }

        internal fun formatStatus(time: String, battery: Int): String =
            if (battery in 0..100) "$time  ·  $battery%" else time

        internal fun formatQuickControlsAccessibility(time: String, hardware: HardwareStatus): String =
            buildString {
                append("Quick controls")
                if (time.isNotEmpty()) append(", ").append(time)
                if (hardware.battery in 0..100) {
                    append(", battery ").append(hardware.battery).append(" percent")
                }
                if (hardware.charging) append(", charging")
                for (desc in hardware.badgeDescriptions()) {
                    append(", ").append(desc)
                }
            }
    }
}
