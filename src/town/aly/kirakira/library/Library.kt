package town.aly.kirakira

import android.content.*
import android.content.pm.*
import android.os.Environment
import android.os.storage.*
import android.util.*
import java.io.*
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.attribute.BasicFileAttributes
import java.util.*
import java.util.concurrent.*
import org.xmlpull.v1.*

class Library {
    private var scannedFolders: List<String> = emptyList()

    internal data class ScanSummary(val games: Int, val systems: List<String>, val folders: List<String>)

    internal fun scanSummary() = ScanSummary(games.size, systems.map { it.title }, scannedFolders)

    internal fun menuPreviewRows(icon: String, sortLabel: String): List<kotlin.Pair<String, String>> =
        when (icon) {
            "heart-fill" -> {
                var favGames = 0
                for (g in games) if (g.favorite) favGames++
                var favApps = 0
                for (a in apps) if (a.favorite) favApps++
                listOf("Games" to favGames.toString(), "Apps" to favApps.toString())
            }
            "clock-counter-clockwise-bold" -> {
                var playedCount = 0
                var latestTitle: String? = null
                var latestAt = 0L
                for (g in games) {
                    if (g.lastPlayed > 0L) {
                        playedCount++
                        if (g.lastPlayed > latestAt) {
                            latestAt = g.lastPlayed
                            latestTitle = g.title
                        }
                    }
                }
                listOf(
                    "Played titles" to playedCount.toString(),
                    "Last played" to (latestTitle ?: "None yet"),
                )
            }
            "game-controller-fill" ->
                listOf(
                    "Total games" to games.size.toString(),
                    "Systems" to systems.size.toString(),
                    "Game order" to sortLabel,
                )
            "squares-four-fill" ->
                listOf("Installed apps" to apps.size.toString())
            "timer-duotone" -> {
                var tracked = 0
                var totalRuns = 0
                var totalMs = 0L
                for (g in games) {
                    if (g.playtime > 0L || g.playCount > 0) {
                        tracked++
                        totalRuns += g.playCount
                        totalMs += g.playtime
                    }
                }
                listOf(
                    "Tracked games" to tracked.toString(),
                    "Sessions" to totalRuns.toString(),
                    "Total time" to PlaySession.formatPlayStats(totalMs, 0).ifEmpty { "0m" },
                )
            }
            else -> emptyList()
        }

    val games = mutableListOf<Entry>()
    // The session worker may still be iterating the previous list during a package update.
    @Volatile var apps = mutableListOf<Entry>()
        internal set

    fun appForPackage(name: String) = apps.firstOrNull { it.app?.packageName == name }

    val systems = mutableListOf<Entry>()
    val warnings = mutableListOf<String>()
    val supportedGamePackages: Set<String>
        get() = supportedPackages
    private val supportedPackages = LinkedHashSet<String>()
    var fingerprint: String = ""
        private set
    internal val hasRomFolder: Boolean
    private val roots: List<File>
    private val scrapedStore: ScraperStore?
    private val customArtDir: File?

    constructor() {
        hasRomFolder = false
        roots = emptyList()
        scrapedStore = null
        customArtDir = null
    }

    constructor(
        root: File,
        internal: File,
        prefs: SharedPreferences,
        parsers: () -> XmlPullParser,
        catalog: SystemCatalog,
        scrapedRoot: File? = null,
        customArtDir: File? = null,
    ) : this(listOf(root), internal, prefs, parsers, catalog, scrapedRoot, customArtDir)

    constructor(
        romRoots: List<File>,
        internal: File,
        prefs: SharedPreferences,
        parsers: () -> XmlPullParser,
        catalog: SystemCatalog,
        scrapedRoot: File? = null,
        customArtDir: File? = null,
    ) {
        hasRomFolder = romRoots.isNotEmpty()
        roots = storageAll(romRoots, internal)
        scrapedStore = scrapedRoot?.let(::ScraperStore)
        this.customArtDir = customArtDir
        scanAll(romRoots, prefs, parsers, catalog)
    }

