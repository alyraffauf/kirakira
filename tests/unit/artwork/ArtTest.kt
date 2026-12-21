package town.aly.kirakira

import java.io.File

object ArtTest {
    private fun game(name: String): Entry {
        val e = Entry(Fixtures.ADVANCE, File(name + ".gba"), emptyMap())
        e.hero = File(name + ".png")
        return e
    }

    private fun customArtSurvivesScrapeAndRestoresEligibleFallbacks() {
        val entry = game("Curated")
        val curatedHero = entry.hero
        val customCover = File("custom-cover.png")
        val customHero = File("custom-hero.png")
        val cover = File("downloaded-cover.png")
        val logo = File("logo.png")
        entry.overrideArtwork(customCover, customHero)
        check(entry.mergeArtwork(cover, File("downloaded-hero.png"), logo) { it == null })
        check(entry.cover == customCover && entry.hero == customHero)
        entry.overrideArtwork(null, null)
        check(entry.cover == cover && entry.hero == curatedHero && entry.logo == logo)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        customArtSurvivesScrapeAndRestoresEligibleFallbacks()
        val b = Browser()
        val id = b.shelf.create("Favorites")
        val first = game("A")
        val second = game("B")
        val original = Entry(id, "Favorites")
        for (e in listOf(first, second)) {
            b.index.put(e.key, e)
            b.shelf.add(id, e.key)
        }
        b.index.put(id, original)
        b.shelf.add(Shelf.TRAY, id)
        b.refreshTray()
        b.open(id)
        original.count = b.items.size
        FolderArt.select(original, b.items, null, null)
        b.beginMove()
        b.go(1)
        b.finishMove(true)
        b.open(Shelf.HOME)
        val home = checkNotNull(b.selected())
        if (
            second.hero != home.cover ||
                first.hero != home.hero ||
                !(listOf(second.hero) == home.previews)
        ) {
            throw AssertionError(
                "Expected B tile, A banner and B preview after moving A past B, got " +
                    home.cover +
                    ", " +
                    home.hero +
                    ", " +
                    home.previews
            )
        }
        if (b.tray[0] !== home || home === original || home.count != 2) {
            throw AssertionError("Home and tray must share a fresh folder for the artwork caches")
        }

        // Distinct series dedup skips twin editions when other games are available.
        val gba = Entry("gba", "Game Boy Advance", Fixtures.ADVANCE)
        val entries =
            listOf(
                "Castlevania - Aria of Sorrow",
                "DemiKids - Dark Version",
                "DemiKids - Light Version",
                "Donkey Kong Country",
                "Fire Emblem",
                "Golden Sun",
                "Metroid Fusion",
                "Zelda - Minish Cap",
            ).map { title ->
                Entry(Fixtures.ADVANCE, File("$title.gba"), emptyMap()).apply {
                    cover = File("covers/$title.png")
                    hero = File("heroes/$title.jpg")
                }
            }
        entries[5].lastPlayed = 500L // Golden Sun played most recently -> center cover + ambient wash
        FolderArt.select(gba, entries, null, null)
        if (gba.hero != entries[5].cover || gba.ambient != entries[5].hero) {
            throw AssertionError("Expected last-played Golden Sun as center cover & ambient wash")
        }
        val demiCount = gba.previews.count { it.name.startsWith("DemiKids") }
        if (gba.previews.size != 4 || demiCount > 1) {
            throw AssertionError("Expected 4 distinct-series flanks, got ${gba.previews}")
        }

        // Loaded Browser: refreshFoldersFor updates overlapping system + custom folders + tray,
        // preserves unchanged snapshots, keeps focus, and survives an out-of-range cursor.
        val loaded = Browser()
        val sysFolder = Entry(Fixtures.ADVANCE.folder, "GBA", Fixtures.ADVANCE)
        val lib =
            Library().apply {
                games.addAll(entries)
                systems.add(sysFolder)
            }
        val customId = loaded.shelf.create("Picked")
        loaded.shelf.add(customId, entries[0].key)
        loaded.shelf.add(customId, entries[7].key)
        loaded.shelf.add(Shelf.TRAY, Fixtures.ADVANCE.folder)
        loaded.shelf.add(Shelf.TRAY, customId)
        loaded.rebuild(lib)
        loaded.open(Shelf.HOME)
        loaded.focus(customId)

        val sysBefore = checkNotNull(loaded.index[Fixtures.ADVANCE.folder])
        val customBefore = checkNotNull(loaded.index[customId])
        // Updating a game not in the custom folder updates GBA only and retains custom snapshot.
        entries[6].lastPlayed = 900L
        loaded.refreshFoldersFor(entries[6])
        val sysAfter = checkNotNull(loaded.index[Fixtures.ADVANCE.folder])
        if (sysAfter === sysBefore || sysAfter.hero != entries[6].cover || sysAfter.ambient != entries[6].hero) {
            throw AssertionError("Expected GBA folder to refresh to last-played Metroid Fusion")
        }
        if (loaded.tray[0] !== sysAfter) {
            throw AssertionError("Tray must share refreshed system folder Entry")
        }
        if (loaded.index[customId] !== customBefore || loaded.selected() !== customBefore) {
            throw AssertionError("Unrelated folder snapshot and Home focus must stay intact")
        }
        // Playing a game present in both folders refreshes both, even if cursor was out of range.
        loaded.cursor = 99
        entries[7].lastPlayed = 1000L
        loaded.refreshFoldersFor(entries[7])
        val sysBoth = checkNotNull(loaded.index[Fixtures.ADVANCE.folder])
        val customBoth = checkNotNull(loaded.index[customId])
        if (sysBoth.hero != entries[7].cover || customBoth.hero != entries[7].cover) {
            throw AssertionError("Expected both system and custom folders to reflect new last-played game")
        }
        if (loaded.cursor !in loaded.items.indices) {
            throw AssertionError("Cursor must stay clamped after refreshFoldersFor")
        }
        // Re-running with no art change must not allocate a fresh Entry or churn caches.
        loaded.refreshFoldersFor(entries[7])
        if (loaded.index[Fixtures.ADVANCE.folder] !== sysBoth || loaded.index[customId] !== customBoth) {
            throw AssertionError("Unchanged folder snapshots must be retained")
        }

        // Porcelain backdrop uses uniform center-crop scaling so circles never squash on 4:3 panels.
        for ((bw, bh) in listOf(1920 to 1080, 960 to 540, 1280 to 960, 640 to 480, 2560 to 1080, 800 to 800, 720 to 960)) {
            val t = Porcelain.backdropTransform(bw, bh)
            val expectedScale = maxOf(bw / 1920f, bh / 1080f)
            if (kotlin.math.abs(t.scale - expectedScale) > 1e-5f) {
                throw AssertionError("Expected uniform scale $expectedScale for ${bw}x$bh, got ${t.scale}")
            }
            val cx = t.tx + 960f * t.scale
            val cy = t.ty + 540f * t.scale
            if (kotlin.math.abs(cx - bw * 0.5f) > 1e-3f || kotlin.math.abs(cy - bh * 0.5f) > 1e-3f) {
                throw AssertionError("Backdrop center misaligned for ${bw}x$bh: ($cx, $cy)")
            }
            if (t.tx > 1e-3f || t.ty > 1e-3f || t.tx + 1920f * t.scale < bw - 1e-3f || t.ty + 1080f * t.scale < bh - 1e-3f) {
                throw AssertionError("Backdrop did not cover ${bw}x$bh: $t")
            }
        }

        // Artwork foreground trim retains visible/active scenes and evicts non-visible entries.
        val active = entries[0]
        val swipeNeighbor = entries[1]
        val currentScene = entries[2]
        val offscreen = entries[3]
        if (
            !Artwork.shouldKeepOnTrim(active, active, swipeNeighbor, currentScene) ||
                !Artwork.shouldKeepOnTrim(swipeNeighbor, active, swipeNeighbor, currentScene) ||
                !Artwork.shouldKeepOnTrim(currentScene, active, swipeNeighbor, currentScene)
        ) {
            throw AssertionError("Visible/active scenes must be retained during trimVisible")
        }
        if (Artwork.shouldKeepOnTrim(offscreen, active, swipeNeighbor, currentScene)) {
            throw AssertionError("Non-visible cached scenes must be evicted during trimVisible")
        }

        // Gallery cards preserve wide/square/tall box proportions and lock lead card to center X.
        val (snesW, snesH) = Artwork.Scene.galleryCardSize(560, 400, 415f, 444f)
        val (gbW, gbH) = Artwork.Scene.galleryCardSize(400, 400, 415f, 444f)
        val (gcW, gcH) = Artwork.Scene.galleryCardSize(400, 560, 415f, 444f)
        check(snesW > snesH && kotlin.math.abs(gbW - gbH) < 1e-3f && gcH > gcW) {
            "Expected wide/square/tall gallery card ratios, got SNES=${snesW}x$snesH GB=${gbW}x$gbH GC=${gcW}x$gcH"
        }
        check(snesH <= 444f && gbH <= 444f && gcH <= 444f) {
            "Gallery card height exceeded stage ceiling"
        }
        for (galleryW in listOf(1080, 1600)) {
            for (flanks in 0..4) {
                val flankWidths = FloatArray(flanks) { idx -> if (idx < 2) snesW * 0.85f else snesW * 0.72f }
                val centers =
                    Artwork.Scene.galleryCardCenters(
                        galleryW = galleryW,
                        mainW = snesW,
                        flankWidths = flankWidths,
                        wide = galleryW > 1200,
                    )
                check(centers.size == flanks + 1 && kotlin.math.abs(centers[0] - galleryW * 0.5f) < 1e-3f) {
                    "Lead gallery card must stay centered for flanks=$flanks on width=$galleryW: ${centers.toList()}"
                }
                for (i in flankWidths.indices) {
                    val halfW = flankWidths[i] * 0.5f
                    check(centers[i + 1] - halfW >= 0f && centers[i + 1] + halfW <= galleryW.toFloat()) {
                        "Flank card $i overflowed gallery width $galleryW: center=${centers[i + 1]}, w=${flankWidths[i]}"
                    }
                }
            }
        }

        check(Studio.displayFallbackTitle("mario_kart_super_circuit") == "mario kart super circuit")
        check(Studio.displayFallbackTitle("Chrono Trigger") == "Chrono Trigger")

        // Bloom 3-slice metrics cover the full downward shadow and blur margin for every capsule height.
        for (h in listOf(72f, 78f, 82f, 84f, 96f, PanelLayout.BAR_HEIGHT)) {
            val m = Bloom.sliceMetrics(h)
            val blur = h * 0.095f * 2.5f
            check(m.padX >= 1f + blur) { "padX ${m.padX} clipped shadow for height $h" }
            check(m.padBottom >= 5f + h * 0.085f + blur) { "padBottom ${m.padBottom} clipped shadow for height $h" }
            check(m.padTop >= 4) { "padTop ${m.padTop} too small for rim stroke at height $h" }
            check(m.bitmapWidth == m.padX * 2 + m.cap * 2 + m.centerPad * 2 + m.centerSlice)
            check(m.bitmapHeight >= m.padTop + h.toInt() + m.padBottom)
        }

        // PagePreview renders backdrops at half-res ARGB_8888 clamped to 960x540 (-75% RAM).
        check(PagePreview.previewBackdropSize(1920, 1080) == (960 to 540))
        check(PagePreview.previewBackdropSize(2560, 1440) == (960 to 540))
        check(PagePreview.previewBackdropSize(1280, 960) == (640 to 480))
        check(PagePreview.previewBackdropSize(400, 300) == (320 to 240))

        verifyGameBoxAsymmetricPaddingAndDensity()
        verifyImageFilesCoverCrop()
        verifyScenePosterCap()
    }

