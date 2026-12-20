package town.aly.kirakira

import android.content.res.Configuration
import kotlin.math.abs

object PanelLayoutTest {
    private fun checkGridGeometry(layout: PanelLayout) {
        val barEdge = PanelLayout.BAR_INSET + PanelLayout.BAR_HEIGHT / 2
        val titleSize = if (layout.wide) 49f else 46f
        val titleY = layout.height - if (layout.wide) 218f else 258f
        val gamesTitleTop = titleY - titleSize * .36f - 22f
        for (overview in listOf(true, false)) {
            var prevTile = Float.MAX_VALUE
            var prevCap = 0
            for (density in TileLayout.Density.entries) {
                val tiles = TileLayout.forPanel(layout, density, overview)
                val cap = tiles.capacity()
                check(tiles.tile < prevTile) {
                    "Expected strictly smaller tiles for $density (wide=${layout.wide}, docked=${layout.docked}, overview=$overview)"
                }
                check(cap >= prevCap) {
                    "Expected non-decreasing capacity for $density (wide=${layout.wide}, docked=${layout.docked}, overview=$overview)"
                }
                prevTile = tiles.tile
                prevCap = cap

                val radius = tiles.tile * .61f
                val minSeparation = tiles.tile * 1.22f
                check(tiles.pitch >= minSeparation) {
                    "Horizontal tile overlap for $density (pitch=${tiles.pitch}, tile=${tiles.tile})"
                }
                check(tiles.step(layout) >= minSeparation) {
                    "Vertical tile overlap for $density (step=${tiles.step(layout)}, tile=${tiles.tile})"
                }

                // Aspect-true game boxes preserve exact clamped proportions and keep neighbor,
                // toolbar, dock, and caption clearances across wide, square, and tall covers.
                check(abs(tiles.boxHeight(layout, 1f) - tiles.tile) < .001f) {
                    "Square game box height drifted from tile size on $density"
                }
                for (aspect in listOf(TileLayout.MIN_BOX_ASPECT, .72f, 1f, 1.40f, TileLayout.MAX_BOX_ASPECT)) {
                    val boxH = tiles.boxHeight(layout, aspect)
                    val boxW = boxH * aspect
                    check(abs(boxW / boxH - aspect) < .0005f) {
                        "Aspect ratio drifted for aspect=$aspect: w=$boxW h=$boxH"
                    }
                    val zoomedSpanX = boxW * .5f * (1f + TileLayout.ZOOM) + boxW * .5f
                    val zoomedSpanY = boxH * .5f * (1f + TileLayout.ZOOM) + boxH * .5f
                    check(zoomedSpanX < tiles.pitch) {
                        "Selected wide game box overlaps neighbor on $density: span=$zoomedSpanX pitch=${tiles.pitch}"
                    }
                    check(zoomedSpanY < tiles.step(layout)) {
                        "Selected tall game box overlaps row on $density: span=$zoomedSpanY step=${tiles.step(layout)}"
                    }
                }

                val sampleCounts =
                    linkedSetOf(1, tiles.columns, tiles.columns + 1, cap - 1, cap)
                        .filter { it in 1..cap }
                for (count in sampleCounts) {
                    for (i in 0 until count) {
                        val x = tiles.x(i, count)
                        val y = tiles.y(i, count, layout)
                        check(abs(x) + radius < layout.width / 2) {
                            "Horizontal clipping: x=$x r=$radius w=${layout.width} ($density, wide=${layout.wide}, docked=${layout.docked}, overview=$overview)"
                        }
                        check(y - radius > barEdge) {
                            "Top toolbar overlap: y=$y r=$radius barEdge=$barEdge ($density, wide=${layout.wide}, docked=${layout.docked}, overview=$overview)"
                        }
                        check(y + radius < layout.height - barEdge) {
                            "QuickTray overlap: y=$y r=$radius h=${layout.height} ($density, wide=${layout.wide}, docked=${layout.docked}, overview=$overview)"
                        }
                        val tickBottom =
                            y + tiles.tile * (TileLayout.TICK_OFFSET - TileLayout.LIFT) + 6f
                        val tallH = tiles.boxHeight(layout, TileLayout.MIN_BOX_ASPECT)
                        val tickGap =
                            tiles.tile * (TileLayout.TICK_OFFSET - .5f * (1f + TileLayout.ZOOM))
                        val tallTickBottom =
                            y -
                                tiles.tile * TileLayout.LIFT +
                                tallH * .5f * (1f + TileLayout.ZOOM) +
                                tickGap +
                                6f
                        if (!overview) {
                            check(y + radius < gamesTitleTop) {
                                "Caption overlap: y=$y r=$radius titleTop=$gamesTitleTop ($density, wide=${layout.wide}, docked=${layout.docked})"
                            }
                            check(y + tallH * .5f * (1f + TileLayout.ZOOM) < gamesTitleTop) {
                                "Tall box body overlaps caption: y=$y tallH=$tallH titleTop=$gamesTitleTop ($density, wide=${layout.wide}, docked=${layout.docked})"
                            }
                            check(tallTickBottom <= maxOf(gamesTitleTop, tickBottom + .01f)) {
                                "Tall box tick overlaps caption: tallTick=$tallTickBottom titleTop=$gamesTitleTop ($density, wide=${layout.wide}, docked=${layout.docked})"
                            }
                        } else {
                            val pinnedBaseline = layout.height - 182f
                            val pinnedPillTop = pinnedBaseline - titleSize * .36f - 22f
                            if (density == TileLayout.Density.LARGE || layout.docked) {
                                check(tickBottom <= pinnedPillTop && tallTickBottom <= pinnedPillTop) {
                                    "Pinned caption pill overlap: tickBottom=$tallTickBottom pinnedPillTop=$pinnedPillTop ($density, wide=${layout.wide}, docked=${layout.docked})"
                                }
                            } else {
                                check(tickBottom <= pinnedBaseline - 22f && tallTickBottom <= pinnedBaseline - 22f) {
                                    "Pinned caption overlap: tickBottom=$tallTickBottom pinnedBaseline=$pinnedBaseline ($density, wide=${layout.wide}, docked=${layout.docked})"
                                }
                            }
                        }
                    }
                    // Verify balanced margins on centered and left-aligned grids.
                    val rows = tiles.usedRows(count)
                    for (line in 0 until rows) {
                        val first = line * tiles.columns
                        val last = first + tiles.rowSize(line, count) - 1
                        if (overview) {
                            check(abs(tiles.x(first, count) + tiles.x(last, count)) < .001f) {
                                "Centered row $line is asymmetric for count=$count ($density)"
                            }
                        } else {
                            check(abs(tiles.x(first, count) - tiles.x(0, count)) < .001f) {
                                "Left-aligned row $line drifted for count=$count ($density)"
                            }
                            if (tiles.rowSize(line, count) == tiles.columns) {
                                check(abs(tiles.x(first, count) + tiles.x(last, count)) < .001f) {
                                    "Full left-aligned row $line is asymmetric ($density)"
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun checkDockedDetection() {
        // Handheld dual-screen panels (Duo Lite / AYN Thor) must never trigger docked mode.
        check(!PanelLayout.isDockedDisplay(wide = false, widthPx = 1280, heightPx = 960, densityDpi = 360, dualScreen = true))
        check(!PanelLayout.isDockedDisplay(wide = false, widthPx = 1280, heightPx = 960, densityDpi = 160, dualScreen = false))
        check(!PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 320, dualScreen = true))
        check(!PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 400, dualScreen = false))
        check(!PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 320, dualScreen = false, xdpi = 367f, ydpi = 367f))
        // Credible physical handheld dimensions override low logical DPI.
        check(!PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 240, dualScreen = false, xdpi = 367f, ydpi = 367f))
        // High-DPI smartphones must stay handheld.
        check(!PanelLayout.isDockedDisplay(wide = true, widthPx = 2400, heightPx = 1080, densityDpi = 420, dualScreen = false, xdpi = 395f, ydpi = 395f))
        check(!PanelLayout.isDockedDisplay(wide = true, widthPx = 3120, heightPx = 1440, densityDpi = 560, dualScreen = false, xdpi = 512f, ydpi = 512f))
        // Small 720p displays must stay handheld.
        check(!PanelLayout.isDockedDisplay(wide = true, widthPx = 1280, heightPx = 720, densityDpi = 160, dualScreen = false))

        // External / docked monitors, TVs, and large tablets trigger docked scaling.
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 160))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 213))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 240))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 320, uiModeType = Configuration.UI_MODE_TYPE_TELEVISION))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 320, uiModeType = Configuration.UI_MODE_TYPE_DESK))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 320, externalDisplay = true))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 320, xdpi = 147f, ydpi = 147f))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 2560, heightPx = 1440, densityDpi = 320))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 3840, heightPx = 2160, densityDpi = 480))
        // 4K external presentation gets docked scaling even while dual-screen presentation is attached.
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 3840, heightPx = 2160, densityDpi = 480, dualScreen = true))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 160, dualScreen = true, xdpi = 96f, ydpi = 96f))
        // 1080p external presentation at 160 logical DPI with unknown physical DPI gets docked scaling.
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 1920, heightPx = 1080, densityDpi = 160, dualScreen = true))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 3440, heightPx = 1440, densityDpi = 320))
        check(PanelLayout.isDockedDisplay(wide = true, widthPx = 2560, heightPx = 1600, densityDpi = 320))

        // Docked compact provides 5-row scaling.
        val dockedCompact = TileLayout.forPanel(wide = true, density = TileLayout.Density.COMPACT, overview = false, docked = true)
        check(dockedCompact.rows == 5 && dockedCompact.columns == 10)
    }

    private fun checkDensityPreferences() {
        val fresh = Preferences.create()
        check(TileLayout.Density.read(fresh) == TileLayout.Density.MEDIUM)

        val legacyFalse = Preferences.create()
        legacyFalse.edit().putBoolean(TileLayout.Density.LEGACY_PREF_KEY, false).apply()
        check(TileLayout.Density.read(legacyFalse) == TileLayout.Density.MEDIUM)

        val legacyTrue = Preferences.create()
        legacyTrue.edit().putBoolean(TileLayout.Density.LEGACY_PREF_KEY, true).apply()
        check(TileLayout.Density.read(legacyTrue) == TileLayout.Density.COMPACT)

        for (density in TileLayout.Density.entries) {
            TileLayout.Density.write(fresh, density)
            check(TileLayout.Density.read(fresh) == density)
            check(fresh.getBoolean(TileLayout.Density.LEGACY_PREF_KEY, false) == (density == TileLayout.Density.COMPACT))
        }

        // Unknown value falls back gracefully to legacy dense flag.
        fresh.edit().putString(TileLayout.Density.PREF_KEY, "UNKNOWN").putBoolean(TileLayout.Density.LEGACY_PREF_KEY, true).apply()
        check(TileLayout.Density.read(fresh) == TileLayout.Density.COMPACT)
        fresh.edit().putBoolean(TileLayout.Density.LEGACY_PREF_KEY, false).apply()
        check(TileLayout.Density.read(fresh) == TileLayout.Density.MEDIUM)

        // Malformed stored preference types must fall back safely without throwing ClassCastException.
        val malformed = Preferences.create()
        malformed.edit().putBoolean(TileLayout.Density.PREF_KEY, true).apply()
        check(TileLayout.Density.read(malformed) == TileLayout.Density.MEDIUM)
        val malformedLegacy = Preferences.create()
        malformedLegacy.edit().putString(TileLayout.Density.LEGACY_PREF_KEY, "yes").apply()
        check(TileLayout.Density.read(malformedLegacy) == TileLayout.Density.MEDIUM)

        // Cycling order: LARGE -> MEDIUM -> COMPACT -> LARGE.
        check(TileLayout.Density.LARGE.next() == TileLayout.Density.MEDIUM)
        check(TileLayout.Density.MEDIUM.next() == TileLayout.Density.COMPACT)
        check(TileLayout.Density.COMPACT.next() == TileLayout.Density.LARGE)
        check(TileLayout.Density.LARGE.next(-1) == TileLayout.Density.COMPACT)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        // Include small windows, noninteger scales, square, 16:10, 4K and ultrawide panels.
        for (width in listOf(480, 960, 1240, 1280, 1600, 1920, 2560, 3440, 3840)) {
            for (height in listOf(480, 720, 800, 960, 1080, 1200, 1440, 1600, 2160)) {
                for (wide in listOf(true, false)) {
                    for (docked in if (wide) listOf(false, true) else listOf(false)) {
                        val layout = PanelLayout(wide, width, height, docked)
                        check(layout.inset >= 0 && layout.extraHeight >= 0)
                        check(abs(layout.width * layout.scale - width) < .001f)
                        check(abs(layout.height * layout.scale - height) < .001f)
                        for (rows in 2..5) {
                            check(abs(layout.rowGap(rows) * (rows + 1) - layout.extraHeight) < .001f)
                        }
                        checkGridGeometry(layout)
                        val center = if (wide) 960f else 640f
                        check(abs(layout.contentX(width / 2f) - center) < .001f)
                        for (x in listOf(0f, 100f, center, 2 * center)) {
                            val pixel = (layout.inset + x) * layout.scale
                            check(abs(layout.contentX(pixel) - x) < .001f)
                        }
                    }
                }
            }
        }
        checkDockedDetection()
        checkDensityPreferences()
        checkBoxAspectContracts()
        println("Panel scale, docked scaling, 3-level density geometry and touch alignment passed")
    }

    private fun checkBoxAspectContracts() {
        check(TileLayout.clampBoxAspect(0f) == 1f)
        check(TileLayout.clampBoxAspect(-3f) == 1f)
        check(TileLayout.clampBoxAspect(Float.NaN) == 1f)
        check(TileLayout.clampBoxAspect(Float.POSITIVE_INFINITY) == 1f)
        check(TileLayout.clampBoxAspect(.40f) == TileLayout.MIN_BOX_ASPECT)
        check(TileLayout.clampBoxAspect(2.20f) == TileLayout.MAX_BOX_ASPECT)
        check(abs(TileLayout.clampBoxAspect(1.42f) - 1.42f) < .0001f)
        check(abs(Platform.defaultBoxAspect("snes") - 1.40f) < .0001f)
        check(abs(Platform.defaultBoxAspect("n64") - 1.40f) < .0001f)
        check(abs(Platform.defaultBoxAspect("sfc") - .72f) < .0001f)
        check(abs(Platform.defaultBoxAspect("switch") - .72f) < .0001f)
        check(abs(Platform.defaultBoxAspect("gc") - .72f) < .0001f)
        check(abs(Platform.defaultBoxAspect("gbc") - 1f) < .0001f)
        check(abs(Platform.defaultBoxAspect("psx") - 1f) < .0001f)
    }
}
