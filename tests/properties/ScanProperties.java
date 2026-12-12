package town.aly.luma;

import org.kxml2.io.KXmlParser;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Check every combination of sibling records, XML order and primary artwork type. */
final class ScanProperties {
    private enum Record {
        MISSING,
        HIDDEN,
        NORMAL,
        STARRED
    }

    private enum Cover {
        ABSENT,
        DIRECTORY,
        FILE
    }

    private static final String STEM = "Game & Co. (2)";
    private static final String XML_STEM = "Game &amp; Co. (2)";

    static void run() throws IOException {
        Path root = Files.createTempDirectory("scan");
        Path roms = Files.createDirectories(root.resolve("roms/gba"));
        for (String ext : List.of("gba", "zip", "sav", "srm"))
            Files.createFile(roms.resolve(STEM + "." + ext));
        Files.createDirectory(roms.resolve("Empty.gba"));
        Files.createFile(roms.resolve(".partial.gba"));
        Path xml =
                Files.createDirectories(root.resolve("ES-DE/gamelists/gba"))
                        .resolve("gamelist.xml");
        Path media = root.resolve("ES-DE/downloaded_media/gba");
        Path primary = Files.createDirectories(media.resolve("covers")).resolve(STEM + ".PNG");
        Path fallback =
                Files.createFile(
                        Files.createDirectories(media.resolve("miximages")).resolve(STEM + ".jpg"));

        for (Cover cover : Cover.values()) {
            Files.deleteIfExists(primary);
            if (cover == Cover.DIRECTORY) Files.createDirectory(primary);
            if (cover == Cover.FILE) Files.createFile(primary);
            for (Record raw : Record.values())
                for (Record zip : Record.values())
                    for (boolean reverse : List.of(false, true)) {
                        String rows = record("gba", raw) + record("zip", zip);
                        String others =
                                record("sav", Record.HIDDEN)
                                        + record("gba", Record.HIDDEN).replace("./", "./nested/");
                        Files.writeString(
                                xml,
                                "<alternativeEmulator/><gameList>"
                                        + (reverse ? others + rows : rows + others)
                                        + "</gameList>");
                        var library =
                                new Library(
                                        root.resolve("roms").toFile(),
                                        root.toFile(),
                                        Preferences.create(),
                                        KXmlParser::new, Fixtures.catalog());
                        try {
                            check(library, raw, zip, cover == Cover.FILE ? primary : fallback);
                        } catch (AssertionError failure) {
                            throw new AssertionError(
                                    List.of(raw, zip, cover, reverse).toString(), failure);
                        }
                    }
        }
    }

    private static String record(String ext, Record state) {
        if (state == Record.MISSING) return "";
        return """
        <game><path>./%s.%s</path><name>Label &amp; %s</name>
        <hidden>%s</hidden><favorite>%s</favorite></game>
        """
                .formatted(XML_STEM, ext, ext, state == Record.HIDDEN, state == Record.STARRED);
    }

    private static void check(Library library, Record raw, Record zip, Path chosen) {
        if (!library.warnings.isEmpty()) throw new AssertionError(library.warnings);
        Map<String, Record> expected = new HashMap<>(Map.of("gba", raw, "zip", zip));
        expected.values().removeIf(s -> s == Record.HIDDEN);
        if (library.systems.size() != (expected.isEmpty() ? 0 : 1))
            throw new AssertionError("system visibility");
        for (Entry entry : library.games) {
            String ext = entry.key.substring(entry.key.lastIndexOf('.') + 1);
            Record state = expected.remove(ext);
            if (state == null || !entry.key.equals("gba/" + STEM + "." + ext))
                throw new AssertionError(entry.key);
            String name = state == Record.MISSING ? STEM : "Label & " + ext;
            if (!entry.title.equals(name) || entry.favorite != (state == Record.STARRED))
                throw new AssertionError(entry.key + " inherited unrelated metadata");
            if (!chosen.toFile().equals(entry.cover))
                throw new AssertionError("wrong cover: " + entry.cover);
        }
        if (!expected.isEmpty()) throw new AssertionError("missing entries " + expected);
    }
}
