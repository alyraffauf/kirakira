package town.aly.luma;

import java.io.File;
import java.util.List;
import java.util.Map;

public final class RemovedTileTest {
    public static void main(String[] args) {
        Entry system = new Entry("gba", "Game Boy Advance", Platform.ADVANCE, null);
        Entry local = new Entry(Platform.ADVANCE, new File("Local.gba"), Map.of());
        local.hero = new File("local.png");
        Entry shortcut = new Entry(Platform.DS, new File("Other.nds"), Map.of());
        shortcut.hero = new File("other.png");
        FolderArt.select(system, List.of(shortcut, local), shortcut, null);
        if (!shortcut.hero.equals(system.cover)) throw new AssertionError("setup");

        // After removing the shortcut, its key can still resolve elsewhere in the library.
        FolderArt.select(system, List.of(local), shortcut, null);
        File whenIndexed = system.cover;
        FolderArt.select(system, List.of(local), null, null);
        if (!java.util.Objects.equals(whenIndexed, system.cover))
            throw new AssertionError(
                    "An unrelated game's availability changed the system tile: "
                            + whenIndexed
                            + " versus "
                            + system.cover);
    }
}
