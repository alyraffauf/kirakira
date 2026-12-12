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
        println("Custom systems, emulator overrides, playlists and split storage passed")
    }
}
