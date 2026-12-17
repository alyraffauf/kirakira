package town.aly.kirakira

import android.content.Context
import android.graphics.*
import android.graphics.Paint.Align.*
import android.os.SystemClock
import android.view.*
import kotlin.math.abs
import town.aly.kirakira.Studio.Companion.WHITE

class Grid internal constructor(
    context: Context,
    private val home: Home,
    internal val panel: PanelLayout,
) :
    android.widget.FrameLayout(context) {
    private val wide = panel.wide
    private val tray: QuickTray
    private val toolbar = Bloom(home.palette, PanelLayout.BAR_HEIGHT)
    private val toolStep = panel.toolStep
    private val toolbarHalf = panel.toolbarHalf
    private val access: CanvasAccess
    private val colors: Palette
    private val browser: Browser
    private val draw: Studio
    private val logicalWidth = panel.width
    private val logicalHeight = panel.height
    private val titleY = logicalHeight - if (wide) 218f else 258f
    private val dotsY = titleY + if (wide) 42f else 50f
    private var tiles = home.browser.layout
    private val pitch
        get() = tiles.pitch
    private val tile
        get() = tiles.tile
    private var pressed: PressedEntry? = null
    private val heldIndex get() = pressed?.indexIn(browser.items) ?: -1
    private val heldShortcut get() = pressed?.indexIn(browser.tray) ?: -1
    private var dragging = false
    private val selection: TileFocus
    private var revealed = 0L
    private var sourceX = 0f
    private var sourceY = 0f
    private var pageSign = 0
    var turnDirection = 0
    private var previousPage = 0
    private var arriving = false
    private val touch = TouchDrag()
    private val pull = Slide(0f)
    private var pager: Pager? = null
    private var caughtPage = false
    private var caughtPull = false
    private var committing = false
    private var grabX = 0f
    private var grabY = 0f
    private var dragX = 0f
    private var dragY = 0f
    private var dragMoved = false
    private var edgeDirection = 0
    private val focus: View
    private var oldStart = -1
    private var oldTab = ""
    private var prevQuick = -1
    private var oldQuick = -1
    private var trayStarted = 0L
    private var toolFromX = -1f
    private var toolStarted = 0L
    private var cachedTitleItem: Entry? = null
    private var cachedTitleSize = 0f
    private var cachedTitleText = ""
    private var cachedTitleFitted = 0f
    private var cachedBadgeWidth = 0f
    private var cachedTitleX = 0f
    private var focusTight = false
    private val tightenFocus = Runnable {
        if (focusTight && width > 0 && height > 0) {
            // Return settled tiles to the cached page in the same frame we shrink the child.
            if (selection.motion.departures.isNotEmpty()) {
                selection.motion.departures.clear()
                invalidate()
                focus.invalidate()
            }
            layoutFocus(true)
        }
    }

    init {
        colors = home.palette
        this.browser = home.browser
        draw = Studio(context)
        tray = QuickTray(home, draw, logicalWidth, logicalHeight)
        selection = TileFocus(draw, colors)
        setWillNotDraw(false)
        focus =
            object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    canvas.translate((-getLeft()).toFloat(), (-getTop()).toFloat())
                    if (
                        this@Grid.width.toFloat() != logicalWidth ||
                            this@Grid.height.toFloat() != logicalHeight
                    ) {
                        canvas.scale(
                            this@Grid.width / logicalWidth,
                            this@Grid.height / logicalHeight,
                        )
                    }
                    cursor(canvas)
                }
            }
        focus.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        addView(focus)
        access = CanvasAccess(this, logicalWidth, logicalHeight, ::describe)
        setDefaultFocusHighlightEnabled(false)
        setFocusable(true)
        setFocusableInTouchMode(true)
    }

    internal fun launchOrigin(item: Entry): GameTransition.Origin? {
        if (browser.highlighted()?.key != item.key || home.tool >= 0) return null
        val pin = browser.inTray()
        val cx = if (pin) tray.x(browser.quick) else x(browser.cursor)
        val cy = if (pin) tray.y - 5f else y(browser.cursor) - tile * TileLayout.LIFT
        val size = if (pin) 78f else tile * (1f + TileLayout.ZOOM)
        return GameTransition.Origin(
            (cx - logicalWidth / 2) * panel.scale,
            (cy - logicalHeight / 2) * panel.scale,
            size / minOf(logicalWidth, logicalHeight),
        )
    }

    internal fun pressLaunchTile(pressed: Boolean) {
        val scale = if (pressed && !browser.inTray()) .9f else 1f
        focus.scaleX = scale
        focus.scaleY = scale
    }

    fun nearestShortcut(): Int =
        tray.closest(if (browser.items.isEmpty()) logicalWidth / 2 else x(browser.cursor))

    fun navColumns(): Int = browser.columns

    private fun x(index: Int): Float {
        val local = index % browser.capacity()
        return logicalWidth / 2 + tiles.x(local, browser.items.size - (index - local))
    }

    private fun y(index: Int): Float {
        val local = index % browser.capacity()
        return tiles.y(local, browser.items.size - (index - local), panel)
    }

    fun assetsReady() {
        postInvalidateOnAnimation()
        focus.postInvalidateOnAnimation()
    }

    fun selected() {
        if (!committing && !(dragging && browser.moving())) cancelGesture()
        val oldTiles = tiles
        tiles = browser.layout
        val folder = oldTab != browser.tab
        val layoutChanged = oldTiles !== tiles
        val jump = oldStart != browser.start() || folder || layoutChanged
        val now = SystemClock.uptimeMillis()
        val x = x(browser.cursor)
        val y = y(browser.cursor)
        if (jump) {
            previousPage = if (oldStart < 0) 0 else oldStart / browser.capacity()
            pageSign =
                if (turnDirection != 0) turnDirection
                else if (folder || layoutChanged) 0
                else Integer.compare(browser.start(), oldStart)
            sourceX = if (oldStart < 0) logicalWidth / 2 else if (browser.overview()) x else selection.toX
            sourceY = if (oldStart < 0) logicalHeight / 2 else if (browser.overview()) y else selection.toY
            revealed = now
            arriving = !committing && android.animation.ValueAnimator.areAnimatorsEnabled()
        }
        turnDirection = 0
        if (oldQuick != browser.quick) {
            prevQuick = oldQuick
            oldQuick = browser.quick
            trayStarted = now
        }
        val index =
            if (browser.inTray() || home.emptyTrayFocused || home.tool >= 0) -1 else browser.cursor
        selection.move(index, x, y, now, jump, !committing && !dragging)
        val initial = oldStart < 0
        oldStart = browser.start()
        oldTab = browser.tab
        if (folder || initial) {
            setAccessibilityPaneTitle(browser.title())
        }
        describeFocus()
        focusTight = false
        if (width > 0 && height > 0) {
            layoutFocus()
        } else {
            requestLayout()
        }
        focus.invalidate()
        invalidate()
    }

    private fun toolProgress(now: Long): Float =
        if (android.animation.ValueAnimator.areAnimatorsEnabled())
            Motion.progress(now - toolStarted, TOOL_DURATION_MS)
        else 1f

    private fun toolPosition(index: Int, spring: Float): Float {
        val target = toolX(index)
        return if (toolFromX >= 0f) toolFromX + (target - toolFromX) * spring else target
    }

    fun toolbarMoved(from: Int, to: Int) {
        if (!committing && from != to) cancelGesture()
        if (to < 0) {
            toolFromX = -1f
            return
        }
        val now = SystemClock.uptimeMillis()
        if (from >= 0 && from != to) {
            toolFromX = toolPosition(from, Motion.spring(toolProgress(now), TOOL_BOUNCE))
            toolStarted = now
        } else {
            toolFromX = toolX(to)
            toolStarted = now - TOOL_DURATION_MS
        }
    }

    override fun onDraw(c: Canvas) {
        // dispatchDraw uses this same canvas. The focus child applies the panel scale itself.
        val save = c.save()
        c.scale(width / logicalWidth, height / logicalHeight)
        drawGrid(c)
        c.restoreToCount(save)
    }

    private fun drawGrid(c: Canvas) {
        val field = home.art.field
        if (field == null) {
            c.drawColor(colors.canvas)
        } else {
            home.clearGridWindowBackground()
            draw.bitmap(c, field, 0f, 0f, logicalWidth, logicalHeight, true)
        }
        if (!browser.loaded()) {
            draw.center(c, "Library", logicalWidth / 2, logicalHeight / 2, 54f, colors.ink)
            return
        }
        header(c)
        if (arriving) {
            arriving = drawingTime - revealed < if (pageSign == 0) 377 else 190
            if (arriving) {
                postInvalidateOnAnimation()
            }
        }
        val enabled = android.animation.ValueAnimator.areAnimatorsEnabled()
        val now = drawingTime
        if (pull.animate(now, enabled)) {
            postInvalidateOnAnimation()
        }
        val pager = pager
        if (pager != null) {
            if (pager.animate(now, enabled)) postInvalidateOnAnimation()
            else if (touch.ended) finishPreview()
        }
        val dx = if (pager == null) 0f else pager.offset()
        val dy = pull.position
        if (dy != 0f) {
            c.save()
            c.clipRect(0f, 130f, logicalWidth, logicalHeight - 146)
            draw.pullHint(c, colors, logicalWidth, 130f, logicalHeight - 146, dy, backHint())
            c.translate(0f, dy)
        }
        if (pager != null && dx != 0f) {
            val step = if (dx < 0) 1 else -1
            val next = pager.relative(step)
            home.art.previewPage(browser, pager.page(), next)
            page(c, pager.page() * browser.capacity(), dx)
            page(c, next * browser.capacity(), dx + step * logicalWidth)
        } else {
            page(c, if (pager == null) browser.start() else pager.page() * browser.capacity(), 0f)
        }
        // The focus child normally draws separately from the grid. A vertical pull must clip
        // the tile, its halo and its caption together, between the fixed toolbar and tray.
        val selectedPage = browser.cursor / browser.capacity()
        val focusVisible =
            dy == 0f &&
                (pager == null ||
                    dx == 0f && pager.page() == selectedPage ||
                    dx != 0f &&
                        (selectedPage == pager.page() ||
                            selectedPage == pager.relative(if (dx < 0) 1 else -1)))
        focus.alpha = if (focusVisible) 1f else 0f
        if (dy != 0f) {
            cursor(c)
        }
        if (!dragging) {
            var tx = dx
            if (pager != null && pager.page() != selectedPage) {
                tx += if (dx < 0) logicalWidth else -logicalWidth
            }
            translateFocus(tx, dy)
        }
        val item = browser.selected()
        if (item == null && !browser.inTray()) {
            draw.center(c, emptyHint(), logicalWidth / 2, logicalHeight * .44f, 36f, colors.ink)
        }
        caption(c, item)
        if (dy != 0f) {
            c.restore()
        }
        footer(c)
    }

    private fun emptyHint(): String {
        return when (browser.tab) {
            Browser.FAVORITES -> "Hold a game or app, or press Y → Add to favorites"
            Shelf.HOME,
            Browser.ALL -> "Open Settings → Library → Rescan library"
            Browser.APPS -> "No apps available"
            Browser.RECENT -> "Games you open will appear here"
            Browser.SEARCH -> "No games found"
            else -> "Press Y on a game or app to add it here"
        }
    }

    private fun backHint(): String {
        if (browser.moving()) return "Cancel move"
        return if (browser.inTray() || home.emptyTrayFocused || home.tool >= 0) "Back" else "Library"
    }

    private fun translateFocus(dx: Float, dy: Float) {
        focus.translationX = dx * width / logicalWidth
        focus.translationY = dy * height / logicalHeight
    }

    private fun page(c: Canvas, start: Int, dx: Float) {
        c.save()
        c.translate(dx, 0f)
        val end = pageEnd(start, browser.capacity(), browser.items.size)
        val focused = home.tool < 0 && !browser.inTray() && !home.emptyTrayFocused
        for (i in start until end) {
            if (focused && (i == browser.cursor || selection.motion.departing(i) != null)) continue
            if (dx != 0f && abs(x(i) + dx - logicalWidth / 2) > logicalWidth / 2 + tile * .7f)
                continue
            if (arriving) {
                c.save()
                enter(c, x(i), y(i))
            }
            val press = if (heldIndex == i && !dragging) .935f else 1f
            game(c, i, press)
            if (arriving) {
                c.restore()
            }
        }
        c.restore()
    }

    // Keep the animated region local to the cursor. The rest of the page stays in HWUI's display
    // list.
    private fun layoutFocus(tight: Boolean = focusTight) {
        val sx = width / logicalWidth
        val sy = height / logicalHeight
        val margin = tile * .96f + if (arriving) 152 else 0
        var leftX = if (tight) selection.toX else minOf(selection.fromX, selection.toX)
        var rightX = if (tight) selection.toX else maxOf(selection.fromX, selection.toX)
        var topY = if (tight) selection.toY else minOf(selection.fromY, selection.toY)
        var bottomY = if (tight) selection.toY else maxOf(selection.fromY, selection.toY)
        val departures = selection.motion.departures
        for (n in departures.indices) {
            val depart = departures[n].index
            if (depart !in browser.items.indices) continue
            val dx = x(depart)
            val dy = y(depart)
            leftX = minOf(leftX, dx)
            rightX = maxOf(rightX, dx)
            topY = minOf(topY, dy)
            bottomY = maxOf(bottomY, dy)
        }
        focus.layout(
            ((leftX - margin) * sx).toInt(),
            ((topY - margin) * sy).toInt(),
            ((rightX + margin) * sx).toInt(),
            ((bottomY + margin) * sy).toInt(),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        layoutFocus()
    }

    // Stagger by distance from the folder that was opened, not by list order.
    private fun enter(c: Canvas, x: Float, y: Float) {
        val age = maxOf(0L, drawingTime - revealed)
        if (pageSign != 0) {
            val t = Motion.progress(age, 186)
            c.translate(pageSign * pitch * .38f * (1 - Motion.spring(t, .55f)), 0f)
            return
        }
        val delay = Motion.wave(x, y, sourceX, sourceY).toLong()
        val t = Motion.progress(age - delay, 287)
        val s = Motion.spring(t, 1.24f)
        c.translate((sourceX - x) * .069f * (1 - s), ((sourceY - y) * .08f + 23) * (1 - s))
        c.scale(.62f + .38f * s, .62f + .38f * s, x, y)
    }

    private fun cursor(c: Canvas) {
        if (browser.selected() == null || home.tool >= 0 || browser.inTray() || home.emptyTrayFocused)
            return
        val elapsed = selection.elapsed(drawingTime, dragging)
        val press = if (heldIndex == browser.cursor && !dragging) .935f else 1f
        val departures = selection.motion.departures
        for (n in departures.indices) {
            val depart = departures[n].index
            if (depart !in browser.items.indices) continue
            if (arriving) {
                c.save()
                enter(c, x(depart), y(depart))
            }
            selection.settle(c, tile, elapsed, departures[n]) { game(c, depart, it) }
            if (arriving) c.restore()
        }
        c.save()
        if (arriving && !dragging) enter(c, selection.toX, selection.toY)
        selection.selected(c, tile, elapsed, home.art.halo, press, browser.moving()) {
            game(c, browser.cursor, it)
        }
        c.restore()
        if (!focusTight && !arriving && selection.finishedHop(elapsed)) {
            focusTight = true
            post(tightenFocus)
        }
        if (elapsed < TileFocus.DURATION || arriving) focus.postInvalidateOnAnimation()
    }

    private fun toolX(i: Int) = logicalWidth / 2 + (i - 3) * toolStep

    fun nearestTool(): Int = if (browser.items.isEmpty()) 0 else toolAt(x(browser.cursor))

    private fun toolAt(x: Float): Int {
        for (i in 0 until 6) {
            if (x < (toolX(i) + toolX(i + 1)) * .5f) return i
        }
        return 6
    }

    private fun header(c: Canvas) {
        toolbar.draw(c, logicalWidth / 2, PanelLayout.BAR_INSET, 2 * toolbarHalf)
        if (browser.moving()) {
            draw.center(c, "Move", logicalWidth / 2, PanelLayout.BAR_INSET + 16, 48f, colors.ink)
            return
        }
        c.save()
        c.translate(0f, 12f)
        for (i in 0 until 7) {
            val x = toolX(i)
            if (i == 0 || i == 6) {
                val edge = if (i == 0) (x + toolX(1)) * .5f else (x + toolX(5)) * .5f
                c.drawRect(edge - 1, 35f, edge + 1, 93f, draw.fill(colors.hairline))
            }
            val current =
                when (i) {
                    1 -> browser.tab == Browser.FAVORITES
                    2 -> browser.tab == Browser.RECENT
                    3 -> browser.tab == Browser.ALL
                    4 -> browser.tab == Browser.SEARCH
                    5 -> browser.tab == Browser.APPS
                    else -> false
                }
            if (current) {
                val tint = colors.toolbar[i]
                draw.jellyPill(
                    c,
                    x - 21f,
                    105f,
                    x + 21f,
                    113f,
                    tint,
                    (tint and 0x00ffffff) or (if (colors.dark) 0x3c000000 else 0x2a000000),
                )
            }
        }
        var toolBounce = 0f
        if (home.tool >= 0) {
            val t = toolProgress(drawingTime)
            toolBounce = Motion.spring(t, TOOL_BOUNCE)
            val gx = toolPosition(home.tool, toolBounce)
            if (t < 1f) {
                postInvalidateOnAnimation()
            }
            draw.box(c, gx - 48, 16f, gx + 48, 112f, 28f, colors.tile)
            draw.box(c, gx - 46, 18f, gx + 46, 110f, 28f, colors.selection)
            draw.edge(
                c,
                gx - 47,
                17f,
                gx + 47,
                111f,
                28f,
                if (colors.dark) Palette.withAlpha(colors.accent, 0x62)
                else 0xe4ffffff.toInt(),
                2.2f,
            )
            if (t > 0f && t < 1f) {
                val s = Motion.peak(t)
                draw.sparkle(c, gx + 46f, 20f, 11f * s, colors.starGold, 15f * t)
            }
        }
        for (i in 0 until 7) {
            val x = toolX(i)
            var name = SYMBOLS[i]
            if (i == 0 && !browser.overview()) {
                name = "arrow-left-bold"
            }
            if (i == 6) {
                when (home.density) {
                    TileLayout.Density.LARGE -> name = "squares-four"
                    TileLayout.Density.MEDIUM -> name = "dots-nine-bold"
                    TileLayout.Density.COMPACT -> name = "grid-four-fill"
                }
            }
            val focusedTool = i == home.tool
            val baseSize = (if (i == 3) 82 else if (i == 0 || i == 6) 65 else 68).toFloat()
            val iconSize = if (focusedTool) baseSize * (1f + .11f * toolBounce) else baseSize
            val iconY = if (focusedTool) 64f - 3.5f * toolBounce else 64f
            draw.glyphs.draw(c, name, x, iconY, iconSize, colors.toolbar[i])
        }
        c.restore()
    }

    private fun game(c: Canvas, index: Int, zoom: Float) {
        val item = browser.items[index]
        val x = x(index)
        val y = y(index)
        val r = tile * .5f * zoom
        val base =
            if (
                home.tool < 0 &&
                    !browser.inTray() &&
                    !home.emptyTrayFocused &&
                    index == browser.cursor
            )
                home.art.litGlass
            else home.art.glass
        draw.icon(c, home.art, item, base, colors, x, y, r)
        if (!item.folder() && home.nowPlaying.isSuspended(item.key)) {
            val badgeSize = minOf(19f, r * .30f)
            val insetX = minOf(12f, r * .19f)
            val insetY = minOf(14f, r * .22f)
            draw.liveBadge(c, x - r + insetX, y - r + insetY, badgeSize, colors)
        }
        if (item.favorite) {
            val heartSize = minOf(19f, r * .30f)
            val insetX = minOf(12f, r * .19f)
            val insetY = minOf(14f, r * .22f)
            draw.heart(c, x + r - insetX, y - r + insetY, heartSize, colors)
        }
    }

    private fun selectionTitle(c: Canvas, item: Entry, baseline: Float) {
        val size = (if (browser.overview()) 40 else if (wide) 49 else 46).toFloat()
        if (cachedTitleItem !== item || cachedTitleSize != size) {
            cachedTitleItem = item
            cachedTitleSize = size
            if (item.rom == null) {
                cachedBadgeWidth = 0f
                val max = logicalWidth - 119f
                val width = draw.measure(item.title, size, draw.bold)
                cachedTitleFitted = if (width > max) size * maxOf(.70f, max / width) else size
                cachedTitleText =
                    if (width > max) {
                        draw.text.textSize = cachedTitleFitted
                        android.text.TextUtils.ellipsize(
                                item.title,
                                draw.text,
                                max,
                                android.text.TextUtils.TruncateAt.END,
                            )
                            .toString()
                    } else item.title
                cachedTitleX = logicalWidth / 2f
            } else {
                val system = requireNotNull(item.system).label
                val badge = draw.measure(system, 27f, draw.heavy) + 32f
                val available = logicalWidth - 118f - badge - 20f
                val rawWidth = draw.measure(item.title, size, draw.bold)
                val titleWidth = minOf(available, rawWidth)
                cachedBadgeWidth = badge
                cachedTitleX = (logicalWidth - titleWidth - badge - 20f) / 2f
                cachedTitleFitted =
                    if (rawWidth > available) size * maxOf(.70f, available / rawWidth) else size
                cachedTitleText =
                    if (rawWidth > available) {
                        draw.text.textSize = cachedTitleFitted
                        android.text.TextUtils.ellipsize(
                                item.title,
                                draw.text,
                                available,
                                android.text.TextUtils.TruncateAt.END,
                            )
                            .toString()
                    } else item.title
            }
        }
        if (item.rom == null) {
            draw.label(
                c,
                cachedTitleText,
                cachedTitleX,
                baseline,
                cachedTitleFitted,
                colors.ink,
                draw.bold,
                CENTER,
            )
            return
        }
        // Use the platform of the file as a cute glossy pastel candy pill.
        val platform = requireNotNull(item.system)
        val system = platform.label
        val pill = draw.systemPillColors(platform.folder, colors.dark)
        val badge = cachedBadgeWidth
        val x = cachedTitleX
        val middle = baseline - size * .36f
        draw.box(c, x, middle - 22, x + badge, middle + 22, 22f, pill[0])
        draw.edge(c, x, middle - 22, x + badge, middle + 22, 22f, pill[1], 1.8f)
        draw.label(
            c,
            system,
            x + badge / 2,
            middle + 10,
            27f,
            pill[2],
            draw.heavy,
            CENTER,
        )
        draw.label(
            c,
            cachedTitleText,
            x + badge + 20,
            baseline,
            cachedTitleFitted,
            colors.ink,
            draw.bold,
            LEFT,
        )
    }

    private fun caption(c: Canvas, item: Entry?) {
        val pager = pager
        if (home.tool >= 0) return
        if (browser.inTray()) {
            val shortcut = browser.highlighted() ?: return
            selectionTitle(c, shortcut, if (browser.overview()) logicalHeight - 165 else titleY)
            return
        }
        val pages = browser.pages()
        val pin = browser.overview() && item != null && !item.folder()
        if (item != null && !item.folder()) {
            selectionTitle(
                c,
                item,
                if (pin) logicalHeight - (if (pages > 1) 182 else 163) else titleY,
            )
        }
        val y = if (browser.overview()) logicalHeight - (if (pin) 150 else 164) else dotsY
        if (pages > 20) {
            var current = browser.cursor / browser.capacity()
            if (pager != null) {
                current = pager.page()
                if (abs(pager.offset()) > logicalWidth / 2) {
                    current = pager.relative(if (pager.offset() < 0) 1 else -1)
                }
            }
            draw.center(
                c,
                (current + 1).toString() + " / " + pages,
                logicalWidth / 2,
                y + 10,
                29f,
                colors.muted,
            )
        } else if (pages > 1) {
            val current = browser.cursor / browser.capacity()
            val dotStep = 26f
            val left = logicalWidth / 2 - (pages - 1) * dotStep / 2
            for (i in 0 until pages) {
                c.drawCircle(
                    left + i * dotStep,
                    y,
                    5f,
                    draw.fill(colors.color(0x50485a71, 0x66afbdcc)),
                )
            }
            val end = left + current * dotStep
            var head = end
            var tail = end
            if (pager != null && pager.offset() != 0f) {
                val step = if (pager.offset() < 0) 1 else -1
                val next = pager.relative(step)
                val t = abs(pager.offset()) / logicalWidth
                val position =
                    if (abs(next - pager.page()) == 1) pager.page() + (next - pager.page()) * t
                    else (if (t < .5f) pager.page() else next).toFloat()
                tail = left + position * dotStep
                head = tail
            } else if (arriving && pageSign != 0 && abs(previousPage - current) == 1) {
                val t = Motion.progress(drawingTime - revealed, 186)
                head -=
                    (current - previousPage) * dotStep * (1 - Motion.smooth(minOf(1f, t * 1.5f)))
                tail -=
                    (current - previousPage) *
                        dotStep *
                        (1 - Motion.smooth(maxOf(0f, (t - .33f) / .67f)))
            }
            draw.jellyPill(
                c,
                minOf(head, tail) - 14f,
                y - 5.5f,
                maxOf(head, tail) + 14f,
                y + 5.5f,
                colors.accent,
                colors.accentGlow,
            )
        }
    }

    private fun toolLabel(index: Int): String {
        if (index == 0 && !browser.overview()) return "Library"
        if (index == 6) return "Grid size: ${home.density.label}"
        return TOOLS[index]
    }

    @Suppress("DEPRECATION")
    fun announceDensity(text: String) {
        announceForAccessibility(text)
    }

    override fun getAccessibilityNodeProvider(): CanvasAccess = access

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        access.hover(event) || super.dispatchHoverEvent(event)

    fun describeFocus() {
        access.changed()
        access.announceSelection()
    }

    private fun describe(out: CanvasAccess) {
        if (home.panels.open()) return
        if (!browser.loaded()) {
            out.add("loading", "Opening library", 0f, 0f, logicalWidth, logicalHeight, null)
            return
        }
        val moving = browser.moving()
        if (!moving) {
            for (i in 0 until TOOLS.size) {
                val index = i
                val left = if (i == 0) logicalWidth / 2 - toolbarHalf else toolX(i) - toolStep / 2
                val right = if (i == TOOLS.lastIndex) logicalWidth / 2 + toolbarHalf else toolX(i) + toolStep / 2
                val name = toolLabel(i)
                val key = if (i == 6) "tool/grid" else "tool/$name"
                val control =
                    out.add(key, name, left, 0f, right, 132f, { home.shortcut(index) })
                        .selected(home.tool == i)
                if (index == 0) control.extra("Menu", home.pages::menu)
            }
        }
        val start = browser.start()
        val end = pageEnd(start, browser.capacity(), browser.items.size)
        val countOnPage = end - start
        if (countOnPage > 0) {
            out.collection(tiles.usedRows(countOnPage), minOf(browser.columns, countOnPage))
        }
        if (end == 0 && !browser.inTray()) {
            out.add(
                "empty",
                browser.title() + ". " + emptyHint(),
                0f,
                150f,
                logicalWidth,
                logicalHeight - 150,
                null,
            )
        }
        val radius = tile * .5f
        for (i in start until end) {
            val index = i
            val local = i - start
            val row = local / browser.columns
            val col = local % browser.columns
            val e = browser.items[i]
            val cx = x(i)
            val cy = y(i)
            if (moving) {
                out.add(
                        "place/" + i,
                        "Move " +
                            requireNotNull(browser.selected()).title +
                            " to position " +
                            (i + 1) +
                            ", " +
                            e.title,
                        cx - radius,
                        cy - radius,
                        cx + radius,
                        cy + radius,
                        { home.pick(index) },
                    )
                    .selected(i == browser.cursor)
                    .cell(row, col)
            } else {
                entry(out, e, false, index, cx, cy, radius, row, col)
            }
        }
        if (browser.pages() > 1) {
            out.pages(home::page)
            if (home.tool < 0 && !browser.inTray() && !home.emptyTrayFocused) {
                val position =
                    ", page " + (start / browser.capacity() + 1) + " of " + browser.pages()
                val y = if (browser.overview()) logicalHeight - 164 else dotsY
                out.add(
                    "previous",
                    "Previous page" + position,
                    0f,
                    y - 36,
                    logicalWidth / 2,
                    y + 36,
                    { home.page(-1) },
                )
                out.add(
                    "next",
                    "Next page" + position,
                    logicalWidth / 2,
                    y - 36,
                    logicalWidth,
                    y + 36,
                    { home.page(1) },
                )
            }
        }
        if (moving) {
            out.add(
                "cancel",
                "Cancel move",
                0f,
                logicalHeight - 126,
                logicalWidth / 2,
                logicalHeight,
                { home.drop(false) },
            )
            out.add(
                "save",
                "Place " + requireNotNull(browser.selected()).title,
                logicalWidth / 2,
                logicalHeight - 126,
                logicalWidth,
                logicalHeight,
                { home.drop(true) },
            )
        } else if (home.tool >= 0) {
            out.add(
                "exitTools",
                "Return to grid",
                0f,
                logicalHeight - 126,
                logicalWidth,
                logicalHeight,
                { home.toolbar(-1) },
            )
        } else if (browser.tray.isEmpty() && browser.selected() != null) {
            out.add(
                    "add",
                    "Shortcut options",
                    logicalWidth / 2 - 68,
                    logicalHeight - 133,
                    logicalWidth / 2 + 68,
                    logicalHeight,
                    home.panels::organize,
                )
                .selected(home.emptyTrayFocused)
        } else {
            for (i in 0 until browser.tray.size) {
                entry(out, browser.tray[i], true, i, tray.x(i), tray.y, tray.step / 2)
            }
        }
    }

    private fun entry(
        out: CanvasAccess,
        item: Entry,
        pin: Boolean,
        index: Int,
        cx: Float,
        cy: Float,
        r: Float,
        row: Int = -1,
        col: Int = -1,
    ) {
        val picked =
            home.tool < 0 &&
                !home.emptyTrayFocused &&
                if (pin) browser.quick == index else !browser.inTray() && browser.cursor == index
        val preview: () -> Unit = {
            if (pin) {
                home.focusTray(index)
            } else {
                browser.go(index)
                home.focusTray(-1)
            }
        }
        val suspended = if (item.folder()) null else home.nowPlaying.findByKey(item.key)
        val label =
            (if (pin) "Tray, " else "") +
                (if (suspended != null) "Suspended, " else "") +
                CanvasAccess.label(item)
        val control =
            out.add(
                    (if (pin) "pin/" else "tile/") + item.key,
                    label,
                    cx - r,
                    cy - r,
                    cx + r,
                    cy + r,
                    {
                        preview()
                        home.launch()
                    },
                )
                .selected(picked)
                .preview(preview)
                .hold(
                    "Options",
                    {
                        preview()
                        home.panels.organize()
                    },
                )
        if (row >= 0 && col >= 0) {
            control.cell(row, col)
        }
        if (!item.folder()) {
            control.extra(
                if (item.rom == null) "App info" else "Game details",
                {
                    preview()
                    home.details()
                },
            )
        }
    }

    private fun footer(c: Canvas) {
        if (home.tool >= 0) {
            draw.center(
                c,
                toolLabel(home.tool),
                logicalWidth / 2,
                logicalHeight - 58,
                44f,
                colors.ink,
            )
            return
        }
        if (browser.inTray()) {
            val fraction =
                if (android.animation.ValueAnimator.areAnimatorsEnabled())
                    Motion.progress(drawingTime - trayStarted, 170)
                else 1f
            tray.render(c, fraction, prevQuick, heldShortcut, home.emptyTrayFocused)
            if (fraction < 1) {
                postInvalidateOnAnimation()
            }
            return
        }
        val cy = logicalHeight - 72
        if (browser.moving()) {
            key(c, logicalWidth / 2 - 118, cy, home.buttons.cancel.name, "Cancel")
            key(c, logicalWidth / 2 + 118, cy, home.buttons.confirm.name, "Place")
        } else {
            tray.render(c, 1f, -1, heldShortcut, home.emptyTrayFocused)
        }
    }

    private fun key(c: Canvas, x: Float, y: Float, key: String, title: String) {
        val color = colors.ink
        draw.text.typeface = draw.regular
        draw.text.setTextSize(30f)
        val l = x - (draw.text.measureText(title) + 55) / 2
        c.drawCircle(
            l + 20,
            y,
            19f,
            draw.fill(colors.color(0xff63718a.toInt(), 0xff435367.toInt())),
        )
        draw.center(c, key, l + 20, y + 9, 25f, WHITE)
        draw.label(c, title, l + 54, y + 10, 30f, color, draw.regular, LEFT)
    }

    private fun indexAt(x: Float, y: Float): Int {
        val start = browser.start()
        val count = browser.items.size - start
        val line = Math.round((y - tiles.y(0, count, panel)) / tiles.step(panel))
        val left = logicalWidth / 2 + tiles.lineStart(line, count)
        val column = Math.round((x - left) / pitch)
        if (column < 0 || column >= browser.columns || line < 0 || line >= browser.rows) return -1
        val index = start + line * browser.columns + column
        if (
            index >= browser.items.size ||
                abs(x - x(index)) > tile * .61f ||
                abs(y - y(index)) > tile * .65f
        )
            return -1
        return index
    }

    private val hold: Runnable = Runnable { longPress() }

    private val edgeTurn: Runnable =
        object : Runnable {
            override fun run() {
                if (!dragging || !browser.moving() || !isAttachedToWindow()) {
                    cancelEdgeTurn()
                    return
                }
                val dir =
                    edgeTurnDirection(
                        dragX,
                        logicalWidth,
                        browser.cursor / browser.capacity(),
                        browser.pages(),
                    )
                if (dir == 0 || dir != edgeDirection) {
                    cancelEdgeTurn()
                    return
                }
                turnDirection = dir
                dragMoved = true
                home.page(dir)
                val target = indexAt(dragX, dragY)
                if (target >= 0 && target != browser.cursor) {
                    browser.go(target)
                    home.changed()
                }
                translateFocus(
                    grabX + touch.dx - this@Grid.x(browser.cursor),
                    grabY + touch.dy - this@Grid.y(browser.cursor),
                )
                val nextDir =
                    edgeTurnDirection(
                        dragX,
                        logicalWidth,
                        browser.cursor / browser.capacity(),
                        browser.pages(),
                    )
                if (nextDir != 0) {
                    edgeDirection = nextDir
                    postDelayed(this, EDGE_TURN_MS)
                } else {
                    edgeDirection = 0
                }
            }
        }

    private fun cancelEdgeTurn() {
        edgeDirection = 0
        removeCallbacks(edgeTurn)
    }

    private fun updateEdgeTurn(x: Float, y: Float) {
        dragX = x
        dragY = y
        val dir =
            edgeTurnDirection(
                x,
                logicalWidth,
                browser.cursor / browser.capacity(),
                browser.pages(),
            )
        if (dir == 0) {
            cancelEdgeTurn()
        } else if (dir != edgeDirection) {
            removeCallbacks(edgeTurn)
            edgeDirection = dir
            postDelayed(edgeTurn, EDGE_TURN_MS)
        }
    }

    override fun onDetachedFromWindow() {
        cancelEdgeTurn()
        removeCallbacks(hold)
        super.onDetachedFromWindow()
    }

    private fun clearPress() {
        if (pressed == null) return
        removeCallbacks(hold)
        pressed = null
        focus.invalidate()
        invalidate()
    }

    private fun finishPreview() {
        if (pager == null) return
        pager = null
        home.art.finishPreview()
    }

    fun cancelGesture() {
        cancelEdgeTurn()
        dragMoved = false
        touch.stop()
        clearPress()
        finishPreview()
        pull.grab()
        pull.position = 0f
        translateFocus(0f, 0f)
        if (dragging) {
            dragging = false
            if (browser.moving()) home.drop(false)
        }
        invalidate()
    }

    private fun longPress() {
        if (home.panels.open() || !isAttachedToWindow() || browser.moving()) return
        val shortcut = heldShortcut
        val index = heldIndex
        clearPress()
        if (shortcut >= 0 && home.tool < 0) {
            home.focusTray(shortcut)
            home.panels.organize()
            return
        }
        if (index < 0) return
        home.tool = -1
        browser.quick = -1
        browser.go(index)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (browser.sortable() && browser.items.size > 1) {
            dragging = true
            dragMoved = false
            cancelEdgeTurn()
            grabX = x(browser.cursor)
            grabY = y(browser.cursor)
            home.arrange()
        } else {
            home.changed()
            home.panels.organize()
        }
    }

    private fun turnPage() {
        val pager =
            pager
                ?: Pager(browser.pages(), browser.cursor / browser.capacity(), logicalWidth).also {
                    pager = it
                }
        pager.dragBy(touch.stepX)
        arriving = false
        if (touch.ended) {
            val target = pager.finish(touch.cancelled, touch.speedX, touch.time)
            val step = target - browser.cursor / browser.capacity()
            if (step != 0) {
                committing = true
                home.page(step)
                committing = false
            }
        }
        invalidate()
    }

    private fun pullMenu() {
        val back =
            browser.inTray() ||
                home.emptyTrayFocused ||
                home.tool >= 0 ||
                browser.moving() ||
                !browser.overview()
        pull.drag(
            touch.stepY,
            if (browser.moving()) 0f else -logicalHeight,
            if (back) logicalHeight else 0f,
        )
        if (touch.ended) {
            val dy = pull.position
            pull.settle(0f, touch.time)
            if (!touch.cancelled && touch.vertical) {
                if (dy > 115) {
                    home.back()
                } else if (dy < -115) {
                    home.pages.menu()
                }
            }
        }
        invalidate()
    }

    private fun reorder(x: Float, y: Float) {
        val index = indexAt(x, y)
        if (!touch.cancelled && index >= 0 && index != browser.cursor) {
            dragMoved = true
            browser.go(index)
            home.changed()
        }
        if (touch.ended) {
            cancelEdgeTurn()
            dragging = false
            translateFocus(0f, 0f)
            val moved = dragMoved
            dragMoved = false
            val stationary = !moved && abs(touch.dx) < 27 && abs(touch.dy) < 27
            home.drop(!touch.cancelled && (index >= 0 || moved) && !stationary)
            if (!touch.cancelled && stationary) {
                home.panels.organize()
            }
        } else {
            updateEdgeTurn(x, y)
            translateFocus(
                grabX + touch.dx - this.x(browser.cursor),
                grabY + touch.dy - this.y(browser.cursor),
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (home.panels.open() || !browser.loaded()) {
            cancelGesture()
            return true
        }
        if (!touch.read(this, event, logicalWidth, logicalHeight)) return true
        val x = event.x * logicalWidth / width
        val y = event.y * logicalHeight / height
        if (touch.down) {
            clearPress()
            caughtPage = pager?.grab() == true
            caughtPull = pull.grab()
            if (caughtPage || caughtPull) return true
            val shortcut = if (home.tool < 0 && !browser.moving()) tray.hit(x, y) else -1
            pressed =
                if (shortcut >= 0) PressedEntry.capture(browser.tray, shortcut)
                else PressedEntry.capture(browser.items, indexAt(x, y))
            if (pressed != null) {
                invalidate()
                if (heldIndex == browser.cursor) {
                    focus.invalidate()
                }
                if (!browser.moving()) postDelayed(hold, TouchDrag.HOLD_MS.toLong())
            }
            return true
        }
        val tapped = pressed
        if (touch.ended || touch.horizontal || touch.vertical) clearPress()
        if (dragging) {
            reorder(x, y)
            return true
        }
        if (touch.horizontal || caughtPage) {
            if (pull.position != 0f) {
                pull.settle(0f, touch.time)
            }
            turnPage()
            return true
        }
        if (touch.vertical || caughtPull) {
            pullMenu()
            return true
        }
        if (!touch.ended || touch.cancelled) return true
        if (y > logicalHeight - 133 || (!browser.moving() && home.tool < 0 && tray.hit(x, y) >= 0)) {
            if (home.tool >= 0) {
                home.toolbar(-1)
            } else if (browser.moving()) {
                if (x < logicalWidth / 2) {
                    home.drop(false)
                } else {
                    home.drop(true)
                }
            } else if (browser.tray.isEmpty()) {
                if (abs(x - logicalWidth / 2) < 68 && browser.selected() != null) {
                    home.panels.organize()
                }
            } else {
                val hit = tray.hit(x, y)
                if (hit >= 0 && hit == tapped?.indexIn(browser.tray)) {
                    home.focusTray(hit)
                    home.launch()
                } else if (browser.inTray()) {
                    home.focusTray(-1)
                }
            }
        } else if (y < 132) {
            if (browser.moving()) {
                home.back()
                return true
            }
            if (abs(x - logicalWidth / 2) <= toolbarHalf) home.shortcut(toolAt(x))
        } else {
            val hit = indexAt(x, y)
            if (hit >= 0 && hit == tapped?.indexIn(browser.items)) {
                home.pick(hit)
            }
        }
        return true
    }

    companion object {
        private const val TOOL_DURATION_MS = 185
        private const val TOOL_BOUNCE = 1.25f
        internal const val EDGE_TURN_MS = 450L

        internal fun edgeZone(width: Float): Float = minOf(width * 0.09f, 150f)

        internal fun edgeTurnDirection(x: Float, width: Float, page: Int, pages: Int): Int {
            if (pages <= 1 || width <= 0f) return 0
            val zone = edgeZone(width)
            return when {
                x < zone && page > 0 -> -1
                x > width - zone && page < pages - 1 -> 1
                else -> 0
            }
        }

        private val SYMBOLS: Array<String> =
            arrayOf(
                "gear-six-fill",
                "heart-fill",
                "clock-counter-clockwise-bold",
                "game-controller-fill",
                "magnifying-glass-bold",
                "squares-four-fill",
                "dots-nine-bold",
            )
        private val TOOLS: Array<String> =
            arrayOf(
                "Settings",
                "Favorites",
                "Recently played",
                "All games",
                "Search",
                "Apps",
                "Grid size",
            )
    }
}
