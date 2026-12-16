package town.aly.kirakira

import android.graphics.*
import android.graphics.Paint.Align.*
import android.os.BatteryManager
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.*
import java.util.Date
import kotlin.math.abs
import town.aly.kirakira.Companion as GameCompanion

/** The toolbar and tray stay pinned to the display while the app drawer moves. */
class CompanionView(private val activity: GameCompanion) : View(activity) {
    private val home: Home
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
    var badgesOpen = false
    private var slider = false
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
    private val batteryManager: BatteryManager? =
        activity.getSystemService(BatteryManager::class.java)
    private var statusText = ""
    private var statusMinute = Long.MIN_VALUE
    private var statusAt = Long.MIN_VALUE
    private val hideSlider: Runnable = Runnable {
        slider = false
        controlsChanged()
    }
    private val holdCue: Runnable = Runnable {
        if (!isAttachedToWindow() || activity.sleeping() || activity.promptOpen()) return@Runnable
        val pinHoldable =
            pressedPin?.indexIn(home.browser.tray)?.let {
                it >= 0 && !home.browser.tray[it].folder()
            } == true
        if (!pinHoldable && drawer?.hasHoldablePress() != true) return@Runnable
        holdCued = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    internal enum class Target {
        NONE,
        WAKE,
        HOME,
        APPS,
        LINK,
        SUN,
        MOON,
        TROPHY,
        SLIDER,
        PIN,
        CLOSE,
    }

    private var down: Target = Target.NONE
    private var pressedPin: PressedEntry? = null

    init {
        home = activity.home
        item = activity.item
        colors = Palette(home.darkTheme)
        draw = Studio(activity)
        tray = QuickTray(home, draw, 1280f, panel.height, colors)
        drawerHeight = if (home.browser.tray.isEmpty()) panel.height else panel.height - 149f
        drawerY = Slide(drawerHeight)
        updateShade()
        access = CanvasAccess(this, panel.width, panel.height, ::describe, panel.inset)
    }

    private fun updateShade() {
        val base = colors.canvas
        shade.setShader(
            LinearGradient(
                0f,
                130f,
                0f,
                774f + extra,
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
        tray = QuickTray(home, draw, 1280f, panel.height, colors)
        drawerHeight = if (home.browser.tray.isEmpty()) panel.height else panel.height - 149f
        if (wasClosed) {
            drawerY.position = drawerHeight
        } else {
            drawerY.position = drawerY.position.coerceIn(0f, drawerHeight)
        }
        drawer?.resize(extra)
        updateShade()
        access.resize(panel.width, panel.height, panel.inset)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hideSlider)
        cancelHoldCue()
        super.onDetachedFromWindow()
    }

    internal fun startHoldCue(entry: Entry?) {
        cancelHoldCue()
        if (entry != null && !entry.folder()) {
            postDelayed(holdCue, TouchDrag.HOLD_MS.toLong())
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

    private fun statusText(): String {
        val wall = System.currentTimeMillis()
        val minute = wall / 60_000L
        val now = SystemClock.uptimeMillis()
        if (minute == statusMinute && statusAt != Long.MIN_VALUE && now - statusAt < 30_000L) {
            return statusText
        }
        statusMinute = minute
        statusAt = now
        val time = DateFormat.getTimeFormat(context).format(Date(wall))
        val level =
            try {
                batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            } catch (_: RuntimeException) {
                -1
            }
        statusText = formatStatus(time, level)
        return statusText
    }

    override fun getAccessibilityNodeProvider(): CanvasAccess = access

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        access.hover(event) || super.dispatchHoverEvent(event)

    fun controlsChanged() {
        access.changed()
        invalidate()
    }

    private fun describe(out: CanvasAccess) {
        if (activity.promptOpen()) return
        if (activity.sleeping()) {
            out.add(
                "wake",
                "Wake lower screen",
                0f,
                0f,
                1280f,
                panel.height,
                { activate(Target.WAKE) },
            )
            return
        }
        if (badgesOpen) {
            out.add("title", item.title + " achievements", 0f, 0f, 1060f, 145f, null)
            out.add(
                "close",
                "Close achievements",
                1060f,
                0f,
                1280f,
                145f,
                { activate(Target.CLOSE) },
            )
            return
        }
        if (drawer != null) {
            drawer?.describe(out)
        } else {
            out.add("home", "Home", 0f, 0f, 211f, 135f, { activate(Target.HOME) })
            if (slider) {
                val levels = activity.light.levels
                out.add(
                    "link",
                    if (levels.linked()) "Both screens, unlink brightness"
                    else "Lower screen, link brightness",
                    211f,
                    0f,
                    478f,
                    135f,
                    { activate(Target.LINK) },
                )
                out.add(
                        "level",
                        if (levels.linked()) "Brightness of both screens"
                        else "Lower screen brightness",
                        478f,
                        0f,
                        893f,
                        135f,
                        null,
                    )
                    .slider(
                        ScreenLevels.MIN_PERCENT,
                        Math.round(levels.level() * 100),
                        { value ->
                            activity.light.touch(false)
                            activity.light.slide(value / 100f)
                            activity.light.finishSlide()
                            activity.light.touch(true)
                            controlsChanged()
                        },
                    )
            } else {
                out.add("apps", "Apps", 211f, 0f, 478f, 135f, { activate(Target.APPS) })
            }
            out.add(
                "sun",
                if (slider) "Hide brightness" else "Brightness",
                893f,
                0f,
                1069f,
                135f,
                { activate(Target.SUN) },
            )
            out.add("moon", "Blank lower screen", 1069f, 0f, 1280f, 135f, { activate(Target.MOON) })
            val playing = "Playing " + CanvasAccess.label(item)
            out.add("playing", playing, 0f, 135f, 1280f, 673f + extra, null).liveLabel {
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
                    673f + extra,
                    1280f,
                    790f + extra,
                    { activate(Target.TROPHY) },
                )
            }
        }
        for (i in 0 until home.browser.tray.size) {
            val x = tray.x(i)
            shortcut(
                out,
                home.browser.tray[i],
                true,
                x - tray.step / 2,
                tray.y - 69,
                x + tray.step / 2,
                tray.y + 69,
            )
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
        if (item.rom == null || banner == null || badgesOpen) {
            draw.bitmap(c, field, -panel.inset, 0f, 1280f + panel.inset, panel.height, true)
        }
        if (badgesOpen) {
            drawHinge(c)
            draw.glyphs.draw(c, "trophy-fill", 94f, 64f, 56f, 0xffffb634.toInt())
            draw.fit(c, item.title, 153f, 79f, 44f, 926f, colors.ink, LEFT)
            draw.glyphs.draw(c, "x-bold", 1180f, 64f, 54f, colors.muted)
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
            if (home.browser.tray.isNotEmpty()) {
                tray.render(c, 1f, -1, glass)
            }
        }
        c.restore()
    }

    private fun header(c: Canvas) {
        drawHinge(c)
        draw.glyphs.draw(c, "house-simple", 100f, 64f, 64f, 0xff9ab6d7.toInt())
        c.drawRect(210f, 32f, 212f, 96f, draw.fill(colors.hairline))
        c.drawRect(1068f, 32f, 1070f, 96f, draw.fill(colors.hairline))
        draw.glyphs.draw(c, "moon-stars-duotone", 1180f, 64f, 66f, 0xffc5b3ff.toInt())
        draw.glyphs.draw(c, "sun-duotone", 960f, 64f, 70f, 0xffffc567.toInt())
        if (!slider) {
            draw.glyphs.draw(c, "squares-four-fill", 309f, 64f, 63f, 0xffb28cff.toInt())
            draw.label(c, "Apps", 362f, 78f, 40f, colors.ink, draw.bold, LEFT)
            val status = statusText()
            if (status.isNotEmpty()) {
                draw.fit(c, status, 685f, 75f, 32f, 390f, colors.muted, CENTER)
            }
            return
        }
        val levels = activity.light.levels
        val linked = levels.linked()
        draw.glyphs.draw(
            c,
            if (linked) "link-bold" else "link-break-bold",
            292f,
            64f,
            54f,
            if (linked) colors.accent else colors.muted,
        )
        draw.label(c, if (linked) "Both" else "Lower", 342f, 77f, 36f, colors.ink, draw.bold, LEFT)
        draw.box(c, 522f, 56f, 837f, 72f, 8f, colors.hairline)
        val x = 522 + 315 * levels.level()
        draw.jellyPill(c, 522f, 56f, maxOf(536f, x), 72f, colors.accent, colors.accentGlow)
        c.drawCircle(x, 64f, 23f, draw.fill(colors.ink))
        c.drawCircle(x, 64f, 23f, draw.stroke(Palette.withAlpha(colors.accent, 0x88), 3f))
    }

    private fun glass(c: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float) {
        draw.box(c, l, t + 5, r, b + 5, radius, 0x24000000)
        draw.box(c, l, t, r, b, radius, colors.color(0xeefbfcff.toInt(), 0xd812141a.toInt()))
        draw.edge(c, l, t, r, b, radius, colors.color(0xdfffffff.toInt(), 0x3effffff), 2f)
    }

    private fun game(c: Canvas) {
        c.save()
        c.clipRect(-panel.inset, 130f, 1280f + panel.inset, 774f + extra)
        draw.bitmap(c, banner, -panel.inset, 130f, 1280f + panel.inset, 774f + extra, true)
        c.drawPaint(shade)
        c.restore()
        val tile = if (cover == null) home.art.tile(item) else cover
        var left = 72f
        if (tile != null) {
            val aspect = tile.width / tile.height.toFloat()
            val w = minOf(280f, 212 * aspect)
            val h = w / aspect
            val top = 645 + extra - h / 2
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
            586f + extra,
            34f,
            colors.ink,
            draw.bold,
            LEFT,
        )
        draw.fit(c, item.title, left, 662f + extra, 61f, 1210 - left, colors.ink, LEFT)
        stats(c, left, 725f + extra)
    }

    private fun app(c: Canvas) {
        draw.icon(c, home.art, item, glass, colors, 640f, 389f + extra / 2, 143f)
        draw.fit(c, item.title, 640f, 632f + extra, 66f, 1110f, colors.ink, CENTER)
        stats(c, 0f, 712f + extra)
    }

    private fun stats(c: Canvas, left: Float, y: Float) {
        var x = left
        val time = PlaySession.elapsed(SystemClock.uptimeMillis() - activity.started)
        val score = home.achievements.score(item)
        val width = 58 + draw.measure(time, 37f, draw.bold)
        val space = maxOf(255f, width + 42)
        if (x == 0f) {
            x = (1280 - if (score == null) width else space + 550) / 2
        }
        draw.glyphs.draw(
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
        draw.glyphs.draw(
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
        draw.glyphs.draw(c, "caret-right-bold", r + 40, y, 30f, colors.muted)
    }

    private fun hit(x: Float, y: Float): Target {
        if (activity.sleeping()) return Target.WAKE
        if (badgesOpen) return headerTarget(x, y, true, slider)
        val header = headerTarget(x, y, false, slider)
        if (header !== Target.NONE) return header
        if (tray.hit(x, y) >= 0) return Target.PIN
        if (y > 673 + extra && y < 790 + extra && x >= trophyLeft && x < trophyLeft + 620)
            return Target.TROPHY
        return Target.NONE
    }

    fun pick(entry: Entry) {
        val cued = holdCued
        cancelHoldCue()
        if (drag.held()) {
            if (!entry.folder()) {
                if (!cued) {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                activity.askFavorite(entry)
            }
            return
        }
        open(entry)
    }

    private fun open(entry: Entry) {
        if (drawer != null) {
            closeDrawer()
        }
        activity.shortcut(entry)
    }

    private fun openDrawer() {
        slider = false
        drawer = AppDrawer(this, activity, extra)
        drawerY.settle(0f, SystemClock.uptimeMillis())
    }

    fun dismissDrawer() {
        drawerY.settle(drawerHeight, SystemClock.uptimeMillis())
        invalidate()
    }

    private fun closeDrawer() {
        cancelHoldCue()
        drawerY.grab()
        drawerY.position = drawerHeight
        drawer = null
        activity.light.touch(true)
        home.art.loadCompanion(item, home.browser.tray)
        controlsChanged()
    }

    private fun activate(target: Target) {
        removeCallbacks(hideSlider)
        // Accessibility actions bypass the activity's touch dispatcher.
        activity.light.touch(true)
        when (target) {
            Target.WAKE,
            Target.MOON -> {
                slider = false
                activity.toggleBlack()
            }
            Target.HOME -> activity.goHome(null)
            Target.APPS -> openDrawer()
            Target.LINK -> activity.light.toggle()
            Target.TROPHY,
            Target.CLOSE -> {
                slider = false
                activity.toggleBadges()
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
                (drawer != null || down !== Target.SLIDER && drag.startY > 135 && drag.dy < 0)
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
                down = hit(x, y)
                val pinHit = tray.hit(x, y)
                pressedPin = PressedEntry.capture(home.browser.tray, pinHit)
                startHoldCue(
                    if (down === Target.PIN && pinHit >= 0) home.browser.tray[pinHit] else null
                )
            }
            MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelHoldCue()
                if (down === Target.SLIDER) {
                    activity.light.finishSlide()
                }
                down = Target.NONE
                if (slider && !access.exploring()) {
                    postDelayed(hideSlider, 4000L)
                }
                access.changed()
                return true
            }
        }
        if (down === Target.SLIDER) {
            activity.light.slide((x - 522) / 315)
            invalidate()
        }
        if (action == MotionEvent.ACTION_UP) {
            if (down === Target.SLIDER) {
                activity.light.finishSlide()
                access.changed()
            } else if (!drag.horizontal && !drag.vertical && down === hit(x, y)) {
                if (down === Target.PIN) {
                    slider = false
                    val pin = tray.hit(x, y)
                    if (pin >= 0 && pin == tapped?.indexIn(home.browser.tray)) {
                        pick(home.browser.tray[pin])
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

        internal fun headerTarget(
            x: Float,
            y: Float,
            badgesOpen: Boolean,
            sliderOpen: Boolean,
        ): Target {
            if (badgesOpen) return if (y < 145f && x > 1060f) Target.CLOSE else Target.NONE
            if (y < 135f) {
                if (x < 211f) return Target.HOME
                if (x > 1069f) return Target.MOON
                if (x >= 893f) return Target.SUN
                if (x < 478f) return if (sliderOpen) Target.LINK else Target.APPS
                if (sliderOpen) return Target.SLIDER
            }
            return Target.NONE
        }

        internal fun formatStatus(time: String, battery: Int): String =
            if (battery in 0..100) "$time  ·  $battery%" else time
    }
}
