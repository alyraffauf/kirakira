package town.aly.kirakira

import android.content.res.Configuration
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

/**
 * Model-based property tests for three-level grid zoom (TileLayout.Density) and external/docked
 * display scaling (PanelLayout.isDockedDisplay).
 */
object DisplayScalingProperties {
    private enum class PrefOp {
        SET_LARGE,
        SET_MEDIUM,
        SET_COMPACT,
        CYCLE_FORWARD,
        CYCLE_BACKWARD,
        LEGACY_TRUE,
        LEGACY_FALSE,
        CORRUPT_DENSITY_BOOL,
        CORRUPT_DENSITY_STR,
        CORRUPT_LEGACY_STR,
    }

    fun run(seed: Long, cases: Int) {
        // 1. Density persistence, cycling, legacy migration, and malformed preference resilience.
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(lists().of(arbitrary().enumValues(PrefOp::class.java)).ofSizeBetween(1, 40))
            .checkAssert { trace ->
                val prefs = Preferences.create()
                var expectedDensity = TileLayout.Density.MEDIUM
                var hasExplicitValidDensity = false
                var legacyDense = false

                fun verify() {
                    val actual = TileLayout.Density.read(prefs)
                    val modelExpected =
                        if (hasExplicitValidDensity) expectedDensity
                        else if (legacyDense) TileLayout.Density.COMPACT else TileLayout.Density.MEDIUM
                    check(actual == modelExpected) {
                        "Density read mismatch: expected=$modelExpected actual=$actual"
                    }
                }

                verify()
                for (op in trace) {
                    when (op) {
                        PrefOp.SET_LARGE -> {
                            TileLayout.Density.write(prefs, TileLayout.Density.LARGE)
                            expectedDensity = TileLayout.Density.LARGE
                            hasExplicitValidDensity = true
                            legacyDense = false
                        }
                        PrefOp.SET_MEDIUM -> {
                            TileLayout.Density.write(prefs, TileLayout.Density.MEDIUM)
                            expectedDensity = TileLayout.Density.MEDIUM
                            hasExplicitValidDensity = true
                            legacyDense = false
                        }
                        PrefOp.SET_COMPACT -> {
                            TileLayout.Density.write(prefs, TileLayout.Density.COMPACT)
                            expectedDensity = TileLayout.Density.COMPACT
                            hasExplicitValidDensity = true
                            legacyDense = true
                        }
                        PrefOp.CYCLE_FORWARD -> {
                            val cur = TileLayout.Density.read(prefs)
                            val next = cur.next(1)
                            check(next != cur)
                            check(next.next(1).next(1) == cur)
                            TileLayout.Density.write(prefs, next)
                            expectedDensity = next
                            hasExplicitValidDensity = true
                            legacyDense = next == TileLayout.Density.COMPACT
                        }
                        PrefOp.CYCLE_BACKWARD -> {
                            val cur = TileLayout.Density.read(prefs)
                            val prev = cur.next(-1)
                            check(prev.next(1) == cur)
                            TileLayout.Density.write(prefs, prev)
                            expectedDensity = prev
                            hasExplicitValidDensity = true
                            legacyDense = prev == TileLayout.Density.COMPACT
                        }
                        PrefOp.LEGACY_TRUE -> {
                            prefs.edit().remove(TileLayout.Density.PREF_KEY).putBoolean(TileLayout.Density.LEGACY_PREF_KEY, true).apply()
                            hasExplicitValidDensity = false
                            legacyDense = true
                        }
                        PrefOp.LEGACY_FALSE -> {
                            prefs.edit().remove(TileLayout.Density.PREF_KEY).putBoolean(TileLayout.Density.LEGACY_PREF_KEY, false).apply()
                            hasExplicitValidDensity = false
                            legacyDense = false
                        }
                        PrefOp.CORRUPT_DENSITY_BOOL -> {
                            prefs.edit().putBoolean(TileLayout.Density.PREF_KEY, true).apply()
                            hasExplicitValidDensity = false
                        }
                        PrefOp.CORRUPT_DENSITY_STR -> {
                            prefs.edit().putString(TileLayout.Density.PREF_KEY, "ULTRA_GIGANTIC").apply()
                            hasExplicitValidDensity = false
                        }
                        PrefOp.CORRUPT_LEGACY_STR -> {
                            prefs.edit().remove(TileLayout.Density.PREF_KEY).putString(TileLayout.Density.LEGACY_PREF_KEY, "yes").apply()
                            hasExplicitValidDensity = false
                            legacyDense = false
                        }
                    }
                    verify()
                }
            }

        // 2. Geometry invariants across all 18 (wide, docked, density, overview) shapes & item counts.
        val shapeGen =
            integers().between(0, 2).zip(
                arbitrary().enumValues(TileLayout.Density::class.java),
                booleans().all(),
            ) { panelKind, density, overview -> Triple(panelKind, density, overview) }

        qt()
            .withFixedSeed(seed xor 0x1111L)
            .withExamples(cases)
            .forAll(shapeGen, integers().between(1, 60))
            .checkAssert { (panelKind, density, overview), rawCount ->
                val panel =
                    when (panelKind) {
                        0 -> PanelLayout(wide = false, widthPx = 1280, heightPx = 960, docked = false)
                        1 -> PanelLayout(wide = true, widthPx = 1920, heightPx = 1080, docked = false)
                        else -> PanelLayout(wide = true, widthPx = 3840, heightPx = 2160, docked = true)
                    }
                val layout = TileLayout.forPanel(panel.wide, density, overview, panel.docked)
                val count = minOf(rawCount, layout.capacity())
                val centerX = panel.width / 2f
                val halfTile = layout.tile / 2f

                for (i in 0 until count) {
                    val cx = centerX + layout.x(i, count)
                    val cy = layout.y(i, count, panel)
                    // Tile stays strictly inside horizontal panel bounds and below top status bar.
                    check(cx - halfTile >= 0f && cx + halfTile <= panel.width) {
                        "Tile $i horizontal overflow on $panelKind/$density/$overview: cx=$cx half=$halfTile w=${panel.width}"
                    }
                    check(cy - halfTile >= PanelLayout.BAR_HEIGHT - 1f) {
                        "Tile $i overlapped top bar on $panelKind/$density/$overview: top=${cy - halfTile}"
                    }
                    check(cy + halfTile <= panel.height) {
                        "Tile $i overflowed bottom on $panelKind/$density/$overview: bottom=${cy + halfTile} h=${panel.height}"
                    }
                    // Adjacent tiles in same row never overlap horizontally.
                    val col = i % layout.columns
                    if (col + 1 < layout.rowSize(i / layout.columns, count)) {
                        val nextCx = centerX + layout.x(i + 1, count)
                        check(nextCx - cx >= layout.tile + 8f) {
                            "Tiles $i and ${i + 1} too close horizontally: dx=${nextCx - cx} tile=${layout.tile}"
                        }
                    }
                    // Adjacent rows never overlap vertically.
                    val row = i / layout.columns
                    if (row + 1 < layout.usedRows(count)) {
                        val nextCy = layout.y((row + 1) * layout.columns, count, panel)
                        check(nextCy - cy >= layout.tile + 8f) {
                            "Rows $row and ${row + 1} too close vertically: dy=${nextCy - cy} tile=${layout.tile}"
                        }
                    }
                }
                // Monotonicity: COMPACT capacity >= MEDIUM capacity >= LARGE capacity.
                val capLarge = TileLayout.forPanel(panel.wide, TileLayout.Density.LARGE, overview, panel.docked).capacity()
                val capMed = TileLayout.forPanel(panel.wide, TileLayout.Density.MEDIUM, overview, panel.docked).capacity()
                val capComp = TileLayout.forPanel(panel.wide, TileLayout.Density.COMPACT, overview, panel.docked).capacity()
                check(capComp >= capMed && capMed >= capLarge) {
                    "Capacity monotonicity violated: large=$capLarge med=$capMed compact=$capComp"
                }
            }

        // 3. Docked display classification invariants across arbitrary display metrics.
        val resGen =
            integers().between(640, 4096).zip(integers().between(480, 2400), ::Pair)
        val dpiGen =
            integers().between(120, 640).zip(
                integers().between(0, 600),
                integers().between(0, 600),
            ) { dpi, xdpi, ydpi -> Triple(dpi, xdpi.toFloat(), ydpi.toFloat()) }
        val flagsGen =
            booleans().all().zip(
                booleans().all(),
                arbitrary().pick(
                    listOf(
                        Configuration.UI_MODE_TYPE_NORMAL,
                        Configuration.UI_MODE_TYPE_TELEVISION,
                        Configuration.UI_MODE_TYPE_DESK,
                    )
                ),
            ) { dual, ext, mode -> Triple(dual, ext, mode) }

        qt()
            .withFixedSeed(seed xor 0x2222L)
            .withExamples(cases)
            .forAll(resGen, dpiGen, flagsGen)
            .checkAssert { (w, h), (dpi, xdpi, ydpi), (dual, ext, uiMode) ->
                val wide = w.toFloat() / h.toFloat() >= 1.55f
                val docked =
                    PanelLayout.isDockedDisplay(
                        wide = wide,
                        widthPx = w,
                        heightPx = h,
                        densityDpi = dpi,
                        uiModeType = uiMode,
                        dualScreen = dual,
                        externalDisplay = ext,
                        xdpi = xdpi,
                        ydpi = ydpi,
                    )
                if (!wide || w < 1920 || h < 1080) {
                    check(!docked) { "Sub-1080p or non-wide display must never be docked ($w x $h, wide=$wide)" }
                } else {
                    if (
                        uiMode == Configuration.UI_MODE_TYPE_TELEVISION ||
                            uiMode == Configuration.UI_MODE_TYPE_DESK ||
                            ext
                    ) {
                        check(docked) { "TV/Desk/External >=1080p wide display must be docked" }
                    } else if (xdpi in 50f..1000f && ydpi in 50f..1000f) {
                        val diagSq = (w / xdpi) * (w / xdpi) + (h / ydpi) * (h / ydpi)
                        if (diagSq in 9f..72.25f) {
                            check(!docked) {
                                "Credible handheld physical size (diagSq=$diagSq) must NOT be docked in normal UI mode"
                            }
                        } else if (diagSq in 100f..14_400f) {
                            check(docked) {
                                "Credible >=10in monitor physical size (diagSq=$diagSq) must be docked"
                            }
                        }
                    }
                }
            }

        // 4. Aspect-true game box sizing invariants across arbitrary cover dimensions and grids.
        val coverGen = integers().between(32, 2400).zip(integers().between(32, 2400), ::Pair)
        qt()
            .withFixedSeed(seed xor 0x4444L)
            .withExamples(cases)
            .forAll(shapeGen, coverGen)
            .checkAssert { (panelKind, density, overview), (coverW, coverH) ->
                val panel =
                    when (panelKind) {
                        0 -> PanelLayout(wide = false, widthPx = 1280, heightPx = 960, docked = false)
                        1 -> PanelLayout(wide = true, widthPx = 1920, heightPx = 1080, docked = false)
                        else -> PanelLayout(wide = true, widthPx = 3840, heightPx = 2160, docked = true)
                    }
                val layout = TileLayout.forPanel(panel.wide, density, overview, panel.docked)
                val clamped = TileLayout.clampBoxAspect(coverW.toFloat() / coverH.toFloat())
                check(clamped in TileLayout.MIN_BOX_ASPECT..TileLayout.MAX_BOX_ASPECT)
                val boxH = layout.boxHeight(panel, clamped)
                val boxW = boxH * clamped
                check(boxH > 0f && boxW > 0f)
                check(kotlin.math.abs(boxW / boxH - clamped) < .0005f) {
                    "Box ratio drifted: w=$boxW h=$boxH clamped=$clamped"
                }
                check(boxW * (1f + TileLayout.ZOOM * .5f) < layout.pitch) {
                    "Zoomed box width exceeded column pitch: w=$boxW pitch=${layout.pitch}"
                }
                check(boxH * (1f + TileLayout.ZOOM * .5f) < layout.step(panel)) {
                    "Zoomed box height exceeded row step: h=$boxH step=${layout.step(panel)}"
                }
            }
    }
}
