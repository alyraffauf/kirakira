package town.aly.kirakira

import java.io.*
import java.nio.file.*
import kotlin.io.path.writeText
import org.kxml2.io.KXmlParser

object CatalogTest {
    private fun load(catalog: SystemCatalog, xml: String) {
        ByteArrayInputStream(xml.toByteArray()).use { input -> catalog.read(input, KXmlParser()) }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val catalog = Fixtures.catalog()
        load(
            catalog,
            """
            <systemList>
              <system><name>future</name><fullname>Future Console</fullname>
                <path>%ROMPATH%/games</path><extension>.disc .M3U</extension>
                <command label="Standard">%EMULATOR_PLAYER%</command>
                <command label="Other">%EMULATOR_ALT% %DATA%=%ROMSAF%</command>
              </system>
              <system><name>escape</name><path>%ROMPATH%/../outside</path></system>
            </systemList>
            """,
        )
        load(
            catalog,
            """
            <ruleList><emulator name="ALT">
              <rule type="androidpackage"><entry>example.player/.Main</entry></rule>
            </emulator></ruleList>
            """,
        )
        check(!catalog.systems.containsKey("escape"))
        check((catalog.packages.getValue("ALT")[0] == "example.player/.Main"))
        val internal = Files.createTempDirectory("internal")
        val sd = Files.createTempDirectory("card")
        val root = sd.resolve("roms/roms")
        val games = Files.createDirectories(root.resolve("games"))
        Files.createFile(games.resolve("Twin.disc"))
        Files.createFile(games.resolve("Secret.disc"))
        Files.createFile(games.resolve("ignore.sav"))
        val sub = Files.createDirectories(games.resolve("set"))
        sub.resolve("Twin.m3u").writeText("CD1.disc\n")
        Files.createFile(sub.resolve("CD1.disc"))
        val lists = Files.createDirectories(sd.resolve("ES-DE/gamelists/future"))
        lists
            .resolve("gamelist.xml")
            .writeText(
                """<?xml version="1.0" encoding="UTF-8"?>
            <!-- This document contains a <gameList> after the emulator choice. -->
            ${" ".repeat(8192)}
            <alternativeEmulator><label>Other</label></alternativeEmulator>
            <gameList>
            <game><path>./Twin.disc</path><name>One</name><altemulator>Standard</altemulator></game>
            <game><path>./set/Twin.m3u</path><name>Two</name></game>
            <game><path>./set/CD1.disc</path><name>Disc 1</name></game>
            <game><path>./Secret.disc</path><hidden>true</hidden></game>
            </gameList>
            """
            )
        val media =
            Files.createDirectories(internal.resolve("ES-DE/downloaded_media/future/covers"))
        val cover = Files.createFile(media.resolve("Twin.jpg"))
        val library =
            Library(root.toFile(), internal.toFile(), Preferences.create(), ::KXmlParser, catalog)
        check(library.warnings.isEmpty())
        check(library.systems.size == 1)
        check((library.systems[0].title == "Future Console"))
        check(library.games.size == 2)
        val first = library.games[0]
        val second = library.games[1]
        check((first.key == "future/Twin.disc") && (second.key == "future/set/Twin.m3u"))
        check((checkNotNull(first.system).playerName(first) == "Standard"))
        check((checkNotNull(second.system).playerName(second) == "Other"))
        check((first.cover == cover.toFile()))

        // Blank <entry>, trailing <entry> outside </rule>, nested <name>, trailing path slash, blank <command>.
        val edgeCatalog = Fixtures.catalog()
        val retroBefore = edgeCatalog.packages["RETROARCH"].orEmpty()
        edgeCatalog.read(
            """
            <ruleList>
              <emulator name="RETROARCH"><rule type="androidpackage"><entry>   </entry></rule></emulator>
              <emulator name="EDGE">
                <rule type="androidpackage"><entry>a/.B</entry></rule>
                <entry>leak/.C</entry>
              </emulator>
            </ruleList>
            """
                .byteInputStream(),
            KXmlParser(),
        )
        check(edgeCatalog.packages["RETROARCH"] == retroBefore) { "Blank entry overwrote RETROARCH" }
        check(edgeCatalog.packages["EDGE"] == listOf("a/.B")) { "Entry outside rule leaked" }
        edgeCatalog.read(
            """
            <systemList>
              <system>
                <name>trail</name>
                <fullname>Trail</fullname>
                <path>%ROMPATH%/trail/</path>
                <extension>.rom</extension>
                <extra><name>hijack</name></extra>
                <command label="Blank">   </command>
                <command label="Real">%EMULATOR_EDGE% %ROM%</command>
              </system>
            </systemList>
            """
                .byteInputStream(),
            KXmlParser(),
        )
        val trail = checkNotNull(edgeCatalog.systems["trail"]) { "Trailing slash dropped system" }
        check(trail.directory == "trail")
        check(trail.commands.keys == setOf("Real")) { "Blank command kept: ${trail.commands.keys}" }
        check(!edgeCatalog.systems.containsKey("hijack")) { "Nested name hijacked system id" }

        // Remapping a configured system ID to another folder must not spawn a duplicate fallback scan.
        val remapCatalog = Fixtures.catalog()
        load(
            remapCatalog,
            """
            <systemList>
              <system>
                <name>gba</name>
                <fullname>Game Boy Advance</fullname>
                <path>%ROMPATH%/alt</path>
                <extension>.gba</extension>
                <command label="mGBA">%EMULATOR_RETROARCH% %ROM%</command>
              </system>
            </systemList>
            """,
        )
        val remapRoot = Files.createTempDirectory("kirakira-remap")
        try {
            val altDir = Files.createDirectories(remapRoot.resolve("roms/alt"))
            val gbaDir = Files.createDirectories(remapRoot.resolve("roms/gba"))
            Files.createFile(altDir.resolve("Game.gba"))
            Files.createFile(gbaDir.resolve("Game.gba"))
            val remapList = Files.createDirectories(remapRoot.resolve("ES-DE/gamelists/gba"))
            remapList.resolve("gamelist.xml").toFile().writeText(
                "<gameList><game><path>./Game.gba</path><name>Remapped</name></game></gameList>"
            )
            val remapLib =
                Library(
                    remapRoot.resolve("roms").toFile(),
                    remapRoot.toFile(),
                    Preferences.create(),
                    ::KXmlParser,
                    remapCatalog,
                )
            check(remapLib.games.size == 1) {
                "Expected single remapped game, got ${remapLib.games.map { it.key to it.rom }}"
            }
            check(remapLib.games[0].rom == altDir.resolve("Game.gba").toFile())
            check(checkNotNull(remapLib.games[0].system).player(remapLib.games[0]) != null)
        } finally {
            remapRoot.toFile().deleteRecursively()
        }
        println("Custom systems, emulator overrides, playlists and split storage passed")
    }
}
