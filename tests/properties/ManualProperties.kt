package town.aly.kirakira

import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import org.kxml2.io.KXmlParser
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

/**
 * Model-based property tests for CompanionManual:
 * - Page navigation, clamping, save-only-after-render persistence, and malformed-pref tolerance.
 * - PDF render target sizing (strictly <= maxPixels, positive dimensions, aspect preservation).
 * - Pan clamping and swipe-to-flip direction thresholds.
 * - ES-DE > Cocoon and PDF > image manual discovery precedence.
 */
object ManualProperties {
    private enum class Op {
        STEP,
        JUMP,
        RENDER_OK,
        RENDER_FAIL,
        REOPEN,
        TOGGLE_ZOOM,
        CORRUPT_PREF,
    }

    private data class Step(val op: Op, val delta: Int)

    fun run(seed: Long, cases: Int) {
        // 1. Stateful manual reader model: page bounds, persistence only on successful render, zoom toggle.
        val stepGen =
            arbitrary()
                .enumValues(Op::class.java)
                .zip(integers().between(-10, 10), ::Step)
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(integers().between(0, 120), lists().of(stepGen).ofSizeBetween(1, 50))
            .checkAssert { pageCount, trace ->
                val prefs = Preferences.create()
                val item = Entry(Fixtures.SNES, File("Chrono.sfc"), mapOf("name" to "Chrono"))
                var currentPage = CompanionManual.loadPage(item, prefs, pageCount)
                var savedModelPage = 0
                var zoom = CompanionManual.MIN_ZOOM
                check(currentPage == 0)

                for (step in trace) {
                    when (step.op) {
                        Op.STEP -> {
                            val next = CompanionManual.stepPage(currentPage, step.delta, pageCount)
                            val expected =
                                if (pageCount <= 0) 0 else (currentPage + step.delta).coerceIn(0, pageCount - 1)
                            check(next == expected) { "stepPage mismatch: expected=$expected actual=$next" }
                            currentPage = next
                        }
                        Op.JUMP -> {
                            val next = CompanionManual.clampPage(step.delta * 15, pageCount)
                            val expected =
                                if (pageCount <= 0) 0 else (step.delta * 15).coerceIn(0, pageCount - 1)
                            check(next == expected)
                            currentPage = next
                        }
                        Op.RENDER_OK -> {
                            CompanionManual.savePage(item, prefs, currentPage, pageCount)
                            if (pageCount > 0) {
                                savedModelPage = currentPage.coerceIn(0, pageCount - 1)
                            }
                        }
                        Op.RENDER_FAIL -> {
                            // Failed render must NEVER overwrite saved page position.
                            check(CompanionManual.loadPage(item, prefs, pageCount) == savedModelPage) {
                                "Failed render must preserve last successfully rendered page"
                            }
                        }
                        Op.REOPEN -> {
                            val loaded = CompanionManual.loadPage(item, prefs, pageCount)
                            check(loaded == savedModelPage) {
                                "Reopen page mismatch: expected=$savedModelPage actual=$loaded"
                            }
                            currentPage = loaded
                        }
                        Op.TOGGLE_ZOOM -> {
                            val next = CompanionManual.nextZoom(zoom)
                            check(next == CompanionManual.MIN_ZOOM || next == CompanionManual.TOGGLE_ZOOM)
                            check(next != zoom) { "Zoom toggle must alternate between 1x and 2x" }
                            zoom = next
                        }
                        Op.CORRUPT_PREF -> {
                            prefs.edit().putString(CompanionManual.pageKey(item), "not-an-int").apply()
                            savedModelPage = 0
                            check(CompanionManual.loadPage(item, prefs, pageCount) == 0)
                        }
                    }
                    // Label & range invariants
                    val label = CompanionManual.pageLabel(currentPage, pageCount)
                    if (pageCount <= 0) {
                        check(label.isEmpty())
                    } else {
                        check(currentPage in 0 until pageCount)
                        check(label == "Page ${currentPage + 1} / $pageCount") { "Bad label: $label" }
                    }
                }
            }

        // 2. PDF renderSize pixel cap & positivity across arbitrary page/viewport/zoom geometries.
        val pageDims = integers().between(1, 10_000).zip(integers().between(1, 10_000), ::Pair)
        val viewportAndZoom =
            integers().between(1, 4096).zip(integers().between(50, 400)) { vw, zPct ->
                vw to (zPct / 100f)
            }
        qt()
            .withFixedSeed(seed xor 0x1111L)
            .withExamples(cases)
            .forAll(pageDims, viewportAndZoom)
            .checkAssert { (pw, ph), (vw, zoom) ->
                val (w, h) = CompanionManual.renderSize(pw, ph, vw, zoom)
                check(w >= 1 && h >= 1) { "renderSize produced non-positive ${w}x$h" }
                val pixels = w.toLong() * h.toLong()
                check(pixels <= CompanionManual.MAX_RENDER_PIXELS) {
                    "renderSize exceeded 4MP cap: ${w}x$h = $pixels"
                }
                // Aspect ratio stays reasonably close when neither dimension hits 1px floor.
                if (w > 2 && h > 2) {
                    val expectedAspect = ph.toDouble() / pw.toDouble()
                    val actualAspect = h.toDouble() / w.toDouble()
                    val relErr = abs(actualAspect - expectedAspect) / maxOf(expectedAspect, 1e-6)
                    check(relErr < 0.5) {
                        "Aspect distorted: page=${pw}x$ph render=${w}x$h relErr=$relErr"
                    }
                }
            }

        // 3. Pan clamping & swipe direction symmetry / zoom suppression.
        val panInputs =
            integers().between(-2000, 5000).zip(
                integers().between(100, 4000),
                integers().between(100, 2000),
            ) { p, s, v -> Triple(p.toFloat(), s.toFloat(), v.toFloat()) }
        val swipeInputs =
            integers().between(-1000, 1000).zip(
                integers().between(-1000, 1000),
                integers().between(-3000, 3000),
            ) { dx, dy, vx -> Triple(dx.toFloat(), dy.toFloat(), vx.toFloat()) }

        qt()
            .withFixedSeed(seed xor 0x2222L)
            .withExamples(cases)
            .forAll(panInputs, swipeInputs, integers().between(100, 250))
            .checkAssert { (pan, scaled, view), (dx, dy, vx), zoomPct ->
                val clamped = CompanionManual.clampPan(pan, scaled, view)
                val maxPan = maxOf(0f, scaled - view)
                check(clamped in 0f..maxPan) { "clampPan $clamped outside 0..$maxPan" }
                // Idempotent
                check(CompanionManual.clampPan(clamped, scaled, view) == clamped)

                val zoom = zoomPct / 100f
                val dir = CompanionManual.swipeDirection(dx, dy, vx, view, zoom, touchSlop = 16f)
                check(dir in -1..1)
                if (zoom > 1.05f) {
                    check(dir == 0) { "Swipes must be suppressed when zoomed ($zoom)" }
                }
                // Horizontal symmetry: negating dx & vx negates swipe direction.
                val opp = CompanionManual.swipeDirection(-dx, dy, -vx, view, zoom, touchSlop = 16f)
                check(opp == -dir) { "Swipe symmetry violated: dir=$dir opp=$opp (dx=$dx dy=$dy vx=$vx)" }
            }

        // 4. Manual discovery precedence: ES-DE > Cocoon, PDF > Image, non-manual/hidden/dir ignored.
        val work = Files.createTempDirectory("kirakira-manual-prop").toFile()
        try {
            qt()
                .withFixedSeed(seed xor 0x3333L)
                .withExamples(minOf(cases, 128))
                .forAll(
                    booleans().all(),
                    booleans().all(),
                    booleans().all(),
                    booleans().all(),
                )
                .checkAssert { esdePdf, esdeImg, cocoonPdf, cocoonImg ->
                    val root = Files.createTempDirectory(work.toPath(), "disc").toFile()
                    try {
                        val roms = File(root, "roms/gba").apply { mkdirs() }
                        File(roms, "Hero.gba").writeBytes(byteArrayOf(1))
                        val esdeDir = File(root, "ES-DE/downloaded_media/gba/manuals").apply { mkdirs() }
                        val cocoonDir = File(root, "Cocoon/downloaded_media/gba/manuals").apply { mkdirs() }
                        // Noise files that must always be ignored
                        File(esdeDir, ".Hero.pdf").writeBytes(byteArrayOf(1))
                        File(esdeDir, "Hero.txt").writeBytes(byteArrayOf(1))
                        File(esdeDir, "Hero.pdf").takeIf { !esdePdf }?.mkdirs()

                        val fEsdePdf = if (esdePdf) File(esdeDir, "Hero.pdf").apply { writeBytes(byteArrayOf(1)) } else null
                        val fEsdeImg = if (esdeImg) File(esdeDir, "Hero.png").apply { writeBytes(byteArrayOf(1)) } else null
                        val fCocPdf = if (cocoonPdf) File(cocoonDir, "Hero.pdf").apply { writeBytes(byteArrayOf(1)) } else null
                        val fCocImg = if (cocoonImg) File(cocoonDir, "Hero.jpg").apply { writeBytes(byteArrayOf(1)) } else null

                        val lib = Library(File(root, "roms"), root, Preferences.create(), ::KXmlParser, Fixtures.catalog())
                        val entry = lib.games.single { it.key == "gba/Hero.gba" }
                        val expected = fEsdePdf ?: fCocPdf ?: fEsdeImg ?: fCocImg
                        check(entry.manual == expected) {
                            "Manual precedence mismatch ($esdePdf,$esdeImg,$cocoonPdf,$cocoonImg): expected=$expected actual=${entry.manual}"
                        }
                        val expectedTab =
                            if (expected != null) CompanionManual.Tab.MANUAL else CompanionManual.Tab.INFO
                        check(CompanionManual.defaultTab(entry) == expectedTab)
                    } finally {
                        root.deleteRecursively()
                    }
                }
        } finally {
            work.deleteRecursively()
        }
    }
}
