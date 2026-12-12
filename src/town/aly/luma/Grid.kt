package town.aly.luma

import android.content.Context
import android.graphics.*
import android.graphics.Paint.Align.*
import android.os.SystemClock
import android.view.*
import kotlin.math.abs
import town.aly.luma.Studio.Companion.MINT
import town.aly.luma.Studio.Companion.WHITE

class Grid(context: Context, private val home: Home, private val wide: Boolean) :
    android.widget.FrameLayout(context) {
    private val tray: QuickTray
    private val access: CanvasAccess
    private val colors: Palette
    private val browser: Browser
    private val draw: Studio
    internal val panel = PanelLayout.forWindow(context, wide)
    private val logicalWidth = panel.width
    private val logicalHeight = panel.height
    private val titleY = logicalHeight - if (wide) 218f else 258f
    private val dotsY = titleY + if (wide) 42f else 50f
    private var pitch = 0f
    private var row = 0f
    private var tile = 0f
    private var firstY = 0f
    private var heldIndex = -1
    private var dragging = false
    private var fromX = 0f
    private var fromY = 0f
    private var toX = 0f
    private var toY = 0f
    private var started = 0L
    private var revealed = 0L
    private var sourceX = 0f
    private var sourceY = 0f
    private var pageSign = 0
    var turnDirection = 0
    private var previousPage = 0
    private val lightTransform = Matrix()
    private val light =
        LinearGradient(
            -.65f,
            -.22f,
            .65f,
            .42f,
            intArrayOf(0x00ffffff, 0x1cffffff, 0x76ffffff, 0x22ffffff, 0x00ffffff),
            floatArrayOf(0f, .28f, .50f, .74f, 1f),
            Shader.TileMode.CLAMP,
        )
    private val gleam = Paint(Paint.ANTI_ALIAS_FLAG)
    private var arriving = false
    private val shineBox = RectF()
    private val touch = TouchDrag()
    private val pull = Slide(0f)
    private var pager: Pager? = null
    private var caught = false
    private var committing = false
    private var preview = -1
    private var grabX = 0f
    private var grabY = 0f
    private val corners = Path()
    private val focus: View
    private var oldStart = -1
    private var oldTab = ""
    private var prevCursor = -1
    private var prevQuick = -1
    private var oldQuick = -1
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
            layoutFocus(true)
        }
    }

    init {
        colors = home.palette
        this.browser = home.browser
        draw = Studio(context)
        tray = QuickTray(home, draw, logicalWidth, logicalHeight)
        gleam.shader = light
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

    fun nearestShortcut(): Int =
        tray.closest(if (browser.items.isEmpty()) logicalWidth / 2 else x(browser.cursor))

    fun navColumns(): Int = browser.columns

    private fun geometry() {
        if (home.dense) {
            pitch = if (wide) 197f else 196f
            row = if (wide) 173f else 177f
            tile = if (wide) 130f else 137f
            firstY = if (wide) 218f else 221f
            if (browser.overview()) {
                firstY += 43f
            }
        } else if (browser.overview()) {
            pitch = if (wide) 340f else 287f
            row = if (wide) 354f else 300f
            tile = if (wide) 264f else 224f
            firstY = if (wide) 327f else 304f
        } else {
            pitch = if (wide) 247f else 236f
            row = if (wide) 216f else 239f
            tile = if (wide) 168f else 181f
            firstY = if (wide) 233f else 267f
        }
        val gap = panel.rowGap(browser.rows)
        firstY += gap
        row += gap
    }

    private fun firstY(start: Int): Float {
        if (!browser.overview()) return firstY
        val used = (browser.items.size - start + browser.columns - 1) / browser.columns
        return firstY + maxOf(0, browser.rows - used) * row / 2
    }

    private fun lineStart(start: Int, line: Int): Float {
        val columns = browser.columns
        val count =
            if (browser.overview()) minOf(columns, browser.items.size - start - line * columns)
            else columns
        return logicalWidth / 2 - (count - 1) * pitch / 2
    }

    private fun x(index: Int): Float {
        val local = index % browser.capacity()
        return lineStart(index - local, local / browser.columns) + local % browser.columns * pitch
    }

    private fun y(index: Int): Float {
        val local = index % browser.capacity()
        return firstY(index - local) + local / browser.columns * row
    }

    fun assetsReady() {
        postInvalidateOnAnimation()
        focus.postInvalidateOnAnimation()
    }

    fun selected() {
        if (!committing && !dragging) {
            pager = null
            pull.grab()
            pull.position = 0f
            translateFocus(0f, 0f)
        }
        val oldTile = tile
        geometry()
        val folder = oldTab != browser.tab
        val jump = oldStart != browser.start() || folder || oldTile != tile
        val now = SystemClock.uptimeMillis()
        val x = x(browser.cursor)
        val y = y(browser.cursor)
        if (jump) {
            previousPage = if (oldStart < 0) 0 else oldStart / browser.capacity()
            pageSign =
                if (turnDirection != 0) turnDirection
                else if (folder || oldTile != tile) 0
                else Integer.compare(browser.start(), oldStart)
            sourceX = if (oldStart < 0) logicalWidth / 2 else if (browser.overview()) x else toX
            sourceY = if (oldStart < 0) logicalHeight / 2 else if (browser.overview()) y else toY
            revealed = now
            arriving = !committing && android.animation.ValueAnimator.areAnimatorsEnabled()
        }
        turnDirection = 0
        // Begin the next hop where the cursor actually was, even during a fast reversal.
        val fraction = Motion.spring(Motion.progress(now - started, 198), 1.08f)
        val samePageMove =
            !jump && !committing && !dragging && !browser.inTray() && home.tool < 0
        prevCursor = if (samePageMove && oldCursor != browser.cursor) oldCursor else -1
        oldCursor = browser.cursor
        prevQuick = if (browser.inTray() && oldQuick >= 0 && oldQuick != browser.quick) oldQuick else -1
        oldQuick = browser.quick
        fromX = if (jump) x else fromX + (toX - fromX) * fraction
        fromY = if (jump) y else fromY + (toY - fromY) * fraction
        toX = x
        toY = y
        started = if (committing || dragging) now - 600 else now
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

    private var oldCursor = -1

    fun toolbarMoved(from: Int, to: Int) {
        if (to < 0) {
            toolFromX = -1f
            return
        }
        val now = SystemClock.uptimeMillis()
        if (from >= 0 && from != to) {
            val prevX = toolX(from)
            val current =
                if (toolFromX >= 0f) {
                    val t = Motion.progress(now - toolStarted, 155)
                    toolFromX + (prevX - toolFromX) * Motion.spring(t, 1.05f)
                } else prevX
            toolFromX = current
            toolStarted = now
        } else {
            toolFromX = toolX(to)
            toolStarted = now - 200
        }
    }

    override fun onDraw(c: Canvas) {
        if (width.toFloat() != logicalWidth || height.toFloat() != logicalHeight) {
            c.scale(width / logicalWidth, height / logicalHeight)
        }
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
        if (pager != null && pager.animate(now, enabled)) {
            postInvalidateOnAnimation()
        }
        val dx = if (pager == null) 0f else pager.offset()
        val dy = pull.position
        if (dy != 0f) {
            c.save()
            c.clipRect(0f, 130f, logicalWidth, logicalHeight - 146)
            draw.pullHint(c, colors, logicalWidth, 130f, logicalHeight - 146, dy, backHint())
            c.translate(0f, dy)
        }
        if (pager == null) {
            page(c, browser.start(), 0f)
        } else {
            page(c, pager.page() * browser.capacity(), dx)
            if (dx != 0f) {
                val step = if (dx < 0) 1 else -1
                page(c, pager.relative(step) * browser.capacity(), dx + step * logicalWidth)
            }
        }
        // The focus child normally draws separately from the grid. A vertical pull must clip
        // the tile, its halo and its caption together, between the fixed toolbar and tray.
        focus.alpha = if (dy == 0f) 1f else 0f
        if (dy != 0f) {
            cursor(c)
        }
        if (!dragging) {
            var tx = dx
            if (pager != null && pager.page() != browser.cursor / browser.capacity()) {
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
            "favorite" -> "Hold a game or app, or press Y → Add to favorites"
            "systems",
            "all" -> "Check file access in Settings → Rescan library"
            "apps" -> "No apps available"
            "recent" -> "Games you open will appear here"
            "search" -> "No games found"
            else -> "Press Y on a game or app to add it here"
        }
    }

    private fun backHint(): String {
        if (browser.moving()) return "Cancel move"
        return if (browser.inTray() || home.tool >= 0) "Back" else "Library"
    }

    private fun translateFocus(dx: Float, dy: Float) {
        focus.translationX = dx * width / logicalWidth
        focus.translationY = dy * height / logicalHeight
    }

    private fun page(c: Canvas, start: Int, dx: Float) {
        c.save()
        c.translate(dx, 0f)
        val end = minOf(browser.items.size, start + browser.capacity())
        for (i in start until end) {
            if (i == browser.cursor && home.tool < 0 && !browser.inTray()) continue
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
        var leftX = if (tight) toX else minOf(fromX, toX)
        var rightX = if (tight) toX else maxOf(fromX, toX)
        var topY = if (tight) toY else minOf(fromY, toY)
        var bottomY = if (tight) toY else maxOf(fromY, toY)
        val depart = prevCursor
        if (!tight && depart >= 0 && depart < browser.items.size) {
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
        if (browser.selected() == null || home.tool >= 0 || browser.inTray()) return
        val elapsed =
            if (!dragging && android.animation.ValueAnimator.areAnimatorsEnabled())
                maxOf(0L, drawingTime - started)
            else 600L
        val time = Motion.progress(elapsed, 198)
        val spring = Motion.spring(time, 1.08f)
        val x = fromX + (toX - fromX) * spring
        val y = fromY + (toY - fromY) * spring
        val pop = Motion.progress(elapsed, 310)
        val wobble = Motion.wobble(Motion.progress(elapsed, 340))
        val press = if (heldIndex == browser.cursor && !dragging) .935f else 1f
        val scale = (1 + (if (home.glow) .122f else .048f) * spring + .062f * Motion.peak(pop)) * press
        c.save()
        if (arriving) {
            enter(c, toX, toY)
        }
        // Smoothly settle the departing tile back into its resting slot during same-page hops.
        val depart = prevCursor
        if (depart >= 0 && depart < browser.items.size && depart != browser.cursor && elapsed < 145) {
            val decay = 1f - Motion.smooth(Motion.progress(elapsed, 145))
            if (decay > 0.01f) {
                val departScale = 1f + (if (home.glow) .122f else .048f) * decay
                c.save()
                if (home.glow) {
                    c.translate(0f, -tile * .04f * decay)
                }
                game(c, depart, departScale)
                c.restore()
            }
        }
        if (home.glow) {
            // Let the mint halo flow smoothly from the departing tile into the lifted tile.
            val haloX = toX + (x - toX) * .28f
            val haloY = toY + (y - toY) * .28f - tile * .04f * spring
            val radius = tile * .76f * scale
            draw.bitmap(
                c,
                home.art.halo,
                haloX - radius,
                haloY - radius,
                haloX + radius,
                haloY + radius,
                false,
            )
            c.translate(0f, -tile * .042f * spring)
        }
        // Squishy mochi squash-and-stretch + playful charm tilt that settles cleanly at rest.
        val hopDir =
            if (toX != fromX) (if (toX > fromX) 1f else -1f)
            else if ((browser.cursor and 1) == 0) 1f else -1f
        c.save()
        if (wobble != 0f) {
            c.translate(toX, toY)
            c.rotate(hopDir * 2.1f * wobble)
            c.scale(1f + .046f * wobble, 1f - .042f * wobble)
            c.translate(-toX, -toY)
        }
        game(c, browser.cursor, scale)
        val shine = Motion.progress(elapsed - 65, 357)
        if (shine > 0 && shine < 1) {
            val r = tile * .5f * scale
            lightTransform.setScale(r, r)
            lightTransform.postTranslate(toX + r * (3.9f * Motion.smooth(shine) - 1.95f), toY)
            light.setLocalMatrix(lightTransform)
            shineBox.set(toX - r, toY - r, toX + r, toY + r)
            c.drawRoundRect(shineBox, r * .48f, r * .48f, gleam)
        }
        c.restore()
        // Luma starlight sparkles twinkle around the lifted tile and vanish cleanly at rest.
        if (elapsed in 15L..410L) {
            val r = tile * .5f * scale
            val p1 = Motion.progress(elapsed - 15, 325)
            if (p1 > 0f && p1 < 1f) {
                val s = Motion.peak(p1)
                val drift = p1 * 9f
                draw.sparkle(
                    c,
                    toX + r * .92f + drift * .6f,
                    toY - r * .86f - drift * .7f,
                    tile * .096f * s,
                    colors.color(0xffeeb422.toInt(), 0xffffe580.toInt()),
                    16f * p1,
                )
            }
            val p2 = Motion.progress(elapsed - 55, 315)
            if (p2 > 0f && p2 < 1f) {
                val s = Motion.peak(p2)
                val drift = p2 * 8f
                draw.sparkle(
                    c,
                    toX - r * .95f - drift * .6f,
                    toY - r * .72f - drift * .5f,
                    tile * .082f * s,
                    colors.color(0xff14d4b4.toInt(), 0xff6bffe6.toInt()),
                    -18f * p2,
                )
            }
            val p3 = Motion.progress(elapsed - 90, 295)
            if (p3 > 0f && p3 < 1f) {
                val s = Motion.peak(p3)
                val drift = p3 * 7f
                draw.sparkle(
                    c,
                    toX + r * .94f + drift * .5f,
                    toY + r * .68f + drift * .4f,
                    tile * .068f * s,
                    colors.color(0xffff6ea8.toInt(), 0xffff98c6.toInt()),
                    24f * p3,
                )
            }
        }
        val half = tile * (.5f * scale + .078f + .03f * Motion.peak(pop))
        val stretch = .115f * Motion.peak(time)
        val horizontal = abs(toX - fromX) > abs(toY - fromY)
        if (fromX != toX || fromY != toY) {
            c.scale(
                1 + if (horizontal) stretch else -stretch * .45f,
                1 + if (horizontal) -stretch * .45f else stretch,
                x,
                y,
            )
        }
        if (home.glow) {
            val bar = tile * (.108f + stretch * .88f)
            val center = y + tile * .668f
            draw.jellyPill(
                c,
                x - bar,
                center - 5.5f,
                x + bar,
                center + 5.5f,
                if (browser.moving()) 0xff2894ff.toInt()
                else colors.color(0xff08aa9b.toInt(), 0xff6bffe4.toInt()),
                if (browser.moving()) 0x3a2894ff
                else colors.color(0x2c08aa9b, 0x406bffe4),
            )
        } else {
            brackets(
                c,
                x,
                y,
                half,
                if (browser.moving()) 0xff188bf6.toInt() else 0xff10dcaa.toInt(),
            )
        }
        c.restore()
        if (!focusTight && time >= 1f && !arriving && (fromX != toX || fromY != toY)) {
            focusTight = true
            post(tightenFocus)
        }
        if (shine < 1 || arriving) {
            focus.postInvalidateOnAnimation()
        }
    }

    private fun brackets(c: Canvas, x: Float, y: Float, r: Float, tint: Int) {
        corners.rewind()
        val rad = r * .32f
        val arm = r * .49f
        corners.moveTo(-r + arm, -r)
        corners.lineTo(-r + rad, -r)
        corners.quadTo(-r, -r, -r, -r + rad)
        corners.lineTo(-r, -r + arm)
        c.save()
        c.translate(x, y)
        for (i in 0 until 4) {
            c.drawPath(
                corners,
                draw.stroke(colors.color(0x80ffffff.toInt(), 0x4012182c), r * .127f),
            )
            c.drawPath(corners, draw.stroke(tint, r * .088f))
            c.rotate(90f)
        }
        c.restore()
    }

    private fun toolX(i: Int): Float {
        if (i == 0) return if (wide) 150f else 100f
        if (i == 6) return logicalWidth - if (wide) 150 else 100
        return logicalWidth / 2 + (i - 3) * if (wide) 205 else 146
    }

    fun nearestTool(): Int = if (browser.items.isEmpty()) 0 else toolAt(x(browser.cursor))

    private fun toolAt(x: Float): Int {
        for (i in 0 until 6) {
            if (x < (toolX(i) + toolX(i + 1)) * .5f) return i
        }
        return 6
    }

    private fun header(c: Canvas) {
        draw.hinge(c, logicalWidth, colors)
        if (browser.moving()) {
            draw.center(c, "Move", logicalWidth / 2, 80f, 48f, colors.ink)
            return
        }
        for (i in 0 until 7) {
            val x = toolX(i)
            var name = SYMBOLS[i]
            if (i == 0 && !browser.overview()) {
                name = "arrow-left-bold"
            }
            if (i == 6 && home.dense) {
                name = "grid-four-fill"
            }
            if (i == 0 || i == 6) {
                val edge = if (i == 0) (x + toolX(1)) * .5f else (x + toolX(5)) * .5f
                c.drawRect(edge - 1, 32f, edge + 1, 96f, draw.fill(colors.hairline))
            }
            val current =
                when (i) {
                    1 -> browser.tab == "favorite"
                    2 -> browser.tab == "recent"
                    3 -> browser.tab == "all"
                    4 -> browser.tab == "search"
                    5 -> browser.tab == "apps"
                    else -> false
                }
            if (current) {
                val tint = (if (colors.dark) NIGHT_ICONS else TINTS)[i]
                draw.jellyPill(
                    c,
                    x - 21f,
                    107f,
                    x + 21f,
                    115f,
                    tint,
                    (tint and 0x00ffffff) or (if (colors.dark) 0x3c000000 else 0x2a000000),
                )
            }
        }
        // Smoothly glide the bouncy toolbar focus capsule across the 7 icons.
        var toolBounce = 0f
        if (home.tool >= 0) {
            val targetX = toolX(home.tool)
            val t =
                if (android.animation.ValueAnimator.areAnimatorsEnabled())
                    Motion.progress(drawingTime - toolStarted, 185)
                else 1f
            val spring = Motion.spring(t, 1.25f)
            toolBounce = spring
            val gx =
                if (toolFromX >= 0f) toolFromX + (targetX - toolFromX) * spring
                else targetX
            if (t < 1f) {
                postInvalidateOnAnimation()
            }
            draw.box(c, gx - 48, 16f, gx + 48, 112f, 28f, colors.tile)
            if (home.glow) {
                draw.box(c, gx - 46, 18f, gx + 46, 110f, 28f, colors.selection)
                draw.edge(
                    c,
                    gx - 47,
                    17f,
                    gx + 47,
                    111f,
                    28f,
                    colors.color(0xe4ffffff.toInt(), 0x5c92ffec),
                    2.2f,
                )
            } else {
                brackets(c, gx, 64f, 51f, MINT)
            }
            if (t > 0f && t < 1f) {
                val s = Motion.peak(t)
                draw.sparkle(
                    c,
                    gx + 46f,
                    20f,
                    11f * s,
                    colors.color(0xffffc83d.toInt(), 0xffffea8a.toInt()),
                    15f * t,
                )
            }
        }
        for (i in 0 until 7) {
            val x = toolX(i)
            var name = SYMBOLS[i]
            if (i == 0 && !browser.overview()) {
                name = "arrow-left-bold"
            }
            if (i == 6 && home.dense) {
                name = "grid-four-fill"
            }
            val focusedTool = i == home.tool
            val baseSize = (if (i == 3) 82 else if (i == 0 || i == 6) 65 else 68).toFloat()
            val iconSize = if (focusedTool) baseSize * (1f + .11f * toolBounce) else baseSize
            val iconY = if (focusedTool) 64f - 3.5f * toolBounce else 64f
            draw.glyphs.draw(
                c,
                name,
                x,
                iconY,
                iconSize,
                (if (colors.dark) NIGHT_ICONS else TINTS)[i],
            )
        }
    }

    private fun game(c: Canvas, index: Int, zoom: Float) {
        val item = browser.items[index]
        val x = x(index)
        val y = y(index)
        val r = tile * .5f * zoom
        val base =
            if (home.glow && home.tool < 0 && !browser.inTray() && index == browser.cursor)
                home.art.litGlass
            else home.art.glass
        draw.icon(c, home.art, item, base, colors, x, y, r)
        if (item.favorite) {
            draw.heart(c, x + r - 12, y - r + 14, 19f, colors)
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
                colors.color(0xff14b6a0.toInt(), 0xff65f2d2.toInt()),
                colors.color(0x2c14b6a0, 0x3e65f2d2),
            )
        }
    }

    private fun toolLabel(index: Int): String {
        if (index == 0 && !browser.overview()) return "Library"
        if (index == 6 && home.dense) return "Larger tiles"
        return TOOLS[index]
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
                val left = if (i == 0) 0f else (toolX(i - 1) + toolX(i)) / 2
                val right = if (i == TOOLS.size - 1) logicalWidth else (toolX(i) + toolX(i + 1)) / 2
                val name = toolLabel(i)
                out.add("tool/" + name, name, left, 0f, right, 130f, { home.shortcut(index) })
                    .selected(home.tool == i)
            }
        }
        val start = browser.start()
        val end = minOf(browser.items.size, start + browser.capacity())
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
            } else {
                entry(out, e, false, index, cx, cy, radius)
            }
        }
        if (browser.pages() > 1) {
            out.pages(home::page)
            if (home.tool < 0 && !browser.inTray()) {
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
    ) {
        val picked =
            home.tool < 0 &&
                if (pin) browser.quick == index else !browser.inTray() && browser.cursor == index
        val preview: () -> Unit = {
            if (pin) {
                home.focusTray(index)
            } else {
                home.tool = -1
                browser.quick = -1
                browser.go(index)
                home.changed()
            }
        }
        val label = (if (pin) "Tray, " else "") + CanvasAccess.label(item)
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
                    Motion.progress(drawingTime - started, 235)
                else 1f
            tray.render(c, fraction, prevQuick, heldShortcut)
            if (fraction < 1) {
                postInvalidateOnAnimation()
            }
            return
        }
        val cy = logicalHeight - 72
        if (browser.moving()) {
            key(c, logicalWidth / 2 - 118, cy, "B", "Cancel")
            key(c, logicalWidth / 2 + 118, cy, "A", "Place")
        } else {
            tray.render(c, 1f, -1, heldShortcut)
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
        if (pitch == 0f) return -1
        val line = Math.round((y - firstY(browser.start())) / row)
        val column = Math.round((x - lineStart(browser.start(), line)) / pitch)
        if (column < 0 || column >= browser.columns || line < 0 || line >= browser.rows) return -1
        val index = browser.start() + line * browser.columns + column
        if (
            index >= browser.items.size ||
                abs(x - x(index)) > tile * .61f ||
                abs(y - y(index)) > tile * .65f
        )
            return -1
        return index
    }

    private var heldShortcut = -1
    private var consumedHold = false
    private val hold: Runnable = Runnable { longPress() }

    private fun longPress() {
        if (home.panels.open() || !isAttachedToWindow()) return
        if (heldShortcut >= 0 && heldShortcut < browser.tray.size) {
            if (home.tool >= 0 || browser.moving()) return
            consumedHold = true
            home.focusTray(heldShortcut)
            home.panels.organize()
            return
        }
        if (browser.inTray()) {
            home.focusTray(-1)
        }
        if (home.tool >= 0) {
            home.toolbar(-1)
        }
        if (
            heldIndex < 0 ||
                heldIndex >= browser.items.size ||
                home.panels.open() ||
                !isAttachedToWindow()
        )
            return
        browser.go(heldIndex)
        home.changed()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (browser.sortable() && browser.items.size > 1) {
            dragging = true
            grabX = x(browser.cursor)
            grabY = y(browser.cursor)
            home.arrange()
        } else {
            home.panels.organize()
        }
        heldIndex = -1
    }

    private fun turnPage() {
        val pager =
            pager
                ?: Pager(browser.pages(), browser.cursor / browser.capacity(), logicalWidth).also {
                    pager = it
                }
        pager.dragBy(touch.stepX)
        if (pager.offset() != 0f) {
            val next = pager.relative(if (pager.offset() < 0) 1 else -1)
            if (preview != next) {
                home.art.previewPage(browser, next)
                preview = next
            }
        }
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
        val back = browser.inTray() || home.tool >= 0 || browser.moving() || !browser.overview()
        pull.drag(
            touch.stepY,
            if (browser.moving()) 0f else -logicalHeight,
            if (back) logicalHeight else 0f,
        )
        if (touch.ended) {
            val dy = pull.position
            pull.settle(0f, touch.time)
            if (!touch.cancelled) {
                if (dy > 115) {
                    home.back()
                } else if (dy < -115) {
                    home.panels.menu()
                }
            }
        }
        invalidate()
    }

    private fun reorder(x: Float, y: Float) {
        val index = indexAt(x, y)
        if (!touch.cancelled && index >= 0 && index != browser.cursor) {
            browser.go(index)
            home.changed()
        }
        if (touch.ended) {
            dragging = false
            translateFocus(0f, 0f)
            val stationary = abs(touch.dx) < 27 && abs(touch.dy) < 27
            home.drop(!touch.cancelled && index >= 0 && !stationary)
            if (!touch.cancelled && stationary) {
                home.panels.organize()
            }
        } else {
            translateFocus(
                grabX + touch.dx - this.x(browser.cursor),
                grabY + touch.dy - this.y(browser.cursor),
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (home.panels.open() || !browser.loaded()) {
            removeCallbacks(hold)
            touch.stop()
            return true
        }
        if (!touch.read(this, event, logicalWidth, logicalHeight)) return true
        val x = event.x * logicalWidth / width
        val y = event.y * logicalHeight / height
        if (touch.down) {
            consumedHold = false
            preview = -1
            caught = pager?.grab() == true
            if (pull.grab()) {
                caught = true
            }
            heldShortcut = if (home.tool < 0 && !browser.moving()) tray.hit(x, y) else -1
            heldIndex = indexAt(x, y)
            if (heldIndex >= 0 || heldShortcut >= 0) {
                invalidate()
                if (heldIndex == browser.cursor) {
                    focus.invalidate()
                }
            }
            if (!caught && (heldIndex >= 0 || heldShortcut >= 0) && !browser.moving()) {
                postDelayed(hold, TouchDrag.HOLD_MS.toLong())
            }
            return true
        }
        if (touch.ended || touch.horizontal || touch.vertical) {
            removeCallbacks(hold)
        }
        if (touch.horizontal || touch.vertical) {
            if (heldIndex >= 0 || heldShortcut >= 0) {
                heldIndex = -1
                heldShortcut = -1
                invalidate()
                focus.invalidate()
            }
        }
        if (consumedHold) {
            if (touch.ended) {
                heldIndex = -1
                heldShortcut = -1
                invalidate()
                focus.invalidate()
            }
            return true
        }
        if (dragging) {
            reorder(x, y)
            return true
        }
        if (touch.horizontal || caught && pager?.offset() ?: 0f != 0f) {
            if (pull.position != 0f) {
                pull.settle(0f, touch.time)
            }
            turnPage()
            return true
        }
        if (touch.vertical || caught) {
            pullMenu()
            return true
        }
        if (!touch.ended) return true
        val tappedIndex = heldIndex
        val tappedShortcut = heldShortcut
        if (heldIndex >= 0 || heldShortcut >= 0) {
            heldIndex = -1
            heldShortcut = -1
            invalidate()
            focus.invalidate()
        }
        if (touch.cancelled) return true
        if (y > logicalHeight - 133) {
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
                if (hit >= 0 && hit == tappedShortcut) {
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
            home.shortcut(toolAt(x))
        } else {
            val hit = indexAt(x, y)
            if (hit >= 0 && hit == tappedIndex) {
                home.pick(hit)
            }
        }
        return true
    }

    companion object {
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
        private val NIGHT_ICONS: IntArray =
            intArrayOf(
                0xff9ab6d7.toInt(),
                0xffff617d.toInt(),
                0xffffb136.toInt(),
                0xff49e7ab.toInt(),
                0xff62c2ff.toInt(),
                0xffb28cff.toInt(),
                0xff9ab6d7.toInt(),
            )
        private val TINTS: IntArray =
            intArrayOf(
                0xff6885a1.toInt(),
                0xffff4164.toInt(),
                0xfff49a0d.toInt(),
                0xff14ba86.toInt(),
                0xff1497f6.toInt(),
                0xff9964f5.toInt(),
                0xff6885a1.toInt(),
            )
        private val TOOLS: Array<String> =
            arrayOf(
                "Menu",
                "Favorites",
                "Recently played",
                "All games",
                "Search",
                "Apps",
                "Smaller tiles",
            )
    }
}
