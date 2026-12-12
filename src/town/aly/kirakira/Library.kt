package town.aly.kirakira

import android.content.*
import android.content.pm.*
import android.os.Environment
import android.os.storage.*
import android.util.*
import java.io.*
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.text.Normalizer
import java.util.*
import java.util.concurrent.*
import org.xmlpull.v1.*

class Library {
    val games = mutableListOf<Entry>()
    val apps = mutableListOf<Entry>()
    val systems = mutableListOf<Entry>()
    val warnings = mutableListOf<String>()
    private val roots: List<File>

    constructor() {
        roots = emptyList()
    }

    constructor(
        root: File,
        internal: File,
        prefs: SharedPreferences,
        parsers: () -> XmlPullParser,
        catalog: SystemCatalog,
    ) {
        roots = storage(root, internal)
        scan(root, prefs, parsers, catalog)
    }

    constructor(context: Context, prefs: SharedPreferences) {
        val root = findLibrary(context)
        roots = storage(root, Environment.getExternalStorageDirectory())
        // PackageManager queries and SD card scanning are independent; overlap them on startup.
        val appScan = Thread({ readApps(context, prefs) }, "KiraKira-Apps")
        appScan.start()
        if (root == null) {
            warnings.add("No ROMs/roms folder found. Check the SD card and file access.")
        } else {
            scan(root, prefs, Xml::newPullParser, SystemCatalog.load(context, roots))
        }
        try {
            appScan.join()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        Log.i(
            "KiraKira",
            "${games.size} games, ${systems.size} systems, ${apps.size} apps, " +
                "${games.count { it.cover != null }} covers, ${games.count { it.hero != null }} backgrounds, " +
                "${games.count { it.metadata.isNotEmpty() }} ES-DE records",
        )
    }

    private class SystemScan(
        val games: MutableList<Entry> = ArrayList(),
        val systems: MutableList<Entry> = ArrayList(),
        val warnings: MutableList<String> = ArrayList(),
    )

    private fun scan(
        root: File,
        prefs: SharedPreferences,
        parsers: () -> XmlPullParser,
        catalog: SystemCatalog,
    ) {
        warnings.addAll(catalog.warnings)
        val directories =
            root.listFiles()
                ?.filter { it.isDirectory && SystemCatalog.validId(it.name) }
                ?.sortedBy { it.name }
                .orEmpty()
        val configured = catalog.systems.values.groupBy { it.directory.substringBefore('/') }
        fun scanDirectory(directory: File): SystemScan {
            val out = SystemScan()
            val definitions = configured[directory.name]
            if (definitions != null) {
                for (system in definitions) readGames(root, system, prefs, parsers, out)
            } else if (gameList(directory.name) != null) {
                // An exported collection may outlive its custom system definition.
                val id = directory.name
                readGames(root, Platform(id, id, id, "", emptyMap(), catalog), prefs, parsers, out)
            }
            return out
        }
        if (directories.size < 4) {
            for (directory in directories) {
                val result = scanDirectory(directory)
                games.addAll(result.games)
                systems.addAll(result.systems)
                warnings.addAll(result.warnings)
            }
            return
        }
        val pool = Executors.newFixedThreadPool(minOf(4, directories.size))
        try {
            val futures = directories.map { dir -> pool.submit(Callable { scanDirectory(dir) }) }
            for (future in futures) {
                val result = future.get()
                games.addAll(result.games)
                systems.addAll(result.systems)
                warnings.addAll(result.warnings)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun gameList(id: String) =
        roots
            .asSequence()
            .map { File(it, "ES-DE/gamelists/$id/gamelist.xml") }
            .firstOrNull { it.isFile }

    private fun foldKey(base: java.nio.file.Path, file: File): String {
        val rel =
            try {
                base.relativize(file.toPath()).toString()
            } catch (_: IllegalArgumentException) {
                file.path
            }
        return Normalizer.normalize(rel.replace('\\', '/'), Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
    }

    private fun sameFile(a: File, b: File): Boolean =
        a == b ||
            try {
                Files.isSameFile(a.toPath(), b.toPath())
            } catch (_: IOException) {
                false
            }

    private fun candidates(
        directory: File,
        system: Platform,
        metadata: MutableMap<File, Map<String, String>>,
        scanWarnings: MutableList<String>,
    ): List<File> {
        // Include indexed subfolders without walking emulator data directories on every rescan.
        // On case-insensitive SD cards (exFAT/FUSE), gamelist.xml paths can differ in case or
        // Unicode normalization from listFiles(); collapse identical files and keep their metadata.
        val files = linkedSetOf<File>()
        val byKey = hashMapOf<String, MutableList<File>>()
        val base = directory.toPath()
        val listedOnly = system.commands.isEmpty()

        fun register(file: File, fromMetadata: Boolean) {
            val key = foldKey(base, file)
            val existing = byKey[key]?.firstOrNull { sameFile(it, file) }
            if (existing != null) {
                if (fromMetadata && existing != file) {
                    val record = metadata[file]
                    if (record != null && !metadata.containsKey(existing)) {
                        metadata[existing] = record
                    }
                }
                return
            }
            files.add(file)
            byKey.getOrPut(key) { ArrayList(1) }.add(file)
        }

        if (!listedOnly) {
            for (file in directory.listFiles().orEmpty()) {
                if (system.playable(file.name) && file.isFile) register(file, false)
            }
        }
        for (file in metadata.keys.toList()) {
            if (!file.toPath().startsWith(base) || !file.isFile) continue
            if (file.relativeTo(directory).anyHidden()) continue
            if (listedOnly || system.playable(file.name)) register(file, true)
        }
        val discs = hashSetOf<File>()
        val discKeys = hashMapOf<String, MutableList<File>>()

        fun hideReferenced(owner: File, target: String) {
            val ref =
                try {
                    owner.toPath().resolveSibling(target).normalize().toFile()
                } catch (_: java.nio.file.InvalidPathException) {
                    return
                }
            if (discs.add(ref)) {
                discKeys.getOrPut(foldKey(base, ref)) { ArrayList(1) }.add(ref)
            }
        }

        for (file in files) {
            if (file.length() > 1024 * 1024) continue
            if (file.extension.equals("m3u", true)) {
                try {
                    file.forEachLine { line ->
                        val name = line.trim().removePrefix("\uFEFF").replace('\\', '/')
                        if (name.isNotEmpty() && !name.startsWith('#')) {
                            hideReferenced(file, name)
                        }
                    }
                } catch (_: IOException) {
                    scanWarnings.add("Could not read " + file.name)
                }
            } else if (file.extension.equals("cue", true)) {
                try {
                    file.forEachLine { line ->
                        val track = cueFileTarget(line)
                        if (track != null) {
                            hideReferenced(file, track)
                        }
                    }
                } catch (_: IOException) {
                    scanWarnings.add("Could not read " + file.name)
                }
            }
        }
        if (discs.isEmpty()) return files.toList()
        return files.filterNot { candidate ->
            candidate in discs ||
                discKeys[foldKey(base, candidate)]?.any { sameFile(it, candidate) } == true
        }
    }

    private fun File.anyHidden() = path.split(File.separatorChar).any { it.startsWith('.') }

    private fun readGames(
        root: File,
        system: Platform,
        prefs: SharedPreferences,
        parsers: () -> XmlPullParser,
        out: SystemScan,
    ) {
        val directory = File(root, system.directory)
        if (!directory.isDirectory) return
        val metadata = parse(system, directory, parsers, out.warnings)
        val files = candidates(directory, system, metadata, out.warnings)
        if (files.isEmpty()) return
        val covers = artwork(system, "icon", "covers", "miximages", "3dboxes")
        val heroes = artwork(system, "hero", "fanart")
        val logos = artwork(system, "logo", "marquees")
        var shots: MutableMap<String, File>? = null
        val entries = ArrayList<Entry>(files.size)
        val allowUnlistedZip =
            system.catalog.profiles[system.folder]
                ?.optString("extensions")
                ?.split(" ")
                ?.contains("zip") != false
        for (file in files) {
            val relative = file.relativeTo(directory).invariantSeparatorsPath
            val name = Entry.stem(file)
            // A patch release beside its extracted executable isn't another game.
            if (!allowUnlistedZip && file.extension.equals("zip", true) && file !in metadata)
                continue
            val item = Entry(system, file, metadata[file].orEmpty(), relative)
            if ("true" == item.field("hidden")) continue
            item.cover = covers[name]
            item.hero = heroes[name]
            item.logo = logos[name]
            if (item.hero == null) {
                if (shots == null) {
                    shots = artwork(system, "screenshot_gameplay", "screenshots", "titlescreens")
                    for (volume in roots) addArtwork(
                        shots,
                        File(volume, "Cocoon/downloaded_media/" + system.folder),
                        "screenshot_title",
                    )
                }
                item.hero = shots[name]
            }
            readPreferences(item, prefs)
            entries.add(item)
        }
        if (entries.isEmpty()) return
        entries.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        out.games.addAll(entries)
        out.systems.add(Entry(system.folder, system.title, system, null))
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
            val list = File(media, folder).listFiles() ?: continue
            for (file in list) {
                val name = file.name
                if (!hasImageExtension(name)) continue
                val stem = Entry.stem(file)
                if (index.containsKey(stem)) continue
                if (file.isFile) {
                    index[stem] = file
                }
            }
        }
    }

    private fun parse(
        system: Platform,
        directory: File,
        parsers: () -> XmlPullParser,
        scanWarnings: MutableList<String>,
    ): MutableMap<File, Map<String, String>> {
        val records: MutableMap<File, Map<String, String>> = HashMap()
        val file = gameList(system.folder) ?: return records
        try {
            // Stream the gamelist without copying the entire file into large Java Strings.
            // ES-DE writes alternativeEmulator as a sibling of gameList, outside the XML root.
            BufferedInputStream(FileInputStream(file), 16384).use { stream ->
                val header = ByteArray(4096)
                stream.mark(header.size)
                val read = stream.read(header)
                if (read <= 0) throw IOException("Missing gameList")
                val head = String(header, 0, read, StandardCharsets.UTF_8)
                val startChar = head.indexOf("<gameList")
                if (startChar >= 0) {
                    val prefixText = head.substring(0, startChar)
                    val startByte = prefixText.toByteArray(StandardCharsets.UTF_8).size.toLong()
                    stream.reset()
                    var skipped = 0L
                    while (skipped < startByte) {
                        val n = stream.skip(startByte - skipped)
                        if (n <= 0) break
                        skipped += n
                    }
                    parseAlternativeEmulator(system, prefixText, parsers)
                    parseGameList(directory, parsers, stream, null, records)
                } else {
                    val xml = String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
                    val start = xml.indexOf("<gameList")
                    if (start < 0) throw IOException("Missing gameList")
                    parseAlternativeEmulator(system, xml.substring(0, start), parsers)
                    parseGameList(
                        directory,
                        parsers,
                        null,
                        StringReader(xml.substring(start)),
                        records,
                    )
                }
            }
        } catch (e: IOException) {
            scanWarnings.add("Check the ES-DE game list for " + system.title)
        } catch (e: XmlPullParserException) {
            scanWarnings.add("Check the ES-DE game list for " + system.title)
        }
        return records
    }

    private fun parseAlternativeEmulator(
        system: Platform,
        prefix: String,
        parsers: () -> XmlPullParser,
    ) {
        val alt = prefix.indexOf("<alternativeEmulator")
        if (alt < 0) return
        val choice = parsers()
        choice.setInput(StringReader(prefix.substring(alt)))
        while (choice.next() != XmlPullParser.END_DOCUMENT) {
            if (choice.eventType == XmlPullParser.START_TAG && choice.name == "label") {
                system.preferred = choice.nextText().trim()
                break
            }
        }
    }

    private fun parseGameList(
        directory: File,
        parsers: () -> XmlPullParser,
        stream: InputStream?,
        reader: Reader?,
        records: MutableMap<File, Map<String, String>>,
    ) {
        val parser = parsers()
        if (stream != null) {
            parser.setInput(stream, "UTF-8")
        } else {
            parser.setInput(reader)
        }
        val basePath = directory.toPath()
        var game: MutableMap<String, String>? = null
        var romPath: String? = null
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name
            if (event == XmlPullParser.START_TAG && "game" == tag) {
                game = HashMap(6)
                romPath = null
            } else if (event == XmlPullParser.START_TAG && game != null) {
                if ("path" == tag) {
                    val text = parser.nextText().trim()
                    if (text.isNotEmpty()) romPath = text
                } else if (tag in KEPT_FIELDS) {
                    val text = parser.nextText().trim()
                    if (text.isNotEmpty()) {
                        game[tag] = text
                    }
                }
            } else if (event == XmlPullParser.END_TAG && "game" == tag && game != null) {
                // A hidden ZIP or a game in a subfolder must not mask a different ROM.
                val path = romPath?.replace('\\', '/')
                if (path != null && path.indexOf('\u0000') < 0) {
                    records[basePath.resolve(path).normalize().toFile()] =
                        if (game.isEmpty()) emptyMap() else game
                }
                game = null
                romPath = null
            }
            event = parser.next()
        }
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
        private fun cueFileTarget(line: String): String? {
            val trimmed = line.trim().removePrefix("\uFEFF")
            if (trimmed.length < 6 || !trimmed.regionMatches(0, "FILE", 0, 4, true)) return null
            if (!trimmed[4].isWhitespace()) return null
            val rest = trimmed.substring(5).trimStart()
            if (rest.isEmpty()) return null
            val raw =
                if (rest[0] == '"') {
                    val end = rest.indexOf('"', 1)
                    if (end <= 1) return null
                    rest.substring(1, end)
                } else {
                    rest.substringBefore(' ').substringBefore('\t')
                }
            val cleaned = raw.trim().replace('\\', '/')
            return cleaned.ifEmpty { null }
        }

        private val KEPT_FIELDS =
            setOf(
                "name",
                "hidden",
                "favorite",
                "altemulator",
                "genre",
                "players",
                "rating",
                "desc",
                "developer",
                "publisher",
                "releasedate",
            )

        private fun hasImageExtension(name: String): Boolean {
            val dot = name.lastIndexOf('.')
            if (dot <= 0) return false
            val len = name.length - dot - 1
            return when (len) {
                3 ->
                    name.regionMatches(dot + 1, "jpg", 0, 3, true) ||
                        name.regionMatches(dot + 1, "png", 0, 3, true)
                4 ->
                    name.regionMatches(dot + 1, "jpeg", 0, 4, true) ||
                        name.regionMatches(dot + 1, "webp", 0, 4, true)
                else -> false
            }
        }

        private fun storage(root: File?, internal: File): List<File> {
            val parent = root?.parentFile
            val volume = parent?.takeIf { it.name.equals("ROMs", true) }?.parentFile
            return listOfNotNull(volume, internal).distinct()
        }

        // Document IDs preserve spelling even when the SD card filesystem folds case.
        private fun File.child(name: String): File? {
            val children = listFiles() ?: return null
            return children.firstOrNull { it.name == name }
                ?: children.firstOrNull { it.name.equals(name, true) }
        }

        internal fun findLibrary(context: Context): File? {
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

        fun readPreferences(item: Entry, prefs: SharedPreferences) {
            item.favorite = prefs.getBoolean("star/" + item.key, "true" == item.field("favorite"))
            if (item.rom == null) return
            item.hideLogo = prefs.getBoolean("hideLogo/" + item.key, false)
            item.lastPlayed = prefs.getLong("play/" + item.key, 0L)
        }
    }
}
