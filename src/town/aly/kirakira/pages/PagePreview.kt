package town.aly.kirakira

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.Paint.Align.*
import android.widget.FrameLayout
import town.aly.kirakira.Palette.Companion.withAlpha

/**
 * Read-only companion to the settings controls. Palette previews never mutate live Home artwork.
 */
internal class PagePreview(
    context: Context,
    private val pages: PageModel,
    private val layout: PanelLayout,
    private val renderer: java.util.concurrent.Executor,
    private val main: android.os.Handler,
) : FrameLayout(context) {
    private val ambient = AmbientOverlay(context, pages.palette, layout.width, layout.height)
    private var info: PreviewInfo? = null
    private var visual: PreviewVisual? = null
    private var title = ""
    private var caption = ""

    init {
        setWillNotDraw(false)
        addView(ambient)
        ambient.visibility = GONE
    }

    fun syncEffects() {
        ambient.setActive(
            visual == PreviewVisual.SEASON && pages.items.getOrNull(pages.index)?.toggle == true &&
                isShown && !pages.blocked()
        )
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) syncEffects() else ambient.setActive(false)
    }

    private val wide = layout.wide
    private val studio = Studio(context)
    private val paint = PagePainter(studio, pages.palette)
    private val statusBars =
        mutableMapOf(pages.palette.theme to StatusBar(studio, pages.palette, wide))
    private var status = statusBars.getValue(pages.palette.theme)
    private var samplesReady = false

    private class Materials(val colors: Palette, w: Int, h: Int) {
        private val porcelain = Porcelain(colors)
        private val backdropSize = previewBackdropSize(w, h)
        val paper = porcelain.backdrop(backdropSize.first, backdropSize.second, true, halfScale = false)
        val base = porcelain.glass(false)
        val selected = porcelain.glass(true)
        val halo = porcelain.halo()
        var drawn = false
        private var recycled = false

        fun recycle() {
            if (recycled) return
            recycled = true
            paper.recycle()
            base.recycle()
            selected.recycle()
            halo.recycle()
        }
    }

    @Volatile private var requested: Palette.Theme? = null
    private var preview: Materials? = null

    private fun disposeMaterials(materials: Materials) {
        if (!materials.drawn) {
            materials.recycle()
        } else {
            // Wait past in-flight HWUI RenderThread frames before freeing native pixels.
            main.postDelayed({ materials.recycle() }, RECYCLE_BARRIER_MS)
        }
    }

    private fun deferRecycleBitmaps(bitmaps: List<Bitmap>) {
        if (bitmaps.isEmpty()) return
        main.postDelayed({ for (bmp in bitmaps) bmp.recycle() }, RECYCLE_BARRIER_MS)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Pre-warm bundled portraits in Glyphs' shared cache without allocating duplicate 240px bitmaps.
        renderer.execute {
            for (key in SAMPLE_PORTRAITS) {
                Glyphs.preloadPortrait(context, key)
            }
            main.post {
                if (isAttachedToWindow) {
                    samplesReady = true
                    invalidate()
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        requested = null
        samplesReady = false
        val stale = preview
        preview = null
        stale?.let(::disposeMaterials)
        paint.clearFaces(::deferRecycleBitmaps)
        statusBars.clear()
        super.onDetachedFromWindow()
    }

    private fun display(materials: Materials?) {
        val previous = preview
        preview = materials
        if (previous != null && previous !== materials) {
            disposeMaterials(previous)
        }
        val colors = materials?.colors ?: pages.palette
        if (paint.colors !== colors) {
            paint.retheme(colors, ::deferRecycleBitmaps)
            status = statusBars.getOrPut(colors.theme) { StatusBar(studio, colors, wide) }
        }
        invalidate()
    }

    fun update() {
        val page = pages.previewPage
        val theme = pages.selectedTheme
        val item = pages.items.getOrNull(pages.index)
        visual = item?.visual
        info = pages.previewInfo()
        if (info == null) updateCaption(page, item)
        syncEffects()
        contentDescription =
            info?.describe()
                ?: if (pages.page != page) "${page.title}, $title, $caption" else "$title, $caption"
        isScreenReaderFocusable = true
        if (requested == theme) {
            invalidate()
            return
        }
        requested = theme
        if (theme == pages.palette.theme) {
            display(null)
            return
        }
        val targetW = layout.widthPx
        val targetH = layout.heightPx
        renderer.execute {
            if (requested != theme) return@execute
            val materials = Materials(Palette(theme), targetW, targetH)
            main.post {
                if (requested == theme && isAttachedToWindow) {
                    display(materials)
                } else {
                    materials.recycle()
                }
            }
        }
    }

    private fun showingGridPreview(page: Page): Boolean =
        page == Page.APPEARANCE && pages.page == page && pages.index == PageModel.GRID_SIZE_INDEX

    private fun gridSummary(): String {
        val gp = pages.gridPanel
        val overview = TileLayout.forPanel(gp, pages.density, overview = true)
        val games = TileLayout.forPanel(gp, pages.density, overview = false)
        val base = "${overview.columns} × ${overview.rows} Home  ·  ${games.columns} × ${games.rows} Games"
        return if (gp.docked) "$base  ·  Docked" else base
    }

    private fun updateCaption(page: Page, item: PageItem?) {
        val theme = pages.selectedTheme
        val enabled = item?.toggle == true
        when {
            page == Page.CONTROLS -> {
                title = "Touch controls"
                caption = "Tap again to open, hold for options, swipe to turn the page"
            }
            showingGridPreview(page) -> {
                title = "${pages.density.label} grid"
                caption = gridSummary()
            }
            visual == PreviewVisual.SEASON -> {
                val effect = AmbientParticles.kindFor(theme).name.lowercase().replaceFirstChar { it.uppercase() }
                title = "$effect  ·  " + if (enabled) "On" else "Off"
                caption = if (enabled && !ValueAnimator.areAnimatorsEnabled()) "Android animations are off"
                    else theme.shortName
            }
            visual == PreviewVisual.VIDEO -> {
                title = if (enabled) "Video snaps on" else "Video snaps off"
                caption = if (enabled) "Pause on a game to play its muted video"
                    else "Show game artwork instead of video"
            }
            visual == PreviewVisual.RESET -> {
                title = "Restore both backgrounds"
                caption = "Remove custom wallpapers and use the current theme"
            }
            visual == PreviewVisual.UI_SOUNDS ||
                visual == PreviewVisual.HAPTICS ||
                visual == PreviewVisual.BGM ||
                visual == PreviewVisual.BGM_TRACK -> {
                val am = context.getSystemService(android.media.AudioManager::class.java)
                val ringerMuted =
                    am != null && am.ringerMode != android.media.AudioManager.RINGER_MODE_NORMAL
                val customTrack = pages.customBgmLabel
                val (headline, sub) =
                    SettingsPreview.appearanceAudio(
                        checkNotNull(visual),
                        enabled,
                        theme,
                        customTrack,
                        ringerMuted,
                    )
                title = headline
                caption = sub
            }
            visual != null -> {
                title = if (visual == PreviewVisual.LOWER) "Lower screen" else "Upper screen"
                caption = "${item?.detail} wallpaper"
            }
            else -> {
                title = theme.shortName
                caption = when {
                    pages.page == Page.APPEARANCE && item?.theme == null ->
                        "Mode  ·  " + pages.appearance.name.lowercase().replaceFirstChar { it.uppercase() }
                    theme.dark -> "Dark theme"
                    else -> "Light theme"
                }
            }
        }
    }

    override fun onDraw(c: Canvas) {
        val page = pages.page ?: return
        val art = pages.art
        val currentPreview = preview
        currentPreview?.drawn = true
        val slot = when (visual) {
            PreviewVisual.LOWER -> CustomArt.WallpaperSlot.LOWER
            PreviewVisual.UPPER -> CustomArt.WallpaperSlot.UPPER
            else -> null
        }
        c.drawColor(paint.colors.canvas)
        val paper =
            if (slot != null) {
                if (slot == art.fieldSlot) art.field else art.wallpaperForDraw(c.isHardwareAccelerated)
            } else {
                currentPreview?.paper ?: art.wallpaperForDraw(c.isHardwareAccelerated)
            }
        studio.bitmap(c, paper, 0f, 0f, width.toFloat(), height.toFloat(), false)
        if (info != null) c.drawColor(withAlpha(paint.colors.canvas, 145))
        c.save()
        val scale = minOf(width / 1920f, height / 1080f)
        c.translate((width - 1920 * scale) / 2, (height - 1080 * scale) / 2)
        c.scale(scale, scale)
        val snapshot = info
        when {
            snapshot != null -> summary(c, snapshot)
            page == Page.CONTROLS -> guide(c)
            visual != null -> {
                val activeItem = pages.items.getOrNull(pages.index)
                val v = checkNotNull(visual)
                if (
                    v != PreviewVisual.LOWER &&
                        v != PreviewVisual.UPPER &&
                        (v != PreviewVisual.SEASON || activeItem?.toggle != true)
                ) {
                    visualStage(c, v, activeItem)
                }
                studio.box(c, 380f, 775f, 1540f, 995f, 72f, withAlpha(paint.colors.canvas, 235))
                studio.edge(c, 380f, 775f, 1540f, 995f, 72f, withAlpha(paint.accent, 84), 2.5f)
                studio.fit(c, title, 960f, 875f, 68f, 1060f, paint.ink, CENTER)
                studio.fit(c, caption, 960f, 946f, 44f, 1050f, paint.muted, CENTER)
            }
            else -> {
                if (showingGridPreview(page)) gridPreview(c) else cards(c)
                paint.label(c, title, 960f, 780f, 93f, font = studio.heavy)
                studio.fit(c, caption, 960f, 912f, 49f, 1680f, paint.muted, CENTER)
            }
        }
        c.restore()
        c.save()
        c.scale(width / layout.width, height / layout.height)
        pages.drawStatus(status, c, layout.width)
        c.restore()
    }

    private fun summary(c: Canvas, snapshot: PreviewInfo) = with(paint) {
        val top = 562f - snapshot.rows.size * 59f
        val bottom = top + snapshot.rows.size * 118f
        studio.fit(c, snapshot.headline, 960f, top - 68f, 92f, 1500f, ink, CENTER)
        studio.box(c, 198f, top, 1722f, bottom, 60f, withAlpha(colors.canvas, 235))
        studio.edge(c, 198f, top, 1722f, bottom, 60f, withAlpha(accent, 96), 3f)
        for ((index, row) in snapshot.rows.withIndex()) {
            val y = top + index * 118f
            if (index > 0) studio.box(c, 268f, y, 1652f, y + 2f, 1f, withAlpha(muted, 54))
            studio.fit(c, row.first, 266f, y + 75f, 45f, 475f, highlight, LEFT)
            studio.fit(c, row.second, 1654f, y + 75f, 49f, 875f, ink, RIGHT)
        }
        studio.fit(c, snapshot.hint, 960f, bottom + 108f, 48f, 1600f, ink, CENTER)
    }

    private fun visualStage(c: Canvas, v: PreviewVisual, item: PageItem?) =
        with(paint) {
            val lit = item?.toggle != false
            val glyph =
                item?.icon
                    ?: when (v) {
                        PreviewVisual.VIDEO -> "monitor-play-duotone"
                        PreviewVisual.UI_SOUNDS -> "speaker-high-duotone"
                        PreviewVisual.HAPTICS -> "vibrate-duotone"
                        PreviewVisual.BGM -> "music-notes-duotone"
                        PreviewVisual.BGM_TRACK -> "music-note-bold"
                        PreviewVisual.RESET -> "arrows-clockwise"
                        else -> "sparkle-duotone"
                    }
            val badge =
                when {
                    item?.toggle == true -> "ON"
                    item?.toggle == false -> "OFF"
                    v == PreviewVisual.BGM_TRACK -> (item?.detail ?: "Theme").uppercase()
                    v == PreviewVisual.RESET -> "THEME"
                    else -> ""
                }
            tile(c, 960f, 430f, 368f, lit)
            symbol(c, glyph, 960f, if (badge.isNotEmpty()) 404f else 426f, 178f)
            if (badge.isNotEmpty()) {
                studio.fit(
                    c,
                    badge,
                    960f,
                    552f,
                    38f,
                    260f,
                    if (lit) highlight else muted,
                    CENTER,
                )
            }
            if (lit) {
                studio.sparkle(c, 1188f, 286f, 30f, colors.starGold, 9f)
                studio.sparkle(c, 730f, 524f, 24f, accent, -12f)
            }
        }

    private fun tile(c: Canvas, x: Float, y: Float, size: Float, active: Boolean) {
        val art = pages.art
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
        if (samplesReady && i in SAMPLE_PORTRAITS.indices) {
            c.save()
            c.translate(x, y - size * .128f)
            val portraitScale = (size * .65f / 240f) * 1.15f
            c.scale(portraitScale, portraitScale)
            studio.portrait(c, SAMPLE_PORTRAITS[i])
            c.restore()
        }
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
        }

    private fun gridPreview(c: Canvas) =
        with(paint) {
            val gp = pages.gridPanel
            val games = TileLayout.forPanel(gp, pages.density, overview = false)
            val frameW = if (gp.wide) 780f else 600f
            val frameH = if (gp.wide) 440f else 450f
            val left = 960f - frameW / 2f
            val top = 430f - frameH / 2f
            studio.box(c, left, top, left + frameW, top + frameH, 44f, colors.canvas)
            studio.edge(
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
            studio.box(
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
            studio.box(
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
                studio.box(
                    c,
                    tx - r,
                    ty - r,
                    tx + r,
                    ty + r,
                    corner,
                    if (active) colors.selection else colors.tile,
                )
                studio.edge(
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
        }

    private fun guide(c: Canvas) =
        with(paint) {
            label(c, "Touch controls", 960f, 221f, 84f, font = studio.heavy)
            for (i in 0..2) {
                val x = 960f + (i - 1) * 564
                card(c, i, x, 500f, 280f, i == 1)
                if (i == 2) {
                    icon(c, "caret-left-bold", x - 207, 500f, 67f, highlight)
                    icon(c, "caret-right-bold", x + 207, 500f, 67f, highlight)
                } else {
                    c.drawCircle(x + 111, 591f, 55f, studio.fill(withAlpha(accent, 68)))
                    c.drawCircle(x + 111, 591f, 31f, studio.fill(accent))
                    c.drawCircle(x + 111, 591f, 35f, studio.stroke(Color.WHITE, 5f))
                    if (i == 1) c.drawCircle(x + 111, 591f, 64f, studio.stroke(accent, 5f))
                }
                label(c, listOf("Tap", "Hold", "Swipe")[i], x, 784f, 63f, font = studio.heavy)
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

    companion object {
        internal const val RECYCLE_BARRIER_MS = 96L
        private val SAMPLE_PORTRAITS = listOf("gba", "gbc", "n3ds")

        internal fun previewBackdropSize(widthPx: Int, heightPx: Int): Pair<Int, Int> =
            (widthPx / 2).coerceIn(320, 960) to (heightPx / 2).coerceIn(240, 540)
    }
}
