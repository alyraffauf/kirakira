package town.aly.luma;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** JVM fixtures use the same offline data as a device without the ES-DE APK. */
final class Fixtures {
    static SystemCatalog catalog() {
        try {
            return new SystemCatalog(
                    Files.readString(Path.of("assets/standalone.json")),
                    Files.readString(Path.of("assets/systems/catalog.json")),
                    Files.readString(Path.of("assets/systems/aliases.json")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static final Map<String, Platform> SYSTEMS = catalog().getSystems();
    static final Platform THREE_DS = SYSTEMS.get("n3ds");
    static final Platform DS = SYSTEMS.get("nds");
    static final Platform ADVANCE = SYSTEMS.get("gba");
    static final Platform COLOR = SYSTEMS.get("gbc");
    static final Platform GAME_BOY = SYSTEMS.get("gb");
    static final Platform N64 = SYSTEMS.get("n64");
    static final Platform SNES = SYSTEMS.get("snes");
    static final Platform NES = SYSTEMS.get("nes");

    static Collection<Platform> values() {
        return SYSTEMS.values();
    }
}
