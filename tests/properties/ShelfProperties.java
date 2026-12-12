package town.aly.luma;

import static org.quicktheories.QuickTheory.qt;
import static org.quicktheories.generators.SourceDSL.*;

import java.io.File;
import java.util.*;

/** A tray with removable media. Hidden pins still occupy slots, even across a restart. */
final class ShelfProperties {
    private enum Op {
        PIN,
        UNPIN,
        TOGGLE_MEDIA,
        SWAP,
        EMPTY,
        RESTART,
        DELETE_FOLDER
    }

    private record Step(Op op, int value) {}

    static void run(long seed, int cases) {
        // Weight insertion enough to keep duplicates and the full-tray branch reachable.
        var op =
                arbitrary()
                        .pick(
                                List.of(
                                        Op.PIN,
                                        Op.PIN,
                                        Op.PIN,
                                        Op.UNPIN,
                                        Op.SWAP,
                                        Op.TOGGLE_MEDIA,
                                        Op.TOGGLE_MEDIA,
                                        Op.RESTART,
                                        Op.DELETE_FOLDER,
                                        Op.EMPTY));
        var command = op.zip(integers().between(0, 10), Step::new);
        qt().withFixedSeed(seed)
                .withExamples(cases)
                .forAll(integers().between(0, 8), lists().of(command).ofSizeBetween(1, 64))
                .checkAssert(
                        (count, trace) -> {
                            Tray tray = new Tray(count);
                            for (Step step : trace) tray.apply(step);
                            tray.restart();
                            tray.verify();
                        });
    }

    private static final class Tray {
        final Browser browser = new Browser();
        final List<Entry> catalog = new ArrayList<>();
        // Reference model keeps the complete physical order, including missing games.
        final List<Entry> pins = new ArrayList<>();
        final Entry folder;
        final String title = "夏・A \"test\" 🕹️";
        boolean deleted;

        Tray(int count) {
            for (int i = 0; i < 10; i++)
                catalog.add(new Entry(Platform.ADVANCE, new File("game " + i + ".gba"), Map.of()));
            String id = browser.shelf.create(title);
            folder = new Entry(id, title, null, null);
            browser.shelf.add(id, catalog.get(0).key);
            browser.shelf.covers.put(id, catalog.get(0).key);
            browser.shelf.banners.put(id, catalog.get(0).key);
            catalog.add(folder);
            for (Entry e : catalog) browser.index.put(e.key, e);
            browser.shelf.initializeTray(List.of());
            for (int i = 0; i < count; i++) apply(new Step(Op.PIN, i));
        }

        void apply(Step step) {
            Entry target = catalog.get(step.value);
            Shelf shelf = browser.shelf;
            switch (step.op) {
                case PIN -> {
                    if (browser.index.containsKey(target.key)) {
                        boolean accepted = pins.size() < 8 && !pins.contains(target);
                        if (shelf.add(Shelf.TRAY, target.key) != accepted)
                            throw new AssertionError("pin result");
                        if (accepted) pins.add(target);
                    }
                }
                case UNPIN -> {
                    if (pins.remove(target) != shelf.order(Shelf.TRAY).remove(target.key))
                        throw new AssertionError("unpin result");
                }
                case TOGGLE_MEDIA -> {
                    if (target != folder && browser.index.remove(target.key) == null)
                        browser.index.put(target.key, target);
                }
                case SWAP -> {
                    List<Entry> visible = visible();
                    if (visible.size() > 1) {
                        int from = step.value % visible.size(), to = (from + 1) % visible.size();
                        Collections.swap(
                                pins,
                                pins.indexOf(visible.get(from)),
                                pins.indexOf(visible.get(to)));
                        Collections.swap(browser.tray, from, to);
                        shelf.reorder(Shelf.TRAY, browser.tray);
                    }
                }
                case DELETE_FOLDER -> {
                    shelf.delete(folder.key);
                    browser.index.remove(folder.key);
                    pins.remove(folder);
                    deleted = true;
                }
                case EMPTY -> {
                    pins.clear();
                    shelf.order(Shelf.TRAY).clear();
                }
                case RESTART -> restart();
            }
            verify();
        }

        void restart() {
            var prefs = Preferences.create();
            ShelfStore.save(prefs, browser.shelf);
            browser.shelf = ShelfStore.read(prefs);
            browser.shelf.initializeTray(
                    List.of(new Entry("com.android.chrome/Main", "Chrome", null, null)));
        }

        List<Entry> visible() {
            return pins.stream().filter(e -> browser.index.containsKey(e.key)).toList();
        }

        void verify() {
            browser.refreshTray();
            Shelf shelf = browser.shelf;
            if (!browser.tray.equals(visible())) throw new AssertionError("visible tray");
            if (!shelf.order(Shelf.TRAY).equals(pins.stream().map(e -> e.key).toList()))
                throw new AssertionError("pin order, including absent media");
            String id = folder.key;
            if (deleted) {
                if (shelf.names.containsKey(id)
                        || shelf.rows.containsKey(id)
                        || shelf.order(Shelf.HOME).contains(id)
                        || shelf.covers.containsKey(id)
                        || shelf.banners.containsKey(id))
                    throw new AssertionError("deleted folder survived");
            } else {
                String first = catalog.get(0).key;
                if (!title.equals(shelf.names.get(id))
                        || !shelf.order(id).equals(List.of(first))
                        || !shelf.order(Shelf.HOME).equals(List.of(id))
                        || !first.equals(shelf.covers.get(id))
                        || !first.equals(shelf.banners.get(id)))
                    throw new AssertionError("folder metadata");
            }
        }
    }
}
