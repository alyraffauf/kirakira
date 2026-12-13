package town.aly.kirakira

import android.content.Context
import android.graphics.*
import android.graphics.Paint.Align.*
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import town.aly.kirakira.Palette.Companion.withAlpha

/** The interactive display. Touch and accessibility use the same logical hit areas. */
internal class PageView(
    context: Context,
    private val home: Home,
    private val panel: PanelLayout,
    private val single: Boolean,
) : View(context) {
    private val pages = home.pages
    private val colors = home.palette
    private val paint = PagePainter(context, colors)
    private val dock = Bloom(colors, PanelLayout.BAR_HEIGHT)
    private val focus =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(colors.selection, 227)
            setShadowLayer(18f, 0f, 4f, withAlpha(colors.accent, if (colors.dark) 104 else 64))
        }
    private val palettes = mutableMapOf<Palette.Theme, Palette>()

    // Center the 1280 × 960 design coordinates while anchoring the bars to the panel edges.
    private val offsetX = panel.width / 2 - 640f
    private val offsetY = panel.height / 2 - 480f
    private val headerY = PanelLayout.BAR_INSET - offsetY
    private val footerY = panel.height - PanelLayout.BAR_INSET - offsetY
    private val left = 640f - panel.toolbarHalf
    private val right = 640f + panel.toolbarHalf
    private val access = CanvasAccess(this, panel.width, panel.height, ::describe, offsetX)
    private val targets = mutableListOf<Target>()
    private var pressed: Target? = null
    private val selection = TileFocus(paint.draw, colors)
    private var selectedIndex = -1

    private class Target(
        val id: String,
        val name: String,
        val bounds: RectF,
        val index: Int = -1,
        val action: (() -> Unit)?,
    )

    override fun getAccessibilityNodeProvider(): CanvasAccess = access

    override fun dispatchHoverEvent(event: MotionEvent) =
        access.hover(event) || super.dispatchHoverEvent(event)

    private fun describe(out: CanvasAccess) {
        if (home.panels.open()) return
        val page = pages.page ?: return
        for (target in targets) {
            val r = target.bounds
            val control =
                out.add(
                    "$page/${target.id}",
                    target.name,
                    r.left,
                    r.top + offsetY,
                    r.right,
                    r.bottom + offsetY,
                    target.action,
                )
            if (target.index >= 0) {
                control.selected(target.index == pages.index)
                control.preview { pages.focus(target.index) }
            }
        }
        info(page)?.let {
            val y = infoY(page) + offsetY
            out.add("$page/info", it, left, y - 38, right, y + 38, null)
        }
    }

    private fun hit(e: MotionEvent): Target? {
        val x = e.x * panel.width / width - offsetX
        val y = e.y * panel.height / height - offsetY
        return targets.firstOrNull { it.action != null && it.bounds.contains(x, y) }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (home.panels.open()) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> pressed = hit(event)
            MotionEvent.ACTION_MOVE -> if (hit(event) !== pressed) pressed = null
            MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_POINTER_DOWN -> pressed = null
            MotionEvent.ACTION_UP -> {
                val down = pressed
                pressed = null
                if (down != null && down === hit(event)) down.action?.invoke()
            }
        }
        return true
    }

    private fun backWidth() =
        maxOf(206f, paint.draw.measure(pages.parent, 37f, paint.draw.bold) + 109)

    private fun actionWidth() = 432f + paint.draw.measure(pages.action, 40f, paint.draw.bold)

    private fun rowY(page: Page, i: Int) =
        when {
            page.isPalette -> 480f + (i - (pages.items.size - 1) / 2f) * 134
            page == Page.APPEARANCE -> 480f + (i - 1) * 204
            page == Page.ACHIEVEMENTS && pages.account.isNotEmpty() -> 347f + 166 * i
            page == Page.SYSTEM -> 281f + 166 * i
            else -> 272f + 195 * i
        }

    private fun infoY(page: Page) =
        when {
            page == Page.SYSTEM -> 753f
            pages.items.size > 1 -> 207f
            else -> 420f
        }

    private fun tileX(i: Int, count: Int) = 640f + pages.layout.x(i, count)

    private fun tileY(i: Int, count: Int) = pages.layout.y(i, count, panel) - offsetY

    private val modeLabels = listOf("System", "Light", "Dark")
    private val help =
        listOf(
            "A" to "Open",
            "B" to "Back",
            "X" to "Details",
            "Y" to "Options",
            "L" to "Previous page",
            "R" to "Next page",
            "L3" to "Apps",
            "R3" to "Search",
        )
    private val gestures =
        "Tap to select, tap again to open. Hold for options. Swipe to turn the page."
    private val checkSize = 32f
    private val checkSpace = checkSize + 10f
    private val modeStep =
        modeLabels.maxOf { paint.draw.measure(it, 40f, paint.draw.heavy) } + checkSpace + 60f
    private val modeWidth = modeStep * modeLabels.size
    private val modeLeft = right - 35f - modeWidth
    private val chosenTheme
        get() = if (pages.page == Page.DARK) home.darkTheme else home.lightTheme

    private fun info(page: Page): String? =
        when (page) {
            Page.SYSTEM -> "Systematic icons by baxysquare  ·  MIT"
            Page.LIBRARY ->
                if (home.reading) "Scanning library…" else "Refresh games and ES-DE artwork"
            Page.ACHIEVEMENTS -> {
                val user = pages.account
                val status = home.achievements.status
                when {
                    user.isEmpty() -> "Connect your account to see progress"
                    single && !status.endsWith(user) -> "$user  ·  $status"
                    else -> status
                }
            }
            else -> null
        }

    fun update() {
        val page = pages.page ?: return
        val changed = accessibilityPaneTitle != page.title
        val moved = changed || selectedIndex != pages.index
        val count = page.tileCount(pages.items.size)
        if (moved) {
            val grid = page.isGrid && pages.index < count
            val jump = changed || !grid || selectedIndex !in 0 until count
            selection.move(
                if (grid) pages.index else -1,
                if (grid) tileX(pages.index, count) else 640f,
                if (grid) tileY(pages.index, count) else footerY,
                SystemClock.uptimeMillis(),
                jump,
            )
        }
        accessibilityPaneTitle = page.title
        selectedIndex = pages.index
        pressed = null
        targets.clear()
        targets +=
            Target(
                "parent",
                "Back to " + pages.parent,
                RectF(left, headerY - 66, left + backWidth(), headerY + 66),
                action = pages::back,
            )
        if (page == Page.CONTROLS) {
            val text = help.joinToString(". ") { (button, title) -> "$button, $title" }
            targets +=
                Target(
                    "guide",
                    "$text. Select, swap screens. Start, menu. $gestures",
                    RectF(left, 156f, right, 802f),
                    action = null,
                )
        }
        for ((i, item) in pages.items.withIndex()) {
            if (page == Page.APPEARANCE && i == 0) {
                val y = rowY(page, i)
                for (mode in Palette.Mode.entries) {
                    val x = modeLeft + mode.ordinal * modeStep
                    val state = if (home.appearance == mode) ", active" else ""
                    targets +=
                        Target(
                            "mode/$mode",
                            modeLabels[mode.ordinal] + " mode" + state,
                            RectF(x, y - 82, x + modeStep, y + 82),
                            if (mode == home.appearance) 0 else -1,
                        ) {
                            pages.mode(mode)
                        }
                }
                continue
            }
            val rect =
                when {
                    page == Page.MENU && i == count -> RectF(418f, footerY - 74, 862f, footerY + 74)
                    page.isGrid -> {
                        val x = tileX(i, count)
                        val y = tileY(i, count)
                        val r = pages.layout.tile * .61f
                        RectF(x - r, y - r, x + r, y + r)
                    }
                    else -> {
                        val y = rowY(page, i)
                        val h = if (page.isPalette) 64 else 82
                        RectF(left - 8, y - h, right + 8, y + h)
                    }
                }
            val value =
                when {
                    item.toggle != null -> if (item.toggle) ", on" else ", off"
                    page.isPalette -> if (item.theme == chosenTheme) ", active" else ""
                    item.theme != null -> ", " + item.theme.label
                    else -> ""
                }
            targets += Target(item.label, item.label + value, rect, i) { pages.activate(i) }
        }
        if (page != Page.MENU) {
            val start = 640 - actionWidth() / 2
            val divider = start + 255
            targets +=
                Target(
                    "back",
                    "B, Back",
                    RectF(start - 12, footerY - 74, divider, footerY + 74),
                    action = pages::back,
                )
            val name = pages.items.getOrNull(pages.index)?.label.orEmpty()
            targets +=
                Target(
                    "action",
                    "A, ${pages.action} $name",
                    RectF(divider, footerY - 74, 1292 - start, footerY + 74),
                ) {
                    pages.activate(pages.index)
                }
        }
        access.changed()
        if (moved) access.announceSelection()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val page = pages.page ?: return
        canvas.drawColor(colors.canvas)
        paint.draw.stretchBitmap(canvas, home.art.field, 0f, 0f, width.toFloat(), height.toFloat())
        canvas.scale(width / panel.width, height / panel.height)
        canvas.translate(offsetX, offsetY)
        header(canvas, page)
        val elapsed = selection.elapsed(drawingTime)
        when {
            page.isGrid -> tiles(canvas, page, elapsed)
            page == Page.CONTROLS -> guide(canvas)
            else -> rows(canvas, page, elapsed)
        }
        if (page != Page.MENU) legend(canvas)
        if (page != Page.CONTROLS && elapsed < TileFocus.DURATION) postInvalidateOnAnimation()
    }

    private fun header(c: Canvas, page: Page) =
        with(paint) {
            dock.draw(c, 640f, headerY, panel.toolbarHalf * 2)
            icon(c, "caret-left-bold", left + 47, headerY, 37f, highlight)
            label(c, pages.parent, left + 82, headerY, 37f, ink, LEFT)
            val edge = left + backWidth()
            draw.box(c, edge - 1, headerY - 29, edge + 1, headerY + 29, 1f, colors.hairline)
            label(c, page.title, 640f, headerY, 51f, ink, CENTER, draw.heavy)
        }

    private fun section(c: Canvas, i: Int, count: Int, scale: Float) {
        paint.section(
            c,
            pages.items[i],
            tileX(i, count),
            tileY(i, count),
            pages.layout.tile * scale,
            pages.index == i,
            home.art,
        )
    }

    private fun tiles(c: Canvas, page: Page, elapsed: Long) =
        with(paint) {
            val count = page.tileCount(pages.items.size)
            val base = pages.layout.tile
            for (i in 0 until count) {
                if (i == pages.index) continue
                val departure = selection.motion.departing(i)
                if (departure != null) {
                    selection.settle(c, base, elapsed, departure) { section(c, i, count, it) }
                } else section(c, i, count, 1f)
            }
            if (pages.index < count) {
                selection.selected(c, base, elapsed, home.art.halo) {
                    section(c, pages.index, count, it)
                }
            }
            if (page == Page.MENU) {
                dock.draw(c, 640f, footerY, 405f)
                if (pages.index == count) {
                    c.drawRoundRect(440f, footerY - 54, 840f, footerY + 54, 54f, 54f, focus)
                    tick(c, 640f, footerY + 54, 60f)
                    selection.sparkles(c, 640f, footerY, 209f, 62f, 162f, elapsed)
                }
                icon(c, "gear-six-fill", 519f, footerY, 58f, muted)
                label(c, "Settings", 683f, footerY, 46f)
            }
        }

    private fun rows(c: Canvas, page: Page, elapsed: Long) =
        with(paint) {
            val h = if (page.isPalette) 56f else 74f
            for ((i, item) in pages.items.withIndex()) {
                val y = rowY(page, i)
                val on = pages.index == i
                if (on) {
                    c.drawRoundRect(left, y - h, right, y + h, 48f, 48f, focus)
                    draw.edge(c, left, y - h, right, y + h, 48f, withAlpha(accent, 154), 3f)
                    tick(c, 640f, y + h, 59f)
                    selection.sparkles(c, 640f, y, panel.toolbarHalf + 34, h + 10, 170f, elapsed)
                }
                icon(c, item.icon, left + 69, y, 62f, tone(item.icon))
                label(c, item.label, left + 130, y, if (page.isPalette) 43f else 46f, ink, LEFT)
                when {
                    page == Page.APPEARANCE && i == 0 -> modes(c, y)
                    item.theme != null -> {
                        val name = item.theme.shortName
                        val end = right - 133
                        val width = if (page.isPalette) 0f else draw.measure(name, 43f, draw.bold)
                        val preview = palettes.getOrPut(item.theme) { Palette(item.theme) }
                        swatches(c, end - width, y, preview)
                        if (!page.isPalette) {
                            label(c, name, end, y, 43f, if (on) ink else muted, RIGHT)
                            icon(
                                c,
                                "caret-right-bold",
                                right - 66,
                                y,
                                39f,
                                if (on) highlight else muted,
                            )
                        } else if (item.theme == chosenTheme) {
                            icon(c, "check-fat-duotone", right - 66, y, 47f, highlight)
                        }
                    }
                    item.toggle != null -> toggle(c, y, item.toggle)
                    else ->
                        icon(
                            c,
                            "caret-right-bold",
                            right - 66,
                            y,
                            39f,
                            if (on) highlight else muted,
                        )
                }
            }
            info(page)?.let {
                draw.fit(c, it, 640f, infoY(page) + 14f, 41f, right - left, muted, CENTER)
            }
        }

    private fun swatches(c: Canvas, end: Float, y: Float, sample: Palette) =
        with(paint) {
            for ((i, tint) in listOf(sample.tile, sample.accentSoft, sample.accent).withIndex()) {
                val x = end - 116 + i * 31
                c.drawCircle(x, y + 2, 29f, draw.fill(withAlpha(ink, 31)))
                c.drawCircle(x, y, 28f, draw.fill(colors.color(Color.WHITE, 0xff383541.toInt())))
                c.drawCircle(x, y, 24.5f, draw.fill(tint))
                c.drawCircle(x - 6, y - 7, 7f, draw.fill(0x44ffffff))
            }
        }

    private fun modes(c: Canvas, y: Float) =
        with(paint) {
            dock.draw(c, modeLeft + modeWidth / 2, y, modeWidth)
            for ((i, name) in modeLabels.withIndex()) {
                val x = modeLeft + modeStep * (i + .5f)
                val on = i == home.appearance.ordinal
                if (on) {
                    val half = modeStep / 2 - 9
                    draw.box(c, x - half, y - 47, x + half, y + 47, 47f, colors.selection)
                    draw.edge(
                        c,
                        x - half,
                        y - 47,
                        x + half,
                        y + 47,
                        47f,
                        withAlpha(accent, 148),
                        3f,
                    )
                    val start = x - (draw.measure(name, 40f, draw.heavy) + checkSpace) / 2
                    icon(c, "check-fat-duotone", start + checkSize / 2, y, checkSize, highlight)
                }
                label(
                    c,
                    name,
                    x + if (on) checkSpace / 2 else 0f,
                    y,
                    40f,
                    if (on) ink else muted,
                    CENTER,
                    if (on) draw.heavy else draw.bold,
                )
            }
        }

    private fun toggle(c: Canvas, y: Float, on: Boolean) =
        with(paint) {
            draw.box(
                c,
                right - 219,
                y - 42,
                right - 51,
                y + 42,
                46f,
                if (on) accent else withAlpha(muted, 100),
            )
            val x = right - if (on) 95 else 175
            c.drawCircle(x, y + 2, 36f, draw.fill(0x21000000))
            c.drawCircle(x, y - 1, 35f, draw.fill(Color.WHITE))
            if (on)
                icon(
                    c,
                    "check-fat-duotone",
                    x,
                    y,
                    43f,
                    if (colors.dark) colors.canvas else highlight,
                )
        }

    private fun cap(c: Canvas, x: Float, y: Float, letter: String, title: String) =
        with(paint) {
            c.drawCircle(x, y + 3, 32f, draw.fill(withAlpha(ink, 26)))
            c.drawCircle(x, y, 31f, draw.fill(colors.color(0xff53667e.toInt(), 0xff697594.toInt())))
            c.drawCircle(
                x,
                y - 1,
                29f,
                draw.fill(colors.color(0xff5a6f89.toInt(), 0xff3b4763.toInt())),
            )
            label(c, letter, x, y, 35f, Color.WHITE, CENTER, draw.heavy)
            label(c, title, x + 52, y, 40f, ink, LEFT)
        }

    private fun legend(c: Canvas) =
        with(paint) {
            val action = pages.action
            val w = actionWidth()
            val start = 640 - w / 2
            dock.draw(c, 640f, footerY, w)
            cap(c, start + 75, footerY, "B", "Back")
            cap(c, start + 336, footerY, "A", action)
            draw.box(c, start + 253, footerY - 26, start + 256, footerY + 26, 2f, colors.hairline)
        }

    private fun guide(c: Canvas) =
        with(paint) {
            for ((i, pair) in help.withIndex()) {
                cap(
                    c,
                    (if (i % 2 == 0) left else 640f) + 40,
                    230f + (i / 2) * 108,
                    pair.first,
                    pair.second,
                )
            }
            label(c, "Select", left + 4, 653f, 42f, ink, LEFT, draw.heavy)
            label(c, "Swap screens", left + 164, 653f, 42f, muted, LEFT)
            label(c, "Start", 680f, 653f, 42f, ink, LEFT, draw.heavy)
            label(c, "Menu", 816f, 653f, 42f, muted, LEFT)
            val hint =
                if (single) gestures
                else "Up for tools   ·   Down for the dock   ·   Drag to rearrange"
            draw.fit(c, hint, 640f, 774f, 36f, right - left, muted, CENTER)
        }
}
