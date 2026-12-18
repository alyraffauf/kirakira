package town.aly.kirakira

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.abs

/** The lower Apps page. The upper activity retains the controller while it is open. */
class AppDrawer(
    private val view: CompanionView,
    private val activity: Companion,
    private var extra: Float,
) {
    private var apps = activity.home.browser.library.apps
    private var pages = AppPages(apps.size)
    private val draw = view.draw
    private val colors = view.colors
    private var backPressed = false
    private var pressed: PressedEntry? = null
    private var caught = false

    init {
        activity.home.art.loadApps(apps, pages)
    }

    fun resize(extraHeight: Float) {
        extra = extraHeight
    }

    internal fun hasHoldablePress(): Boolean {
        val current = pressed ?: return false
        val appIndex = current.indexIn(apps)
        if (appIndex >= 0) return !apps[appIndex].folder()
        val trayIndex = current.indexIn(activity.home.browser.tray)
        return trayIndex >= 0 && !activity.home.browser.shortcutAt(trayIndex).folder()
    }

    fun refreshApps() {
        val currentPage = pages.selectedPage
        apps = activity.home.browser.library.apps
        pages = AppPages(apps.size)
        if (pages.pages > 1 && currentPage > 0) {
            pages.move(minOf(currentPage, pages.pages - 1))
        }
        activity.home.art.loadApps(apps, pages)
    }

    fun describe(out: CanvasAccess) {
        out.add("back", "Close apps", 0f, 0f, 200f, 130f, view::dismissDrawer)
        if (apps.isEmpty()) {
            out.add("empty", "No apps available", 0f, 130f, 1280f, 680f + extra, null)
        }
        for (i in pages.start() until pages.end()) {
            val x = AppPages.x(i)
            val y = AppPages.y(i) + extra / 2
            view.shortcut(out, apps[i], false, x - 110, y - 106, x + 110, y + 141)
        }
        if (pages.pages <= 1) return
        out.pages(::turn)
        val position = ", page " + (pages.selectedPage + 1) + " of " + pages.pages
        out.add(
            "previous",
            "Previous page" + position,
            0f,
            685f + extra,
            210f,
            810f + extra,
            { turn(-1) },
        )
        out.add(
            "next",
            "Next page" + position,
            1070f,
            685f + extra,
            1280f,
            810f + extra,
            { turn(1) },
        )
    }

    private fun turn(direction: Int) {
        activity.home.performHaptic(HapticCue.PAGE, view)
        pages.settle(direction, android.os.SystemClock.uptimeMillis())
        pageChanged()
    }

    private fun pageChanged() {
        activity.home.art.loadApps(apps, pages)
        view.controlsChanged()
    }

    fun render(c: Canvas) {
        view.drawHinge(c)
        draw.glyph(c, "arrow-left-bold", 100f, 64f, 62f, 0xff9ab6d7.toInt())
        draw.glyph(c, "squares-four-fill", 572f, 64f, 58f, 0xffb28cff.toInt())
        draw.label(c, "Apps", 617f, 79f, 43f, colors.ink, draw.bold, Paint.Align.LEFT)
        if (apps.isEmpty()) {
            draw.center(c, "No apps available", 640f, 444f + extra / 2, 44f, colors.muted)
        }
        val enabled = ValueAnimator.areAnimatorsEnabled()
        val now = view.drawingTime
        val before = pages.page()
        if (pages.animate(now, enabled)) {
            view.postInvalidateOnAnimation()
        }
        if (before != pages.page()) {
            pageChanged()
        }
        val dx = pages.offset()
        val neighbor = if (dx < 0) 1 else -1
        c.save()
        c.clipRect(0f, 130f, AppPages.WIDTH.toFloat(), view.panel.height)
        page(c, pages.page(), dx)
        if (dx != 0f) {
            page(c, pages.relative(neighbor), dx + neighbor * AppPages.WIDTH)
        }
        c.restore()
        if (pages.pages > 1) {
            c.save()
            c.translate(0f, extra)
            footer(c, pages.relative(neighbor), abs(dx) / AppPages.WIDTH)
            c.restore()
        }
    }

    private fun page(c: Canvas, page: Int, offset: Float) {
        val start = page * AppPages.SIZE
        val end = pageEnd(start, AppPages.SIZE, apps.size)
        for (i in start until end) {
            val x = AppPages.x(i) + offset
            val y = AppPages.y(i) + extra / 2
            if (x < -110 || x > AppPages.WIDTH + 110) continue
            val app = apps[i]
            draw.icon(
                c,
                activity.home.art,
                app,
                view.glass,
                colors,
                x,
                y,
                if (pressed?.indexIn(apps) == i) 77f else 85f,
            )
            if (app.favorite) {
                draw.heart(c, x + 73, y - 71, 19f, colors)
            }
            draw.fit(c, app.title, x, y + 132, 32f, 219f, colors.ink, Paint.Align.CENTER)
        }
    }

    private fun footer(c: Canvas, neighbor: Int, fraction: Float) {
        draw.glyph(c, "caret-left-bold", 100f, 748f, 46f, colors.muted)
        draw.glyph(c, "caret-right-bold", 1180f, 748f, 46f, colors.muted)
        val current = pages.page()
        if (pages.pages > 20) {
            val nearest = if (fraction > .5f) neighbor else current
            draw.center(
                c,
                (nearest + 1).toString() + " / " + pages.pages,
                640f,
                759f,
                32f,
                colors.muted,
            )
        } else {
            val left = (640 - 15 * (pages.pages - 1)).toFloat()
            for (p in 0 until pages.pages) {
                c.drawCircle(left + 30 * p, 748f, 5f, draw.fill(0x66afbdcc))
            }
            if (abs(neighbor - current) == 1) {
                marker(c, left + 30 * (current + (neighbor - current) * fraction), 1f)
            } else {
                // Wrap from the last page to the first without sweeping over unrelated dots.
                marker(c, left + 30 * current, 1 - fraction)
                marker(c, left + 30 * neighbor, fraction)
            }
        }
    }

    private fun marker(c: Canvas, x: Float, size: Float) {
        draw.jellyPill(
            c,
            x - 14f * size,
            742.5f,
            x + 14f * size,
            753.5f,
            colors.accent,
            colors.accentGlow,
        )
    }

    fun touch(drag: TouchDrag, x: Float, y: Float, tray: QuickTray) {
        val page = pages.page()
        val selected = pages.selectedPage
        if (drag.down) {
            backPressed = x < 200 && y < 130
            caught = pages.grab()
            val appHit = if (caught) -1 else pages.hit(x, y - extra / 2)
            val trayHit = if (caught || appHit >= 0) -1 else tray.hit(x, y)
            pressed =
                if (appHit >= 0) PressedEntry.capture(apps, appHit)
                else PressedEntry.capture(activity.home.browser.tray, trayHit)
            val heldEntry =
                when {
                    appHit >= 0 -> apps[appHit]
                    trayHit >= 0 -> activity.home.browser.shortcutAt(trayHit)
                    else -> null
                }
            view.startHoldCue(heldEntry)
        }
        if (drag.horizontal || drag.vertical) {
            pressed = null
            view.cancelHoldCue()
        }
        if (drag.horizontal) {
            pages.dragBy(drag.stepX)
        }
        // CompanionView owns the rest of a vertical gesture, including its UP.
        if (drag.ended || drag.vertical) {
            if (drag.cancelled || drag.horizontal || drag.vertical) {
                view.cancelHoldCue()
                pages.finish(drag.cancelled || drag.vertical, drag.speedX, drag.time)
            } else if (caught) {
                view.cancelHoldCue()
                pages.release(0f, drag.time)
            } else {
                tap(x, y, tray, drag.time)
                view.cancelHoldCue()
            }
            pressed = null
        }
        if (page != pages.page() || selected != pages.selectedPage) {
            if (selected != pages.selectedPage) {
                activity.home.performHaptic(HapticCue.PAGE, view)
            }
            pageChanged()
        } else {
            view.invalidate()
        }
    }

    private fun tap(x: Float, y: Float, tray: QuickTray, now: Long) {
        val pin = tray.hit(x, y)
        val app = pages.hit(x, y - extra / 2)
        if (backPressed && y < 130 && x < 200) {
            view.dismissDrawer()
        } else if (app >= 0 && app == pressed?.indexIn(apps)) {
            view.pick(apps[app])
        } else if (pin >= 0 && pin == pressed?.indexIn(activity.home.browser.tray)) {
            view.pick(activity.home.browser.shortcutAt(pin))
        } else if (y > 685 + extra && y < 810 + extra && (x < 210 || x > 1070)) {
            pages.settle(if (x < 640) -1 else 1, now)
        }
    }
}
