package town.aly.luma;

import static org.quicktheories.QuickTheory.qt;
import static org.quicktheories.generators.SourceDSL.integers;
import static org.quicktheories.generators.SourceDSL.lists;

import java.io.File;
import java.util.*;

final class ArtProperties {
    private static final String ID = "folder:art";

    static void run(long seed, int cases) throws Exception {
        qt().withFixedSeed(seed)
                .withExamples(cases)
                .forAll(
                        lists().of(integers().between(0, 7)).ofSizeBetween(0, 9),
                        integers().between(-3, 10),
                        integers().between(-3, 10),
                        lists().of(integers().between(0, 39)).ofSizeBetween(1, 10))
                .checkAssert(ArtProperties::history);
    }

    // The scanner matches art by stem. A zipped and a raw ROM can share both images.
    private static List<Entry> games(List<Integer> masks) {
        List<Entry> games = new ArrayList<>();
        for (int i = 0; i < masks.size(); i++) {
            int mask = masks.get(i);
            String name = i == 2 ? "Mother 3" : "Game" + i;
            for (String ext : (mask & 4) == 0 ? List.of(".gba") : List.of(".gba", ".zip")) {
                Entry e = new Entry(Platform.ADVANCE, new File(name + ext), Map.of());
                if ((mask & 1) != 0) e.cover = new File("covers", name + ".png");
                if ((mask & 2) != 0) e.hero = new File("fanart", name + ".jpg");
                games.add(e);
            }
        }
        return games;
    }

    private static Entry choice(List<Entry> games, int i) {
        if (i < 0 || i >= games.size() || picture(games.get(i)) == null) return null;
        return games.get(i);
    }

    private static File picture(Entry e) {
        return e.hero != null ? e.hero : e.cover;
    }

    // Rank the complete candidate set, preserving the first occurrence of each path.
    private static void check(Entry folder, List<Entry> order, Entry tile, Entry banner) {
        Set<File> ranked = new LinkedHashSet<>();
        for (Entry e : order) ranked.add(e.hero);
        for (Entry e : order) ranked.add(e.cover);
        ranked.remove(null);
        File cover =
                order.contains(tile)
                        ? picture(tile)
                        : folder.system == null && !ranked.isEmpty()
                                ? ranked.iterator().next()
                                : null;
        if (order.size() > 1) ranked.remove(cover);
        File hero = ranked.isEmpty() ? cover : ranked.iterator().next();
        if (folder.system == Platform.ADVANCE)
            for (Entry e : order)
                if (e.title.equals("Mother 3") && e.hero != null && ranked.contains(e.hero))
                    hero = e.hero;
        if (order.contains(banner)) hero = picture(banner);
        File main = hero;
        List<File> previews =
                order.stream()
                        .filter(e -> main == null || !(main.equals(e.hero) || main.equals(e.cover)))
                        .map(ArtProperties::picture)
                        .filter(Objects::nonNull)
                        .distinct()
                        .limit(4)
                        .toList();
        if (!Objects.equals(cover, folder.cover)
                || !Objects.equals(hero, folder.hero)
                || !previews.equals(folder.previews))
            throw new AssertionError(
                    order.stream().map(e -> e.key).toList()
                            + " expected "
                            + Arrays.asList(cover, hero, previews)
                            + " got "
                            + Arrays.asList(folder.cover, folder.hero, folder.previews));
    }

    private static void history(List<Integer> masks, int t, int h, List<Integer> moves) {
        List<Entry> order = games(masks);
        Entry tile = choice(order, t), banner = choice(order, h);
        Entry system = new Entry("gba", "GBA", Platform.ADVANCE, null);
        FolderArt.select(system, order, tile, banner);
        check(system, order, tile, banner);
        FolderArt.select(system, order, null, null);
        check(system, order, null, null);

        Browser b = new Browser();
        b.shelf.names.put(ID, "Art");
        b.shelf.add(Shelf.HOME, ID);
        b.shelf.add(Shelf.TRAY, ID);
        Entry folder = new Entry(ID, "Art", null, null);
        b.index.put(ID, folder);
        for (Entry e : order) {
            b.shelf.add(ID, e.key);
            b.index.put(e.key, e);
        }
        if (tile != null) b.shelf.covers.put(ID, tile.key);
        if (banner != null) b.shelf.banners.put(ID, banner.key);
        b.refreshTray();
        folder.count = order.size();
        FolderArt.select(folder, order, tile, banner);
        check(folder, order, tile, banner);
        if (order.size() < 2) return;
        for (int move : moves) {
            b.open(ID);
            int from = (move / 2) % order.size();
            int to = move < 20 ? (from + 1) % order.size() : 0;
            boolean save = move % 2 == 0;
            b.go(from);
            b.beginMove();
            b.go(to);
            b.finishMove(save);
            if (save) order.add(to, order.remove(from));
            b.open(Shelf.HOME);
            check(b.selected(), order, tile, banner);
            check(b.tray.get(0), order, tile, banner);
        }

        // A removed shortcut may still resolve in the library. Reuse the destination across reads.
        Entry removed = order.remove(0);
        FolderArt.select(system, order, tile, banner);
        check(system, order, tile, banner);
        FolderArt.select(folder, order, tile, banner);
        check(folder, order, tile, banner);
        order.add(removed);
        FolderArt.select(folder, order, tile, banner);
        check(folder, order, tile, banner);
    }
}
