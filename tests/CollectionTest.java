package town.aly.luma;

import java.io.File;
import java.util.*;

public final class CollectionTest {
    public static void main(String[] args) {
        Browser b = new Browser();
        b.library = new Library(null, new File("."), null, null);
        Entry a = new Entry(Platform.ADVANCE, new File("First.gba"), Map.of());
        Entry z = new Entry(Platform.COLOR, new File("Last.gbc"), Map.of());
        Entry app = new Entry("test.app/Main", "Clock", null, null);
        b.library.games.addAll(List.of(a, z));
        b.library.apps.add(app);
        b.shelf.add(Shelf.TRAY, a.key);
        b.rebuild();
        a.favorite = app.favorite = true;
        b.open("favorite");
        assert b.items.equals(List.of(app, a)) : "missing app favorite or incorrect title order";
        b.quick = 0;
        a.favorite = false;
        b.refreshCollection("favorite");
        assert b.items.equals(List.of(app)) && b.selected() == app && b.highlighted() == a;
        app.favorite = false;
        b.refreshCollection("favorite");
        assert b.items.isEmpty() && b.selected() == null && b.highlighted() == a;
        assert b.tray.equals(List.of(a)) : "Removing the last favorite changed the tray";

        a.lastPlayed = 2;
        z.lastPlayed = 1;
        b.open("recent");
        b.focus(z.key);
        z.lastPlayed = 3;
        b.refreshCollection("recent");
        assert b.items.equals(List.of(z, a)) && b.selected() == z;
        b.quick = 0;
        a.lastPlayed = 4;
        b.refreshCollection("recent");
        assert b.items.equals(List.of(a, z)) && b.selected() == z && b.highlighted() == a;

        var prefs = Preferences.create();
        Entry imported = new Entry(Platform.ADVANCE, a.rom, Map.of("favorite", "true"));
        Library.readPreferences(imported, prefs);
        assert imported.favorite;
        prefs.edit()
                .putBoolean("star/" + a.key, false)
                .putBoolean("star/" + app.key, true)
                .putLong("play/" + a.key, 42)
                .apply();
        Library.readPreferences(imported, prefs);
        Library.readPreferences(app, prefs);
        assert !imported.favorite && imported.lastPlayed == 42;
        assert app.favorite;
        System.out.println("Mixed favorites, local overrides, recent order and tray focus passed");
    }
}
