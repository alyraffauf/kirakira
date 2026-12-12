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

    @JvmStatic
    fun main(args: Array<String>) {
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
    }
}
