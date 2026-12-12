package town.aly.luma;

import java.io.File;
import java.util.List;
import java.util.Locale;

/** Pairs for this library. Only existing local files participate, with a deterministic fallback. */
final class FolderArt {
    static void select(Entry folder, List<Entry> entries, Entry tile, Entry banner) {
        String[] pair =
                switch (folder.key) {
                    case "n3ds" -> new String[] {"link between worlds", "ultra sun"};
                    case "nds" -> new String[] {"heartgold", "chrono trigger"};
                    case "gba" -> new String[] {"metroid fusion", "mother 3"};
                    case "gbc" -> new String[] {"silver version", "gold version"};
                    case "gb" -> new String[] {"kirby's dream land.", "dream land 2"};
                    case "n64" -> new String[] {"super mario 64", "ocarina of time"};
                    case "snes" -> new String[] {"donkey kong country", "yoshi's island"};
                    default -> new String[] {"", ""};
                };
        // System tiles use their own symbol unless the chosen game can still supply art.
        folder.cover =
                folder.system == null ? find(entries, tile, pair[0], null) : chosen(entries, tile);
        folder.hero = find(entries, banner, pair[1], entries.size() == 1 ? null : folder.cover);
        if (folder.hero == null && !entries.isEmpty()) folder.hero = folder.cover;
        folder.previews.clear();
        for (Entry e : entries) {
            if (folder.hero != null && (folder.hero.equals(e.hero) || folder.hero.equals(e.cover)))
                continue;
            File picture = e.hero == null ? e.cover : e.hero;
            if (picture != null
                    && !picture.equals(folder.hero)
                    && !folder.previews.contains(picture)) folder.previews.add(picture);
            if (folder.previews.size() == 4) break;
        }
    }

    private static File chosen(List<Entry> items, Entry choice) {
        if (choice == null || !items.contains(choice)) return null;
        return choice.hero == null ? choice.cover : choice.hero;
    }

    private static File find(List<Entry> items, Entry choice, String part, File avoid) {
        File selected = chosen(items, choice);
        if (selected != null) return selected;
        File fallback = null;
        for (Entry e : items) {
            if (e.hero == null || e.hero.equals(avoid)) continue;
            if (fallback == null) fallback = e.hero;
            if (e.rom != null && e.rom.getName().toLowerCase(Locale.ROOT).contains(part))
                return e.hero;
        }
        if (fallback == null)
            for (Entry e : items) if (e.cover != null && !e.cover.equals(avoid)) return e.cover;
        return fallback;
    }
}