    constructor(context: Context, prefs: SharedPreferences) {
        val romRoots = LibraryRoots.findAll(context, prefs)
        hasRomFolder = romRoots.isNotEmpty()
        roots = storageAll(romRoots, Environment.getExternalStorageDirectory())
        scrapedStore = ScraperStore(context.filesDir)
        customArtDir = CustomArt.dir(context)
        // PackageManager queries and SD card scanning are independent; overlap them on startup.
        val catalog = SystemCatalog.load(context, roots)
        val discoveredApps = scanWithApps({ readApps(context, prefs) }) {
            rememberSupportedPackages(catalog)
            if (romRoots.isEmpty()) {
                warnings.add("No ROM folder found. Open Settings → Library → ROM folders.")
            } else {
                scanAll(romRoots, prefs, Xml::newPullParser, catalog)
            }
        }
        apps.addAll(discoveredApps)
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

    private fun rememberSupportedPackages(catalog: SystemCatalog) {
        supportedPackages.clear()
        for (components in catalog.packages.values) {
            for (entry in components) {
                val pkg = entry.substringBefore('/').trim()
                if (NowPlaying.isValidPackageName(pkg)) supportedPackages.add(pkg)
            }
        }
        for (system in catalog.systems.values) {
            supportedPackages.addAll(Players.packagesForSystem(system))
        }
    }

    private fun scanAll(
        romRoots: List<File>,
        prefs: SharedPreferences,
        parsers: () -> XmlPullParser,
        catalog: SystemCatalog,
    ) {
        scannedFolders = romRoots.map { it.path }
        warnings.addAll(catalog.warnings)
        rememberSupportedPackages(catalog)
        if (romRoots.isEmpty()) return
        for (system in catalog.systems.values) {
            system.preferred = null
        }
        val seenGameKeys = HashSet<String>()
        val systemsByKey = LinkedHashMap<String, Entry>()
        val gamesBySystem = LinkedHashMap<String, MutableList<Entry>>()
        for (root in romRoots) {
            if (!root.isDirectory) continue
            val rootGames = ArrayList<Entry>()
            val rootSystems = ArrayList<Entry>()
            val rootWarnings = ArrayList<String>()
            scanRoot(root, prefs, parsers, catalog, rootGames, rootSystems, rootWarnings)
            for (w in rootWarnings) {
                if (w !in warnings) warnings.add(w)
            }
            for (sys in rootSystems) {
                systemsByKey.putIfAbsent(sys.key, sys)
            }
            for (g in rootGames) {
                if (seenGameKeys.add(g.key)) {
                    val sysKey = g.system?.folder ?: continue
                    gamesBySystem.getOrPut(sysKey) { ArrayList() }.add(g)
                }
            }
        }
        val sortedSystemKeys = systemsByKey.keys.sorted()
        for (sysKey in sortedSystemKeys) {
            val sysEntry = systemsByKey[sysKey] ?: continue
            val sysGames = gamesBySystem[sysKey].orEmpty()
            if (sysGames.isEmpty()) continue
            val sortedGames =
                sysGames.sortedWith(
                    compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) {
                            it.field("sortname").ifEmpty { it.title }
                        }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
                )
            // Keep the folder default on the first contributing root. Each game retains its own.
            sysEntry.system?.preferred = sysGames.first().rootPlayer?.ifBlank { null }
            systems.add(sysEntry)
            games.addAll(sortedGames)
        }
        val userScreenshotPath =
            prefs.getString(Screenshots.PREF_DIR, null)?.trim()?.takeIf { it.isNotEmpty() }
        val userScreenshots =
            userScreenshotPath?.let { path ->
                Screenshots.UserFolderIndex.scan(File(path), catalog.systems.keys)
            }
        if (userScreenshots != null) {
            resolveUserScreenshots(userScreenshots)
        }
        fingerprint = Achievements.libraryFingerprint(games)
    }

