package town.aly.luma;

import static org.quicktheories.QuickTheory.qt;
import static org.quicktheories.generators.SourceDSL.*;

import org.quicktheories.core.Gen;

import java.io.File;
import java.util.*;

final class NavigationProperties {
    private static final String FOLDER = "folder:collection";

    private enum Action {
        LEFT,
        RIGHT,
        UP,
        DOWN,
        PREVIOUS,
        NEXT,
        FIRST_ON_PAGE,
        LAST_ON_PAGE,
        BEGIN,
        SAVE,
        CANCEL,
        SWAP_SCREEN,
        TOGGLE_DENSITY,
        OPEN_OTHER,
        REOPEN_MISSING,
        REOPEN_FOCUS_LAST
    }

    static void run(long seed, int cases) throws Exception {
        // Include short rows and both sides of every page boundary.
        Gen<Integer> count =
                arbitrary()
                        .pick(0, 1, 4, 5, 6, 7, 8, 9, 10, 18, 21, 36, 72)
                        .zip(integers().between(-1, 1), (n, offset) -> Math.max(0, n + offset))
                        .mix(integers().between(0, 95));
        Gen<Action> action =
                arbitrary()
                        .enumValues(Action.class)
                        .mix(
                                arbitrary()
                                        .pick(
                                                Action.BEGIN,
                                                Action.LEFT,
                                                Action.RIGHT,
                                                Action.UP,
                                                Action.DOWN,
                                                Action.NEXT,
                                                Action.PREVIOUS));
        qt().withFixedSeed(seed)
                .withExamples(cases)
                .forAll(count, count, lists().of(action).ofSizeBetween(1, 90))
                .checkAssert(NavigationProperties::replay);
    }

    private static final class Tab {
        final String id;
        List<Entry> saved = new ArrayList<>();
        int cursor;
        int origin = -1;

        Tab(Browser browser, String id, int count) {
            this.id = id;
            if (id.equals(Shelf.HOME)) saved.add(new Entry(FOLDER, "Collection", null, null));
            else browser.shelf.names.put(id, "Collection");
            for (int i = 0; i < count; i++)
                saved.add(new Entry(Platform.ADVANCE, new File(id + i + ".gba"), Map.of()));
            for (Entry e : saved) {
                browser.index.put(e.key, e);
                browser.shelf.add(id, e.key);
            }
        }

        // Reconstruct from the committed order, regardless of the path taken by the drag.
        List<Entry> preview() {
            if (origin < 0) return saved;
            List<Entry> result = new ArrayList<>(saved);
            int low = Math.min(origin, cursor), high = Math.max(origin, cursor);
            Collections.rotate(result.subList(low, high + 1), Integer.compare(origin, cursor));
            return result;
        }

        void finish(boolean save) {
            if (origin < 0) return;
            if (save) saved = preview();
            else cursor = origin;
            origin = -1;
        }

        void checkSaved(Browser browser) {
            List<String> keys = browser.shelf.order(id);
            equal(id + " saved size", saved.size(), keys.size());
            for (int i = 0; i < saved.size(); i++)
                if (!saved.get(i).key.equals(keys.get(i)))
                    throw new AssertionError(
                            id + " changed at slot " + i + ", found " + keys.get(i));
        }
    }

    private record Layout(int columns, int rows) {
        static Layout of(boolean home, boolean wide, boolean dense) {
            if (dense) return wide ? new Layout(9, 4) : new Layout(6, 3);
            if (home) return wide ? new Layout(5, 2) : new Layout(4, 2);
            return wide ? new Layout(7, 3) : new Layout(5, 2);
        }

        int capacity() {
            return rows * columns;
        }

        int horizontal(Tab tab, int direction) {
            int size = tab.saved.size(), cursor = tab.cursor;
            if (size == 0) return 0;
            int candidate = cursor + direction;
            if (candidate >= 0 && candidate < size && candidate / columns == cursor / columns)
                return candidate;
            // Walk page edges and choose the occupied row closest to the starting height.
            int pageCount = (size + capacity() - 1) / capacity();
            int page = Math.floorMod(cursor / capacity() + direction, pageCount);
            int targetRow = cursor / columns % rows;
            int best = -1, gap = Integer.MAX_VALUE;
            for (int i = page * capacity(); i < size && i / capacity() == page; i++) {
                int distance = Math.abs(i / columns % rows - targetRow);
                if (distance < gap || (distance == gap && direction < 0)) {
                    best = i;
                    gap = distance;
                }
            }
            return best;
        }

        int vertical(Tab tab, int direction) {
            int size = tab.saved.size(), cursor = tab.cursor;
            if (size == 0) return 0;
            if (!tab.id.equals(Shelf.HOME))
                return Math.max(0, Math.min(size - 1, cursor + direction * columns));
            // Pick the closest tile center in the neighboring row. Ties go right.
            int row = cursor / columns + direction;
            int best = cursor, distance = Integer.MAX_VALUE;
            for (int i = 0; i < size; i++) {
                if (i / columns != row) continue;
                int gap = Math.abs(center(i, size) - center(cursor, size));
                if (gap <= distance) {
                    distance = gap;
                    best = i;
                }
            }
            return best;
        }