    private fun verifyGameBoxAsymmetricPaddingAndDensity() {
        check(Studio.gameBoxMaxInner(TileLayout.Density.COMPACT, wideGrid = true, lowRam = false) == 160)
        check(Studio.gameBoxMaxInner(TileLayout.Density.MEDIUM, wideGrid = true, lowRam = false) == 200)
        check(Studio.gameBoxMaxInner(TileLayout.Density.LARGE, wideGrid = true, lowRam = false) == 256)
        check(Studio.gameBoxMaxInner(TileLayout.Density.LARGE, wideGrid = false, lowRam = false) == 224)
        check(Studio.gameBoxMaxInner(TileLayout.Density.LARGE, wideGrid = true, lowRam = true) == 224)

        for (maxInner in listOf(160, 200, 224, 256)) {
            for (aspect in listOf(0.68f, 0.72f, 1.0f, 1.38f, 1.44f)) {
                val m = Studio.gameBoxMetrics(aspect, maxInner)
                val topMargin = m.cy - m.bodyH * .5f
                val bottomMargin = m.bmpH - (m.cy + m.bodyH * .5f)
                val sideMargin = m.cx - m.bodyW * .5f
                check(topMargin >= Studio.BOX_PAD_TOP - 0.5f && bottomMargin >= Studio.BOX_PAD_BOTTOM - 0.5f) {
                    "Shadow margins too tight for aspect=$aspect maxInner=$maxInner: top=$topMargin bottom=$bottomMargin"
                }
                check(sideMargin >= Studio.BOX_PAD_SIDE - 0.5f) {
                    "Side margin too tight for aspect=$aspect maxInner=$maxInner: side=$sideMargin"
                }
                check(bottomMargin > topMargin + 15f) {
                    "Expected asymmetric bottom > top shadow margin, got top=$topMargin bottom=$bottomMargin"
                }
                check(m.bodyOffsetY > 0f) { "bodyOffsetY must shift bitmap downward when padBottom > padTop" }

                // Verify drawBox alignment: body top/bottom must land symmetrically around y.
                val y = 420f
                val boxH = 180f
                val drawnH = boxH / m.bodyFractionY
                val bmpTop = y + m.bodyOffsetY * drawnH - drawnH * .5f
                val scaleY = drawnH / m.bmpH
                val screenBodyTop = bmpTop + (m.cy - m.bodyH * .5f) * scaleY
                val screenBodyBottom = bmpTop + (m.cy + m.bodyH * .5f) * scaleY
                check(kotlin.math.abs(screenBodyTop - (y - boxH * .5f)) < 1e-3f) {
                    "Body top misaligned: $screenBodyTop vs ${y - boxH * .5f}"
                }
                check(kotlin.math.abs(screenBodyBottom - (y + boxH * .5f)) < 1e-3f) {
                    "Body bottom misaligned: $screenBodyBottom vs ${y + boxH * .5f}"
                }
            }
        }
        // Compact square box must save >50% pixels compared to legacy 256 + 68 symmetric padding.
        val compactSq = Studio.gameBoxMetrics(1.0f, 160)
        val legacyPixels = (256 + 19 + 68) * (256 + 19 + 68)
        check(compactSq.bmpW * compactSq.bmpH * 2 < legacyPixels) {
            "Expected >50% pixel reduction on Compact GameBox, got ${compactSq.bmpW}x${compactSq.bmpH}"
        }
    }

