package town.aly.luma;

import java.io.File;
import java.util.List;
import java.util.Map;

public final class ArtTest {
    private static Entry game(String name) {
        Entry e = new Entry(Platform.ADVANCE, new File(name + ".gba"), Map.of());
        e.hero = new File(name + ".png");
        return e;
    }

    public static void main(String[] args) {
        Browser b = new Browser();
        String id = b.shelf.create("Favorites");
        Entry first = game("A"), second = game("B");
        Entry original = new Entry(id, "Favorites", null, null);
        for (Entry e : List.of(first, second)) {
            b.index.put(e.key, e);
            b.shelf.add(id, e.key);
        }
        b.index.put(id, original);
        b.shelf.add(Shelf.TRAY, id);
        b.refreshTray();
        b.open(id);
        original.count = b.items.size();
        FolderArt.select(original, b.items, null, null);
        b.beginMove();
        b.go(1);
        b.finishMove(true);
        b.open(Shelf.HOME);
        Entry home = b.selected();
        if (!second.hero.equals(home.cover)
                || !first.hero.equals(home.hero)
                || !List.of(second.hero).equals(home.previews))
            throw new AssertionError(
                    "Expected B tile, A banner and B preview after moving A past B, got "
                            + home.cover
                            + ", "
                            + home.hero
                            + ", "
                            + home.previews);
        if (b.tray.get(0) != home || home == original || home.count != 2)
            throw new AssertionError(
                    "Home and tray must share a fresh folder for the artwork caches");
    }
}
