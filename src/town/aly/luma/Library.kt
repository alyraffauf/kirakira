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
    @JvmField val games = mutableListOf<Entry>()
    @JvmField val apps = mutableListOf<Entry>()
    @JvmField val systems = mutableListOf<Entry>()
    @JvmField val warnings = mutableListOf<String>()
    private val roots: List<File>

    constructor() {
        roots = emptyList()
    }

    constructor(
        root: File,
        internal: File,
        prefs: SharedPreferences,
        parsers: Supplier<XmlPullParser>,
        catalog: SystemCatalog,
    ) {
        roots = storage(root, internal)
        scan(root, prefs, parsers, catalog)
    }

    constructor(context: Context, prefs: SharedPreferences) {
        val root = findLibrary(context)
        roots = storage(root, Environment.getExternalStorageDirectory())
        if (root == null) {
            warnings.add("No ROMs/roms folder found. Check the SD card and file access.")
        } else {
            scan(root, prefs, Xml::newPullParser, SystemCatalog.load(context, roots))
        }
        readApps(context, prefs)
        Log.i(
            "Luma",
            "${games.size} games, ${systems.size} systems, ${apps.size} apps, " +
                "${games.count { it.cover != null }} covers, ${games.count { it.hero != null }} backgrounds, " +
                "${games.count { it.metadata.isNotEmpty() }} ES-DE records",
        )
    }

    private fun scan(
        root: File,
        prefs: SharedPreferences,
        parsers: Supplier<XmlPullParser>,
        catalog: SystemCatalog,
    ) {
        warnings.addAll(catalog.warnings)
        val directories =
            root.listFiles()?.filter { it.isDirectory && SystemCatalog.validId(it.name) }.orEmpty()
        val configured = catalog.systems.values.groupBy { it.directory.substringBefore('/') }
        for (directory in directories.sortedBy { it.name }) {
            val definitions = configured[directory.name]
            if (definitions != null) {
                for (system in definitions) readGames(root, system, prefs, parsers)
            } else if (gameList(directory.name) != null) {
                // An exported collection may outlive its custom system definition.
                val id = directory.name
                readGames(root, Platform(id, id, id, "", emptyMap(), catalog), prefs, parsers)
            }
        }
    }

    private fun gameList(id: String) =
        roots
            .asSequence()
            .map { File(it, "ES-DE/gamelists/$id/gamelist.xml") }
            .firstOrNull { it.isFile }

    private fun candidates(
        directory: File,
        system: Platform,
        metadata: Map<File, Map<String, String>>,
    ): List<File> {
        // Include indexed subfolders without walking emulator data directories on every rescan.
        val files = linkedSetOf<File>()
        val base = directory.toPath()
        val listedOnly = system.commands.isEmpty()
        if (!listedOnly) {
            for (file in directory.listFiles().orEmpty()) {
                if (system.playable(file.name) && file.isFile) files.add(file)
            }
        }
        for (file in metadata.keys) {
            if (!file.toPath().startsWith(base) || !file.isFile) continue
            if (file.relativeTo(directory).anyHidden()) continue
            if (listedOnly || system.playable(file.name)) files.add(file)
        }
        val discs = hashSetOf<File>()
        for (file in files) {
            if (!file.extension.equals("m3u", true) || file.length() > 1024 * 1024) continue
            try {
                file.forEachLine { line ->
                    val name = line.trim().removePrefix("\uFEFF")
                    if (name.isNotEmpty() && !name.startsWith('#'))
                        discs.add(file.resolveSibling(name).normalize())
                }
            } catch (_: IOException) {
                warnings.add("Could not read " + file.name)
            }
        }
        return files.filterNot { it in discs }
    }

    private fun File.anyHidden() = path.split(File.separatorChar).any { it.startsWith('.') }

    private fun readGames(
        root: File,
        system: Platform,
        prefs: SharedPreferences,
        parsers: Supplier<XmlPullParser>,
    ) {
        val directory = File(root, system.directory)
        if (!directory.isDirectory) return
        val metadata = parse(system, directory, parsers)
        val files = candidates(directory, system, metadata)
        if (files.isEmpty()) return
        val covers = artwork(system, "icon", "covers", "miximages", "3dboxes")
        val heroes = artwork(system, "hero", "fanart")
        val logos = artwork(system, "logo", "marquees")
        val shots = artwork(system, "screenshot_gameplay", "screenshots", "titlescreens")
        for (volume in roots) addArtwork(
            shots,
            File(volume, "Cocoon/downloaded_media/" + system.folder),
            "screenshot_title",
        )
        val entries: MutableList<Entry> = ArrayList()
        for (file in files) {
            val relative = file.relativeTo(directory).invariantSeparatorsPath
            val name = Entry.stem(file)
            // A patch release beside its extracted executable isn't another game.
            if (
                file.extension.equals("zip", true) &&
                    file !in metadata &&
                    system.catalog.profiles[system.folder]
                        ?.optString("extensions")
                        ?.split(" ")
                        ?.contains("zip") == false
            )
                continue
            val item = Entry(system, file, metadata[file].orEmpty(), relative)
            if ("true" == item.field("hidden")) continue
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

    private fun artwork(
        system: Platform,
        fallback: String,
        vararg folders: String,
    ): MutableMap<String, File> {
        val index = hashMapOf<String, File>()
        for (volume in roots) addArtwork(
            index,
            File(volume, "ES-DE/downloaded_media/" + system.folder),
            *folders,
        )
        for (volume in roots) addArtwork(
            index,
            File(volume, "Cocoon/downloaded_media/" + system.folder),
            fallback,
        )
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
        val file = gameList(system.folder) ?: return records
        try {
            // ES-DE writes alternativeEmulator as a sibling of gameList, outside the XML root.
            val xml = String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
            val start = xml.indexOf("<gameList")
            if (start < 0) throw IOException("Missing gameList")
            val parser = parsers.get()
            val prefix = xml.substring(0, start)
            if (prefix.contains("<alternativeEmulator")) {
                val choice = parsers.get()
                choice.setInput(
                    StringReader(prefix.substring(prefix.indexOf("<alternativeEmulator")))
                )
                while (choice.next() != XmlPullParser.END_DOCUMENT) {
                    if (choice.eventType == XmlPullParser.START_TAG && choice.name == "label") {
                        system.preferred = choice.nextText().trim()
                        break
                    }
                }
            }
            parser.setInput(StringReader(xml.substring(start)))
            var game: MutableMap<String, String>? = null
            var event = parser.next()
            while (event != XmlPullParser.END_DOCUMENT) {
                val tag = parser.name
                if (event == XmlPullParser.START_TAG && "game" == tag) {
                    game = HashMap()
                } else if (event == XmlPullParser.START_TAG && game != null) {
                    val text = parser.nextText().trim()
                    if (text.isNotEmpty()) {
                        game.put(tag, text)
                    }
                } else if (event == XmlPullParser.END_TAG && "game" == tag && game != null) {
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
        val packages = context.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        for (info in
            packages.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))) {
            val activity = info.activityInfo
            if (!activity.exported || activity.packageName == context.packageName) continue
            val name = ComponentName(activity.packageName, activity.name)
            val app = Entry(name.flattenToString(), info.loadLabel(packages).toString(), null, name)
            readPreferences(app, prefs)
            apps.add(app)
        }
        apps.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }

    companion object {
        private fun storage(root: File?, internal: File): List<File> {
            val parent = root?.parentFile
            val volume = parent?.takeIf { it.name.equals("ROMs", true) }?.parentFile
            return listOfNotNull(volume, internal).distinct()
        }

        // Document IDs preserve spelling even when the SD card filesystem folds case.
        private fun File.child(name: String) =
            listFiles()?.firstOrNull { it.name == name }
                ?: listFiles()?.firstOrNull { it.name.equals(name, true) }

        private fun findLibrary(context: Context): File? {
            val volumes = context.getSystemService(StorageManager::class.java).storageVolumes
            val roots =
                volumes.filter { it.isRemovable }.mapNotNull { it.directory } +
                    Environment.getExternalStorageDirectory()
            for (volume in roots) {
                val parent = volume.child("ROMs") ?: continue
                val root = parent.child("roms")
                if (root?.isDirectory == true) return root
            }
            return null
        }

        @JvmStatic
        fun readPreferences(item: Entry, prefs: SharedPreferences) {
            item.favorite = prefs.getBoolean("star/" + item.key, "true" == item.field("favorite"))
            if (item.rom == null) return
            item.hideLogo = prefs.getBoolean("hideLogo/" + item.key, false)
            item.lastPlayed = prefs.getLong("play/" + item.key, 0L)
        }
    }
}
