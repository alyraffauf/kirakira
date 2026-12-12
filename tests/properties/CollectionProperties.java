package town.aly.luma;

import static org.quicktheories.QuickTheory.qt;
import static org.quicktheories.generators.SourceDSL.*;

import java.io.File;
import java.util.*;

final class CollectionProperties {
    private enum Action {
        FAVORITE,
        PLAY,
        RESCAN,
        TRAY,
        GRID,
        VIEW_FAVORITES,
        VIEW_RECENT
    }

    private record Step(Action action, int id) {}

    static void run(long seed, int cases) {
        var action =
                arbitrary()
                        .enumValues(Action.class)
                        .mix(arbitrary().pick(Action.FAVORITE, Action.PLAY));
        var step = action.zip(integers().between(0, 7), Step::new);
        qt().withFixedSeed(seed)
                .withExamples(cases)
                .forAll(lists().of(step).ofSizeBetween(1, 55))
                .checkAssert(CollectionProperties::replay);
    }

    // The last two entries stand in for Android app rows. Their ComponentNames are
    // only available on-device. This model checks collection membership by key.
    private static Library scan(android.content.SharedPreferences prefs) {
        Library l = new Library(null, new File("."), null, null);
        for (int i = 0; i < 8; i++) {
            String title = "Title " + (7 - i);
            Entry item;
            if (i < 6) {
                item =
                        new Entry(
                                Platform.ADVANCE,
                                new File(title + ".gba"),
                                Map.of("favorite", Boolean.toString(i == 2)));
                l.games.add(item);
            } else {
                item = new Entry("app." + i + "/Main", title, null, null);
                l.apps.add(item);
            }
            Library.readPreferences(item, prefs);
        }
        return l;
    }

    private static void replay(List<Step> steps) {
        var prefs = Preferences.create();
        Browser b = new Browser();
        b.library = scan(prefs);
        List<Entry> catalog = new ArrayList<>(b.library.games);
        catalog.addAll(b.library.apps);
        List<String> keys = catalog.stream().map(e -> e.key).toList();
        for (String key : keys) b.shelf.add(Shelf.TRAY, key);
        b.rebuild();
        b.open("favorite");
        Set<Integer> hearts = new TreeSet<>(Comparator.reverseOrder());
        hearts.add(2);
        List<Integer> recents = new ArrayList<>();
        int clock = 0;
        for (Step step : steps) {
            int i = step.id;
            Entry e = b.index.get(keys.get(i));
            Entry grid = b.selected();
            int tray = b.quick;
            boolean edit = false;
            switch (step.action) {
                case FAVORITE -> {
                    if (!hearts.add(i)) hearts.remove(i);
                    e.favorite = !e.favorite;
                    prefs.edit().putBoolean("star/" + e.key, e.favorite).apply();
                    b.refreshCollection("favorite");
                    edit = true;
                }
                case PLAY -> {
                    int played = i % 6;
                    recents.remove(Integer.valueOf(played));
                    recents.add(0, played);
                    Entry game = b.index.get(keys.get(played));
                    game.lastPlayed = ++clock;
                    prefs.edit().putLong("play/" + game.key, clock).apply();
                    b.refreshCollection("recent");
                    edit = true;
                }
                case RESCAN -> {
                    b.library = scan(prefs);
                    b.rebuild();
                    b.open(b.tab);
                    if (grid != null) b.focus(grid.key);
                }
                case TRAY -> b.quick = i;
                case GRID -> {
                    b.quick = -1;
                    if (!b.items.isEmpty()) b.go(i % b.items.size());
                }
                case VIEW_FAVORITES -> b.open("favorite");
                case VIEW_RECENT -> b.open("recent");
            }
            Collection<Integer> expected = b.tab.equals("recent") ? recents : hearts;
            assert expected.stream()
                    .map(keys::get)
                    .toList()
                    .equals(b.items.stream().map(item -> item.key).toList());
            assert b.tray.stream().map(item -> item.key).toList().equals(keys);
            assert b.cursor >= 0 && b.cursor < Math.max(1, b.items.size());
            if (edit) {
                assert b.quick == tray;
                if (grid != null && b.items.contains(grid)) assert b.selected() == grid;
            }
        }
    }
}
