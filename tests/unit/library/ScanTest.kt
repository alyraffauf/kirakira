package town.aly.kirakira

import java.nio.file.*
import kotlin.io.path.writeText
import org.kxml2.io.KXmlParser

object ScanTest {
    private fun matchConfiguredDirectoryByIdentity() {
        val root = Files.createTempDirectory("case")
        val uppercase = Files.createDirectories(root.resolve("roms/GBA"))
        val configured = root.resolve("roms/gba")
        Files.createFile(uppercase.resolve("Upper.gba"))
        val expected =
            if (Files.isDirectory(configured)) uppercase.resolve("Upper.gba")
            else Files.createFile(Files.createDirectory(configured).resolve("Lower.gba"))

        val library =
            Library(
                root.resolve("roms").toFile(),
                root.toFile(),
                Preferences.create(),
                ::KXmlParser,
                Fixtures.catalog(),
            )
        val game = library.games.single()
        check(game.rom == expected.toFile())
        check(game.key == "gba/" + expected.fileName)
        check(checkNotNull(game.system).player(game) != null)
    }

    private fun emptyLibraryFollowsResolvedFoldersAndScanState() {
        val volume = Files.createTempDirectory("empty-library").toFile()
        val browser = Browser()
        fun scan() {
            val roots = LibraryRoots.resolveAll(listOf(volume))
            browser.rebuild(Library(roots, volume, Preferences.create(), ::KXmlParser, Fixtures.catalog()))
            browser.open(Shelf.HOME)
        }

        scan()
        check(browser.emptyLibrary(fileAccess = false, reading = false) == Browser.EmptyLibrary.ACCESS)
        check(browser.emptyLibrary(fileAccess = true, reading = false) == Browser.EmptyLibrary.CHOOSE)
        browser.open(Browser.ALL)
        check(browser.emptyLibrary(true, false) == Browser.EmptyLibrary.CHOOSE)
        browser.open(Browser.FAVORITES)
        check(browser.emptyLibrary(true, false) == null)

        val gba = volume.resolve("ROMs/roms/gba").apply { mkdirs() }
        scan()
        check(browser.emptyLibrary(true, false) == Browser.EmptyLibrary.RESCAN)
        check(browser.emptyLibrary(true, true) == Browser.EmptyLibrary.SCANNING)
        check(browser.emptyLibrary(false, false) == Browser.EmptyLibrary.ACCESS)

        gba.resolve("Example.gba").createNewFile()
        scan()
        check(browser.emptyLibrary(true, false) == null)
        browser.open(Browser.ALL)
        check(browser.items.single().key == "gba/Example.gba")
        check(browser.emptyLibrary(true, false) == null)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        emptyLibraryFollowsResolvedFoldersAndScanState()
        matchConfiguredDirectoryByIdentity()
        val root = Files.createTempDirectory("library")
        val games = Files.createDirectories(root.resolve("roms/gba"))
        Files.createFile(games.resolve("Twin.gba"))
        Files.createFile(games.resolve("Twin.zip"))
        val lists = Files.createDirectories(root.resolve("ES-DE/gamelists/gba"))
        lists
            .resolve("gamelist.xml")
            .writeText(
                """
                <gameList>
                  <game><path>./Twin.gba</path><name>Visible</name><favorite>true</favorite></game>
                  <game><path>./Twin.zip</path><hidden>true</hidden></game>
                  <game><path>./sub/Twin.gba</path><hidden>true</hidden></game>
                </gameList>
                """
            )
        val media = root.resolve("ES-DE/downloaded_media/gba")
        Files.createDirectories(media.resolve("covers/Twin.png"))
        val fallback =
            Files.createFile(
                Files.createDirectories(media.resolve("miximages")).resolve("Twin.jpg")
            )
        val library =
            Library(
                root.resolve("roms").toFile(),
                root.toFile(),
                Preferences.create(),
                ::KXmlParser,
                Fixtures.catalog(),
            )
        if (
            library.games.size != 1 ||
                !(library.games[0].key == "gba/Twin.gba") ||
                !(library.games[0].title == "Visible") ||
                !library.games[0].favorite
        ) {
            throw AssertionError("A hidden sibling must not hide Twin.gba or change its metadata")
        }
        if (!(fallback.toFile() == library.games[0].cover)) {
            throw AssertionError("A directory named Twin.png must not hide the fallback cover")
        }

        // Cue sheets hide their referenced binary tracks, and m3u playlists with Windows
        // separators hide both nested cue sheets and raw disc tracks without duplicating entries.
        val discRoot = Files.createTempDirectory("discs")
        val catalog = Fixtures.catalog()
        java.io.ByteArrayInputStream(
                """
                <systemList>
                  <system>
                    <name>psx</name>
                    <fullname>PlayStation</fullname>
                    <path>%ROMPATH%/psx</path>
                    <extension>.bin .cue .m3u</extension>
                    <command label="DuckStation">%EMULATOR_PLAYER%</command>
                  </system>
                </systemList>
                """
                    .toByteArray()
            )
            .use { catalog.read(it, KXmlParser()) }
        val psx = Files.createDirectories(discRoot.resolve("roms/psx"))
        Files.createFile(psx.resolve("Single (Track 1).bin"))
        Files.createFile(psx.resolve("Single (Track 2).bin"))
        psx.resolve("Single.cue")
            .writeText(
                "FILE \"Single (Track 1).bin\" BINARY\n  TRACK 01 MODE2/2352\n" +
                    "FILE \"Single (Track 2).bin\" BINARY\n  TRACK 02 AUDIO\n"
            )
        val sub = Files.createDirectories(psx.resolve("Saga"))
        Files.createFile(sub.resolve("Disc1.bin"))
        sub.resolve("Disc1.cue").writeText("FILE Disc1.bin BINARY\n  TRACK 01 MODE2/2352\n")
        psx.resolve("Saga.m3u").writeText("Saga\\Disc1.cue\r\n")
        val psxList = Files.createDirectories(discRoot.resolve("ES-DE/gamelists/psx"))
        psxList
            .resolve("gamelist.xml")
            .writeText(
                """
                <gameList>
                  <game><path>./Single.cue</path><name>Single Disc</name></game>
                  <game><path>./single.cue</path><name>Single Lower</name></game>
                  <game><path>./Saga.m3u</path><name>Multi Disc</name></game>
                  <game><path>./Saga/Disc1.cue</path><name>Multi Disc</name></game>
                  <game><path>./Saga/Disc1.bin</path><name>Multi Disc</name></game>
                </gameList>
                """
            )
        val discLibrary =
            Library(
                discRoot.resolve("roms").toFile(),
                discRoot.toFile(),
                Preferences.create(),
                ::KXmlParser,
                catalog,
            )
        val keys = discLibrary.games.map { it.key }
        if (keys != listOf("psx/Saga.m3u", "psx/Single.cue")) {
            throw AssertionError("Expected cue tracks and m3u discs to collapse, got $keys")
        }

        // BOM + leading spaces in CUE/M3U, self-referencing M3U, unnormalized root, and nested XML tags.
        val edgeRoot = Files.createTempDirectory("kirakira-scan-edge")
        val edgePsx = Files.createDirectories(edgeRoot.resolve("roms/psx"))
        edgePsx.resolve("BomCue.cue").toFile().writeText("\uFEFF  FILE \"BomTrack.bin\" BINARY\n")
        Files.createFile(edgePsx.resolve("BomTrack.bin"))
        edgePsx.resolve("BomList.m3u").toFile().writeText("\uFEFF  #EXTM3U\n\uFEFF  DiscA.bin\nBomList.m3u\n")
        Files.createFile(edgePsx.resolve("DiscA.bin"))
        val edgeList = Files.createDirectories(edgeRoot.resolve("ES-DE/gamelists/psx"))
        edgeList.resolve("gamelist.xml").toFile().writeText(
            """
            <gameList>
              <game>
                <path>./BomCue.cue</path>
                <name>Outer Title</name>
                <nested><name>Inner Hijack</name><path>./BomTrack.bin</path></nested>
              </game>
            </gameList>
            """
        )
        val unnormalized = java.io.File(edgeRoot.toFile(), "./roms")
        val edgeLib =
            Library(unnormalized, edgeRoot.toFile(), Preferences.create(), ::KXmlParser, catalog)
        val edgeKeys = edgeLib.games.map { it.key }
        if (edgeKeys != listOf("psx/BomList.m3u", "psx/BomCue.cue")) {
            throw AssertionError("Expected BOM tracks hidden and self-m3u kept, got $edgeKeys")
        }
        val bomCue = edgeLib.games.first { it.key == "psx/BomCue.cue" }
        if (bomCue.title != "Outer Title") {
            throw AssertionError("Expected Outer Title with unnormalized root & nested tag guard, got ${bomCue.title}")
        }

        // Nested <label> inside <alternativeEmulator> must not override the direct label, and
        // filesystem-identical aliases (Unicode folding or symlinks) must dedup, propagate
        // hidden metadata, and collapse under playlist references.
        val aliasRoot = Files.createTempDirectory("kirakira-scan-alias")
        try {
            val aliasPsx = Files.createDirectories(aliasRoot.resolve("roms/psx"))
            val strasse = Files.createFile(aliasPsx.resolve("Straße.bin"))
            val upperStrasse = aliasPsx.resolve("STRASSE.bin")
            val sameUnicode =
                try {
                    Files.isSameFile(strasse, upperStrasse)
                } catch (_: java.io.IOException) {
                    false
                }
            if (!sameUnicode) {
                Files.createSymbolicLink(upperStrasse, strasse.fileName)
            }
            val hiddenOrig = Files.createFile(aliasPsx.resolve("σ.bin"))
            val hiddenAlias = aliasPsx.resolve("ς.bin")
            val sameSigma =
                try {
                    Files.isSameFile(hiddenOrig, hiddenAlias)
                } catch (_: java.io.IOException) {
                    false
                }
            if (!sameSigma) {
                Files.createSymbolicLink(hiddenAlias, hiddenOrig.fileName)
            }
            aliasPsx.resolve("Pack.m3u").toFile().writeText("STRASSE.bin\n")
            val aliasList = Files.createDirectories(aliasRoot.resolve("ES-DE/gamelists/psx"))
            aliasList.resolve("gamelist.xml").toFile().writeText(
                """
                <alternativeEmulator>
                  <label>DuckStation</label>
                  <extra><label>Hijack</label></extra>
                </alternativeEmulator>
                <gameList>
                  <game><path>./STRASSE.bin</path><name>Alias</name></game>
                  <game><path>./ς.bin</path><hidden>true</hidden></game>
                </gameList>
                """
            )
            val aliasLib =
                Library(
                    aliasRoot.resolve("roms").toFile(),
                    aliasRoot.toFile(),
                    Preferences.create(),
                    ::KXmlParser,
                    catalog,
                )
            check(aliasLib.games.map { it.key } == listOf("psx/Pack.m3u")) {
                "Expected Unicode/inode aliases to collapse and hide, got ${aliasLib.games.map { it.key }}"
            }
            check(checkNotNull(aliasLib.games[0].system).preferred == "DuckStation") {
                "Nested alternativeEmulator label hijacked preferred: ${aliasLib.games[0].system?.preferred}"
            }
        } finally {
            aliasRoot.toFile().deleteRecursively()
        }
        unlistedZipFollowsActivePlatform()
        alternativeEmulatorOrderingAndMalformedPaths()
        nestedArtworkAndDirectoryGames()
        manualDiscovery()
    }

