package town.aly.luma

import java.nio.file.*
import kotlin.io.path.writeText
import org.kxml2.io.KXmlParser

object ScanTest {
    @JvmStatic
    fun main(args: Array<String>) {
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
    }
}
