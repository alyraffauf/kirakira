package town.aly.luma;

import java.util.*;

/** References only. Missing items keep their places until the SD card or app is back. */
final class Shelf {
    static final String HOME = "systems", TRAY = "tray";
    static final int TRAY_SIZE = 8;
    private static final List<String> STARTERS =
            List.of(
                    "com.android.chrome",
                    "psplay.grill.com",
                    "com.nvidia.geforcenow",
                    "com.pokedaisy.app");

    void initializeTray(List<Entry> apps) {
        if (rows.containsKey(TRAY)) return;
        order(TRAY);
        for (String pkg : STARTERS) {
            for (Entry app : apps) {
                if (app.key.startsWith(pkg + "/")) {
                    add(TRAY, app.key);
                    break;
                }
            }
        }
    }

    final Map<String, List<String>> rows = new LinkedHashMap<>();
    final Map<String, String> covers = new HashMap<>(), banners = new HashMap<>();
    final Map<String, String> names = new LinkedHashMap<>();

    List<String> order(String folder) {
        return rows.computeIfAbsent(folder, ignored -> new ArrayList<>());
    }

    void includeSystems(List<Entry> systems) {
        for (Entry e : systems) add(HOME, e.key);
    }

    boolean add(String folder, String key) {
        List<String> keys = order(folder);
        if (keys.contains(key) || (TRAY.equals(folder) && keys.size() >= TRAY_SIZE)) return false;
        keys.add(key);
        return true;
    }

    boolean custom(String id) {
        return id.startsWith("folder:") && names.containsKey(id);
    }

    String create(String name) {
        String id = "folder:" + UUID.randomUUID();
        names.put(id, name);
        add(HOME, id);
        return id;
    }

    void delete(String id) {
        if (!custom(id)) return;
        covers.remove(id);
        banners.remove(id);
        names.remove(id);
        rows.remove(id);
        order(HOME).remove(id);
        if (rows.containsKey(TRAY)) order(TRAY).remove(id);
    }

    void reorder(String id, List<Entry> visible) {
        // Only reorder visible slots. An absent game should recover its position after a rescan.
        List<String> keys = order(id);
        Set<String> present = new HashSet<>();
        for (Entry e : visible) present.add(e.key);
        int index = 0;
        for (int i = 0; i < keys.size(); i++)
            if (present.contains(keys.get(i))) keys.set(i, visible.get(index++).key);
        while (index < visible.size()) keys.add(visible.get(index++).key);
    }

    List<Entry> resolve(String folder, Map<String, Entry> index) {
        List<Entry> entries = new ArrayList<>();
        for (String key : order(folder)) {
            Entry e = index.get(key);
            if (e != null && (HOME.equals(folder) || TRAY.equals(folder) || !e.folder()))
                entries.add(e);
        }
        return entries;
    }
}
