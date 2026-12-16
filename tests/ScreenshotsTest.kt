package town.aly.kirakira

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import org.kxml2.io.KXmlParser

object ScreenshotsTest {
    private fun mediaOrderingAndHeroFallback() {
        val root = Files.createTempDirectory("kirakira-shots-order")
        try {
            val gba = Files.createDirectories(root.resolve("roms/gba"))
            Files.createFile(gba.resolve("Emerald.gba"))
            Files.createFile(gba.resolve("WithHero.gba"))
            Files.createFile(gba.resolve("Empty.gba"))

            val esde = root.resolve("ES-DE/downloaded_media/gba")
            val cocoon = root.resolve("Cocoon/downloaded_media/gba")
            val userDir = Files.createDirectories(root.resolve("Pictures/Screenshots"))

            val esdeShot = Files.createFile(Files.createDirectories(esde.resolve("screenshots")).resolve("Emerald.png"))
            val esdeShot10 = Files.createFile(esde.resolve("screenshots/Emerald-10.png"))
            val esdeShot2 = Files.createFile(esde.resolve("screenshots/Emerald-2.png"))
            val esdeShot1 = Files.createFile(esde.resolve("screenshots/Emerald_1.png"))
            val esdeTitle = Files.createFile(Files.createDirectories(esde.resolve("titlescreens")).resolve("Emerald.jpg"))
            val cocoonPlay = Files.createFile(Files.createDirectories(cocoon.resolve("screenshot_gameplay")).resolve("Emerald.webp"))
            val cocoonTitle = Files.createFile(Files.createDirectories(cocoon.resolve("screenshot_title")).resolve("Emerald.png"))
            val userShot = Files.createFile(userDir.resolve("Emerald-250412-190122.png"))

            // WithHero has explicit fanart hero AND a screenshot; hero must stay fanart while screenshots still populate.
            val heroArt = Files.createFile(Files.createDirectories(esde.resolve("fanart")).resolve("WithHero.jpg"))
            val withHeroShot = Files.createFile(esde.resolve("titlescreens/WithHero.png"))

            val prefs = Preferences.create()
            prefs.edit().putString(Screenshots.PREF_DIR, userDir.toString()).apply()

            val library =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    prefs,
                    ::KXmlParser,
                    Fixtures.catalog(),
                )
            val byKey = library.games.associateBy { it.key }

            val emerald = byKey.getValue("gba/Emerald.gba")
            val expectedOrder =
                listOf(
                    esdeShot,
                    esdeShot1,
                    esdeShot2,
                    esdeShot10,
                    cocoonPlay,
                    esdeTitle,
                    cocoonTitle,
                    userShot,
                ).map(Path::toFile)
            check(emerald.screenshots == expectedOrder) {
                "Unexpected screenshot order:\nexpected=$expectedOrder\nactual=${emerald.screenshots}"
            }
            check(emerald.hero == esdeShot.toFile()) {
                "Expected hero fallback to first gameplay screenshot, got ${emerald.hero}"
            }

            val withHero = byKey.getValue("gba/WithHero.gba")
            check(withHero.hero == heroArt.toFile()) {
                "Explicit fanart hero was overwritten by screenshot: ${withHero.hero}"
            }
            check(withHero.screenshots == listOf(withHeroShot.toFile())) {
                "Expected screenshots collected even when hero exists: ${withHero.screenshots}"
            }

            val empty = byKey.getValue("gba/Empty.gba")
            check(empty.screenshots.isEmpty() && empty.hero == null) {
                "Game without media should have empty screenshots and null hero"
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun variantMatchingAndSiblingIsolation() {
        val root = Files.createTempDirectory("kirakira-shots-variants")
        try {
            val gba = Files.createDirectories(root.resolve("roms/gba"))
            Files.createFile(gba.resolve("Mega Man.gba"))
            Files.createFile(gba.resolve("Mega Man 2.gba"))
            Files.createFile(gba.resolve("Act.gba"))
            Files.createFile(gba.resolve("Act-1.gba"))

            val shots = Files.createDirectories(root.resolve("ES-DE/downloaded_media/gba/screenshots"))
            val mmBase = Files.createFile(shots.resolve("Mega Man.png"))
            val mmVar = Files.createFile(shots.resolve("Mega Man-1.png"))
            val mm2 = Files.createFile(shots.resolve("Mega Man 2.png"))
            Files.createFile(shots.resolve("Mega Man X.png"))
            Files.createFile(shots.resolve("Mega Man - Boss.png"))
            Files.createFile(shots.resolve("Mega Man (2).png"))

            val actBase = Files.createFile(shots.resolve("Act.png"))
            val act1 = Files.createFile(shots.resolve("Act-1.png"))
            val act1Var = Files.createFile(shots.resolve("Act-1-2.png"))

            val library =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    Preferences.create(),
                    ::KXmlParser,
                    Fixtures.catalog(),
                )
            val byKey = library.games.associateBy { it.key }

            check(byKey.getValue("gba/Mega Man.gba").screenshots == listOf(mmBase.toFile(), mmVar.toFile())) {
                "Mega Man absorbed unrelated titles: ${byKey.getValue("gba/Mega Man.gba").screenshots}"
            }
            check(byKey.getValue("gba/Mega Man 2.gba").screenshots == listOf(mm2.toFile())) {
                "Mega Man 2 mismatch: ${byKey.getValue("gba/Mega Man 2.gba").screenshots}"
            }
            check(byKey.getValue("gba/Act.gba").screenshots == listOf(actBase.toFile())) {
                "Act.gba stole sibling ROM Act-1.png: ${byKey.getValue("gba/Act.gba").screenshots}"
            }
            check(byKey.getValue("gba/Act-1.gba").screenshots == listOf(act1.toFile(), act1Var.toFile())) {
                "Act-1.gba missed exact or numbered variant: ${byKey.getValue("gba/Act-1.gba").screenshots}"
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun deduplicationAndNestedSubfolders() {
        val root = Files.createTempDirectory("kirakira-shots-dedup")
        try {
            val gba = Files.createDirectories(root.resolve("roms/gba"))
            val usa = Files.createDirectories(gba.resolve("usa"))
            val jpn = Files.createDirectories(gba.resolve("jpn"))
            val eur = Files.createDirectories(gba.resolve("eur"))
            Files.createFile(usa.resolve("Hero.gba"))
            Files.createFile(jpn.resolve("Hero.gba"))
            Files.createFile(eur.resolve("Hero.gba"))
            Files.createFile(eur.resolve("Solo.gba"))
            val lists = Files.createDirectories(root.resolve("ES-DE/gamelists/gba"))
            lists.resolve("gamelist.xml").writeText(
                """
                <gameList>
                  <game><path>./usa/Hero.gba</path><name>Hero US</name></game>
                  <game><path>./jpn/Hero.gba</path><name>Hero JP</name></game>
                  <game><path>./eur/Hero.gba</path><name>Hero EU</name></game>
                  <game><path>./eur/Solo.gba</path><name>Solo EU</name></game>
                </gameList>
                """
            )
            val shots = Files.createDirectories(root.resolve("ES-DE/downloaded_media/gba/screenshots"))
            val usShot = Files.createFile(Files.createDirectories(shots.resolve("usa")).resolve("Hero.png"))
            val usAlias = shots.resolve("usa/Hero-1.png")
            Files.createSymbolicLink(usAlias, usShot.fileName)
            val jpShot = Files.createFile(Files.createDirectories(shots.resolve("jpn")).resolve("Hero.png"))
            val soloShot = Files.createFile(shots.resolve("Solo.png"))

            // Point user screenshot dir directly at the ES-DE screenshots dir to ensure dedup preserves order.
            val prefs = Preferences.create()
            prefs.edit().putString(Screenshots.PREF_DIR, shots.toString()).apply()

            val library =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    prefs,
                    ::KXmlParser,
                    Fixtures.catalog(),
                )
            val byKey = library.games.associateBy { it.key }
            check(byKey.getValue("gba/usa/Hero.gba").screenshots == listOf(usShot.toFile())) {
                "Symlink/overlap failed to deduplicate: ${byKey.getValue("gba/usa/Hero.gba").screenshots}"
            }
            check(byKey.getValue("gba/jpn/Hero.gba").screenshots == listOf(jpShot.toFile())) {
                "JPN nested screenshot mismatch: ${byKey.getValue("gba/jpn/Hero.gba").screenshots}"
            }
            check(byKey.getValue("gba/eur/Hero.gba").screenshots.isEmpty()) {
                "Ambiguous nested screenshot leaked to eur/Hero.gba: ${byKey.getValue("gba/eur/Hero.gba").screenshots}"
            }
            check(byKey.getValue("gba/eur/Solo.gba").screenshots == listOf(soloShot.toFile())) {
                "Flat screenshot fallback or dedup failed for eur/Solo.gba: ${byKey.getValue("gba/eur/Solo.gba").screenshots}"
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun userFolderSystemAndDirectoryMatching() {
        val root = Files.createTempDirectory("kirakira-shots-user")
        try {
            val gba = Files.createDirectories(root.resolve("roms/gba"))
            val snes = Files.createDirectories(root.resolve("roms/snes"))
            Files.createFile(gba.resolve("Mario.gba"))
            Files.createFile(snes.resolve("Mario.sfc"))
            val sagaDir = Files.createDirectories(gba.resolve("Saga"))
            Files.createFile(sagaDir.resolve("Disc1.gba"))
            val glyphsDir = Files.createDirectories(gba.resolve("Glyphs"))
            Files.createFile(glyphsDir.resolve("Disc1.gba"))
            Files.createFile(snes.resolve("Glyphs.sfc"))
            val lists = Files.createDirectories(root.resolve("ES-DE/gamelists/gba"))
            lists.resolve("gamelist.xml").writeText(
                """
                <gameList>
                  <game><path>./Mario.gba</path><name>Mario GBA</name></game>
                  <game><path>./Saga/Disc1.gba</path><name>Saga</name></game>
                  <game><path>./Glyphs/Disc1.gba</path><name>Glyphs Disc</name></game>
                  <game><path>./usa/Hero.gba</path><name>Hero</name></game>
                </gameList>
                """
            )

            val userDir = Files.createDirectories(root.resolve("EmuShots"))
            val gbaMario = Files.createFile(Files.createDirectories(userDir.resolve("gba")).resolve("Mario_01.png"))
            val snesMario = Files.createFile(Files.createDirectories(userDir.resolve("snes")).resolve("Mario_01.png"))
            val unscopedMario = Files.createFile(userDir.resolve("Mario.png"))
            val sagaBoss = Files.createFile(Files.createDirectories(userDir.resolve("Saga")).resolve("boss.png"))
            val marioFolderShot =
                Files.createFile(Files.createDirectories(userDir.resolve("gba/Mario")).resolve("ending.png"))
            // Parent-folder fallback isolation: usa/Hero.gba must NOT pick up shots/usa/Mario.png (belongs to Mario).
            Files.createFile(Files.createDirectories(gba.resolve("usa")).resolve("Hero.gba"))
            val usaMarioShot =
                Files.createFile(Files.createDirectories(userDir.resolve("usa")).resolve("Mario.png"))
            // Parent folder matching another ROM's stem (snes/Glyphs.sfc) must NOT leak into gba/Glyphs/Disc1.gba.
            val glyphsShot =
                Files.createFile(Files.createDirectories(userDir.resolve("Glyphs")).resolve("stage.png"))

            val prefs = Preferences.create()
            prefs.edit().putString(Screenshots.PREF_DIR, userDir.toString()).apply()

            val library =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    prefs,
                    ::KXmlParser,
                    Fixtures.catalog(),
                )
            val byKey = library.games.associateBy { it.key }
            check(
                byKey.getValue("gba/Mario.gba").screenshots ==
                    listOf(gbaMario.toFile(), marioFolderShot.toFile())
            ) {
                "GBA Mario user folder mismatch: ${byKey.getValue("gba/Mario.gba").screenshots}"
            }
            check(unscopedMario.toFile() !in byKey.getValue("gba/Mario.gba").screenshots) {
                "Unscoped ambiguous Mario.png leaked into GBA Mario"
            }
            check(byKey.getValue("snes/Mario.sfc").screenshots == listOf(snesMario.toFile())) {
                "SNES Mario leaked GBA or unscoped screenshots: ${byKey.getValue("snes/Mario.sfc").screenshots}"
            }
            check(byKey.getValue("gba/Saga/Disc1.gba").screenshots == listOf(sagaBoss.toFile())) {
                "ROM parent folder match failed: ${byKey.getValue("gba/Saga/Disc1.gba").screenshots}"
            }
            check(usaMarioShot.toFile() !in byKey.getValue("gba/usa/Hero.gba").screenshots) {
                "shots/usa/Mario.png leaked into gba/usa/Hero.gba: ${byKey.getValue("gba/usa/Hero.gba").screenshots}"
            }
            check(byKey.getValue("snes/Glyphs.sfc").screenshots == listOf(glyphsShot.toFile())) {
                "snes/Glyphs.sfc should own shots/Glyphs/stage.png: ${byKey.getValue("snes/Glyphs.sfc").screenshots}"
            }
            check(glyphsShot.toFile() !in byKey.getValue("gba/Glyphs/Disc1.gba").screenshots) {
                "shots/Glyphs/stage.png leaked into gba/Glyphs/Disc1.gba: ${byKey.getValue("gba/Glyphs/Disc1.gba").screenshots}"
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun viewerHelpersAndTreeResolution() {
        check(Screenshots.stepIndex(0, -1, 4) == 3, "wrap backward from 0")
        check(Screenshots.stepIndex(3, 1, 4) == 0, "wrap forward from last")
        check(Screenshots.stepIndex(1, 1, 4) == 2, "step forward")
        check(Screenshots.stepIndex(0, 1, 1) == 0, "single screenshot stays at 0")
        check(Screenshots.stepIndex(0, -5, 4) == 3, "large negative wrap")
        check(Screenshots.stepIndex(2, 1, 0) == 0, "empty list returns 0")

        check(Screenshots.counter(0, 4) == "1 / 4", "first counter")
        check(Screenshots.counter(3, 4) == "4 / 4", "last counter")
        check(Screenshots.counter(0, 0) == "", "empty counter")

        check(
            Screenshots.caption(File("/sd/ES-DE/downloaded_media/gba/screenshots/Emerald.png")) == "Gameplay",
            "ES-DE gameplay caption",
        )
        check(
            Screenshots.caption(File("/sd/ES-DE/downloaded_media/gba/screenshots/Emerald-2.png")) == "Gameplay 2",
            "ES-DE numbered gameplay caption",
        )
        check(
            Screenshots.caption(File("/sd/ES-DE/downloaded_media/gba/titlescreens/Emerald.png")) == "Title screen",
            "ES-DE title screen caption",
        )
        check(
            Screenshots.caption(File("/sd/Cocoon/downloaded_media/gba/screenshot_gameplay/Emerald.png")) == "Gameplay",
            "Cocoon gameplay caption",
        )
        check(
            Screenshots.caption(File("/sd/Cocoon/downloaded_media/gba/screenshot_title/Emerald_3.png")) == "Title screen 3",
            "Cocoon numbered title caption",
        )
        check(
            Screenshots.caption(File("/storage/emulated/0/Pictures/Screenshots/Emerald-250412-190122.png")) ==
                "Emerald-250412-190122.png",
            "Android Pictures/Screenshots filename caption",
        )
        check(
            Screenshots.caption(File("/storage/emulated/0/MyCaptures/Emerald/boss.png")) == "boss.png",
            "Custom folder filename caption",
        )
        check(
            Screenshots.viewerDescription("Emerald", 1, 4, "Gameplay 2") ==
                "Screenshot 2 of 4 for Emerald, Gameplay 2",
            "Viewer accessibility description",
        )
        check(
            Screenshots.thumbnailDescription(0, 3, "Title screen") ==
                "Open screenshot 1 of 3, Title screen",
            "Thumbnail accessibility description",
        )
        check(
            Screenshots.shortFolderLabel("/storage/emulated/0/Pictures/Screenshots") ==
                "Pictures/Screenshots",
            "Short folder label",
        )

        val root = Files.createTempDirectory("kirakira-tree-uri")
        try {
            val primary = Files.createDirectories(root.resolve("primary"))
            val pics = Files.createDirectories(primary.resolve("Pictures/Screenshots"))
            val sd = Files.createDirectories(root.resolve("sd"))
            val ra = Files.createDirectories(sd.resolve("RetroArch/screenshots"))
            val volumes = mapOf("ABCD-1234" to sd.toFile())

            check(
                Screenshots.resolveTreeDocumentId("primary:Pictures/Screenshots", volumes, primary.toFile()) ==
                    pics.toFile(),
                "Resolve primary tree document ID",
            )
            check(
                Screenshots.resolveTreeDocumentId("primary:", volumes, primary.toFile()) == primary.toFile(),
                "Resolve primary root tree document ID",
            )
            check(
                Screenshots.resolveTreeDocumentId("abcd-1234:RetroArch/screenshots", volumes, primary.toFile()) ==
                    ra.toFile(),
                "Resolve removable volume tree document ID case-insensitively",
            )
            check(
                Screenshots.resolveTreeDocumentId("primary:../sd", volumes, primary.toFile()) == null,
                "Reject path traversal in tree document ID",
            )
            check(
                Screenshots.resolveTreeDocumentId("primary:DoesNotExist", volumes, primary.toFile()) == null,
                "Reject missing directory",
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun check(value: Boolean, message: String) {
        if (!value) throw AssertionError(message)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        mediaOrderingAndHeroFallback()
        variantMatchingAndSiblingIsolation()
        deduplicationAndNestedSubfolders()
        userFolderSystemAndDirectoryMatching()
        viewerHelpersAndTreeResolution()
        println("Screenshot discovery, deduplication, ordering, viewer helpers and tree URI checks passed")
    }
}
