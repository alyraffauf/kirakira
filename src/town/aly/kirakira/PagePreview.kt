package town.aly.kirakira

import android.content.Context
import android.graphics.*
import android.graphics.Paint.Align.*
import android.view.View
import town.aly.kirakira.Palette.Companion.withAlpha

/**
 * Read-only companion to the settings controls. Palette previews never mutate live Home artwork.
 */
internal class PagePreview(
    context: Context,
    private val home: Home,
    private val layout: PanelLayout,
) : View(context) {
    private val pages = home.pages
    private val wide = layout.wide
    private val paint = PagePainter(context, home.palette)
    private val statusBars =
        mutableMapOf(home.palette.theme to StatusBar(paint.draw, home.palette, wide))
    private var status = statusBars.getValue(home.palette.theme)
    private var samples: List<Bitmap> = emptyList()

    private class Materials(val colors: Palette) {
        private val porcelain = Porcelain(colors)
        val paper = porcelain.backdrop(1280, 720, true)
        val base = porcelain.glass(false)
        val selected = porcelain.glass(true)
        val halo = porcelain.halo()
        var drawn = false

        fun recycle() {
            paper.recycle()
            base.recycle()
            selected.recycle()
            halo.recycle()
        }
    }

    @Volatile private var requested: Palette.Theme? = null
    private var preview: Materials? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Use bundled portraits even on devices with no ROMs or storage permission.
        home.heroRenderer.execute {
            val glyphs = Glyphs(context)
            val portraits =
                listOf("gba", "gbc", "n3ds").map { key ->
                    val b = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(b)
                    canvas.translate(120f, 120f)
                    canvas.scale(1.15f, 1.15f)
                    glyphs.portrait(canvas, key)
                    b
                }
            home.main.post {
                if (isAttachedToWindow) {
                    samples = portraits
                    invalidate()
                } else {
                    for (b in portraits) b.recycle()
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        requested = null
        val stale = preview
        preview = null
        if (stale != null && !stale.drawn) {
            stale.recycle()
        }
        super.onDetachedFromWindow()
    }

    private fun display(materials: Materials?) {
        val previous = preview
        preview = materials
        if (previous != null && previous !== materials && !previous.drawn) {
            previous.recycle()
        }
        val colors = materials?.colors ?: home.palette
        if (paint.colors !== colors) {
            paint.retheme(colors)
            status = statusBars.getOrPut(colors.theme) { StatusBar(paint.draw, colors, wide) }
        }
        invalidate()
    }

    fun update() {
        val page = pages.previewPage
        val theme = pages.selectedTheme
        contentDescription = "${page.title}, ${subtitle(page)}"
        isScreenReaderFocusable = true
        if (requested == theme) {
            invalidate()
            return
        }
        requested = theme
        if (theme == home.palette.theme) {
            display(null)
            return
        }
        home.heroRenderer.execute {
            if (requested != theme) return@execute
            val materials = Materials(Palette(theme))
            home.main.post {
                if (requested == theme && isAttachedToWindow) {
                    display(materials)
                } else {
                    materials.recycle()
                }
            }
        }
    }

    private fun showingGridPreview(page: Page): Boolean =
        page == Page.APPEARANCE && pages.index == LauncherPages.GRID_SIZE_INDEX

    private fun gridSummary(): String {
        val gp = pages.gridPanel
        val overview = TileLayout.forPanel(gp, home.density, overview = true)
        val games = TileLayout.forPanel(gp, home.density, overview = false)
        val base = "${overview.columns} × ${overview.rows} Home  ·  ${games.columns} × ${games.rows} Games"
        return if (gp.docked) "$base  ·  Docked" else base
    }

    private fun subtitle(page: Page): String =
        when (page) {
            Page.APPEARANCE ->
                if (showingGridPreview(page)) "${home.density.label} grid, ${gridSummary()}"
                else pages.selectedTheme.shortName
            Page.LIGHT,
            Page.DARK -> pages.selectedTheme.shortName
            Page.COMPANION ->
                when {
                    !pages.companionEnabled -> "Companion is off"
                    pages.dim -> "Dims after 12 seconds"
                    else -> "Stays bright while idle"
                }
            Page.LIBRARY -> if (home.reading) "Scanning library…" else "Scan games and artwork"
            Page.SCRAPER -> home.scraper.summaryStatus()
            Page.ACHIEVEMENTS -> pages.account.ifEmpty { "Connect to RetroAchievements" }
            Page.CONTROLS -> "Controller and touch shortcuts"
            Page.ACCESS ->
                if (ShizukuBridge.isReadyCached()) "Find games opened elsewhere and close them from Now playing"
                else "Connect to track and close games opened outside KiraKira"
            Page.SYSTEM -> home.updateStatus.ifEmpty { "KiraKira ${home.appVersion ?: "version unknown"}" }
            else -> "Displays, Home app and Android settings"
        }

    override fun onDraw(c: Canvas) {
        val page = pages.page ?: return
        val art = home.art
        val currentPreview = preview
        currentPreview?.drawn = true
        val paper = currentPreview?.paper ?: art.wallpaper
        if (currentPreview == null && paper != null && c.isHardwareAccelerated)
            art.wallpaperHardwareDrawn = true
        c.drawColor(paint.colors.canvas)
        paint.draw.stretchBitmap(c, paper, 0f, 0f, width.toFloat(), height.toFloat())
        val section = pages.previewPage
        c.save()
        val scale = minOf(width / 1920f, height / 1080f)
        c.translate((width - 1920 * scale) / 2, (height - 1080 * scale) / 2)
        c.scale(scale, scale)
        if (page == Page.CONTROLS) guide(c)
        else {
            val gridPreview = showingGridPreview(page)
            val appearance = section == Page.APPEARANCE || page.isPalette
            when {
                gridPreview -> gridPreview(c)
                appearance -> cards(c)
                section == Page.COMPANION -> companion(c)
                else -> illustration(c, section)
            }
            val detail = appearance && page != Page.SETTINGS && !gridPreview
            val title =
                when {
                    gridPreview -> "${home.density.label} grid"
                    detail -> paint.colors.theme.shortName
                    else -> section.title
                }
            val text =
                when {
                    gridPreview -> gridSummary()
                    detail -> if (paint.colors.dark) "Dark theme" else "Light theme"
                    else -> subtitle(section)
                }
            paint.label(c, title, 960f, 780f, 93f, font = paint.draw.heavy)
            paint.draw.fit(c, text, 960f, 912f, 49f, 1680f, paint.muted, CENTER)
        }
        c.restore()
        c.scale(width / layout.width, height / layout.height)
        val count = home.achievements.total()
        status.draw(
            c,
            layout.width,
            home.networkStatus,
            home.date,
            home.clock,
            home.battery,
            if (count == 0) "" else count.toString(),
        )
    }

    private fun tile(c: Canvas, x: Float, y: Float, size: Float, active: Boolean) {
        val art = home.art
        paint.tile(
            c,
            x,
            y,
            size,
            active,
            preview?.base ?: art.glass,
            preview?.selected ?: art.litGlass,
            preview?.halo ?: art.halo,
        )
    }

    private fun card(c: Canvas, i: Int, x: Float, y: Float, size: Float, active: Boolean) {
        tile(c, x, y, size, active)
        paint.bitmap(c, samples.getOrNull(i), x, y - size * .128f, size * .65f)
        val name =
            when (i) {
                0 -> "GBA"
                1 -> "GBC"
                else -> "3DS"
            }
        paint.label(c, name, x, y + size * .278f, size * .16f)
    }

    private fun cards(c: Canvas) =
        with(paint) {
            for (i in listOf(0, 2, 1)) {
                val x = 960f + (i - 1) * 378
                val y = if (i == 1) 415f else 442f
                c.save()
                c.rotate((i - 1) * 7f, x, y)
                card(c, i, x, y, if (i == 1) 376f else 293f, i == 1)
                c.restore()
            }
            draw.sparkle(c, 1243f, 201f, 38f, colors.starGold, 10f)
            draw.sparkle(c, 673f, 244f, 21f, accent, -12f)
            draw.sparkle(c, 1534f, 520f, 26f, colors.accentSoft, 16f)
            draw.sparkle(c, 362f, 379f, 25f, colors.starGold, -5f)
        }

    private fun gridPreview(c: Canvas) =
        with(paint) {
            val gp = pages.gridPanel
            val games = TileLayout.forPanel(gp, home.density, overview = false)
            val frameW = if (gp.wide) 780f else 600f
            val frameH = if (gp.wide) 440f else 450f
            val left = 960f - frameW / 2f
            val top = 430f - frameH / 2f
            draw.box(c, left, top, left + frameW, top + frameH, 44f, colors.canvas)
            draw.edge(
                c,
                left,
                top,
                left + frameW,
                top + frameH,
                44f,
                withAlpha(accent, if (colors.dark) 128 else 96),
                4f,
            )
            val s = minOf(frameW / gp.width, frameH / gp.height)
            val ox = left + (frameW - gp.width * s) / 2f
            val oy = top + (frameH - gp.height * s) / 2f
            val barHalf = gp.toolbarHalf * s
            val barH = PanelLayout.BAR_HEIGHT * s * 0.72f
            val barY = oy + PanelLayout.BAR_INSET * s
            draw.box(
                c,
                960f - barHalf,
                barY - barH / 2f,
                960f + barHalf,
                barY + barH / 2f,
                barH / 2f,
                withAlpha(muted, 48),
            )
            val trayHalf = barHalf * 0.56f
            val trayY = oy + (gp.height - PanelLayout.BAR_INSET) * s
            draw.box(
                c,
                960f - trayHalf,
                trayY - barH / 2f,
                960f + trayHalf,
                trayY + barH / 2f,
                barH / 2f,
                withAlpha(muted, 48),
            )
            val count = games.capacity()
            val highlightIndex = games.columns / 2
            val halfTile = games.tile * s * 0.48f
            val corner = maxOf(6f, halfTile * 0.34f)
            for (i in 0 until count) {
                val tx = ox + (gp.width / 2f + games.x(i, count)) * s
                val ty = oy + games.y(i, count, gp) * s
                val active = i == highlightIndex
                val r = if (active) halfTile * 1.1f else halfTile
                draw.box(
                    c,
                    tx - r,
                    ty - r,
                    tx + r,
                    ty + r,
                    corner,
                    if (active) colors.selection else colors.tile,
                )
                draw.edge(
                    c,
                    tx - r,
                    ty - r,
                    tx + r,
                    ty + r,
                    corner,
                    if (active) accent else withAlpha(muted, 72),
                    if (active) 3f else 1.5f,
                )
            }
            draw.sparkle(c, left + frameW + 38f, top + 46f, 32f, colors.starGold, 10f)
            draw.sparkle(c, left - 42f, top + frameH - 64f, 24f, accent, -14f)
            draw.sparkle(c, left + frameW + 24f, top + frameH - 96f, 20f, colors.accentSoft, 18f)
        }

    private fun illustration(c: Canvas, section: Page) =
        with(paint) {
            val glyph =
                when (section) {
                    Page.LIBRARY -> "folder-open-fill"
                    Page.ACCESS, Page.SCRAPER -> "sparkle-duotone"
                    Page.ACHIEVEMENTS -> "trophy-fill"
                    Page.CONTROLS -> "game-controller-fill"
                    else -> "gear-six-fill"
                }
            this@PagePreview.tile(c, 960f, 426f, 376f, true)
            symbol(c, glyph, 960f, 426f, 227f)
            draw.sparkle(c, 1232f, 274f, 34f, colors.starGold, 9f)
            draw.sparkle(c, 676f, 470f, 26f, accent, 10f)
        }

    private fun companion(c: Canvas) =
        with(paint) {
            draw.box(c, 623f, 178f, 1297f, 683f, 50f, 0xff191c25.toInt())
            draw.edge(c, 623f, 178f, 1297f, 683f, 50f, 0x608e9bb4, 5f)
            if (!pages.companionEnabled) {
                icon(c, "monitor-play-duotone", 960f, 430f, 148f, 0xff697594.toInt())
                return@with
            }
            draw.box(c, 710f, 210f, 1210f, 270f, 30f, 0x40ffffff)
            icon(c, "house-simple", 765f, 240f, 34f, 0xff9ab6d7.toInt())
            icon(c, "squares-four-fill", 855f, 240f, 34f, 0xffb28cff.toInt())
            label(c, "Apps", 885f, 240f, 25f, Color.WHITE, LEFT)
            icon(c, "sun-duotone", 1075f, 240f, 38f, 0xffffc567.toInt())
            icon(c, "moon-stars-duotone", 1152f, 240f, 38f, 0xffc5b3ff.toInt())
            draw.box(c, 900f, 312f, 1020f, 433f, 29f, 0x26ffffff)
            bitmap(c, samples.firstOrNull(), 960f, 372f, 106f)
            label(c, "Game Boy Advance", 960f, 483f, 32f, Color.WHITE)
            icon(c, "timer-duotone", 917f, 533f, 28f, 0xffddabff.toInt())
            label(c, "18:24", 973f, 533f, 26f, Color.WHITE)
            draw.box(c, 846f, 584f, 1074f, 638f, 28f, 0x33ffffff)
            for ((i, glyph) in
                listOf("sparkle-duotone", "monitor-play-duotone", "folder-open-fill", "trophy-fill")
                    .withIndex()) {
                icon(c, glyph, 960f + (i - 1.5f) * 53, 611f, 34f, tone(glyph))
            }
            if (pages.dim) {
                draw.box(c, 623f, 178f, 1297f, 683f, 50f, 0x5a000000)
                icon(c, "moon-stars-duotone", 1268f, 216f, 157f, colors.toolbar[5])
            }
        }

    private fun guide(c: Canvas) =
        with(paint) {
            label(c, "Touch controls", 960f, 221f, 84f, font = draw.heavy)
            for (i in 0..2) {
                val x = 960f + (i - 1) * 564
                card(c, i, x, 500f, 280f, i == 1)
                if (i == 2) {
                    icon(c, "caret-left-bold", x - 207, 500f, 67f, highlight)
                    icon(c, "caret-right-bold", x + 207, 500f, 67f, highlight)
                } else {
                    c.drawCircle(x + 111, 591f, 55f, draw.fill(withAlpha(accent, 68)))
                    c.drawCircle(x + 111, 591f, 31f, draw.fill(accent))
                    c.drawCircle(x + 111, 591f, 35f, draw.stroke(Color.WHITE, 5f))
                    if (i == 1) c.drawCircle(x + 111, 591f, 64f, draw.stroke(accent, 5f))
                }
                label(c, listOf("Tap", "Hold", "Swipe")[i], x, 784f, 63f, font = draw.heavy)
                label(
                    c,
                    listOf("Tap again to open", "Show options", "Turn the page")[i],
                    x,
                    870f,
                    43f,
                    muted,
                )
            }
        }
}
