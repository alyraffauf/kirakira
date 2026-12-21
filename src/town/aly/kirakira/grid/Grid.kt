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
    private val toolFocus: BarFocus
    private val toolStep = panel.toolStep
    private val toolbarHalf = panel.toolbarHalf
    private val access: CanvasAccess
    private val colors: Palette
    private val browser: Browser
    private val draw: Studio
    private val logicalWidth = panel.width
    private val logicalHeight = panel.height
    private val emptyButton =
        RectF(logicalWidth / 2 - 238, logicalHeight / 2 - 54, logicalWidth / 2 + 238, logicalHeight / 2 + 54)
    private var pressedEmpty: Browser.EmptyLibrary? = null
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
    private val headerView: View
    private val footerView: View
    private val focus: View
    private val quickJumpView: View
    private var barsReady = false
    private var oldStart = -1
    private var oldTab = ""
    private var prevQuick = -1
    private var oldQuick = -1
    private var trayStarted = 0L
    private var prevTool = -1
    private var toolStarted = 0L
    private var previewAnchor = -1
    private var previewNeighbor = -1
    private val boxHeightCache = HashMap<Int, Float>(16)
    private var cachedTitleItem: Entry? = null
    private var cachedTitleSize = 0f
    private var cachedTitleText = ""
    private var cachedTitleFitted = 0f
    private var cachedBadgeWidth = 0f
    private var cachedTitleX = 0f
    private var quickJumpIndex: QuickJumpIndex? = null
    private var quickJumpBucket = -1
    private val quickJumpBar = Bloom(home.palette, 78f)
    private val moveFooterBar = Bloom(home.palette, 84f)
    private val hideQuickJump = Runnable {
        if (quickJumpIndex == null) return@Runnable
        headerView.visibility = VISIBLE
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            quickJumpView.animate().cancel()
            quickJumpView
                .animate()
                .alpha(0f)
                .setDuration(QUICK_JUMP_FADE_MS.toLong())
                .withLayer()
                .withEndAction { clearQuickJump() }
                .start()
        } else {
            clearQuickJump()
        }
    }
    private var focusTight = false
    private val tightenFocus = Runnable {
        if (focusTight && width > 0 && height > 0) {
            // Return settled tiles to the cached page in the same frame we shrink the child.
            if (selection.finishDepartures()) {
                invalidateGridOnly()
                focus.invalidate()
            }
            layoutFocus(true)
        }
    }

    init {
        colors = home.palette
        this.browser = home.browser
        draw = Studio(context)
        tray =
            QuickTray(
                home.browser,
                home.art,
                home.nowPlaying,
                draw,
                logicalWidth,
                logicalHeight,
                colors,
                glass = toolbar,
                empty = moveFooterBar,
            )
        toolFocus = BarFocus(draw, colors, logicalWidth / 2, PanelLayout.BAR_INSET, toolStep)
        selection = TileFocus(draw, colors)
        setWillNotDraw(false)
        headerView =
            object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    if (!browser.loaded()) return
                    if (
                        this@Grid.width.toFloat() != logicalWidth ||
                            this@Grid.height.toFloat() != logicalHeight
                    ) {
                        canvas.scale(
                            this@Grid.width / logicalWidth,
                            this@Grid.height / logicalHeight,
                        )
                    }
                    header(canvas, this)
                }
            }
        headerView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        addView(headerView)
        footerView =
            object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    if (!browser.loaded()) return
                    canvas.translate(0f, (-top).toFloat())
                    if (
                        this@Grid.width.toFloat() != logicalWidth ||
                            this@Grid.height.toFloat() != logicalHeight
                    ) {
                        canvas.scale(
                            this@Grid.width / logicalWidth,
                            this@Grid.height / logicalHeight,
                        )
                    }
                    footer(canvas, this)
                }
            }
        footerView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        addView(footerView)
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
        quickJumpView =
            object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    if (quickJumpIndex == null) return
                    if (
                        this@Grid.width.toFloat() != logicalWidth ||
                            this@Grid.height.toFloat() != logicalHeight
                    ) {
                        canvas.scale(
                            this@Grid.width / logicalWidth,
                            this@Grid.height / logicalHeight,
                        )
                    }
                    drawQuickJumpHud(canvas)
                }
            }
        quickJumpView.visibility = GONE
        quickJumpView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        addView(quickJumpView)
        barsReady = true
        access = CanvasAccess(this, logicalWidth, logicalHeight, ::describe)
        setDefaultFocusHighlightEnabled(false)
        setFocusable(true)
        setFocusableInTouchMode(true)
    }

    override fun invalidate() {
        super.invalidate()
        if (barsReady) {
            headerView.invalidate()
            footerView.invalidate()
        }
    }

    private fun invalidateGridOnly() {
        super.invalidate()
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
        tray.closest(if (browser.empty()) logicalWidth / 2 else x(browser.cursor))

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
        headerView.postInvalidateOnAnimation()
        footerView.postInvalidateOnAnimation()
    }

    fun selected() {
        if (!committing && !(dragging && browser.moving())) cancelGesture()
        val oldTiles = tiles
        tiles = browser.layout
        val folder = oldTab != browser.tab
        val layoutChanged = oldTiles !== tiles
        if (layoutChanged) boxHeightCache.clear()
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
        val selectedItem = browser.selected()
        val selectedHeight =
            if (selectedItem != null) itemHeight(selectedItem, itemAspect(selectedItem)) else tile
        selection.move(index, x, y, now, jump, !committing && !dragging, selectedHeight)
        val initial = oldStart < 0
        oldStart = browser.start()
        oldTab = browser.tab
        if (folder || initial) {
            clearQuickJump()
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

    private fun barProgress(started: Long, target: View): Float {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return 1f
        val progress = Motion.progress(target.drawingTime - started, 170)
        if (progress < 1f) target.postInvalidateOnAnimation()
        return progress
    }

    fun toolbarMoved(from: Int, to: Int) {
        if (from == to) return
        if (!committing) cancelGesture()
        prevTool = from
        toolStarted = SystemClock.uptimeMillis()
        headerView.invalidate()
    }

    override fun onDraw(c: Canvas) {
        // dispatchDraw uses this same canvas. Child views apply the panel scale themselves.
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
            val anchor = pager.page()
            val next = pager.relative(step)
            if (anchor != previewAnchor || next != previewNeighbor) {
                previewAnchor = anchor
                previewNeighbor = next
                home.art.previewPage(browser, anchor, next)
            }
            page(c, anchor * browser.capacity(), dx)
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
        if (item == null && !browser.inTray() && !home.panels.open()) {
            drawEmpty(c)
        }
        caption(c, item)
        if (dy != 0f) {
            c.restore()
        }
    }

    internal fun showQuickJump(index: QuickJumpIndex, bucket: Int) {
        quickJumpIndex = index
        quickJumpBucket = bucket
        removeCallbacks(hideQuickJump)
        quickJumpView.animate().cancel()
        quickJumpView.alpha = 1f
        quickJumpView.visibility = VISIBLE
        quickJumpView.invalidate()
        headerView.visibility = INVISIBLE
        postDelayed(hideQuickJump, QUICK_JUMP_SHOW_MS)
    }

    internal fun clearQuickJump() {
        removeCallbacks(hideQuickJump)
        quickJumpView.animate().cancel()
        if (quickJumpIndex != null || quickJumpBucket >= 0 || quickJumpView.visibility != GONE) {
            quickJumpIndex = null
            quickJumpBucket = -1
            quickJumpView.alpha = 1f
            quickJumpView.visibility = GONE
            headerView.visibility = VISIBLE
        }
    }

    private fun quickJumpBarWidth(): Float = minOf(logicalWidth - 72f, maxOf(2 * toolbarHalf, 1140f))

    private fun quickJumpBucketAt(x: Float, y: Float): Int {
        if (quickJumpIndex == null) return -1
        val cy = QUICK_JUMP_Y
        if (abs(y - cy) > 46f) return -1
        val barW = quickJumpBarWidth()
        val left = (logicalWidth - barW) * .5f + 22f
        val usableW = barW - 44f
        if (x < left - 16f || x > left + usableW + 16f) return -1
        val ratio = ((x - left) / usableW).coerceIn(0f, 0.9999f)
        return (ratio * QuickJump.BUCKETS.size).toInt().coerceIn(0, QuickJump.BUCKETS.lastIndex)
    }

    private fun drawQuickJumpHud(c: Canvas) {
        val index = quickJumpIndex ?: return
        val bucket = quickJumpBucket
        if (bucket !in QuickJump.BUCKETS.indices) return
        val barW = quickJumpBarWidth()
        val barY = QUICK_JUMP_Y
        quickJumpBar.draw(c, logicalWidth * .5f, barY, barW)
        val innerLeft = (logicalWidth - barW) * .5f + 22f
        val step = (barW - 44f) / QuickJump.BUCKETS.size
        var activeX = logicalWidth * .5f
        for (i in QuickJump.BUCKETS.indices) {
            val cx = innerLeft + (i + .5f) * step
            val isSelected = i == bucket
            val populated = index.hasBucket(i)
            if (isSelected) {
                activeX = cx
                val pillHalfW = maxOf(19f, step * .54f)
                draw.jellyPill(
                    c,
                    cx - pillHalfW,
                    barY - 22f,
                    cx + pillHalfW,
                    barY + 22f,
                    colors.accent,
                    colors.accentGlow,
                )
            }
            val textColor =
                when {
                    isSelected -> WHITE
                    populated -> colors.ink
                    else -> Palette.withAlpha(colors.muted, 96)
                }
            draw.label(
                c,
                QuickJump.BUCKETS[i],
                cx,
                barY + 9f,
                if (isSelected) 27f else 22f,
                textColor,
                if (isSelected) draw.heavy else draw.bold,
                CENTER,
            )
        }
        val count = index.countForBucket(bucket)
        val badgeText =
            "${QuickJump.BUCKETS[bucket]}  ·  $count " + if (count == 1) "title" else "titles"
        val badgeW = draw.measure(badgeText, 23f, draw.bold) + 38f
        val badgeY = barY + 57f
        val badgeX = activeX.coerceIn(badgeW * .5f + 24f, logicalWidth - badgeW * .5f - 24f)
        draw.box(
            c,
            badgeX - badgeW * .5f,
            badgeY - 19f,
            badgeX + badgeW * .5f,
            badgeY + 19f,
            19f,
            colors.color(0xecf7fbff.toInt(), 0xe8151a24.toInt()),
        )
        draw.edge(
            c,
            badgeX - badgeW * .5f,
            badgeY - 19f,
            badgeX + badgeW * .5f,
            badgeY + 19f,
            19f,
            Palette.withAlpha(colors.accent, 140),
            1.8f,
        )
        draw.label(c, badgeText, badgeX, badgeY + 8f, 23f, colors.ink, draw.bold, CENTER)
    }

    private fun drawEmpty(c: Canvas) {
        val state = home.emptyLibrary()
        val x = emptyButton.centerX()
        val y = emptyButton.centerY()
        if (state?.hint == null) {
            draw.fit(
                c,
                state?.label ?: emptyHint(),
                x,
                logicalHeight * .44f,
                36f,
                logicalWidth - 140f,
                colors.ink,
                CENTER,
            )
            return
        }
        draw.fit(c, state.hint, x, y - 108, 36f, logicalWidth - 120, colors.ink, CENTER)
        val focused = home.tool < 0 && !home.statusFocused
        val pressing = pressedEmpty != null
        c.save()
        if (pressing) {
            c.scale(0.97f, 0.97f, x, y)
        }
        val fillTint =
            when {
                pressing -> colors.buttonPress
                focused -> colors.selection
                else -> colors.panel
            }
        c.drawRoundRect(emptyButton, 54f, 54f, draw.fill(fillTint))
        if (focused || pressing) {
            c.drawRoundRect(emptyButton, 54f, 54f, draw.stroke(colors.accent, 4f))
            key(c, x, y, PromptButton.CONFIRM, state.label)
        } else {
            c.drawRoundRect(emptyButton, 54f, 54f, draw.stroke(colors.hairline, 2f))
            draw.center(c, state.label, x, y + 10, 30f, colors.ink)
        }
        c.restore()
    }

    private fun activateEmpty(state: Browser.EmptyLibrary) {
        if (state != home.emptyLibrary() || state == Browser.EmptyLibrary.SCANNING) return
        if (home.tool >= 0) home.toolbar(-1)
        home.launch()
    }

    private fun emptyHint(): String {
        val yToken = home.buttonStyle.token(PromptButton.Y, home.buttons).text
        val confirmToken = home.buttonStyle.token(PromptButton.CONFIRM, home.buttons).text
        return when (browser.tab) {
            Browser.FAVORITES -> "Hold a game or app, or press $yToken → Add to favorites"
            Browser.APPS -> "No apps available"
            Browser.RECENT -> "Games you open will appear here"
            Browser.SEARCH -> "No matching games  ·  Press $confirmToken to change filters"
            else -> "Press $yToken on a game or app to add it here"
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
            if (focused && (i == browser.cursor || selection.departing(i) != null)) continue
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
        val margin = tile * 1.16f + if (arriving) 152 else 0
        var leftX = if (tight) selection.toX else minOf(selection.fromX, selection.toX)
        var rightX = if (tight) selection.toX else maxOf(selection.fromX, selection.toX)
        var topY = if (tight) selection.toY else minOf(selection.fromY, selection.toY)
        var bottomY = if (tight) selection.toY else maxOf(selection.fromY, selection.toY)
        selection.forEachDeparture { tileMotion ->
            val depart = tileMotion.index
            if (depart !in browser.items.indices) return@forEachDeparture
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
        val w = (r - l).coerceAtLeast(0)
        val h = (b - t).coerceAtLeast(0)
        val sy = h / logicalHeight
        headerView.layout(0, 0, w, kotlin.math.ceil((HEADER_STRIP_HEIGHT * sy).toDouble()).toInt().coerceIn(0, h))
        val footerTop = kotlin.math.floor(((logicalHeight - FOOTER_STRIP_HEIGHT) * sy).toDouble()).toInt().coerceIn(0, h)
        footerView.layout(0, footerTop, w, h)
        quickJumpView.layout(
            0,
            0,
            w,
            kotlin.math.ceil(((QUICK_JUMP_Y + 96f) * sy).toDouble()).toInt().coerceIn(0, h),
        )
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
        selection.forEachDeparture { tileMotion ->
            val depart = tileMotion.index
            if (depart !in browser.items.indices) return@forEachDeparture
            if (arriving) {
                c.save()
                enter(c, x(depart), y(depart))
            }
            selection.settle(c, tile, elapsed, tileMotion) { game(c, depart, it) }
            if (arriving) c.restore()
        }
        c.save()
        if (arriving && !dragging) enter(c, selection.toX, selection.toY)
        val current = browser.selected()
        val selAspect = if (current != null) itemAspect(current) else 1f
        val selH = if (current != null) itemHeight(current, selAspect) else tile
        val selW = selH * selAspect
        selection.selected(
            c,
            tile,
            elapsed,
            home.art.halo,
            press,
            browser.moving(),
            selW,
            selH,
        ) {
            game(c, browser.cursor, it)
        }
        c.restore()
        if (!focusTight && !arriving && selection.finishedHop(elapsed)) {
            focusTight = true
            post(tightenFocus)
        }
        if (elapsed < TileMotion.DURATION || arriving) focus.postInvalidateOnAnimation()
    }

    private fun toolX(i: Int) = toolFocus.x(i, SYMBOLS.size)

    internal fun statusOrigin(): Float = when {
        home.tool >= 0 -> toolX(home.tool) / logicalWidth
        browser.inTray() -> tray.x(browser.quick) / logicalWidth
        else -> .5f
    }

    fun nearestTool(): Int = if (browser.empty()) 0 else toolAt(x(browser.cursor))

    private fun toolAt(x: Float): Int {
        for (i in 0 until 6) {
            if (x < (toolX(i) + toolX(i + 1)) * .5f) return i
        }
        return 6
    }

    private fun header(c: Canvas, target: View) {
        if (browser.moving()) {
            toolbar.draw(c, logicalWidth / 2, PanelLayout.BAR_INSET, 280f)
            draw.center(c, "Move", logicalWidth / 2, PanelLayout.BAR_INSET + 16, 46f, colors.ink)
            return
        }
        toolbar.draw(c, logicalWidth / 2, PanelLayout.BAR_INSET, 2 * toolbarHalf)
        val y = PanelLayout.BAR_INSET
        for (i in SYMBOLS.indices) {
            val x = toolX(i)
            if (i == 0 || i == 6) {
                val edge = if (i == 0) (x + toolX(1)) * .5f else (x + toolX(5)) * .5f
                c.drawRect(edge - 1, y - 29f, edge + 1, y + 29f, draw.fill(colors.hairline))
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
                    y + 41f,
                    x + 21f,
                    y + 49f,
                    tint,
                    (tint and 0x00ffffff) or (if (colors.dark) 0x3c000000 else 0x2a000000),
                )
            }
        }
        val progress = if (home.tool >= 0) barProgress(toolStarted, target) else 1f
        val focusedTool = if (home.statusFocused) -1 else home.tool
        toolFocus.render(c, toolbarHalf, SYMBOLS.size, focusedTool, prevTool, progress) { i, x, cy, scale ->
            var name = SYMBOLS[i]
            if (i == 0 && !browser.overview()) {
                name = "arrow-left-bold"
            }
            val baseSize = if (i == 3) 82f else if (i == 0 || i == 6) 65f else 68f
            draw.glyph(c, name, x, cy, baseSize * scale, colors.toolbar[i])
        }
        if (focusedTool in TOOLS.indices) {
            val tipText = toolLabel(home.tool)
            val tipW = draw.measure(tipText, 25f, draw.bold) + 38f
            val tipY = y + 66f
            val tipX =
                toolX(home.tool).coerceIn(
                    logicalWidth * .5f - toolbarHalf + tipW * .5f,
                    logicalWidth * .5f + toolbarHalf - tipW * .5f,
                )
            draw.box(
                c,
                tipX - tipW * .5f,
                tipY - 19f,
                tipX + tipW * .5f,
                tipY + 19f,
                19f,
                colors.color(0xf0f7fbff.toInt(), 0xec151a24.toInt()),
            )
            draw.edge(
                c,
                tipX - tipW * .5f,
                tipY - 19f,
                tipX + tipW * .5f,
                tipY + 19f,
                19f,
                Palette.withAlpha(colors.toolbar[home.tool], 150),
                1.8f,
            )
            draw.label(c, tipText, tipX, tipY + 8.5f, 25f, colors.ink, draw.bold, CENTER)
        }
    }

    private fun itemAspect(item: Entry): Float =
        if (item.rom != null) home.art.gameBoxAspect(item) else 1f

    private fun itemHeight(item: Entry, aspect: Float): Float {
        if (item.rom == null) return tile
        val key = aspect.toRawBits()
        boxHeightCache[key]?.let { return it }
        val computed = tiles.boxHeight(panel, aspect)
        if (boxHeightCache.size < 64) boxHeightCache[key] = computed
        return computed
    }

    private fun game(c: Canvas, index: Int, zoom: Float) {
        val item = browser.itemAt(index)
        val x = x(index)
        val y = y(index)
        val active =
            home.tool < 0 &&
                !browser.inTray() &&
                !home.emptyTrayFocused &&
                index == browser.cursor
        if (item.rom != null) {
            val box = home.art.gameBox(item)
            val aspect = box?.outerAspect ?: TileLayout.clampBoxAspect(item.system?.boxAspect ?: 1f)
            val boxH = itemHeight(item, aspect) * zoom
            val boxW = boxH * aspect
            val rx = boxW * .5f
            val ry = boxH * .5f
            val minR = minOf(rx, ry)
            draw.gameIcon(c, box, colors, x, y, boxW, boxH, active)
            if (home.nowPlaying.isSuspended(item.key)) {
                val badgeSize = minOf(19f, minR * .32f)
                val insetX = minOf(10f, minR * .15f)
                val insetY = minOf(11f, minR * .16f)
                draw.liveBadge(c, x - rx + insetX, y - ry + insetY, badgeSize, colors)
            }
            if (item.favorite) {
                val heartSize = minOf(19f, minR * .32f)
                val insetX = minOf(10f, minR * .15f)
                val insetY = minOf(11f, minR * .16f)
                draw.heart(c, x + rx - insetX, y - ry + insetY, heartSize, colors)
            }
            return
        }
        val r = tile * .5f * zoom
        val base = if (active) home.art.litGlass else home.art.glass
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
                        draw.ellipsize(item.title, cachedTitleFitted, max)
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
                        draw.ellipsize(item.title, cachedTitleFitted, available)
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
        if (home.emptyTrayFocused && !browser.hasShortcuts()) {
            val yToken = home.buttonStyle.token(PromptButton.Y, home.buttons).text
            draw.fit(
                c,
                "Shortcut options  ·  Pin with $yToken",
                logicalWidth / 2,
                if (browser.overview()) logicalHeight - 165 else titleY,
                34f,
                logicalWidth - 140f,
                colors.muted,
                CENTER,
            )
            return
        }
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
                        .selected(!home.statusFocused && home.tool == i)
                if (index == 0) {
                    control.extra("Menu", home.pages::menu)
                    control.extra("Quick controls", home.panels::quickControls)
                }
            }
        }
        val start = browser.start()
        val end = pageEnd(start, browser.capacity(), browser.items.size)
        val countOnPage = end - start
        if (countOnPage > 0) {
            out.collection(tiles.usedRows(countOnPage), minOf(browser.columns, countOnPage))
        }
        if (end == 0 && !browser.inTray()) {
            val state = home.emptyLibrary()
            if (state?.hint == null) {
                out.add(
                    "empty",
                    browser.title() + ". " + (state?.label ?: emptyHint()),
                    0f, 150f, logicalWidth, logicalHeight - 150, null,
                )
            } else {
                out.add(
                    "empty/hint", state.hint,
                    60f, emptyButton.top - 120, logicalWidth - 60, emptyButton.top - 24, null,
                )
                out.add(
                    "empty/${state.name}", state.label,
                    emptyButton.left, emptyButton.top, emptyButton.right, emptyButton.bottom,
                    { activateEmpty(state) },
                ).selected(home.tool < 0 && !home.statusFocused)
            }
        }
        for (i in start until end) {
            val index = i
            val local = i - start
            val row = local / browser.columns
            val col = local % browser.columns
            val e = browser.itemAt(i)
            val cx = x(i)
            val cy = y(i)
            val aspect = itemAspect(e)
            val ry = itemHeight(e, aspect) * .5f
            val rx = ry * aspect
            if (moving) {
                out.add(
                        "place/" + i,
                        "Move " +
                            requireNotNull(browser.selected()).title +
                            " to position " +
                            (i + 1) +
                            ", " +
                            e.title,
                        cx - rx,
                        cy - ry,
                        cx + rx,
                        cy + ry,
                        { home.pick(index) },
                    )
                    .selected(i == browser.cursor)
                    .cell(row, col)
            } else {
                entry(out, e, false, index, cx, cy, rx, ry, row, col)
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
        } else if (!browser.hasShortcuts() && browser.selected() != null) {
            out.add(
                    "add",
                    "Shortcut options",
                    logicalWidth / 2 - 68,
                    logicalHeight - 133,
                    logicalWidth / 2 + 68,
                    logicalHeight,
                    home.panels::organize,
                )
                .selected(!home.statusFocused && home.emptyTrayFocused)
        } else {
            for (i in 0 until browser.tray.size) {
                entry(out, browser.shortcutAt(i), true, i, tray.x(i), tray.y, tray.step / 2)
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
        rx: Float,
        ry: Float = rx,
        row: Int = -1,
        col: Int = -1,
    ) {
        val picked =
            !home.statusFocused && home.tool < 0 &&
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
                    cx - rx,
                    cy - ry,
                    cx + rx,
                    cy + ry,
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

    private fun footer(c: Canvas, target: View) {
        if (home.statusFocused) {
            tray.render(c, 1f, -1, home.art.glass)
            return
        }
        if (browser.inTray()) {
            tray.render(c, barProgress(trayStarted, target), prevQuick, heldShortcut, home.emptyTrayFocused)
            return
        }
        if (browser.moving()) {
            val cy = logicalHeight - 72f
            moveFooterBar.draw(c, logicalWidth / 2, cy, 488f)
            c.drawRect(
                logicalWidth / 2 - 1f,
                cy - 22f,
                logicalWidth / 2 + 1f,
                cy + 22f,
                draw.fill(colors.hairline),
            )
            key(c, logicalWidth / 2 - 122f, cy, PromptButton.CANCEL, "Cancel")
            key(c, logicalWidth / 2 + 122f, cy, PromptButton.CONFIRM, "Place")
            return
        }
        tray.render(c, 1f, -1, heldShortcut, home.emptyTrayFocused)
    }

    private fun key(c: Canvas, x: Float, y: Float, button: PromptButton, title: String) {
        val token = home.buttonStyle.token(button, home.buttons)
        val radius = 19f
        val capW = PromptBarRenderer.measureCapWidth(draw, token, radius)
        val total = capW + 16f + draw.measure(title, 30f, draw.bold)
        val left = x - total * .5f
        PromptBarRenderer.drawCap(c, draw, colors, token, left + capW * .5f, y, radius, home.buttonStyle)
        draw.label(c, title, left + capW + 16f, y + 10, 30f, colors.ink, draw.bold, LEFT)
    }

    private fun indexAt(x: Float, y: Float): Int {
        val start = browser.start()
        val count = browser.items.size - start
        val line = Math.round((y - tiles.y(0, count, panel)) / tiles.step(panel))
        val left = logicalWidth / 2 + tiles.lineStart(line, count)
        val column = Math.round((x - left) / pitch)
        if (column < 0 || column >= browser.columns || line < 0 || line >= browser.rows) return -1
        val index = start + line * browser.columns + column
        if (index >= browser.items.size) return -1
        val item = browser.itemAt(index)
        val aspect = itemAspect(item)
        val boxH = itemHeight(item, aspect)
        val boxW = boxH * aspect
        if (
            abs(x - x(index)) > maxOf(tile * .61f, boxW * .58f) ||
                abs(y - y(index)) > maxOf(tile * .65f, boxH * .60f)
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
        clearQuickJump()
        cancelEdgeTurn()
        removeCallbacks(hold)
        super.onDetachedFromWindow()
    }

    private fun clearPress() {
        val hadEmpty = pressedEmpty != null
        pressedEmpty = null
        if (pressed == null) {
            if (hadEmpty) invalidate()
            return
        }
        removeCallbacks(hold)
        pressed = null
        focus.invalidate()
        invalidate()
    }

    private fun finishPreview() {
        previewAnchor = -1
        previewNeighbor = -1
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
        pull.snapTo(0f)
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
            home.soundscape.longPress(this)
            home.focusTray(shortcut)
            home.panels.organize()
            return
        }
        if (index < 0) return
        home.tool = -1
        browser.focusTray(-1)
        browser.go(index)
        home.soundscape.longPress(this)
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
            } else if (!touch.cancelled && browser.pages() <= 1 && abs(touch.dx) > 72f) {
                home.soundscape.bump(this)
            }
        }
        invalidateGridOnly()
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
        invalidateGridOnly()
    }

    private fun reorder(x: Float, y: Float) {
        val index = indexAt(x, y)
        if (!touch.cancelled && index >= 0 && index != browser.cursor) {
            home.soundscape.focus(index - browser.cursor, this)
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
            home.clearStatusFocus()
            clearPress()
            val hudBucket = quickJumpBucketAt(x, y)
            if (hudBucket >= 0) {
                home.quickJumpToBucket(hudBucket)
                return true
            }
            caughtPage = pager?.grab() == true
            caughtPull = pull.grab()
            if (caughtPage || caughtPull) return true
            if (emptyButton.contains(x, y)) {
                pressedEmpty = home.emptyLibrary()
                if (pressedEmpty != null) invalidate()
            }
            val shortcut = if (home.tool < 0 && !browser.moving()) tray.hit(x, y) else -1
            pressed =
                if (shortcut >= 0) PressedEntry.capture(browser.tray, shortcut)
                else PressedEntry.capture(browser.items, indexAt(x, y))
            if (pressed != null) {
                invalidate()
                if (heldIndex == browser.cursor) {
                    focus.invalidate()
                }
                if (!browser.moving()) postDelayed(hold, TouchDrag.holdTimeout)
            }
            return true
        }
        val tapped = pressed
        val tappedEmpty = pressedEmpty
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
            } else if (!browser.hasShortcuts()) {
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
        } else if (tappedEmpty != null && emptyButton.contains(x, y)) {
            activateEmpty(tappedEmpty)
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
        internal const val EDGE_TURN_MS = 450L
        private const val QUICK_JUMP_SHOW_MS = 1400L
        private const val QUICK_JUMP_FADE_MS = 220
        private const val QUICK_JUMP_Y = 68f
        private const val HEADER_STRIP_HEIGHT = 176f
        private const val FOOTER_STRIP_HEIGHT = 160f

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
                "arrows-out-simple-bold",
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
