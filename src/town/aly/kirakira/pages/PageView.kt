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
    private val pages: PageModel,
    private val panel: PanelLayout,
    private val single: Boolean,
) : View(context) {
    private val colors = pages.palette
    val studio = Studio(context)
    val paint = PagePainter(studio, colors)
    private val dock = Bloom(colors, PanelLayout.BAR_HEIGHT)
    private val focus =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(colors.selection, 227)
            setShadowLayer(18f, 0f, 4f, withAlpha(colors.accent, if (colors.dark) 104 else 64))
        }
    private val pressFill =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(colors.buttonPress, 210)
        }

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
    private val selection = TileFocus(studio, colors)
    private var selectedIndex = -1
    private var selectedCount = 0

    private class Target(
        val id: String,
        val name: String,
        val bounds: RectF,
        val index: Int = -1,
        val heading: Boolean = false,
        val role: CanvasAccess.Role = CanvasAccess.Role.AUTO,
        val row: Int = -1,
        val col: Int = -1,
        val action: (() -> Unit)?,
    )

    override fun getAccessibilityNodeProvider(): CanvasAccess = access

    override fun dispatchHoverEvent(event: MotionEvent) =
        access.hover(event) || super.dispatchHoverEvent(event)

    private fun describe(out: CanvasAccess) {
        if (pages.blocked()) return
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
                    heading = target.heading,
                    role = target.role,
                    row = target.row,
                    col = target.col,
                )
            if (target.index >= 0) {
                control.selected(target.index == pages.index)
                control.preview { pages.focus(target.index) }
            }
        }
    }

    private fun hit(e: MotionEvent): Target? {
        if (width <= 0 || height <= 0) return null
        val x = e.x * panel.width / width - offsetX
        val y = e.y * panel.height / height - offsetY
        return targets.firstOrNull { it.action != null && it.bounds.contains(x, y) }
    }

    private fun setPressedTarget(next: Target?) {
        if (pressed !== next) {
            pressed = next
            invalidate()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (pages.blocked()) return true
        if (pages.page == null) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> setPressedTarget(hit(event))
            MotionEvent.ACTION_MOVE -> if (hit(event) !== pressed) setPressedTarget(null)
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> setPressedTarget(null)
            MotionEvent.ACTION_UP -> {
                val down = pressed
                setPressedTarget(null)
                if (down != null && down === hit(event)) down.action?.invoke()
            }
        }
        return true
    }

    private fun backWidth() =
        maxOf(206f, studio.measure(pages.parent, 37f, studio.bold) + 109)

    private fun actionWidth() = 432f + studio.measure(pages.action, 40f, studio.bold)

    private fun tileX(i: Int, count: Int) = 640f + pages.layout.x(i, count)

    private fun tileY(i: Int, count: Int) = pages.layout.y(i, count, panel) - offsetY

    private val confirmToken
        get() = pages.buttonStyle.token(PromptButton.CONFIRM, pages.buttons)

    private val cancelToken
        get() = pages.buttonStyle.token(PromptButton.CANCEL, pages.buttons)

    private val confirmLabel
        get() = confirmToken.spoken

    private val cancelLabel
        get() = cancelToken.spoken

    private val help
        get() =
            ButtonPrompts.controlsGuide().map { (button, title) ->
                pages.buttonStyle.token(button, pages.buttons) to title
            }
    private val gestures =
        "Tap to select, tap again to open. Hold for options. Swipe to turn the page."
    fun info(page: Page): String? =
        when (page) {
            Page.SYSTEM ->
                pages.updateStatus.ifEmpty {
                    val ver = pages.appVersion ?: "version unknown"
                    "KiraKira $ver  ·  Systematic icons by baxysquare  ·  MIT"
                }
            Page.LIBRARY ->
                when {
                    pages.reading -> "Scanning library…"
                    pages.screenshotFolder().isNotEmpty() ->
                        "Screenshots: " + Screenshots.shortFolderLabel(pages.screenshotFolder())
                    else -> "Refresh games and ES-DE artwork"
                }
            Page.ACCESS -> ShizukuBridge.statusLabel(ShizukuBridge.cachedStatus())
            Page.SCRAPER -> pages.scraperStatus()
            Page.ACHIEVEMENTS -> {
                val user = pages.account
                val status = pages.achievementStatus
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
        val count = page.tileCount(pages.items.size)
        val moved = changed || selectedIndex != pages.index || selectedCount != count
        selectedCount = count
        if (moved) {
            val grid = page.isGrid && pages.index < count
            val jump = changed || !grid || selectedIndex !in 0 until count
            selection.move(
                if (grid) pages.index else -1,
                if (grid) tileX(pages.index, count) else 640f,
                if (grid) tileY(pages.index, count) else footerY,
                SystemClock.uptimeMillis(),
                jump,
                animate = grid,
            )
        }
        accessibilityPaneTitle = page.title
        selectedIndex = pages.index
        pressed = null
        rebuildTargets(page)
        access.changed()
        if (moved) access.announceSelection()
        invalidate()
    }

    private fun rebuildTargets(page: Page) {
        val count = page.tileCount(pages.items.size)
        targets.clear()
        val backEdge = left + backWidth()
        targets +=
            Target(
                "parent",
                "Back to " + pages.parent,
                RectF(left, headerY - 66, backEdge, headerY + 66),
                action = pages::back,
            )
        targets +=
            Target(
                "title",
                page.title,
                RectF(backEdge, headerY - 56, right, headerY + 56),
                heading = true,
                role = CanvasAccess.Role.TEXT,
                action = null,
            )
        if (page == Page.CONTROLS) {
            val text = help.joinToString(". ") { (token, title) -> "${token.spoken}, $title" }
            val selectToken = pages.buttonStyle.token(PromptButton.SELECT, pages.buttons)
            val startToken = pages.buttonStyle.token(PromptButton.START, pages.buttons)
            val swapHint = if (pages.hasSecondDisplay()) "${selectToken.spoken}, swap screens. " else ""
            targets +=
                Target(
                    "guide",
                    "$text. $swapHint${startToken.spoken}, menu. $gestures",
                    RectF(left, 156f, right, 802f),
                    action = null,
                )
        }
        if (page != Page.MENU) {
            val start = 640 - actionWidth() / 2
            val divider = start + 255
            targets +=
                Target(
                    "back",
                    "$cancelLabel, Back",
                    RectF(start - 12, footerY - 74, divider, footerY + 74),
                    action = pages::back,
                )
            val name = pages.items.getOrNull(pages.index)?.label.orEmpty()
            val action = pages.action
            val description = when {
                name.isEmpty() -> action
                name == action || name.startsWith("$action ") -> name
                else -> "$action $name"
            }
            targets +=
                Target(
                    "action",
                    "$confirmLabel, $description",
                    RectF(divider, footerY - 74, 1292 - start, footerY + 74),
                ) {
                    pages.activate(pages.index)
                }
        }
        if (!page.isGrid) return
        for ((i, item) in pages.items.withIndex()) {
            val rect = when {
                page == Page.MENU && i == count ->
                    RectF(244f, footerY - 74, 678f, footerY + 74)
                page == Page.MENU && i == count + 1 ->
                    RectF(682f, footerY - 74, 1036f, footerY + 74)
                else -> {
                    val x = tileX(i, count)
                    val y = tileY(i, count)
                    val r = pages.layout.tile * .61f
                    RectF(x - r, y - r, x + r, y + r)
                }
            }
            targets += Target(
                item.label, item.label, rect,
                index = i,
                role = CanvasAccess.Role.BUTTON,
                row = if (i < count) i / pages.layout.columns else -1,
                col = if (i < count) i % pages.layout.columns else -1,
            ) { pages.activate(i) }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val page = pages.page ?: return
        canvas.drawColor(colors.canvas)
        studio.stretchBitmap(canvas, pages.art.field, 0f, 0f, width.toFloat(), height.toFloat())
        canvas.scale(width / panel.width, height / panel.height)
        canvas.translate(offsetX, offsetY)
        header(canvas, page)
        val elapsed = selection.elapsed(drawingTime)
        when {
            page.isGrid -> tiles(canvas, page, elapsed)
            page == Page.CONTROLS -> guide(canvas)
        }
        if (page != Page.MENU) legend(canvas)
        if (page.isGrid && elapsed < TileMotion.DURATION) postInvalidateOnAnimation()
    }

    private fun header(c: Canvas, page: Page) =
        with(paint) {
            dock.draw(c, 640f, headerY, panel.toolbarHalf * 2)
            val edge = left + backWidth()
            if (pressed?.id == "parent") {
                c.drawRoundRect(
                    left + 8f,
                    headerY - 46f,
                    edge - 10f,
                    headerY + 46f,
                    46f,
                    46f,
                    pressFill,
                )
            }
            icon(c, "caret-left-bold", left + 47, headerY, 37f, highlight)
            label(c, pages.parent, left + 82, headerY, 37f, ink, LEFT)
            studio.box(c, edge - 1, headerY - 29, edge + 1, headerY + 29, 1f, colors.hairline)
            label(c, page.title, 640f, headerY, 51f, ink, CENTER, studio.heavy)
        }

    private fun section(c: Canvas, i: Int, count: Int, scale: Float) {
        val pressScale = if (pressed?.index == i) 0.94f else 1f
        paint.section(
            c,
            pages.items[i],
            tileX(i, count),
            tileY(i, count),
            pages.layout.tile * scale * pressScale,
            pages.index == i,
            pages.art,
        )
    }

    private fun tiles(c: Canvas, page: Page, elapsed: Long) =
        with(paint) {
            val count = page.tileCount(pages.items.size)
            val base = pages.layout.tile
            for (i in 0 until count) {
                if (i == pages.index) continue
                val departure = selection.departing(i)
                if (departure != null) {
                    selection.settle(c, base, elapsed, departure) { section(c, i, count, it) }
                } else section(c, i, count, 1f)
            }
            if (pages.index < count) {
                selection.selected(c, base, elapsed, pages.art.halo) {
                    section(c, pages.index, count, it)
                }
            }
            if (page == Page.MENU) {
                dock.draw(c, 640f, footerY, 792f)
                if (pressed?.index == count) {
                    c.drawRoundRect(252f, footerY - 50, 672f, footerY + 50, 50f, 50f, pressFill)
                } else if (pages.index == count) {
                    c.drawRoundRect(252f, footerY - 50, 672f, footerY + 50, 50f, 50f, focus)
                    tick(c, 462f, footerY + 50, 60f)
                }
                if (pressed?.index == count + 1) {
                    c.drawRoundRect(688f, footerY - 50, 1028f, footerY + 50, 50f, 50f, pressFill)
                } else if (pages.index == count + 1) {
                    c.drawRoundRect(688f, footerY - 50, 1028f, footerY + 50, 50f, 50f, focus)
                    tick(c, 858f, footerY + 50, 60f)
                }
                icon(c, "sliders-horizontal", 316f, footerY, 52f, highlight)
                label(c, "Quick controls", 364f, footerY, 42f, ink, LEFT)
                studio.box(c, 679f, footerY - 28, 681f, footerY + 28, 1f, colors.hairline)
                icon(c, "gear-six-fill", 748f, footerY, 52f, muted)
                label(c, "Settings", 796f, footerY, 42f, ink, LEFT)
                PromptBarRenderer.drawBar(
                    c = c,
                    draw = studio,
                    colors = colors,
                    items = listOf(PromptItem(PromptButton.CANCEL, "Back")),
                    style = pages.buttonStyle,
                    buttons = pages.buttons,
                    centerX = (left + 236f) * .5f,
                    centerY = footerY,
                    maxWidth = maxOf(140f, 224f - left),
                    textSize = 27f,
                    showBackdrop = true,
                )
                PromptBarRenderer.drawBar(
                    c = c,
                    draw = studio,
                    colors = colors,
                    items = listOf(PromptItem(PromptButton.CONFIRM, "Open")),
                    style = pages.buttonStyle,
                    buttons = pages.buttons,
                    centerX = (1044f + right) * .5f,
                    centerY = footerY,
                    maxWidth = maxOf(140f, right - 1056f),
                    textSize = 27f,
                    showBackdrop = true,
                )
            }
        }

    private fun cap(c: Canvas, x: Float, y: Float, token: ButtonToken, title: String) =
        with(paint) {
            val radius = 29f
            val capW = PromptBarRenderer.measureCapWidth(studio, token, radius)
            val cx = if (token.shape == ButtonShape.CIRCLE) x else x - radius + capW * .5f
            PromptBarRenderer.drawCap(c, studio, colors, token, cx, y, radius, pages.buttonStyle)
            label(c, title, cx + capW * .5f + 22f, y, 40f, ink, LEFT)
        }

    private fun legend(c: Canvas) =
        with(paint) {
            val action = pages.action
            val w = actionWidth()
            val start = 640 - w / 2
            val divider = start + 255
            dock.draw(c, 640f, footerY, w)
            if (pressed?.id == "back") {
                c.drawRoundRect(
                    start + 8f,
                    footerY - 46f,
                    divider - 8f,
                    footerY + 46f,
                    46f,
                    46f,
                    pressFill,
                )
            } else if (pressed?.id == "action") {
                c.drawRoundRect(
                    divider + 8f,
                    footerY - 46f,
                    start + w - 8f,
                    footerY + 46f,
                    46f,
                    46f,
                    pressFill,
                )
            }
            cap(c, start + 75, footerY, cancelToken, "Back")
            cap(c, start + 336, footerY, confirmToken, action)
            studio.box(c, start + 253, footerY - 26, start + 256, footerY + 26, 2f, colors.hairline)
            val sideSpace = start - left - 18f
            val item = pages.items.getOrNull(pages.index)
            val cyclable =
                pages.page == Page.APPEARANCE && (pages.index == 0 || pages.index == PageModel.GRID_SIZE_INDEX) ||
                    item?.value != null
            if (cyclable && sideSpace >= 170f) {
                PromptBarRenderer.drawBar(
                    c = c,
                    draw = studio,
                    colors = colors,
                    items = listOf(PromptItem(PromptButton.DPAD_LR, "Change")),
                    style = pages.buttonStyle,
                    buttons = pages.buttons,
                    centerX = left + sideSpace * .5f,
                    centerY = footerY,
                    maxWidth = sideSpace,
                    textSize = 24f,
                    showBackdrop = true,
                )
            }
            if (pages.hasSecondDisplay() && sideSpace >= 160f) {
                PromptBarRenderer.drawBar(
                    c = c,
                    draw = studio,
                    colors = colors,
                    items = listOf(PromptItem(PromptButton.SELECT, "Swap")),
                    style = pages.buttonStyle,
                    buttons = pages.buttons,
                    centerX = right - sideSpace * .5f,
                    centerY = footerY,
                    maxWidth = sideSpace,
                    textSize = 24f,
                    showBackdrop = true,
                )
            }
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
            val selectToken = pages.buttonStyle.token(PromptButton.SELECT, pages.buttons)
            val startToken = pages.buttonStyle.token(PromptButton.START, pages.buttons)
            if (pages.hasSecondDisplay()) {
                cap(c, left + 40, 653f, selectToken, "Swap screens")
                cap(c, 680f, 653f, startToken, "Menu")
            } else {
                cap(c, left + 40, 653f, startToken, "Menu")
            }
            val hint =
                if (single) gestures
                else "Up for tools   ·   Down for the dock   ·   Drag to rearrange"
            studio.fit(c, hint, 640f, 774f, 36f, right - left, muted, CENTER)
        }
}
