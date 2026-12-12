package town.aly.luma;

import android.content.*;
import android.content.pm.*;
import android.os.Environment;
import android.os.storage.*;
import android.util.*;

import org.xmlpull.v1.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.function.Supplier;

final class Library {
    final List<Entry> games = new ArrayList<>(),
            apps = new ArrayList<>(),
            systems = new ArrayList<>();
    final List<String> warnings = new ArrayList<>();
    private final File internal;
    private final File es;

    Library(File root, File internal, SharedPreferences prefs, Supplier<XmlPullParser> parsers) {
        this.internal = internal;
        es = new File(internal, "ES-DE");
        if (root == null)
            warnings.add("No ROMs/roms folder found. Check the SD card and file access.");
        else for (Platform system : Platform.values()) readGames(root, system, prefs, parsers);
    }

    Library(Context context, SharedPreferences prefs) {
        this(
                findLibrary(context),
                Environment.getExternalStorageDirectory(),
                prefs,
                Xml::newPullParser);
        readApps(context, prefs);
        Log.i(
                "Luma",
                games.size()
                        + " games, "
                        + systems.size()
                        + " systems, "
                        + apps.size()
                        + " apps, "
                        + games.stream().filter(g -> g.cover != null).count()
                        + " covers, "
                        + games.stream().filter(g -> g.hero != null).count()
                        + " backgrounds, "
                        + games.stream().filter(g -> !g.metadata.isEmpty()).count()
                        + " ES-DE records");
    }

    private static File findLibrary(Context context) {
        List<StorageVolume> volumes =
                context.getSystemService(StorageManager.class).getStorageVolumes();
        for (StorageVolume volume : volumes) {
            if (!volume.isRemovable() || volume.getDirectory() == null) continue;
            File root = new File(volume.getDirectory(), "ROMs/roms");
            if (root.isDirectory()) return root;
        }
        File root = new File(Environment.getExternalStorageDirectory(), "ROMs/roms");
        return root.isDirectory() ? root : null;
    }

    private void readGames(
            File root, Platform system, SharedPreferences prefs, Supplier<XmlPullParser> parsers) {
        File directory = new File(root, system.folder);
        File[] files = directory.listFiles();
        if (files == null) return;
        Map<File, Map<String, String>> metadata = parse(system, directory, parsers);
        File primary = new File(es, "downloaded_media/" + system.folder);
        File fallback = new File(internal, "Cocoon/downloaded_media/" + system.folder);
        Map<String, File> covers = artwork(primary, "covers", "miximages", "3dboxes");
        Map<String, File> heroes = artwork(primary, "fanart");
        Map<String, File> logos = artwork(primary, "marquees");
        Map<String, File> shots = artwork(primary, "screenshots", "titlescreens");
        addArtwork(covers, fallback, "icon");
        addArtwork(heroes, fallback, "hero");
        addArtwork(logos, fallback, "logo");
        addArtwork(shots, fallback, "screenshot_gameplay", "screenshot_title");
        List<Entry> entries = new ArrayList<>();
        for (File file : files) {
            if (!system.playable(file.getName()) || !file.isFile()) continue;
            String name = Entry.stem(file);
            Entry item =
                    new Entry(system, file, metadata.getOrDefault(file, Collections.emptyMap()));
            if ("true".equals(item.field("hidden"))) continue;
            item.cover = covers.get(name);
            item.hero = heroes.get(name);
            item.logo = logos.get(name);
            if (item.hero == null) item.hero = shots.get(name);
            readPreferences(item, prefs);
            entries.add(item);
        }
        if (entries.isEmpty()) return;
        entries.sort(Comparator.comparing(game -> game.title, String.CASE_INSENSITIVE_ORDER));
        games.addAll(entries);
        systems.add(new Entry(system.folder, system.title, system, null));
    }

    static void readPreferences(Entry item, SharedPreferences prefs) {
        item.favorite = prefs.getBoolean("star/" + item.key, "true".equals(item.field("favorite")));
        if (item.rom == null) return;
        item.hideLogo = prefs.getBoolean("hideLogo/" + item.key, false);
        item.lastPlayed = prefs.getLong("play/" + item.key, 0);
    }

    private Map<String, File> artwork(File media, String... folders) {
        Map<String, File> index = new HashMap<>();
        addArtwork(index, media, folders);
        return index;
    }

    private void addArtwork(Map<String, File> index, File media, String... folders) {
        for (String folder : folders) {
            File[] list = new File(media, folder).listFiles();
            if (list == null) continue;
            for (File file : list) {
                String name = file.getName().toLowerCase(Locale.ROOT);
                if (file.isFile()
                        && (name.endsWith(".jpg")
                                || name.endsWith(".jpeg")
                                || name.endsWith(".png")
                                || name.endsWith(".webp")))
                    index.putIfAbsent(Entry.stem(file), file);
            }
        }
    }

    private Map<File, Map<String, String>> parse(
            Platform system, File directory, Supplier<XmlPullParser> parsers) {
        Map<File, Map<String, String>> records = new HashMap<>();
        File file = new File(es, "gamelists/" + system.folder + "/gamelist.xml");
        if (!file.isFile()) return records;
        try {
            // ES-DE writes alternativeEmulator as a sibling of gameList, outside the XML root.
            String xml = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            int start = xml.indexOf("<gameList");
            if (start < 0) throw new IOException("Missing gameList");
            XmlPullParser parser = parsers.get();
            parser.setInput(new StringReader(xml.substring(start)));
            Map<String, String> game = null;
            for (int event = parser.next();
                    event != XmlPullParser.END_DOCUMENT;
                    event = parser.next()) {
                String tag = parser.getName();
                if (event == XmlPullParser.START_TAG && "game".equals(tag)) game = new HashMap<>();
                else if (event == XmlPullParser.START_TAG && game != null) {
                    String text = parser.nextText().trim();
                    if (!text.isEmpty()) game.put(tag, text);
                } else if (event == XmlPullParser.END_TAG && "game".equals(tag) && game != null) {
                    // A hidden ZIP or a game in a subfolder must not mask a different ROM.
                    String path = game.get("path");
                    if (path != null && path.indexOf('\0') < 0)
                        records.put(directory.toPath().resolve(path).normalize().toFile(), game);
                    game = null;
                }
            }
        } catch (IOException | XmlPullParserException e) {
            warnings.add("Check the ES-DE game list for " + system.title);
        }
        return records;
    }

    private void readApps(Context context, SharedPreferences prefs) {
        PackageManager packages = context.getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for (ResolveInfo info :
                packages.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0))) {
            ActivityInfo activity = info.activityInfo;
            if (!activity.exported || activity.packageName.equals(context.getPackageName()))
                continue;
            ComponentName name = new ComponentName(activity.packageName, activity.name);
            Entry app =
                    new Entry(
                            name.flattenToString(),
                            info.loadLabel(packages).toString(),
                            null,
                            name);
            readPreferences(app, prefs);
            apps.add(app);
        }
        apps.sort(Comparator.comparing(app -> app.title, String.CASE_INSENSITIVE_ORDER));
    }
}
