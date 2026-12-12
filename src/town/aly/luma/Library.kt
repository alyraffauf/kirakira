package town.aly.luma

import android.content.*
import android.content.pm.*
import android.os.Environment
import android.os.storage.*
import android.util.*
import java.io.*
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.*
import java.util.function.Supplier
import org.xmlpull.v1.*

class Library {
    @JvmField val games: MutableList<Entry> = ArrayList()
    @JvmField val apps: MutableList<Entry> = ArrayList()
    @JvmField val systems: MutableList<Entry> = ArrayList()
    @JvmField val warnings: MutableList<String> = ArrayList()
    private val internal: File
    private val es: File

    constructor(
        root: File?,
        internal: File,
        prefs: SharedPreferences?,
        parsers: Supplier<XmlPullParser>?,
    ) {
        this.internal = internal
        es = File(internal, "ES-DE")
        if (root == null) {
            warnings.add("No ROMs/roms folder found. Check the SD card and file access.")
        } else {
            requireNotNull(prefs)
            requireNotNull(parsers)
            for (system in Platform.entries) {
                readGames(root, system, prefs, parsers)
            }
        }
    }

    constructor(
        context: Context,
        prefs: SharedPreferences,
    ) : this(
        findLibrary(context),
        Environment.getExternalStorageDirectory(),
        prefs,
        Xml::newPullParser,
    ) {
        readApps(context, prefs)
        Log.i(
            "Luma",
            "${games.size} games, ${systems.size} systems, ${apps.size} apps, " +
                "${games.count {it.cover != null}} covers, ${games.count {it.hero != null}} backgrounds, " +
                "${games.count {it.metadata.isNotEmpty()}} ES-DE records",
        )
    }

    private fun readGames(
        root: File,
        system: Platform,
        prefs: SharedPreferences,
        parsers: Supplier<XmlPullParser>,
    ) {
        val directory = File(root, system.folder)
        val files = directory.listFiles()
        if (files == null) return
        val metadata = parse(system, directory, parsers)
        val primary = File(es, "downloaded_media/" + system.folder)
        val fallback = File(internal, "Cocoon/downloaded_media/" + system.folder)
        val covers = artwork(primary, "covers", "miximages", "3dboxes")
        val heroes = artwork(primary, "fanart")
        val logos = artwork(primary, "marquees")
        val shots = artwork(primary, "screenshots", "titlescreens")
        addArtwork(covers, fallback, "icon")
        addArtwork(heroes, fallback, "hero")
        addArtwork(logos, fallback, "logo")
        addArtwork(shots, fallback, "screenshot_gameplay", "screenshot_title")
        val entries: MutableList<Entry> = ArrayList()
        for (file in files) {
            if (!system.playable(file.name) || !file.isFile()) continue
            val name = Entry.stem(file)
            val item = Entry(system, file, metadata[file].orEmpty())
            if (("true" == item.field("hidden"))) continue
            item.cover = covers[name]
            item.hero = heroes[name]
            item.logo = logos[name]
            if (item.hero == null) {
                item.hero = shots[name]
            }
            readPreferences(item, prefs)
            entries.add(item)
        }
        if (entries.isEmpty()) return
        entries.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        games.addAll(entries)
        systems.add(Entry(system.folder, system.title, system, null))
    }

    private fun artwork(media: File, vararg folders: String): MutableMap<String, File> {
        val index: MutableMap<String, File> = HashMap()
        addArtwork(index, media, *folders)
        return index
    }

    private fun addArtwork(index: MutableMap<String, File>, media: File, vararg folders: String) {
        for (folder in folders) {
            val list = File(media, folder).listFiles()
            if (list == null) continue
            for (file in list) {
                val name = file.name.lowercase(Locale.ROOT)
                if (
                    file.isFile() &&
                        (name.endsWith(".jpg") ||
                            name.endsWith(".jpeg") ||
                            name.endsWith(".png") ||
                            name.endsWith(".webp"))
                ) {
                    index.putIfAbsent(Entry.stem(file), file)
                }
            }
        }
    }

    private fun parse(
        system: Platform,
        directory: File,
        parsers: Supplier<XmlPullParser>,
    ): MutableMap<File, MutableMap<String, String>> {
        val records: MutableMap<File, MutableMap<String, String>> = HashMap()
        val file = File(es, "gamelists/" + system.folder + "/gamelist.xml")
        if (!file.isFile()) return records
        try {
            // ES-DE writes alternativeEmulator as a sibling of gameList, outside the XML root.
            val xml = String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
            val start = xml.indexOf("<gameList")
            if (start < 0) throw IOException("Missing gameList")
            val parser = parsers.get()
            parser.setInput(StringReader(xml.substring(start)))
            var game: MutableMap<String, String>? = null
            var event = parser.next()
            while (event != XmlPullParser.END_DOCUMENT) {
                val tag = parser.name
                if (event == XmlPullParser.START_TAG && ("game" == tag)) {
                    game = HashMap()
                } else if (event == XmlPullParser.START_TAG && game != null) {
                    val text = parser.nextText().trim()
                    if (!text.isEmpty()) {
                        game.put(tag, text)
                    }
                } else if (event == XmlPullParser.END_TAG && ("game" == tag) && game != null) {
                    // A hidden ZIP or a game in a subfolder must not mask a different ROM.
                    val path = game["path"]
                    if (path != null && path.indexOf('\u0000') < 0) {
                        records.put(directory.toPath().resolve(path).normalize().toFile(), game)
                    }
                    game = null
                }
                event = parser.next()
            }
        } catch (e: IOException) {
            warnings.add("Check the ES-DE game list for " + system.title)
        } catch (e: XmlPullParserException) {
            warnings.add("Check the ES-DE game list for " + system.title)
        }
        return records
    }

    private fun readApps(context: Context, prefs: SharedPreferences) {
        val packages = context.getPackageManager()
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        for (info in
            packages.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))) {
            val activity = info.activityInfo
            if (!activity.exported || (activity.packageName == context.packageName)) continue
            val name = ComponentName(activity.packageName, activity.name)
            val app = Entry(name.flattenToString(), info.loadLabel(packages).toString(), null, name)
            readPreferences(app, prefs)
            apps.add(app)
        }
        apps.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }

    companion object {
        private fun findLibrary(context: Context): File? {
            val volumes = context.getSystemService(StorageManager::class.java).getStorageVolumes()
            for (volume in volumes) {
                if (!volume.isRemovable() || volume.directory == null) continue
                val root = File(volume.directory, "ROMs/roms")
                if (root.isDirectory()) return root
            }
            val root = File(Environment.getExternalStorageDirectory(), "ROMs/roms")
            return if (root.isDirectory()) root else null
        }

        @JvmStatic
        fun readPreferences(item: Entry, prefs: SharedPreferences) {
            item.favorite = prefs.getBoolean("star/" + item.key, ("true" == item.field("favorite")))
            if (item.rom == null) return
            item.hideLogo = prefs.getBoolean("hideLogo/" + item.key, false)
            item.lastPlayed = prefs.getLong("play/" + item.key, 0L)
        }
    }
}