        int center(int i, int size) {
            int inRow = Math.min(columns, size - (i - i % columns));
            return 2 * (i % columns) - (inRow - 1);
        }
    }

    private static void replay(int pins, int games, List<Action> actions) {
        Browser browser = new Browser();
        Tab home = new Tab(browser, Shelf.HOME, pins), folder = new Tab(browser, FOLDER, games);
        Tab tab = home;
        browser.open(tab.id);
        boolean wide = false, dense = false;
        Layout layout = Layout.of(true, wide, dense);
        browser.resize(wide, dense);
        check(browser, tab, layout);
        for (int step = 0; step < actions.size(); step++) {
            Action action = actions.get(step);
            int size = tab.saved.size(), capacity = layout.capacity();
            int offset = tab.cursor % capacity, first = tab.cursor - offset;
            int last = Math.min(first + capacity, size) - 1;
            switch (action) {
                case LEFT, RIGHT -> {
                    int delta = action == Action.LEFT ? -1 : 1;
                    browser.move(delta);
                    tab.cursor = layout.horizontal(tab, delta);
                }
                case UP, DOWN -> {
                    int direction = action == Action.UP ? -1 : 1;
                    browser.move(direction * layout.columns);
                    tab.cursor = layout.vertical(tab, direction);
                }
                case PREVIOUS, NEXT -> {
                    boolean next = action == Action.NEXT;
                    browser.page(next ? 1 : -1);
                    if (size > 0) {
                        int target = first + (next ? capacity : -capacity);
                        if (target < 0) target = size - 1 - (size - 1) % capacity;
                        if (target >= size) target = 0;
                        tab.cursor = Math.min(target + offset, size - 1);
                    }
                }
                case FIRST_ON_PAGE, LAST_ON_PAGE -> {
                    int target = action == Action.FIRST_ON_PAGE ? first : last;
                    browser.go(target);
                    if (size > 0) tab.cursor = target;
                }
                case BEGIN -> {
                    browser.beginMove();
                    if (size > 0 && tab.origin < 0) tab.origin = tab.cursor;
                }
                case SAVE, CANCEL -> {
                    browser.finishMove(action == Action.SAVE);
                    tab.finish(action == Action.SAVE);
                }
                case SWAP_SCREEN -> wide = !wide;
                case TOGGLE_DENSITY -> dense = !dense;
                case OPEN_OTHER, REOPEN_MISSING, REOPEN_FOCUS_LAST -> {
                    tab.finish(false);
                    if (action == Action.OPEN_OTHER) tab = tab == home ? folder : home;
                    browser.open(tab.id);
                    // Home refocuses by key after a rescan. The old tile may have vanished.
                    if (action == Action.REOPEN_FOCUS_LAST) {
                        if (size > 0) tab.cursor = size - 1;
                        browser.focus(size == 0 ? "missing" : tab.saved.get(tab.cursor).key);
                    } else if (action == Action.REOPEN_MISSING) browser.focus("missing");
                }
            }
            layout = Layout.of(tab == home, wide, dense);
            browser.resize(wide, dense);
            try {
                check(browser, tab, layout);
                home.checkSaved(browser);
                folder.checkSaved(browser);
            } catch (AssertionError e) {
                throw new AssertionError(
                        "step " + step + " " + action + " in " + tab.id + ": " + e.getMessage(), e);
            }
        }
    }

    private static void check(Browser browser, Tab tab, Layout layout) {
        List<Entry> expected = tab.preview();
        int pages = 1, start = 0;
        for (int i = layout.capacity(); i < expected.size(); i += layout.capacity()) {
            pages++;
            if (i <= tab.cursor) start = i;
        }
        int end = Math.min(expected.size(), start + layout.capacity());
        equal("columns", layout.columns, browser.columns);
        equal("rows", layout.rows, browser.rows);
        equal("capacity", layout.capacity(), browser.capacity());
        equal("pages", pages, browser.pages());
        equal("start", start, browser.start());
        equal(
                "bottom row",
                end == 0 || tab.cursor / layout.columns == (end - 1) / layout.columns,
                browser.bottomRow());
        equal("tab", tab.id, browser.tab);
        equal("moving", tab.origin >= 0, browser.moving());
        equal("cursor", tab.cursor, browser.cursor);
        // A committed move can replace the folder's artwork snapshot. Its key stays stable.
        equal("visible size", expected.size(), browser.items.size());
        for (int i = 0; i < expected.size(); i++) {
            Entry item = browser.items.get(i);
            equal("tile key", expected.get(i).key, item.key);
            equal("current snapshot", browser.index.get(item.key), item);
        }
        Entry selected = expected.isEmpty() ? null : browser.items.get(tab.cursor);
        equal("selected", selected, browser.selected());
        equal("highlighted", selected, browser.highlighted());
    }

    private static void equal(String label, Object expected, Object actual) {
        if (!Objects.equals(expected, actual))
            throw new AssertionError(label + ": expected " + expected + ", found " + actual);
    }
}