    private fun verifyImageFilesCoverCrop() {
        // Larger tall source (4:3) into wide poster (1856x918): crops top/bottom to exact 1856x918.
        val tall = ImageFiles.coverDecodePlan(4000, 3000, 1856, 918)
        check(tall.targetWidth == 1856 && tall.targetHeight == 1392)
        val tallCrop = checkNotNull(tall.crop)
        check(tallCrop.width == 1856 && tallCrop.height == 918 && tallCrop.left == 0 && tallCrop.top == 237)

        // Larger panoramic source (4:1) into wide poster: crops left/right to exact 1856x918.
        val wide = ImageFiles.coverDecodePlan(4000, 1000, 1856, 918)
        check(wide.targetWidth == 3672 && wide.targetHeight == 918)
        val wideCrop = checkNotNull(wide.crop)
        check(wideCrop.width == 1856 && wideCrop.height == 918 && wideCrop.top == 0 && wideCrop.left == 908)

        // Matching aspect (16:9 -> 16:9): no crop needed.
        val exact = ImageFiles.coverDecodePlan(1920, 1080, 1280, 720)
        check(exact.targetWidth == 1280 && exact.targetHeight == 720 && exact.crop == null)

        // Source smaller than target: never upscales, crops proportionally to target aspect!
        val smallTall = ImageFiles.coverDecodePlan(600, 800, 1856, 918)
        check(smallTall.targetWidth == 600 && smallTall.targetHeight == 800)
        val smallTallCrop = checkNotNull(smallTall.crop)
        check(smallTallCrop.width == 600 && smallTallCrop.height == 297)

        val smallWide = ImageFiles.coverDecodePlan(800, 200, 1280, 960)
        check(smallWide.targetWidth == 800 && smallWide.targetHeight == 200)
        val smallWideCrop = checkNotNull(smallWide.crop)
        check(smallWideCrop.width == 267 && smallWideCrop.height == 200)
    }

    private fun verifyScenePosterCap() {
        val (w720, h720) = Artwork.Scene.cappedPosterSize(1856f, 918f, 1280f / 1920f)
        check(w720 == 1237 && h720 == 612)
        val (w1080, h1080) = Artwork.Scene.cappedPosterSize(1856f, 918f, 1f)
        check(w1080 == 1856 && h1080 == 918)
        // 4K docked display (scale = 2.0) must cap to 1080p budget (1856x918).
        val (w4k, h4k) = Artwork.Scene.cappedPosterSize(1856f, 918f, 2f)
        check(w4k == 1856 && h4k == 918)
        // Ultrawide 4K stays within 1856x918 preserving aspect.
        val (wUltra, hUltra) = Artwork.Scene.cappedPosterSize(2400f, 918f, 2f)
        check(wUltra <= 1856 && hUltra <= 918 && wUltra > hUltra)
    }
}
