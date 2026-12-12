package town.aly.luma;

import org.kxml2.io.KXmlParser;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

public final class CatalogTest {
    private static void load(SystemCatalog catalog, String xml) throws Exception {
        try (var input = new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))) {
            catalog.read(input, new KXmlParser());
        }
    }

    public static void main(String[] args) throws Exception {
        var catalog = Fixtures.catalog();
        load(catalog, """
            <systemList>
              <system><name>future</name><fullname>Future Console</fullname>
                <path>%ROMPATH%/games</path><extension>.disc .M3U</extension>
                <command label="Standard">%EMULATOR_PLAYER%</command>
                <command label="Other">%EMULATOR_ALT% %DATA%=%ROMSAF%</command>
              </system>
              <system><name>escape</name><path>%ROMPATH%/../outside</path></system>
            </systemList>
            """);
        load(catalog, """
            <ruleList><emulator name="ALT">
              <rule type="androidpackage"><entry>example.player/.Main</entry></rule>
            </emulator></ruleList>
            """);
        assert !catalog.getSystems().containsKey("escape");
        assert catalog.getPackages().get("ALT").get(0).equals("example.player/.Main");
        Path internal = Files.createTempDirectory("internal");
        Path sd = Files.createTempDirectory("card");
        Path root = sd.resolve("roms/roms");
        Path games = Files.createDirectories(root.resolve("games"));
        Files.createFile(games.resolve("Twin.disc"));
        Files.createFile(games.resolve("Secret.disc"));
        Files.createFile(games.resolve("ignore.sav"));
        Path sub = Files.createDirectories(games.resolve("set"));
        Files.writeString(sub.resolve("Twin.m3u"), "CD1.disc\n");
        Files.createFile(sub.resolve("CD1.disc"));
        Path lists = Files.createDirectories(sd.resolve("ES-DE/gamelists/future"));
        Files.writeString(lists.resolve("gamelist.xml"), """
            <alternativeEmulator><label>Other</label></alternativeEmulator>
            <gameList>
            <game><path>./Twin.disc</path><name>One</name><altemulator>Standard</altemulator></game>
            <game><path>./set/Twin.m3u</path><name>Two</name></game>
            <game><path>./set/CD1.disc</path><name>Disc 1</name></game>
            <game><path>./Secret.disc</path><hidden>true</hidden></game>
            </gameList>
            """);
        Path media = Files.createDirectories(internal.resolve("ES-DE/downloaded_media/future/covers"));
        Path cover = Files.createFile(media.resolve("Twin.jpg"));
        var library = new Library(root.toFile(), internal.toFile(), Preferences.create(),
                KXmlParser::new, catalog);
        assert library.warnings.isEmpty();
        assert library.systems.size() == 1;
        assert library.systems.get(0).title.equals("Future Console");
        assert library.games.size() == 2;
        var first = library.games.get(0);
        var second = library.games.get(1);
        assert first.key.equals("future/Twin.disc") && second.key.equals("future/set/Twin.m3u");
        assert first.system.playerName(first).equals("Standard");
        assert second.system.playerName(second).equals("Other");
        assert first.cover.equals(cover.toFile());
        System.out.println("Custom systems, emulator overrides, playlists and split storage passed");
    }
}
