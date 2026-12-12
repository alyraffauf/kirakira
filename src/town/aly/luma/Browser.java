package town.aly.luma;

import java.util.*;

/** Home and each folder have independent positions. A move is a preview until confirmed. */
final class Browser {
    final Map<String, Integer> positions = new HashMap<>();
    final Map<String, Entry> index = new LinkedHashMap<>();
    final List<Entry> items = new ArrayList<>();
    final List<Entry> tray = new ArrayList<>();
    int quick = -1;

    boolean inTray() {
        return quick >= 0 && quick < tray.size();
    }

    Entry highlighted() {
        return inTray() ? tray.get(quick) : selected();
    }

    void refreshTray() {
        tray.clear();
        tray.addAll(shelf.resolve(Shelf.TRAY, index));
        quick = Math.min(quick, tray.size() - 1);
    }

    boolean bottomRow() {
        return (cursor / columns + 1) * columns >= Math.min(items.size(), start() + capacity());
    }

    Library library;
    Shelf shelf = new Shelf();
    String tab = Shelf.HOME, query = "";
    int cursor, columns = 5, rows = 2;
    private int origin = -1;

    void resize(boolean wide, boolean dense) {
        if (dense) {
            columns = wide ? 9 : 6;
            rows = wide ? 4 : 3;
        } else {
            columns = overview() ? (wide ? 5 : 4) : (wide ? 7 : 5);
            rows = wide && !overview() ? 3 : 2;
        }
    }

    int capacity() {
        return columns * rows;
    }

    int start() {
        return cursor / capacity() * capacity();
    }

    int pages() {
        return Math.max(1, (items.size() + capacity() - 1) / capacity());
    }

    Entry selected() {
        return items.isEmpty() ? null : items.get(cursor);
    }

    boolean overview() {
        return tab.equals(Shelf.HOME);
    }

    boolean moving() {
        return origin >= 0;
    }

    boolean sortable() {
        return overview() || shelf.custom(tab);
    }

    boolean isFolder() {
        return index.containsKey(tab) && index.get(tab).folder();
    }

    String title() {
        return switch (tab) {
            case Shelf.HOME -> "Library";
            case "apps" -> "Apps";
            case "all" -> "All games";
            case "recent" -> "Recently played";
            case "favorite" -> "Favorites";
            case "search" -> "“" + query + "”";
            default -> isFolder() ? index.get(tab).title : "Games";
        };
    }

    void rebuild() {
        index.clear();
        for (Entry game : library.games) index.put(game.key, game);
        for (Entry app : library.apps) index.put(app.key, app);
        shelf.includeSystems(library.systems);
        for (Entry system : library.systems) {
            Entry folder =
                    new Entry(
                            system.key,
                            shelf.names.getOrDefault(system.key, system.title),
                            system.system,
                            null);
            index.put(folder.key, folder);
        }
        for (String id : shelf.names.keySet())
            if (shelf.custom(id)) index.put(id, new Entry(id, shelf.names.get(id), null, null));
        shelf.initializeTray(library.apps);
        refreshTray();
        for (Entry folder : folders()) updateFolder(folder, contents(folder.key));
    }

    private void updateFolder(Entry folder, List<Entry> contents) {
        folder.count = contents.size();
        FolderArt.select(
                folder,
                contents,
                index.get(shelf.covers.get(folder.key)),
                index.get(shelf.banners.get(folder.key)));
    }

    List<Entry> folders() {
        List<Entry> result = shelf.resolve(Shelf.HOME, index);
        result.removeIf(e -> !e.folder());
        return result;
    }

    List<Entry> contents(String folder) {
        List<Entry> result = shelf.resolve(folder, index);
        Entry entry = index.get(folder);
        if (entry != null && entry.system != null)
            for (Entry e : library.games)
                if (e.system == entry.system && !result.contains(e)) result.add(e);
        return result;
    }

    void open(String target) {
        quick = -1;
        if (moving()) finishMove(false);
        positions.put(tab, cursor);
        tab = target;
        items.clear();
        switch (target) {
            case Shelf.HOME -> items.addAll(shelf.resolve(Shelf.HOME, index));
            case "apps" -> items.addAll(library.apps);
            case "all" -> items.addAll(library.games);
            case "favorite" -> {
                for (Entry e : library.games) if (e.favorite) items.add(e);
                for (Entry e : library.apps) if (e.favorite) items.add(e);
            }
            case "recent" -> {
                for (Entry e : library.games) if (e.lastPlayed > 0) items.add(e);
                items.sort(Comparator.comparingLong((Entry e) -> e.lastPlayed).reversed());
            }
            case "search" -> {
                String term = query.toLowerCase(Locale.ROOT);
                for (Entry e : library.games)
                    if (e.title.toLowerCase(Locale.ROOT).contains(term)) items.add(e);
            }
            default -> {
                if (isFolder()) items.addAll(contents(target));
                else {
                    open(Shelf.HOME);
                    return;
                }
            }
        }
        if (tab.equals("all") || tab.equals("favorite") || tab.equals("search"))
            items.sort(Comparator.comparing(e -> e.title, String.CASE_INSENSITIVE_ORDER));
        cursor = Math.max(0, Math.min(items.size() - 1, positions.getOrDefault(tab, 0)));
    }

