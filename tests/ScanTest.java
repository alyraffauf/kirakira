package town.aly.luma;

import org.kxml2.io.KXmlParser;

import java.nio.file.*;

public final class ScanTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("library");
        Path games = Files.createDirectories(root.resolve("roms/gba"));
        Files.createFile(games.resolve("Twin.gba"));
        Files.createFile(games.resolve("Twin.zip"));
        Path lists = Files.createDirectories(root.resolve("ES-DE/gamelists/gba"));
        Files.writeString(
                lists.resolve("gamelist.xml"),
                """
                <gameList>
                  <game><path>./Twin.gba</path><name>Visible</name><favorite>true</favorite></game>
                  <game><path>./Twin.zip</path><hidden>true</hidden></game>
                  <game><path>./sub/Twin.gba</path><hidden>true</hidden></game>
                </gameList>
                """);
        Path media = root.resolve("ES-DE/downloaded_media/gba");
        Files.createDirectories(media.resolve("covers/Twin.png"));
        Path fallback =
                Files.createFile(
                        Files.createDirectories(media.resolve("miximages")).resolve("Twin.jpg"));
        Library library =
                new Library(
                        root.resolve("roms").toFile(),
                        root.toFile(),
                        Preferences.create(),
                        KXmlParser::new, Fixtures.catalog());
        if (library.games.size() != 1
                || !library.games.get(0).key.equals("gba/Twin.gba")
                || !library.games.get(0).title.equals("Visible")
                || !library.games.get(0).favorite)
            throw new AssertionError(
                    "A hidden sibling must not hide Twin.gba or change its metadata");
        if (!fallback.toFile().equals(library.games.get(0).cover))
            throw new AssertionError("A directory named Twin.png must not hide the fallback cover");
    }
}