    private fun scanRoot(
        root: File,
        prefs: SharedPreferences,
        parsers: () -> XmlPullParser,
        catalog: SystemCatalog,
        outGames: MutableList<Entry>,
        outSystems: MutableList<Entry>,
        outWarnings: MutableList<String>,
    ) {
        val directories =
            root.listFiles()
                ?.filter { it.isDirectory && SystemCatalog.validId(it.name) }
                ?.sortedBy { it.name }
                .orEmpty()
        val configured = catalog.byDirectory()
        fun scanDirectory(directory: File): SystemScan {
            val out = SystemScan()
            // Match case aliases only if the volume agrees, and keep the on-disk spelling for SAF.
            val definitions =
                configured[directory.name.lowercase()].orEmpty().filter {
                    sameFile(directory, File(root, it.topDirectory))
                }
            for (system in definitions) {
                val folder = File(directory, system.directory.substringAfter('/', ""))
                readGames(root, folder, system, prefs, parsers, out)
            }
            if (definitions.isEmpty() && !catalog.defines(directory.name)) {
                val list = gameList(directory.name, root, directory)
                if (
                    list != null &&
                        !catalog.hasSystem { other ->
                            gameList(other, root)?.let { sameFile(list, it) } == true
                        }
                ) {
                    // An exported collection may outlive its custom system definition.
                    val id = directory.name
                    val system = Platform(id, id, id, "", emptyMap(), catalog)
                    readGames(root, directory, system, prefs, parsers, out)
                }
            }
            return out
        }
        if (directories.size < 4) {
            for (directory in directories) {
                val result = scanDirectory(directory)
                outGames.addAll(result.games)
                outSystems.addAll(result.systems)
                outWarnings.addAll(result.warnings)
            }
            return
        }
        val pool = Executors.newFixedThreadPool(minOf(4, directories.size))
        try {
            val futures = directories.map { dir -> pool.submit(Callable { scanDirectory(dir) }) }
            for (future in futures) {
                val result = future.get()
                outGames.addAll(result.games)
                outSystems.addAll(result.systems)
                outWarnings.addAll(result.warnings)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun resolveUserScreenshots(userScreenshots: Screenshots.UserFolderIndex) {
        if (games.isEmpty()) return
        val globalRomStems = HashSet<String>(games.size * 2)
        val globalFlatCounts = hashMapOf<String, Int>()
        val globalRelCounts = hashMapOf<String, Int>()
        val globalParentCounts = hashMapOf<String, Int>()
        val systemRomStems = hashMapOf<String, MutableSet<String>>()
        val systemFlatCounts = hashMapOf<String, MutableMap<String, Int>>()
        val systemParentCounts = hashMapOf<String, MutableMap<String, Int>>()

        for (item in games) {
            val sys = item.system?.folder ?: continue
            val file = item.rom ?: continue
            val rel = item.key.removePrefix("$sys/")
            val relKey = Screenshots.normalizeKey(relativeStem(rel))
            val flatKey = Screenshots.normalizeKey(Entry.stem(file))
            globalRomStems.add(relKey)
            globalRomStems.add(flatKey)
            globalFlatCounts[flatKey] = (globalFlatCounts[flatKey] ?: 0) + 1
            globalRelCounts[relKey] = (globalRelCounts[relKey] ?: 0) + 1
            val sysStems = systemRomStems.getOrPut(sys) { HashSet() }
            sysStems.add(relKey)
            sysStems.add(flatKey)
            val sysFlats = systemFlatCounts.getOrPut(sys) { hashMapOf() }
            sysFlats[flatKey] = (sysFlats[flatKey] ?: 0) + 1
            val rawParent = rel.substringBeforeLast('/', "").substringAfterLast('/')
            if (rawParent.isNotEmpty()) {
                val parentKey = Screenshots.normalizeKey(rawParent)
                globalParentCounts[parentKey] = (globalParentCounts[parentKey] ?: 0) + 1
                val sysParents = systemParentCounts.getOrPut(sys) { hashMapOf() }
                sysParents[parentKey] = (sysParents[parentKey] ?: 0) + 1
            }
        }

        val globalAmbiguousFlats =
            globalFlatCounts.entries.filter { it.value > 1 }.mapTo(HashSet()) { it.key }
        val globalAmbiguousRels =
            globalRelCounts.entries.filter { it.value > 1 }.mapTo(HashSet()) { it.key }
        val systemAmbiguousFlats =
            systemFlatCounts.mapValues { (_, counts) ->
                counts.entries.filter { it.value > 1 }.mapTo(HashSet()) { it.key }
            }

        for (item in games) {
            val sys = item.system?.folder ?: continue
            val file = item.rom ?: continue
            val rel = item.key.removePrefix("$sys/")
            val relStem = relativeStem(rel)
            val name = Entry.stem(file)
            val rawParent =
                rel.substringBeforeLast('/', "").substringAfterLast('/').ifEmpty { null }
            val parentKey = rawParent?.let { Screenshots.normalizeKey(it) }
            val systemParentUnique =
                parentKey != null && systemParentCounts[sys]?.get(parentKey) == 1
            val globalParentUnique = parentKey != null && globalParentCounts[parentKey] == 1
            val seenIds = HashSet<Any>(item.screenshots.size + 4)
            val seenPaths = HashSet<String>(item.screenshots.size + 4)
            for (existing in item.screenshots) {
                fileIdentity(existing)?.let { seenIds.add(it) }
                seenPaths.add(
                    try {
                        existing.canonicalPath
                    } catch (_: IOException) {
                        existing.absolutePath
                    }
                )
            }
            userScreenshots.collect(
                systemFolder = sys,
                relativeStem = relStem,
                flatStem = name,
                romParentFolder = rawParent,
                systemParentUnique = systemParentUnique,
                globalParentUnique = globalParentUnique,
                systemRomStems = systemRomStems[sys].orEmpty(),
                globalRomStems = globalRomStems,
                out = item.screenshots,
                seenIds = seenIds,
                seenPaths = seenPaths,
                systemAmbiguousRomStems = systemAmbiguousFlats[sys].orEmpty(),
                globalAmbiguousRomStems = globalAmbiguousFlats,
                globalAmbiguousRelStems = globalAmbiguousRels,
            )
            if (item.hero == null) {
                item.hero = item.screenshots.firstOrNull()
            }
        }
    }

    private fun gameList(id: String, romRoot: File? = null, directory: File? = null): File? {
        if (directory != null) {
            val inline = File(directory, "gamelist.xml")
            if (inline.isFile) return inline
        }
        if (romRoot != null) {
            for (local in storageAncestors(romRoot)) {
                val localList = File(local, "ES-DE/gamelists/$id/gamelist.xml")
                if (localList.isFile) return localList
            }
        }
        return roots
            .asSequence()
            .map { File(it, "ES-DE/gamelists/$id/gamelist.xml") }
            .firstOrNull { it.isFile }
    }

    private fun foldKey(base: java.nio.file.Path, file: File): String {
        val rel =
            try {
                base.relativize(file.toPath()).toString()
            } catch (_: IllegalArgumentException) {
                file.path
            }
        return Screenshots.normalizeKey(rel)
    }

    private fun readAttributes(file: File): BasicFileAttributes? =
        try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        } catch (_: IOException) {
            null
        }

    private fun fileIdentity(file: File): Any? = readAttributes(file)?.fileKey()

    private class CandidateScan(
        val files: List<File>,
        val attributes: Map<File, BasicFileAttributes>,
    )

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
    ): CandidateScan {
        // Include indexed subfolders without walking emulator data directories on every rescan.
        // On case-insensitive SD cards (exFAT/FUSE), gamelist.xml paths can differ in case or
        // Unicode normalization from listFiles(); collapse identical files and keep their metadata.
        val files = linkedSetOf<File>()
        val byKey = hashMapOf<String, MutableList<File>>()
        val byId = hashMapOf<Any, File>()
        val idByFile = hashMapOf<File, Any>()
        val attrsByFile = hashMapOf<File, BasicFileAttributes>()
        val base = directory.toPath()
        val listedOnly = !system.hasPlayers()

        fun register(file: File, fromMetadata: Boolean, attrs: BasicFileAttributes?) {
            val key = foldKey(base, file)
            val id = attrs?.fileKey()
            val existing = id?.let(byId::get) ?: byKey[key]?.firstOrNull { sameFile(it, file) }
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
            if (attrs != null) {
                attrsByFile[file] = attrs
            }
            if (id != null) {
                byId[id] = file
                idByFile[file] = id
            }
        }

        if (!listedOnly) {
            for (file in directory.listFiles().orEmpty()) {
                if (!system.playable(file.name)) continue
                val attrs = readAttributes(file) ?: continue
                if (attrs.isRegularFile || (attrs.isDirectory && isDirectoryGame(file, system))) {
                    register(file, false, attrs)
                }
            }
        }
        for (file in metadata.keys.toList()) {
            if (file in files) continue
            if (!file.toPath().startsWith(base)) continue
            if (!listedOnly && !system.playable(file.name)) continue
            if (file.relativeTo(directory).anyHidden()) continue
            val attrs = readAttributes(file) ?: continue
            if (!attrs.isRegularFile && !(attrs.isDirectory && (listedOnly || isDirectoryGame(file, system)))) {
                continue
            }
            register(file, true, attrs)
        }
        val discs = hashSetOf<File>()
        val discIds = hashSetOf<Any>()
        val discKeys = hashMapOf<String, MutableList<File>>()

        fun hideReferenced(owner: File, target: String) {
            val ref =
                try {
                    owner.toPath().resolveSibling(target).normalize().toFile()
                } catch (_: java.nio.file.InvalidPathException) {
                    return
                }
            if (sameFile(ref, owner)) return
            if (discs.add(ref)) {
                (attrsByFile[ref]?.fileKey() ?: fileIdentity(ref))?.let(discIds::add)
                discKeys.getOrPut(foldKey(base, ref)) { ArrayList(1) }.add(ref)
            }
        }

        for (file in files) {
            val isM3u = file.extension.equals("m3u", true)
            val isCue = !isM3u && file.extension.equals("cue", true)
            if (!isM3u && !isCue) continue
            val attrs = attrsByFile[file]
            val isRegular = attrs?.isRegularFile ?: file.isFile
            val size = attrs?.size() ?: file.length()
            if (!isRegular || size > 1024 * 1024) continue
            if (isM3u) {
                try {
                    file.forEachLine { line ->
                        val name = line.removePrefix("\uFEFF").trim().replace('\\', '/')
                        if (name.isNotEmpty() && !name.startsWith('#')) {
                            hideReferenced(file, name)
                        }
                    }
                } catch (_: IOException) {
                    scanWarnings.add("Could not read " + file.name)
                }
            } else {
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
        if (discs.isEmpty()) return CandidateScan(files.toList(), attrsByFile)
        val filtered =
            files.filterNot { candidate ->
                candidate in discs ||
                    idByFile[candidate]?.let(discIds::contains) == true ||
                    discKeys[foldKey(base, candidate)]?.any { sameFile(it, candidate) } == true
            }
        return CandidateScan(filtered, attrsByFile)
    }

    private fun File.anyHidden() = path.split(File.separatorChar).any { it.startsWith('.') }

    private fun readGames(
        romRoot: File,
        rawDirectory: File,
        system: Platform,
        prefs: SharedPreferences,
        parsers: () -> XmlPullParser,
        out: SystemScan,
    ) {
        val directory = rawDirectory.toPath().normalize().toFile()
        if (!directory.isDirectory) return
        val gameList = parse(romRoot, system, directory, parsers, out.warnings)
        val metadata = gameList.records
        val scan = candidates(directory, system, metadata, out.warnings)
        val files = scan.files
        if (files.isEmpty()) return
        val covers = artwork(system, "icon", ScraperStore.Slot.COVER, "covers", "miximages", "3dboxes")
        val heroes = artwork(system, "hero", null, "fanart")
        val logos = artwork(system, "logo", ScraperStore.Slot.LOGO, "marquees")
        val manuals = manuals(system)
        val videos = videos(system)
        val mediaScreenshots = Screenshots.buildMediaIndex(roots, system.folder)
        val scrapedMeta = scrapedStore?.readMetadata(system.folder).orEmpty()
        var scrapedHeroes: ArtworkIndex? = null
        val allowUnlistedZip = system.supportsExtension("zip")
        val romStems = HashSet<String>(files.size * 2)
        val romFlatStemCounts = hashMapOf<String, Int>()
        for (file in files) {
            if (!allowUnlistedZip && file.extension.equals("zip", true) && file !in metadata)
                continue
            if ("true" == metadata[file]?.get("hidden")) continue
            val relative = file.relativeTo(directory).invariantSeparatorsPath
            val relKey = Screenshots.normalizeKey(relativeStem(relative))
            val flatKey = Screenshots.normalizeKey(Entry.stem(file))
            romStems.add(relKey)
            romStems.add(flatKey)
            romFlatStemCounts[flatKey] = (romFlatStemCounts[flatKey] ?: 0) + 1
        }
        val ambiguousRomStems =
            romFlatStemCounts.entries.filter { it.value > 1 }.mapTo(HashSet()) { it.key }
        val entries = ArrayList<Entry>(files.size)
        for (file in files) {
            val relative = file.relativeTo(directory).invariantSeparatorsPath
            val relStem = relativeStem(relative)
            val name = Entry.stem(file)
            // A patch release beside its extracted executable isn't another game.
            if (!allowUnlistedZip && file.extension.equals("zip", true) && file !in metadata)
                continue
            val attrs = scan.attributes[file]
            val item =
                Entry(
                    system,
                    file,
                    metadata[file].orEmpty(),
                    relative,
                    rootPlayer = gameList.preferred,
                    romSize = attrs?.size() ?: -1L,
                    romLastModified = attrs?.lastModifiedTime()?.toMillis() ?: -1L,
                )
            scrapedMeta[relative]?.let(item::mergeMetadata)
            if ("true" == item.field("hidden")) continue
            val seenIds = HashSet<Any>(4)
            val seenPaths = HashSet<String>(4)
            mediaScreenshots.collect(
                relStem,
                name,
                romStems,
                item.screenshots,
                seenIds,
                seenPaths,
                ambiguousRomStems,
            )
            var hero = heroes.resolve(relStem, name)
            if (hero == null && !item.hasScreenshots() && scrapedStore != null) {
                if (scrapedHeroes == null) {
                    scrapedHeroes =
                        ArtworkIndex().also { index ->
                            addArtwork(
                                index,
                                scrapedStore.mediaDir(system.folder),
                                ScraperStore.Slot.HERO.folder,
                                maxDepth = Int.MAX_VALUE,
                            )
                        }
                }
                hero = scrapedHeroes.resolve(relStem, name)
            }
            item.loadMedia(
                covers.resolve(relStem, name), hero, logos.resolve(relStem, name),
                manuals.resolve(relStem, name), videos.resolve(relStem, name),
            )
            readPreferences(item, prefs, customArtDir = customArtDir)
            entries.add(item)
        }
        if (entries.isEmpty()) return
        entries.sortWith(
            compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) {
                    it.field("sortname").ifEmpty { it.title }
                }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        )
        out.games.addAll(entries)
        out.systems.add(Entry(system.folder, system.title, system))
    }

    private class ArtworkIndex {
        private val exact = hashMapOf<String, File>()
        private val flat = hashMapOf<String, File>()
        private val ambiguousFlat = hashSetOf<String>()

        fun add(relativeStem: String, file: File) {
            if (exact.containsKey(relativeStem)) return
            exact[relativeStem] = file
            val slash = relativeStem.lastIndexOf('/')
            if (slash >= 0) {
                val stem = relativeStem.substring(slash + 1)
                if (flat.containsKey(stem)) {
                    ambiguousFlat.add(stem)
                } else {
                    flat[stem] = file
                }
            }
        }

        fun resolve(relativeStem: String, flatStem: String): File? {
            exact[relativeStem]?.let { return it }
            if (relativeStem != flatStem) {
                exact[flatStem]?.let { return it }
                if (flatStem !in ambiguousFlat) return flat[flatStem]
            }
            return null
        }
    }

    private class TieredArtworkIndex(private val tiers: List<ArtworkIndex>) {
        fun resolve(relativeStem: String, flatStem: String): File? {
            for (tier in tiers) {
                tier.resolve(relativeStem, flatStem)?.let { return it }
            }
            return null
        }
    }

    private fun artwork(
        system: Platform,
        fallback: String,
        scrapedSlot: ScraperStore.Slot?,
        vararg folders: String,
    ): TieredArtworkIndex {
        val esde = ArtworkIndex()
        for (volume in roots) addArtwork(
            esde,
            File(volume, "ES-DE/downloaded_media/" + system.folder),
            *folders,
        )
        val cocoon = ArtworkIndex()
        for (volume in roots) addArtwork(
            cocoon,
            File(volume, "Cocoon/downloaded_media/" + system.folder),
            fallback,
        )
        val tiers = ArrayList<ArtworkIndex>(3)
        tiers.add(esde)
        tiers.add(cocoon)
        if (scrapedSlot != null) {
            scrapedStore?.let { store ->
                val scraped = ArtworkIndex()
                addArtwork(
                    scraped,
                    store.mediaDir(system.folder),
                    scrapedSlot.folder,
                    maxDepth = Int.MAX_VALUE,
                )
                tiers.add(scraped)
            }
        }
        return TieredArtworkIndex(tiers)
    }

    private fun addArtwork(
        index: ArtworkIndex,
        media: File,
        vararg folders: String,
        maxDepth: Int = MAX_ARTWORK_DEPTH,
    ) {
        for (folder in folders) {
            val base = File(media, folder)
            if (!base.isDirectory) continue
            scanArtworkDir(index, base, "", 0, maxDepth)
        }
    }

    private fun scanArtworkDir(
        index: ArtworkIndex,
        dir: File,
        prefix: String,
        depth: Int,
        maxDepth: Int = MAX_ARTWORK_DEPTH,
    ) {
        val list = dir.listFiles() ?: return
        list.sortBy { it.name }
        for (file in list) {
            val name = file.name
            if (name.startsWith(".")) continue
            if (file.isDirectory) {
                if (depth < maxDepth && !Files.isSymbolicLink(file.toPath())) {
                    val nextPrefix = if (prefix.isEmpty()) name else "$prefix/$name"
                    scanArtworkDir(index, file, nextPrefix, depth + 1, maxDepth)
                }
                continue
            }
            if (!hasImageExtension(name) || !file.isFile) continue
            val stem = Entry.stem(file)
            val relStem = if (prefix.isEmpty()) stem else "$prefix/$stem"
            index.add(relStem, file)
        }
    }

    private fun manuals(system: Platform): ArtworkIndex {
        val index = ArtworkIndex()
        val imageFallback = ArrayList<kotlin.Pair<String, File>>()
        for (volume in roots) {
            val base = File(volume, "ES-DE/downloaded_media/" + system.folder + "/manuals")
            if (base.isDirectory) scanManualDir(index, imageFallback, base, "", 0)
        }
        for (volume in roots) {
            val base = File(volume, "Cocoon/downloaded_media/" + system.folder + "/manuals")
            if (base.isDirectory) scanManualDir(index, imageFallback, base, "", 0)
        }
        for ((relStem, file) in imageFallback) {
            index.add(relStem, file)
        }
        return index
    }

    private fun scanManualDir(
        index: ArtworkIndex,
        imageFallback: MutableList<kotlin.Pair<String, File>>,
        dir: File,
        prefix: String,
        depth: Int,
    ) {
        val list = dir.listFiles() ?: return
        list.sortBy { it.name }
        for (file in list) {
            val name = file.name
            if (name.startsWith(".")) continue
            if (file.isDirectory) {
                if (depth < MAX_ARTWORK_DEPTH) {
                    val nextPrefix = if (prefix.isEmpty()) name else "$prefix/$name"
                    scanManualDir(index, imageFallback, file, nextPrefix, depth + 1)
                }
                continue
            }
            if (!file.isFile) continue
            val stem = Entry.stem(file)
            val relStem = if (prefix.isEmpty()) stem else "$prefix/$stem"
            if (hasPdfExtension(name)) {
                index.add(relStem, file)
            } else if (hasImageExtension(name)) {
                imageFallback.add(relStem to file)
            }
        }
    }

    private fun videos(system: Platform): ArtworkIndex {
        val index = ArtworkIndex()
        for (volume in roots) {
            val base = File(volume, "ES-DE/downloaded_media/" + system.folder + "/videos")
            if (base.isDirectory) scanVideoDir(index, base, "", 0)
        }
        for (volume in roots) {
            val base = File(volume, "Cocoon/downloaded_media/" + system.folder + "/videos")
            if (base.isDirectory) scanVideoDir(index, base, "", 0)
        }
        return index
    }

    private fun scanVideoDir(
        index: ArtworkIndex,
        dir: File,
        prefix: String,
        depth: Int,
    ) {
        val list = dir.listFiles() ?: return
        list.sortBy { it.name }
        for (file in list) {
            val name = file.name
            if (name.startsWith(".")) continue
            if (file.isDirectory) {
                if (depth < MAX_ARTWORK_DEPTH && !Files.isSymbolicLink(file.toPath())) {
                    val nextPrefix = if (prefix.isEmpty()) name else "$prefix/$name"
                    scanVideoDir(index, file, nextPrefix, depth + 1)
                }
                continue
            }
            if (!file.isFile || !VideoSnap.isSupportedVideo(name)) continue
            val stem = Entry.stem(file)
            val relStem = if (prefix.isEmpty()) stem else "$prefix/$stem"
            index.add(relStem, file)
        }
    }

    private class GameList {
        val records = linkedMapOf<File, Map<String, String>>()
        // Empty selects automatic resolution, even when another root specifies a player.
        var preferred = ""
    }

    private fun parse(
        romRoot: File,
        system: Platform,
        directory: File,
        parsers: () -> XmlPullParser,
        scanWarnings: MutableList<String>,
    ): GameList {
        val result = GameList()
        val file = gameList(system.folder, romRoot, directory) ?: return result
        try {
            file.inputStream().buffered().use { stream ->
                val parser = parsers()
                parser.setInput(wrapGameList(stream), "UTF-8")
                parseGameListDocument(directory, parser, result)
            }
        } catch (_: IOException) {
            scanWarnings.add("Check the ES-DE game list for " + system.title)
        } catch (_: XmlPullParserException) {
            scanWarnings.add("Check the ES-DE game list for " + system.title)
        } catch (_: InvalidPathException) {
            scanWarnings.add("Check the ES-DE game list for " + system.title)
        }
        return result
    }

    // ES-DE emits alternativeEmulator and gameList as sibling roots. Wrap both for the XML
    // parser, stripping the optional UTF-8 BOM and declaration that must precede any root.
    private fun wrapGameList(stream: BufferedInputStream): InputStream {
        stream.mark(3)
        if (stream.read() != 0xef || stream.read() != 0xbb || stream.read() != 0xbf) stream.reset()
        stream.skipXmlWhitespace()
        stream.mark(5)
        if ("<?xml".all { stream.read() == it.code }) {
            while (true) {
                when (stream.read()) {
                    -1 -> throw IOException("Unterminated XML declaration")
                    '>'.code -> break
                }
            }
            stream.skipXmlWhitespace()
        } else {
            stream.reset()
        }
        val parts = listOf("<esde>".byteInputStream(), stream, "</esde>".byteInputStream())
        return SequenceInputStream(Collections.enumeration(parts))
    }

    // The pull parser would otherwise accumulate a long padded prefix as a single text token.
    private fun BufferedInputStream.skipXmlWhitespace() {
        while (true) {
            mark(1)
            val b = read()
            if (b != ' '.code && b != '\t'.code && b != '\r'.code && b != '\n'.code) break
        }
        reset()
    }

    private fun parseGameListDocument(
        directory: File,
        parser: XmlPullParser,
        result: GameList,
    ) {
        val basePath = directory.toPath()
        var sawRoot = false
        var inAlternative = false
        var inGameList = false
        var game: MutableMap<String, String>? = null
        var romPath: String? = null
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name
            if (event == XmlPullParser.START_TAG && parser.depth == 2) {
                when (tag) {
                    "gameList" -> {
                        sawRoot = true
                        inGameList = true
                        inAlternative = false
                    }
                    "alternativeEmulator" -> {
                        sawRoot = true
                        inAlternative = true
                        inGameList = false
                    }
                    else -> {
                        inAlternative = false
                        inGameList = false
                    }
                }
            } else if (event == XmlPullParser.END_TAG && parser.depth == 2) {
                if (tag == "gameList") {
                    inGameList = false
                    game = null
                    romPath = null
                } else if (tag == "alternativeEmulator") {
                    inAlternative = false
                }
            } else if (inAlternative && event == XmlPullParser.START_TAG && parser.depth == 3 && tag == "label") {
                result.preferred = parser.nextText().trim()
            } else if (inGameList) {
                if (event == XmlPullParser.START_TAG && parser.depth == 3 && "game" == tag) {
                    game = HashMap(6)
                    romPath = null
                } else if (event == XmlPullParser.START_TAG && parser.depth == 4 && game != null) {
                    if ("path" == tag) {
                        val text = parser.nextText().trim()
                        if (text.isNotEmpty()) romPath = text
                    } else if (tag in KEPT_FIELDS) {
                        val text = parser.nextText().trim()
                        if (text.isNotEmpty()) {
                            game[tag] = text
                        }
                    }
                } else if (event == XmlPullParser.END_TAG && parser.depth == 3 && "game" == tag && game != null) {
                    // A hidden ZIP or a game in a subfolder must not mask a different ROM.
                    val path = romPath?.replace('\\', '/')
                    if (path != null && path.indexOf('\u0000') < 0) {
                        try {
                            result.records[basePath.resolve(path).normalize().toFile()] =
                                if (game.isEmpty()) emptyMap() else game
                        } catch (_: InvalidPathException) {
                            // Skip a malformed path record rather than aborting the scan.
                        }
                    }
                    game = null
                    romPath = null
                }
            }
            event = parser.next()
        }
        if (!sawRoot) throw IOException("Missing gameList")
    }

    internal fun readApps(context: Context, prefs: SharedPreferences, packageName: String? = null): List<Entry> {
        val discovered = ArrayList<Entry>()
        val packages = context.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
        for (info in
            packages.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))) {
            val activity = info.activityInfo
            if (!activity.exported || activity.packageName == context.packageName) continue
            val app =
                Entry.app(activity.packageName, activity.name, info.loadLabel(packages).toString())
            app.captureOriginalArtwork()
            readPreferences(app, prefs, customArtDir = customArtDir)
            discovered.add(app)
        }
        return discovered.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }

    companion object {
        internal fun scanWithApps(discover: () -> List<Entry>, scanGames: () -> Unit): List<Entry> {
            val task = FutureTask(Callable(discover))
            Thread(task, "KiraKira-Apps").start()
            try {
                scanGames()
                return task.get()
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw interrupted
            } finally {
                task.cancel(true)
            }
        }

        private fun cueFileTarget(line: String): String? {
            val trimmed = line.removePrefix("\uFEFF").trim()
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

        private const val MAX_ARTWORK_DEPTH = 4

        private val DIRECTORY_GAME_EXTENSIONS =
            setOf("scummvm", "ps3", "dos", "m3u", "pc", "daphne", "singe", "wine", "xbox360", "wiiu")

        private fun isDirectoryGame(file: File, system: Platform): Boolean {
            if (!file.isDirectory || !system.playable(file.name)) return false
            if (file.extension.lowercase(Locale.ROOT) in DIRECTORY_GAME_EXTENSIONS) return true
            return file.listFiles()?.isNotEmpty() == true
        }

        private fun relativeStem(relativePath: String): String {
            val slash = relativePath.lastIndexOf('/')
            val dot = relativePath.lastIndexOf('.')
            return if (dot > slash + 1) relativePath.substring(0, dot) else relativePath
        }

        private val KEPT_FIELDS =
            setOf(
                "name",
                "sortname",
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
                "playcount",
            )

        internal fun hasPdfExtension(name: String): Boolean {
            val dot = name.lastIndexOf('.')
            return dot > 0 &&
                name.length - dot - 1 == 3 &&
                name.regionMatches(dot + 1, "pdf", 0, 3, true)
        }

        internal fun hasImageExtension(name: String): Boolean {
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

        private fun hasFrontendDir(dir: File): Boolean =
            dir.child("ES-DE")?.isDirectory == true || dir.child("Cocoon")?.isDirectory == true

        internal fun storageAll(romRoots: List<File>, internal: File): List<File> {
            val out = ArrayList<File>(romRoots.size * 2 + 1)
            for (root in romRoots) {
                for (candidate in storage(root, internal)) {
                    if (candidate !in out) out.add(candidate)
                }
            }
            if (internal !in out) out.add(internal)
            return out
        }

        internal fun storageAncestors(root: File?): List<File> {
            val candidates = ArrayList<File>(2)
            val parent = root?.parentFile
            if (parent != null) {
                if (hasFrontendDir(parent)) {
                    candidates.add(parent)
                }
                val grandParent = parent.parentFile
                if (
                    grandParent != null &&
                        (hasFrontendDir(grandParent) ||
                            parent.name.equals("ROMs", true) ||
                            parent.name.equals("Emulation", true))
                ) {
                    candidates.add(grandParent)
                } else if (
                    candidates.isEmpty() &&
                        !parent.name.equals("ROMs", true) &&
                        !parent.name.equals("Emulation", true)
                ) {
                    candidates.add(parent)
                }
            }
            return candidates.distinct()
        }

        internal fun storage(root: File?, internal: File): List<File> {
            val candidates = ArrayList<File>(3)
            candidates.addAll(storageAncestors(root))
            candidates.add(internal)
            return candidates.distinct()
        }

        // Document IDs preserve spelling even when the SD card filesystem folds case.
        private fun File.child(name: String): File? {
            val children = listFiles() ?: return null
            return children.firstOrNull { it.name == name }
                ?: children.firstOrNull { it.name.equals(name, true) }
        }

        internal fun resolveLibrary(volumes: List<File>, customRoot: String? = null): File? {
            if (!customRoot.isNullOrBlank()) {
                val configured = File(customRoot.trim())
                if (configured.isDirectory) return configured
            }
            for (volume in volumes) {
                val root = volume.child("ROMs")?.child("roms")
                if (root?.isDirectory == true) return root
            }
            for (volume in volumes) {
                val roms = volume.child("ROMs")
                if (roms?.isDirectory == true) return roms
                val emulation = volume.child("Emulation")?.child("roms")
                if (emulation?.isDirectory == true) return emulation
            }
            return null
        }

        internal fun findLibrary(context: Context): File? {
            val custom =
                try {
                    context
                        .getSharedPreferences("kirakira", Context.MODE_PRIVATE)
                        .getString("romRoot", null)
                } catch (_: Exception) {
                    null
                }
            val volumes = context.getSystemService(StorageManager::class.java).storageVolumes
            val roots =
                volumes.filter { it.isRemovable }.mapNotNull { it.directory } +
                    Environment.getExternalStorageDirectory()
            return resolveLibrary(roots, custom)
        }

        fun dualScreen(item: Entry, prefs: SharedPreferences): Boolean {
            val key = "dual/" + item.key
            if (prefs.contains(key)) return prefs.getBoolean(key, false)
            val legacy = item.app?.legacyKey ?: return false
            return prefs.getBoolean("dual/$legacy", false)
        }

        private val ANDROID_PACKAGE =
            Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")
        private val ANDROID_CLASS =
            Regex("\\.?[a-zA-Z_\$][a-zA-Z0-9_\$]*(\\.[a-zA-Z_\$][a-zA-Z0-9_\$]*)*")

        internal fun looksLikeAppKey(key: String): Boolean {
            val slash = key.indexOf('/')
            if (slash <= 0 || slash != key.lastIndexOf('/')) return false
            val pkg = key.substring(0, slash)
            val cls = key.substring(slash + 1)
            return ANDROID_PACKAGE.matches(pkg) && ANDROID_CLASS.matches(cls)
        }

        fun setFavorite(item: Entry, prefs: SharedPreferences, favorite: Boolean) =
            item.setFavorite(prefs, favorite)

        fun readPreferences(
            item: Entry,
            prefs: SharedPreferences,
            appLegacyKeys: Set<String> = emptySet(),
            customArtDir: File? = null,
        ) {
            val key = item.favoriteKey
            val defaultFav = item.field("favorite") == "true"
            val favorite =
                if (prefs.contains(key)) {
                    prefs.getBoolean(key, defaultFav)
                } else {
                    val app = item.app
                    if (app != null) {
                        prefs.getBoolean("star/${app.legacyKey}", defaultFav)
                    } else if (item.key in appLegacyKeys || looksLikeAppKey(item.key)) {
                        defaultFav
                    } else {
                        prefs.getBoolean("star/${item.key}", defaultFav)
                    }
                }
            if (customArtDir != null && !item.folder()) {
                CustomArt.apply(item, prefs, customArtDir)
            }
            item.restorePreferences(prefs, favorite)
        }
    }
}