    // A tray shortcut can change the collection underneath it. Keep both focus positions.
    void refreshCollection(String name) {
        if (!tab.equals(name)) return;
        int shortcut = quick;
        Entry old = selected();
        open(name);
        if (old != null) focus(old.key);
        quick = shortcut;
    }

    void search(String text) {
        query = text.strip();
        open(query.isEmpty() ? "all" : "search");
        cursor = 0;
    }

    void focus(String key) {
        for (int i = 0; i < items.size(); i++)
            if (items.get(i).key.equals(key)) {
                cursor = i;
                break;
            }
    }

    void beginMove() {
        if (sortable() && selected() != null && !moving()) origin = cursor;
    }

    void finishMove(boolean save) {
        if (!moving()) return;
        if (save) {
            shelf.reorder(tab, items);
            if (shelf.custom(tab)) {
                // Artwork caches use Entry identity. Leave the previous snapshot intact.
                Entry folder = new Entry(tab, shelf.names.get(tab), null, null);
                updateFolder(folder, items);
                index.put(tab, folder);
                refreshTray();
            }
        } else go(origin);
        origin = -1;
    }

    void go(int destination) {
        if (destination < 0 || destination >= items.size() || destination == cursor) return;
        if (moving()) items.add(destination, items.remove(cursor));
        cursor = destination;
    }

    void page(int delta) {
        if (pages() <= 1) return;
        int page = Math.floorMod(cursor / capacity() + delta, pages());
        go(Math.min(items.size() - 1, page * capacity() + cursor % capacity()));
    }

    // Only built-in systems participate in the Home-order carousel. Crossing a page
    // while arranging a personal folder must never move a pin out of that folder.
    private String adjacentSystem(int step) {
        Entry current = index.get(tab);
        if (moving() || current == null || current.system == null) return tab;
        List<String> home = shelf.order(Shelf.HOME);
        int start = home.indexOf(tab);
        if (start < 0) return tab;
        for (int i = 1; i < home.size(); i++) {
            Entry e = index.get(home.get(Math.floorMod(start + i * step, home.size())));
            if (e != null && e.folder() && e.system != null && e.count > 0) return e.key;
        }
        return tab;
    }

    private record Target(String tab, int index) {}

    private Target horizontal(int step) {
        int next = cursor + step;
        if (next >= 0 && next < items.size() && next / columns == cursor / columns)
            return new Target(tab, next);

        int page = cursor / capacity() + step;
        int row = cursor % capacity() / columns;
        String folder = tab;
        int count = items.size();
        if (page < 0 || page >= pages()) {
            folder = adjacentSystem(step);
            if (!tab.equals(folder)) count = index.get(folder).count;
            page = step > 0 ? 0 : (count - 1) / capacity();
        }
        int first = page * capacity();
        int last = Math.min(count, first + capacity()) - 1;
        int line = Math.min(row, (last - first) / columns);
        int left = first + line * columns;
        return new Target(folder, step > 0 ? left : Math.min(left + columns - 1, last));
    }

    Entry predicted(int stride) {
        if (items.isEmpty()) return null;
        if (Math.abs(stride) != 1) return items.get(Math.floorMod(cursor + stride, items.size()));
        Target target = horizontal(stride);
        List<Entry> entries = target.tab.equals(tab) ? items : contents(target.tab);
        return entries.get(target.index);
    }

    void move(int delta) {
        if (items.isEmpty()) return;
        if (Math.abs(delta) == 1) {
            Target target = horizontal(delta);
            if (!tab.equals(target.tab)) open(target.tab);
            go(target.index);
        } else if (overview() && Math.abs(delta) == columns) {
            int startRow = (cursor / columns) * columns;
            int dest = startRow + delta;
            if (dest < 0 || dest >= items.size()) return;
            int fromSize = Math.min(items.size() - startRow, columns);
            int toSize = Math.min(items.size() - dest, columns);
            int target = cursor - startRow + Math.round((toSize - fromSize) / 2f);
            go(dest + Math.min(toSize - 1, Math.max(0, target)));
        } else go(Math.min(items.size() - 1, Math.max(0, cursor + delta)));
    }
}