    private fun unlistedZipFollowsActivePlatform() {
        val root = Files.createTempDirectory("kirakira-zip-veto")
        try {
            val n3dsDir = Files.createDirectories(root.resolve("roms/n3ds"))
            Files.createFile(n3dsDir.resolve("Game.zip"))
            Files.createFile(n3dsDir.resolve("Direct.3ds"))

            // Offline n3ds profile does not list .zip, so unlisted Game.zip is excluded.
            val offline =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    Preferences.create(),
                    ::KXmlParser,
                    Fixtures.catalog(),
                )
            check(offline.games.map { it.key } == listOf("n3ds/Direct.3ds")) {
                "Offline n3ds should reject unlisted .zip, got ${offline.games.map { it.key }}"
            }

            // Active ES-DE platform explicitly listing .zip must NOT be vetoed by stale offline profile.
            val activeCatalog = Fixtures.catalog()
            java.io.ByteArrayInputStream(
                    """
                    <systemList>
                      <system>
                        <name>n3ds</name>
                        <fullname>Nintendo 3DS</fullname>
                        <path>%ROMPATH%/n3ds</path>
                        <extension>.3ds .zip</extension>
                        <command label="Azahar">%EMULATOR_AZAHAR% %DATA%=%ROMSAF%</command>
                      </system>
                    </systemList>
                    """
                        .toByteArray()
                )
                .use { activeCatalog.read(it, KXmlParser()) }
            val active =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    Preferences.create(),
                    ::KXmlParser,
                    activeCatalog,
                )
            check(active.games.map { it.key } == listOf("n3ds/Direct.3ds", "n3ds/Game.zip")) {
                "Active n3ds platform listing .zip was vetoed: ${active.games.map { it.key }}"
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun alternativeEmulatorOrderingAndMalformedPaths() {
        val root = Files.createTempDirectory("kirakira-alt-order")
        try {
            val gba = Files.createDirectories(root.resolve("roms/gba"))
            Files.createFile(gba.resolve("First.gba"))
            Files.createFile(gba.resolve("Second.gba"))
            val lists = Files.createDirectories(root.resolve("ES-DE/gamelists/gba"))

            // <alternativeEmulator> after </gameList>, plus sortname & playcount metadata.
            lists.resolve("gamelist.xml").writeText(
                """
                <gameList>
                  <game>
                    <path>./First.gba</path>
                    <name>Zeta</name>
                    <sortname>AAA First</sortname>
                    <playcount>7</playcount>
                  </game>
                  <game>
                    <path>./Second.gba</path>
                    <name>Beta</name>
                  </game>
                </gameList>
                <alternativeEmulator>
                  <label>mGBA</label>
                </alternativeEmulator>
                """
            )
            val afterLib =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    Preferences.create(),
                    ::KXmlParser,
                    Fixtures.catalog(),
                )
            check(afterLib.warnings.isEmpty()) { "Unexpected warnings: ${afterLib.warnings}" }
            check(afterLib.games.map { it.key } == listOf("gba/First.gba", "gba/Second.gba")) {
                "sortname ordering failed: ${afterLib.games.map { it.key }}"
            }
            check(afterLib.games[0].field("playcount") == "7") { "playcount not kept" }
            check(afterLib.games[0].system?.preferred == "mGBA") {
                "Trailing alternativeEmulator was ignored: ${afterLib.games[0].system?.preferred}"
            }

            // Standalone <alternativeEmulator> without <gameList> preserves override without error.
            lists.resolve("gamelist.xml").writeText(
                "<alternativeEmulator><label>mGBA</label></alternativeEmulator>"
            )
            val onlyAlt =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    Preferences.create(),
                    ::KXmlParser,
                    Fixtures.catalog(),
                )
            check(onlyAlt.warnings.isEmpty()) { "Standalone alternativeEmulator warned: ${onlyAlt.warnings}" }
            check(onlyAlt.games.size == 2)
            check(onlyAlt.games[0].system?.preferred == "mGBA") {
                "Standalone alternativeEmulator override dropped"
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun nestedArtworkAndDirectoryGames() {
        val root = Files.createTempDirectory("kirakira-nested-dir")
        try {
            val catalog = Fixtures.catalog()
            java.io.ByteArrayInputStream(
                    """
                    <systemList>
                      <system>
                        <name>scummvm</name>
                        <fullname>ScummVM</fullname>
                        <path>%ROMPATH%/scummvm</path>
                        <extension>.scummvm .dos .ps3 .m3u</extension>
                        <command label="ScummVM">%EMULATOR_SCUMMVM% %ROM%</command>
                      </system>
                    </systemList>
                    """
                        .toByteArray()
                )
                .use { catalog.read(it, KXmlParser()) }

            // Directory-based games (.scummvm, .ps3, .dos, .m3u) are indexed without warnings.
            val scumm = Files.createDirectories(root.resolve("roms/scummvm"))
            Files.createDirectories(scumm.resolve("Monkey.scummvm"))
            Files.createDirectories(scumm.resolve("Doom.dos"))
            Files.createDirectories(scumm.resolve("Pack.m3u"))
            val dirLib =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    Preferences.create(),
                    ::KXmlParser,
                    catalog,
                )
            check(dirLib.warnings.isEmpty()) { "Directory games produced warnings: ${dirLib.warnings}" }
            check(
                dirLib.games.map { it.key } ==
                    listOf("scummvm/Doom.dos", "scummvm/Monkey.scummvm", "scummvm/Pack.m3u")
            ) {
                "Expected directory-based games, got ${dirLib.games.map { it.key }}"
            }

            // Nested artwork matches per subfolder without colliding across same-named ROMs.
            val gba = Files.createDirectories(root.resolve("roms/gba"))
            val sub1 = Files.createDirectories(gba.resolve("usa"))
            val sub2 = Files.createDirectories(gba.resolve("jpn"))
            val sub3 = Files.createDirectories(gba.resolve("eur"))
            Files.createFile(sub1.resolve("Hero.gba"))
            Files.createFile(sub2.resolve("Hero.gba"))
            Files.createFile(sub3.resolve("Hero.gba"))
            Files.createFile(sub3.resolve("Solo.gba"))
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
            val covers = root.resolve("ES-DE/downloaded_media/gba/covers")
            val usCover = Files.createFile(Files.createDirectories(covers.resolve("usa")).resolve("Hero.png"))
            val jpCover = Files.createFile(Files.createDirectories(covers.resolve("jpn")).resolve("Hero.png"))
            val soloCover = Files.createFile(covers.resolve("Solo.png"))

            val artLib =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    Preferences.create(),
                    ::KXmlParser,
                    Fixtures.catalog(),
                )
            val byKey = artLib.games.associateBy { it.key }
            check(byKey.getValue("gba/usa/Hero.gba").cover == usCover.toFile()) { "USA nested cover mismatch" }
            check(byKey.getValue("gba/jpn/Hero.gba").cover == jpCover.toFile()) { "JPN nested cover mismatch" }
            check(byKey.getValue("gba/eur/Hero.gba").cover == null) {
                "Ambiguous nested cover leaked to eur/Hero.gba: ${byKey.getValue("gba/eur/Hero.gba").cover}"
            }
            check(byKey.getValue("gba/eur/Solo.gba").cover == soloCover.toFile()) {
                "Flat fallback cover failed for eur/Solo.gba"
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun manualDiscovery() {
        val root = Files.createTempDirectory("kirakira-manuals")
        try {
            val gba = Files.createDirectories(root.resolve("roms/gba"))
            val usa = Files.createDirectories(gba.resolve("usa"))
            val jpn = Files.createDirectories(gba.resolve("jpn"))
            val eur = Files.createDirectories(gba.resolve("eur"))
            Files.createFile(usa.resolve("Hero.gba"))
            Files.createFile(jpn.resolve("Hero.gba"))
            Files.createFile(eur.resolve("Hero.gba"))
            Files.createFile(eur.resolve("FlatFallback.gba"))
            Files.createFile(gba.resolve("PdfOverImage.gba"))
            Files.createFile(gba.resolve("ImageOnly.gba"))
            Files.createFile(gba.resolve("CocoonOnly.gba"))
            Files.createFile(gba.resolve("EsdeWins.gba"))
            Files.createFile(gba.resolve("FilteredOut.gba"))
            Files.createFile(gba.resolve("UpperPdf.gba"))

            val lists = Files.createDirectories(root.resolve("ES-DE/gamelists/gba"))
            lists.resolve("gamelist.xml").writeText(
                """
                <gameList>
                  <game><path>./usa/Hero.gba</path><name>Hero US</name></game>
                  <game><path>./jpn/Hero.gba</path><name>Hero JP</name></game>
                  <game><path>./eur/Hero.gba</path><name>Hero EU</name></game>
                  <game><path>./eur/FlatFallback.gba</path><name>Flat Fallback</name></game>
                </gameList>
                """
            )

            val esdeManuals = Files.createDirectories(root.resolve("ES-DE/downloaded_media/gba/manuals"))
            val cocoonManuals = Files.createDirectories(root.resolve("Cocoon/downloaded_media/gba/manuals"))

            // Nested PDF manuals match per region without leaking ambiguous stems to eur/.
            val usManual = Files.createFile(Files.createDirectories(esdeManuals.resolve("usa")).resolve("Hero.pdf"))
            val jpManual = Files.createFile(Files.createDirectories(esdeManuals.resolve("jpn")).resolve("Hero.pdf"))
            val flatManual = Files.createFile(esdeManuals.resolve("FlatFallback.pdf"))

            // PDF takes precedence over image manual for the same game.
            val pdfPreferred = Files.createFile(esdeManuals.resolve("PdfOverImage.pdf"))
            Files.createFile(esdeManuals.resolve("PdfOverImage.png"))

            // Image manual works when no PDF exists.
            val imageManual = Files.createFile(esdeManuals.resolve("ImageOnly.webp"))

            // Uppercase .PDF extension matches.
            val upperPdf = Files.createFile(esdeManuals.resolve("UpperPdf.PDF"))

            // ES-DE beats Cocoon; Cocoon is used as fallback when ES-DE lacks a manual.
            val esdePdf = Files.createFile(esdeManuals.resolve("EsdeWins.pdf"))
            Files.createFile(cocoonManuals.resolve("EsdeWins.pdf"))
            val cocoonPdf = Files.createFile(cocoonManuals.resolve("CocoonOnly.pdf"))

            // Hidden files, hidden directories, non-manual files, and directories named *.pdf are ignored.
            Files.createFile(esdeManuals.resolve(".FilteredOut.pdf"))
            Files.createFile(Files.createDirectories(esdeManuals.resolve(".hidden")).resolve("FilteredOut.pdf"))
            Files.createFile(esdeManuals.resolve("FilteredOut.txt"))
            Files.createFile(esdeManuals.resolve("FilteredOut.zip"))
            Files.createFile(esdeManuals.resolve("FilteredOut.xml"))
            Files.createDirectories(esdeManuals.resolve("FilteredOut.pdf"))

            val lib =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    Preferences.create(),
                    ::KXmlParser,
                    Fixtures.catalog(),
                )
            val byKey = lib.games.associateBy { it.key }
            check(byKey.getValue("gba/usa/Hero.gba").manual == usManual.toFile()) {
                "Nested USA PDF manual mismatch"
            }
            check(byKey.getValue("gba/jpn/Hero.gba").manual == jpManual.toFile()) {
                "Nested JPN PDF manual mismatch"
            }
            check(byKey.getValue("gba/eur/Hero.gba").manual == null) {
                "Ambiguous nested manual leaked to eur/Hero.gba: ${byKey.getValue("gba/eur/Hero.gba").manual}"
            }
            check(byKey.getValue("gba/eur/FlatFallback.gba").manual == flatManual.toFile()) {
                "Flat PDF fallback failed for nested ROM"
            }
            check(byKey.getValue("gba/PdfOverImage.gba").manual == pdfPreferred.toFile()) {
                "PDF manual should take priority over image manual"
            }
            check(byKey.getValue("gba/ImageOnly.gba").manual == imageManual.toFile()) {
                "Optional image manual fallback failed"
            }
            check(byKey.getValue("gba/UpperPdf.gba").manual == upperPdf.toFile()) {
                "Uppercase .PDF extension failed to match"
            }
            check(byKey.getValue("gba/EsdeWins.gba").manual == esdePdf.toFile()) {
                "ES-DE manual should take priority over Cocoon manual"
            }
            check(byKey.getValue("gba/CocoonOnly.gba").manual == cocoonPdf.toFile()) {
                "Cocoon fallback manual failed to match"
            }
            check(byKey.getValue("gba/FilteredOut.gba").manual == null) {
                "Hidden, non-PDF, or directory entry leaked as manual: ${byKey.getValue("gba/FilteredOut.gba").manual}"
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
