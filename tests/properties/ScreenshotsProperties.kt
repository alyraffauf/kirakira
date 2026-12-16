package town.aly.kirakira

import java.io.File
import java.nio.file.Files
import org.kxml2.io.KXmlParser
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

/**
 * Model-based property tests for Screenshots:
 * - Multi-system & sibling ROM isolation across ES-DE, Cocoon, and user-configured screenshot
 *   folders (no cross-system leakage, no parent-folder theft, no duplicate canonical paths,
 *   explicit hero preservation, natural numeric variant ordering).
 * - Viewer wrap-around indexing, counter formatting, and SAF tree document-ID path traversal defense.
 */
object ScreenshotsProperties {
    fun run(seed: Long, cases: Int) {
        // 1. Viewer index wrap-around algebra & counter formatting invariants.
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(
                integers().between(-50, 200),
                integers().between(-50, 50),
                integers().between(0, 64),
            )
            .checkAssert { cur, delta, count ->
                val next = Screenshots.stepIndex(cur, delta, count)
                if (count <= 0) {
                    check(next == 0)
                    check(Screenshots.counter(cur, count).isEmpty())
                } else {
                    check(next in 0 until count) { "stepIndex out of bounds: $next for count=$count" }
                    val expected = Math.floorMod(cur + delta, count)
                    check(next == expected) { "stepIndex mismatch: expected=$expected actual=$next" }
                    // Stepping forward then backward by delta returns to normalized cur.
                    val back = Screenshots.stepIndex(next, -delta, count)
                    check(back == Math.floorMod(cur, count)) { "stepIndex inverse failed" }
                    // Full cycle of `count` single steps returns to start.
                    var walked = next
                    repeat(count) { walked = Screenshots.stepIndex(walked, 1, count) }
                    check(walked == next) { "Full cycle did not return to start" }
                    val label = Screenshots.counter(next, count)
                    check(label == "${next + 1} / $count") { "Bad counter label: $label" }
                }
            }

        // 2. Natural numeric variant parsing & ordering property.
        qt()
            .withFixedSeed(seed xor 0x1111L)
            .withExamples(cases)
            .forAll(
                arbitrary().pick(listOf("Mario", "Zelda (USA)", "Metroid Prime")),
                arbitrary().pick(listOf("-", "_")),
                integers().between(1, 500),
                integers().between(1, 500),
            )
            .checkAssert { base, sep, n1, n2 ->
                val m1 = checkNotNull(Screenshots.parseVariant("$base$sep$n1"))
                val m2 = checkNotNull(Screenshots.parseVariant("$base$sep$n2"))
                check(m1.baseStem == base && m1.displayNumber == n1)
                check(m2.baseStem == base && m2.displayNumber == n2)
                check(m1.sortRank.compareTo(m2.sortRank) == n1.compareTo(n2)) {
                    "Natural ordering violated for $n1 vs $n2"
                }
            }

        // 3. SAF tree document ID path-traversal defense property.
        val work = Files.createTempDirectory("kirakira-shots-prop").toFile().canonicalFile
        try {
            val primary = File(work, "primary").apply { mkdirs() }
            val validSub = File(primary, "Pictures/Screenshots").apply { mkdirs() }
            val sd = File(work, "sdcard").apply { mkdirs() }
            val sdSub = File(sd, "RetroArch/screenshots").apply { mkdirs() }
            val volumes = mapOf("ABCD-1234" to sd)

            val docIds =
                arbitrary()
                    .pick(
                        listOf(
                            "primary:Pictures/Screenshots",
                            "PRIMARY:Pictures/Screenshots",
                            "ABCD-1234:RetroArch/screenshots",
                            "primary:../sdcard",
                            "primary:Pictures/../../etc",
                            "ABCD-1234:../primary/Pictures/Screenshots",
                            "unknown:Pictures/Screenshots",
                            "no-colon",
                            "",
                            ":Pictures/Screenshots",
                            "primary:DoesNotExist",
                        )
                    )
            qt()
                .withFixedSeed(seed xor 0x2222L)
                .withExamples(minOf(cases, 200))
                .forAll(docIds)
                .checkAssert { docId ->
                    val resolved = Screenshots.resolveTreeDocumentId(docId, volumes, primary)
                    when (docId) {
                        "primary:Pictures/Screenshots",
                        "PRIMARY:Pictures/Screenshots" -> check(resolved == validSub)
                        "ABCD-1234:RetroArch/screenshots" -> check(resolved == sdSub)
                        else -> check(resolved == null) { "Unsafe/invalid docId resolved: $docId -> $resolved" }
                    }
                }

            // 4. Multi-system & sibling screenshot isolation property across random layouts.
            val flags =
                booleans().all().zip(
                    booleans().all(),
                    booleans().all(),
                ) { a, b, c -> Triple(a, b, c) }
            qt()
                .withFixedSeed(seed xor 0x3333L)
                .withExamples(minOf(cases, 120))
                .forAll(flags, flags, booleans().all())
                .checkAssert { (hasUnscopedMario, hasGbaMario, hasSnesMario), (hasUsaMarioShot, hasGlyphsShot, hasExplicitHero), hasNumericVariants ->
                    val root = Files.createTempDirectory(work.toPath(), "iso").toFile()
                    try {
                        val gba = File(root, "roms/gba").apply { mkdirs() }
                        val snes = File(root, "roms/snes").apply { mkdirs() }
                        File(gba, "Mario.gba").writeBytes(byteArrayOf(1))
                        File(gba, "usa").apply { mkdirs() }.let { File(it, "Hero.gba").writeBytes(byteArrayOf(1)) }
                        File(gba, "Glyphs").apply { mkdirs() }.let { File(it, "Disc1.gba").writeBytes(byteArrayOf(1)) }
                        File(snes, "Mario.sfc").writeBytes(byteArrayOf(1))
                        File(snes, "Glyphs.sfc").writeBytes(byteArrayOf(1))

                        File(root, "ES-DE/gamelists/gba").apply { mkdirs() }.let {
                            File(it, "gamelist.xml").writeText(
                                """
                                <gameList>
                                  <game><path>./Mario.gba</path><name>Mario GBA</name></game>
                                  <game><path>./usa/Hero.gba</path><name>Hero</name></game>
                                  <game><path>./Glyphs/Disc1.gba</path><name>Glyphs Disc</name></game>
                                </gameList>
                                """
                            )
                        }

                        val explicitHeroFile =
                            if (hasExplicitHero) {
                                File(root, "ES-DE/downloaded_media/gba/fanart/Mario.jpg").apply {
                                    parentFile?.mkdirs()
                                    writeBytes(byteArrayOf(1, 2))
                                }
                            } else {
                                null
                            }

                        if (hasNumericVariants) {
                            val esdeShots = File(root, "ES-DE/downloaded_media/gba/screenshots").apply { mkdirs() }
                            File(esdeShots, "Mario-10.png").writeBytes(byteArrayOf(1))
                            File(esdeShots, "Mario-2.png").writeBytes(byteArrayOf(1))
                            File(esdeShots, "Mario-1.png").writeBytes(byteArrayOf(1))
                            File(esdeShots, "Mario.png").writeBytes(byteArrayOf(1))
                        }

                        val userDir = File(root, "UserShots").apply { mkdirs() }
                        val unscopedMario =
                            if (hasUnscopedMario) File(userDir, "Mario.png").apply { writeBytes(byteArrayOf(1)) } else null
                        val gbaMario =
                            if (hasGbaMario) File(userDir, "gba/Mario.png").apply {
                                parentFile?.mkdirs()
                                writeBytes(byteArrayOf(1))
                            } else null
                        val snesMario =
                            if (hasSnesMario) File(userDir, "snes/Mario.png").apply {
                                parentFile?.mkdirs()
                                writeBytes(byteArrayOf(1))
                            } else null
                        val usaMario =
                            if (hasUsaMarioShot) File(userDir, "usa/Mario.png").apply {
                                parentFile?.mkdirs()
                                writeBytes(byteArrayOf(1))
                            } else null
                        val glyphsShot =
                            if (hasGlyphsShot) File(userDir, "Glyphs/stage.png").apply {
                                parentFile?.mkdirs()
                                writeBytes(byteArrayOf(1))
                            } else null

                        val prefs = Preferences.create()
                        prefs.edit().putString(Screenshots.PREF_DIR, userDir.absolutePath).apply()
                        val lib = Library(File(root, "roms"), root, prefs, ::KXmlParser, Fixtures.catalog())
                        val byKey = lib.games.associateBy { it.key }

                        val gbaMarioEntry = byKey.getValue("gba/Mario.gba")
                        val snesMarioEntry = byKey.getValue("snes/Mario.sfc")
                        val usaHeroEntry = byKey.getValue("gba/usa/Hero.gba")
                        val glyphsDiscEntry = byKey.getValue("gba/Glyphs/Disc1.gba")
                        val snesGlyphsEntry = byKey.getValue("snes/Glyphs.sfc")

                        // Invariant A: No duplicate canonical paths in any game's screenshot list.
                        for (g in lib.games) {
                            val canon = g.screenshots.map { it.canonicalPath }
                            check(canon.size == canon.toSet().size) {
                                "Duplicate screenshots for ${g.key}: $canon"
                            }
                        }

                        // Invariant B: Ambiguous unscoped Mario.png NEVER leaks into either GBA or SNES Mario.
                        if (unscopedMario != null) {
                            check(unscopedMario !in gbaMarioEntry.screenshots) { "Unscoped Mario leaked to GBA" }
                            check(unscopedMario !in snesMarioEntry.screenshots) { "Unscoped Mario leaked to SNES" }
                        }

                        // Invariant C: System-scoped screenshots stay strictly inside their system.
                        if (gbaMario != null) {
                            check(gbaMario in gbaMarioEntry.screenshots)
                            check(gbaMario !in snesMarioEntry.screenshots)
                        }
                        if (snesMario != null) {
                            check(snesMario in snesMarioEntry.screenshots)
                            check(snesMario !in gbaMarioEntry.screenshots)
                        }

                        // Invariant D: Parent-folder fallback NEVER steals another ROM's screenshot or ROM-named folder.
                        if (usaMario != null) {
                            check(usaMario !in usaHeroEntry.screenshots) { "usa/Mario.png leaked to usa/Hero.gba" }
                        }
                        if (glyphsShot != null) {
                            check(glyphsShot in snesGlyphsEntry.screenshots)
                            check(glyphsShot !in glyphsDiscEntry.screenshots) {
                                "Glyphs/stage.png leaked to gba/Glyphs/Disc1.gba"
                            }
                        }

                        // Invariant E: Explicit hero is preserved; null hero falls back to first screenshot.
                        if (explicitHeroFile != null) {
                            check(gbaMarioEntry.hero == explicitHeroFile) { "Explicit hero overwritten!" }
                        } else {
                            check(gbaMarioEntry.hero == gbaMarioEntry.screenshots.firstOrNull())
                        }

                        // Invariant F: Natural numeric variant order (base, -1, -2, -10).
                        if (hasNumericVariants) {
                            val names = gbaMarioEntry.screenshots.take(4).map { it.name }
                            check(names == listOf("Mario.png", "Mario-1.png", "Mario-2.png", "Mario-10.png")) {
                                "Natural variant order violated: $names"
                            }
                        }
                    } finally {
                        root.deleteRecursively()
                    }
                }
        } finally {
            work.deleteRecursively()
        }
    }
}
