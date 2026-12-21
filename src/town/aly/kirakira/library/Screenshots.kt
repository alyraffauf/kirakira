package town.aly.kirakira

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.text.Normalizer
import java.util.*

/**
 * Screenshot discovery, natural variant ordering, user folder indexing, and viewer helpers.
 *
 * Kept framework-free so host JVM unit tests exercise the exact discovery, deduplication,
 * captioning, tree-URI resolution, and viewer stepping logic.
 */
object Screenshots {
    const val PREF_DIR = "screenshotDir"
    private const val MAX_MEDIA_DEPTH = 4
    private const val MAX_USER_DEPTH = 3
    private const val MAX_USER_FILES = 4096

    // Trailing numeric index like "-1", "_02" (without matching " 2" or "(2)").
    private val NUMERIC_VARIANT = Regex("^(.+)[-_](\\d{1,5})$")

    // Trailing timestamp like "-250412-190122", "-20250412-190122", "_2025-04-12_19-01-22".
    private val TIMESTAMP_VARIANT =
        Regex("^(.+)[-_](\\d{6,8}[-_]\\d{6}|\\d{4}[-_]\\d{2}[-_]\\d{2}[-_]\\d{2}[-_]\\d{2}[-_]\\d{2})$")

    internal data class VariantMatch(
        val baseStem: String,
        val sortRank: Long,
        val displayNumber: Int?,
    )

    internal fun parseVariant(stem: String): VariantMatch? {
        if (stem.isEmpty() || !stem.last().isDigit()) return null
        TIMESTAMP_VARIANT.matchEntire(stem)?.let { m ->
            val base = m.groupValues[1]
            if (base.isNotEmpty()) {
                val digits = m.groupValues[2].filter(Char::isDigit).toLongOrNull() ?: Long.MAX_VALUE
                return VariantMatch(base, digits, null)
            }
        }
        NUMERIC_VARIANT.matchEntire(stem)?.let { m ->
            val base = m.groupValues[1]
            val num = m.groupValues[2].toIntOrNull()
            if (base.isNotEmpty() && num != null) {
                return VariantMatch(base, num.toLong(), num)
            }
        }
        return null
    }

    internal fun normalizeKey(text: String): String {
        var needsTransform = false
        for (i in text.indices) {
            val c = text[i]
            if (c.code >= 0x80) {
                return Normalizer.normalize(text.replace('\\', '/'), Normalizer.Form.NFC)
                    .lowercase(Locale.ROOT)
            }
            if (c == '\\' || c in 'A'..'Z') needsTransform = true
        }
        if (!needsTransform) return text
        val chars = CharArray(text.length)
        for (i in text.indices) {
            val c = text[i]
            chars[i] =
                when {
                    c == '\\' -> '/'
                    c in 'A'..'Z' -> (c.code + 32).toChar()
                    else -> c
                }
        }
        return String(chars)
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

    private fun fileIdentity(file: File): Any? =
        try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java).fileKey()
        } catch (_: IOException) {
            null
        }

    private fun canonicalKey(file: File): String =
        try {
            normalizeKey(file.canonicalPath)
        } catch (_: IOException) {
            normalizeKey(file.absolutePath)
        }

    private data class IndexedShot(
        val file: File,
        val exactStemKey: String,
        val isVariant: Boolean,
        val sortRank: Long,
        val sourceOrder: Int,
        val flatStemKey: String,
        val normalizedName: String = normalizeKey(file.name),
    )

    private val SHOT_COMPARATOR =
        compareBy<IndexedShot>(
            { it.sourceOrder },
            { it.isVariant },
            { it.sortRank },
            { it.normalizedName },
        )

    /** Per-system index over ES-DE and Cocoon screenshot/titlescreen directories. */
    internal class MediaIndex {
        private val exact = hashMapOf<String, MutableList<IndexedShot>>()
        private val flat = hashMapOf<String, MutableList<IndexedShot>>()
        private val flatOwners = hashMapOf<String, String>()
        private val ambiguousFlat = hashSetOf<String>()
        private var sourceCounter = 0

        fun addFolder(base: File) {
            val order = sourceCounter++
            if (!base.isDirectory) return
            scanDir(base, "", 0, order)
        }

        private fun scanDir(dir: File, prefix: String, depth: Int, sourceOrder: Int) {
            val list = dir.listFiles() ?: return
            list.sortBy { it.name }
            for (file in list) {
                val name = file.name
                if (name.startsWith(".")) continue
                if (file.isDirectory) {
                    if (depth < MAX_MEDIA_DEPTH) {
                        val nextPrefix = if (prefix.isEmpty()) name else "$prefix/$name"
                        scanDir(file, nextPrefix, depth + 1, sourceOrder)
                    }
                    continue
                }
                if (!hasImageExtension(name) || !file.isFile) continue
                val stem = Entry.stem(file)
                val exactKey = normalizeKey(if (prefix.isEmpty()) stem else "$prefix/$stem")
                val flatExactKey = normalizeKey(stem)
                register(
                    exactKey,
                    prefix,
                    IndexedShot(file, exactKey, isVariant = false, sortRank = 0L, sourceOrder, flatExactKey),
                )
                val variant = parseVariant(stem)
                if (variant != null) {
                    val varKey =
                        normalizeKey(
                            if (prefix.isEmpty()) variant.baseStem else "$prefix/${variant.baseStem}"
                        )
                    val flatVarKey = normalizeKey(variant.baseStem)
                    register(
                        varKey,
                        prefix,
                        IndexedShot(
                            file,
                            exactKey,
                            isVariant = true,
                            sortRank = variant.sortRank,
                            sourceOrder = sourceOrder,
                            flatStemKey = flatExactKey,
                        ),
                    )
                    if (prefix.isNotEmpty()) {
                        trackFlat(flatVarKey, prefix, exactKey, file, isVariant = true, variant.sortRank, sourceOrder, flatExactKey)
                    }
                }
            }
        }

        private fun register(key: String, prefix: String, shot: IndexedShot) {
            exact.getOrPut(key) { ArrayList(2) }.add(shot)
            if (prefix.isNotEmpty() && !shot.isVariant) {
                trackFlat(shot.flatStemKey, prefix, shot.exactStemKey, shot.file, isVariant = false, 0L, shot.sourceOrder, shot.flatStemKey)
            }
        }

        private fun trackFlat(
            flatKey: String,
            prefix: String,
            exactStemKey: String,
            file: File,
            isVariant: Boolean,
            sortRank: Long,
            sourceOrder: Int,
            flatExactKey: String,
        ) {
            val normPrefix = normalizeKey(prefix)
            val existingOwner = flatOwners[flatKey]
            if (existingOwner != null && existingOwner != normPrefix) {
                ambiguousFlat.add(flatKey)
                return
            }
            flatOwners[flatKey] = normPrefix
            flat.getOrPut(flatKey) { ArrayList(2) }
                .add(IndexedShot(file, exactStemKey, isVariant, sortRank, sourceOrder, flatExactKey))
        }

        fun collect(
            relativeStem: String,
            flatStem: String,
            otherRomStems: Set<String>,
            out: MutableList<File>,
            seenIds: MutableSet<Any>,
            seenPaths: MutableSet<String>,
            ambiguousRomStems: Set<String> = emptySet(),
        ) {
            val relKey = normalizeKey(relativeStem)
            val flatKey = normalizeKey(flatStem)
            val collected = ArrayList<IndexedShot>(4)
            exact[relKey]?.let(collected::addAll)
            if (relKey != flatKey && flatKey !in ambiguousRomStems) {
                exact[flatKey]?.let(collected::addAll)
                if (flatKey !in ambiguousFlat) {
                    flat[flatKey]?.let(collected::addAll)
                }
            }
            if (collected.isEmpty()) return
            collected.sortWith(SHOT_COMPARATOR)
            for (shot in collected) {
                if (
                    shot.isVariant &&
                        shot.exactStemKey != relKey &&
                        shot.flatStemKey != flatKey &&
                        (shot.exactStemKey in otherRomStems || shot.flatStemKey in otherRomStems)
                ) {
                    continue
                }
                addUnique(shot.file, out, seenIds, seenPaths)
            }
        }
    }

    /**
     * One-pass read-only index of an optional user-configured emulator screenshot folder.
     * Built once per Library scan (bounded depth & file count) and shared safely across threads.
     */
    internal class UserFolderIndex private constructor(
        private val byExactRel: Map<String, List<UserShot>>,
        private val byStem: Map<String, List<UserShot>>,
        private val byNestedStem: Map<String, List<UserShot>>,
        private val ambiguousNestedStems: Set<String>,
        private val byGameDir: Map<String, List<UserShot>>,
    ) {
        private data class UserShot(
            val file: File,
            val systemScope: String?,
            val exactStemKey: String,
            val variantBaseKey: String?,
            val isVariant: Boolean,
            val sortRank: Long,
        )

        fun collect(
            systemFolder: String,
            relativeStem: String,
            flatStem: String,
            romParentFolder: String?,
            systemParentUnique: Boolean,
            globalParentUnique: Boolean,
            systemRomStems: Set<String>,
            globalRomStems: Set<String>,
            out: MutableList<File>,
            seenIds: MutableSet<Any>,
            seenPaths: MutableSet<String>,
            systemAmbiguousRomStems: Set<String> = emptySet(),
            globalAmbiguousRomStems: Set<String> = emptySet(),
            globalAmbiguousRelStems: Set<String> = emptySet(),
        ) {
            val sysKey = normalizeKey(systemFolder)
            val relKey = normalizeKey(relativeStem)
            val stemKey = normalizeKey(flatStem)
            val candidates = ArrayList<UserShot>(4)

            fun belongsToOtherRom(shot: UserShot, romStems: Set<String>, allowKey: String? = null): Boolean {
                val exact = shot.exactStemKey
                if (exact != stemKey && exact != relKey && exact != allowKey && exact in romStems) {
                    return true
                }
                val base = shot.variantBaseKey
                return base != null &&
                    base != stemKey &&
                    base != relKey &&
                    base != allowKey &&
                    base in romStems
            }

            fun addMatching(shots: List<UserShot>?, requireUnambiguousStem: Boolean, isRelLookup: Boolean = false) {
                shots?.forEach { shot ->
                    val scoped = shot.systemScope != null
                    if (scoped) {
                        if (shot.systemScope != sysKey) return@forEach
                        if (requireUnambiguousStem && stemKey in systemAmbiguousRomStems) return@forEach
                        if (shot.isVariant && belongsToOtherRom(shot, systemRomStems)) return@forEach
                    } else {
                        if (isRelLookup && relKey in globalAmbiguousRelStems) return@forEach
                        if (requireUnambiguousStem && stemKey in globalAmbiguousRomStems) return@forEach
                        if (shot.isVariant && belongsToOtherRom(shot, globalRomStems)) return@forEach
                    }
                    candidates.add(shot)
                }
            }

            if (relKey != stemKey) {
                addMatching(byExactRel[relKey], requireUnambiguousStem = false, isRelLookup = true)
            }
            addMatching(byStem[stemKey], requireUnambiguousStem = true)
            if (stemKey !in ambiguousNestedStems) {
                addMatching(byNestedStem[stemKey], requireUnambiguousStem = true)
            }
            byGameDir[stemKey]?.forEach { shot ->
                val scoped = shot.systemScope != null
                if (scoped) {
                    if (shot.systemScope != sysKey) return@forEach
                    if (stemKey in systemAmbiguousRomStems) return@forEach
                    if (belongsToOtherRom(shot, systemRomStems)) return@forEach
                } else {
                    if (stemKey in globalAmbiguousRomStems) return@forEach
                    if (belongsToOtherRom(shot, globalRomStems)) return@forEach
                }
                candidates.add(shot)
            }
            if (!romParentFolder.isNullOrEmpty()) {
                val parentKey = normalizeKey(romParentFolder)
                if (parentKey != stemKey && parentKey != sysKey) {
                    byGameDir[parentKey]?.forEach { shot ->
                        val scoped = shot.systemScope != null
                        if (scoped) {
                            if (shot.systemScope != sysKey || !systemParentUnique) return@forEach
                            if (parentKey in systemRomStems) return@forEach
                            if (belongsToOtherRom(shot, systemRomStems, allowKey = parentKey)) return@forEach
                        } else {
                            if (!globalParentUnique) return@forEach
                            if (parentKey in globalRomStems) return@forEach
                            if (belongsToOtherRom(shot, globalRomStems, allowKey = parentKey)) return@forEach
                        }
                        candidates.add(shot)
                    }
                }
            }
            if (candidates.isEmpty()) return
            candidates.sortWith(
                compareBy<UserShot>(
                    { it.systemScope == null },
                    { it.isVariant },
                    { it.sortRank },
                    { normalizeKey(it.file.name) },
                )
            )
            for (shot in candidates) {
                addUnique(shot.file, out, seenIds, seenPaths)
            }
        }

        companion object {
            fun scan(root: File, knownSystemFolders: Set<String>): UserFolderIndex? {
                if (!root.isDirectory) return null
                val normalizedSystems = knownSystemFolders.mapTo(HashSet()) { normalizeKey(it) }
                val byExactRel = hashMapOf<String, MutableList<UserShot>>()
                val byStem = hashMapOf<String, MutableList<UserShot>>()
                val byNestedStem = hashMapOf<String, MutableList<UserShot>>()
                val nestedStemOwners = hashMapOf<String, String>()
                val ambiguousNestedStems = hashSetOf<String>()
                val byGameDir = hashMapOf<String, MutableList<UserShot>>()
                var scanned = 0
                var visitedEntries = 0
                val visitedDirs = HashSet<Any>()
                val visitedDirPaths = HashSet<String>()
                val maxVisitedEntries = MAX_USER_FILES * 4

                fun markDirVisited(dir: File): Boolean {
                    val key = fileIdentity(dir)
                    if (key != null) {
                        if (!visitedDirs.add(key)) return false
                    }
                    val canonical =
                        try {
                            dir.canonicalPath
                        } catch (_: IOException) {
                            dir.absolutePath
                        }
                    return visitedDirPaths.add(canonical)
                }

                fun recordNestedStem(key: String, owner: String, shot: UserShot) {
                    val existing = nestedStemOwners[key]
                    if (existing != null && existing != owner) {
                        ambiguousNestedStems.add(key)
                        return
                    }
                    nestedStemOwners[key] = owner
                    byNestedStem.getOrPut(key) { ArrayList(2) }.add(shot)
                }

                fun walk(
                    dir: File,
                    depth: Int,
                    systemScope: String?,
                    relPrefix: String,
                    gameDirKey: String?,
                ) {
                    if (scanned >= MAX_USER_FILES || visitedEntries >= maxVisitedEntries) return
                    if (!markDirVisited(dir)) return
                    val remaining = maxVisitedEntries - visitedEntries
                    if (remaining <= 0) return
                    val entries = ArrayList<File>(minOf(remaining, 256))
                    try {
                        Files.newDirectoryStream(dir.toPath()).use { stream ->
                            for (path in stream) {
                                entries.add(path.toFile())
                                visitedEntries++
                                if (entries.size >= remaining) break
                            }
                        }
                    } catch (_: IOException) {
                        return
                    } catch (_: java.nio.file.DirectoryIteratorException) {
                        return
                    } catch (_: SecurityException) {
                        return
                    }
                    entries.sortBy { it.name }
                    for (file in entries) {
                        if (scanned >= MAX_USER_FILES) return
                        val name = file.name
                        if (name.startsWith(".")) continue
                        if (file.isDirectory) {
                            if (depth >= MAX_USER_DEPTH) continue
                            if (Files.isSymbolicLink(file.toPath())) continue
                            val dirKey = normalizeKey(name)
                            if (depth == 0 && dirKey in normalizedSystems) {
                                walk(
                                    file,
                                    depth + 1,
                                    systemScope = dirKey,
                                    relPrefix = "",
                                    gameDirKey = null,
                                )
                            } else {
                                val nextRel =
                                    if (relPrefix.isEmpty()) dirKey else "$relPrefix/$dirKey"
                                walk(
                                    file,
                                    depth + 1,
                                    systemScope = systemScope,
                                    relPrefix = nextRel,
                                    gameDirKey = dirKey,
                                )
                            }
                            continue
                        }
                        if (!hasImageExtension(name) || !file.isFile) continue
                        scanned++
                        val stem = Entry.stem(file)
                        val exactKey = normalizeKey(stem)
                        val variant = parseVariant(stem)
                        val baseVarKey = variant?.let { normalizeKey(it.baseStem) }
                        val baseShot =
                            UserShot(
                                file,
                                systemScope,
                                exactKey,
                                variantBaseKey = baseVarKey,
                                isVariant = false,
                                sortRank = 0L,
                            )
                        val varShot =
                            variant?.let {
                                UserShot(
                                    file,
                                    systemScope,
                                    exactKey,
                                    variantBaseKey = baseVarKey,
                                    isVariant = true,
                                    sortRank = it.sortRank,
                                )
                            }
                        if (relPrefix.isEmpty()) {
                            byStem.getOrPut(exactKey) { ArrayList(2) }.add(baseShot)
                            if (baseVarKey != null && varShot != null) {
                                byStem.getOrPut(baseVarKey) { ArrayList(2) }.add(varShot)
                            }
                        } else {
                            val relExactKey = "$relPrefix/$exactKey"
                            byExactRel.getOrPut(relExactKey) { ArrayList(2) }.add(baseShot)
                            recordNestedStem(exactKey, relPrefix, baseShot)
                            if (baseVarKey != null && varShot != null) {
                                byExactRel.getOrPut("$relPrefix/$baseVarKey") { ArrayList(2) }.add(varShot)
                                recordNestedStem(baseVarKey, relPrefix, varShot)
                            }
                        }
                        if (gameDirKey != null) {
                            val dirRank = variant?.sortRank ?: Long.MAX_VALUE
                            byGameDir
                                .getOrPut(gameDirKey) { ArrayList(2) }
                                .add(
                                    UserShot(
                                        file,
                                        systemScope,
                                        exactKey,
                                        variantBaseKey = baseVarKey,
                                        isVariant = true,
                                        sortRank = dirRank,
                                    )
                                )
                        }
                    }
                }

                walk(root, 0, systemScope = null, relPrefix = "", gameDirKey = null)
                if (byExactRel.isEmpty() && byStem.isEmpty() && byNestedStem.isEmpty() && byGameDir.isEmpty()) {
                    return null
                }
                return UserFolderIndex(
                    byExactRel,
                    byStem,
                    byNestedStem,
                    ambiguousNestedStems,
                    byGameDir,
                )
            }
        }
    }

    internal fun buildMediaIndex(roots: List<File>, systemFolder: String): MediaIndex {
        val index = MediaIndex()
        // Gameplay first (ES-DE, then Cocoon), followed by title screens (ES-DE, then Cocoon).
        for (volume in roots) {
            index.addFolder(File(volume, "ES-DE/downloaded_media/$systemFolder/screenshots"))
        }
        for (volume in roots) {
            index.addFolder(File(volume, "Cocoon/downloaded_media/$systemFolder/screenshot_gameplay"))
        }
        for (volume in roots) {
            index.addFolder(File(volume, "ES-DE/downloaded_media/$systemFolder/titlescreens"))
        }
        for (volume in roots) {
            index.addFolder(File(volume, "Cocoon/downloaded_media/$systemFolder/screenshot_title"))
        }
        return index
    }

    internal fun addUnique(
        file: File,
        out: MutableList<File>,
        seenIds: MutableSet<Any>,
        seenPaths: MutableSet<String>,
    ): Boolean {
        val id = fileIdentity(file)
        if (id != null && !seenIds.add(id)) return false
        val pathKey = canonicalKey(file)
        if (!seenPaths.add(pathKey)) return false
        out.add(file)
        return true
    }

    /** Wraps viewer navigation cleanly across [0, count). */
    fun stepIndex(current: Int, delta: Int, count: Int): Int {
        if (count <= 0) return 0
        return Math.floorMod(current + delta, count)
    }

    fun counter(index: Int, count: Int): String {
        if (count <= 0) return ""
        return "${index.coerceIn(0, count - 1) + 1} / $count"
    }

    /**
     * Human-readable caption for a screenshot based on its source folder:
     * "Gameplay", "Title screen", or the filename for emulator/custom screenshots.
     */
    fun caption(file: File): String {
        val ancestors = ArrayList<String>(6)
        var cursor: File? = file.parentFile
        var hops = 0
        while (cursor != null && hops < 6) {
            ancestors.add(cursor.name)
            cursor = cursor.parentFile
            hops++
        }
        val lowerAncestors = ancestors.map { it.lowercase(Locale.ROOT) }
        val inDownloadedMedia = "downloaded_media" in lowerAncestors
        val inPictures = "pictures" in lowerAncestors
        val variant = parseVariant(Entry.stem(file))
        val suffix =
            if (variant?.displayNumber != null && variant.displayNumber in 1..999) {
                " ${variant.displayNumber}"
            } else {
                ""
            }
        return when {
            "titlescreens" in lowerAncestors || "screenshot_title" in lowerAncestors ->
                "Title screen$suffix"
            "screenshot_gameplay" in lowerAncestors ->
                "Gameplay$suffix"
            "screenshots" in lowerAncestors &&
                (inDownloadedMedia || (!inPictures && ancestors.firstOrNull() == "screenshots")) &&
                (variant == null || variant.displayNumber != null) ->
                "Gameplay$suffix"
            else -> file.name
        }
    }

    fun thumbnailDescription(index: Int, count: Int, caption: String): String =
        "Open screenshot ${index + 1} of $count, $caption"

    fun viewerDescription(gameTitle: String, index: Int, count: Int, caption: String): String =
        "Screenshot ${index + 1} of $count for $gameTitle, $caption"

    fun shortFolderLabel(path: String): String {
        val trimmed = path.trim().trimEnd('/', '\\')
        if (trimmed.isEmpty()) return ""
        val parts = trimmed.split('/', '\\').filter { it.isNotEmpty() }
        return if (parts.size <= 2) trimmed else parts.takeLast(2).joinToString("/")
    }

    /**
     * Resolves an Android ExternalStorageProvider tree document ID
     * (e.g. "primary:Pictures/Screenshots" or "ABCD-1234:RetroArch/screenshots")
     * to an on-disk directory, rejecting path traversal.
     */
    fun resolvePickedFolder(context: android.content.Context, uri: android.net.Uri): File? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId =
            try {
                android.provider.DocumentsContract.getTreeDocumentId(uri)
            } catch (_: IllegalArgumentException) {
                null
            }
        val volumes =
            context
                .getSystemService(android.os.storage.StorageManager::class.java)
                ?.storageVolumes
                .orEmpty()
                .mapNotNull { volume ->
                    val uuid = volume.uuid
                    val dir = volume.directory
                    if (uuid != null && dir != null) uuid to dir else null
                }
                .toMap()
        return resolveTreeDocumentId(
            docId,
            volumes,
            android.os.Environment.getExternalStorageDirectory(),
        )
    }

    fun resolveTreeDocumentId(
        documentId: String?,
        volumeDirs: Map<String, File>,
        primaryRoot: File?,
    ): File? = resolveDocumentPath(documentId, volumeDirs, primaryRoot, requireDirectory = true)

    fun resolveFileDocumentId(
        documentId: String?,
        volumeDirs: Map<String, File>,
        primaryRoot: File?,
    ): File? = resolveDocumentPath(documentId, volumeDirs, primaryRoot, requireDirectory = false)

    private fun resolveDocumentPath(
        documentId: String?,
        volumeDirs: Map<String, File>,
        primaryRoot: File?,
        requireDirectory: Boolean,
    ): File? {
        if (documentId.isNullOrBlank()) return null
        val colon = documentId.indexOf(':')
        if (colon <= 0) return null
        val volumeId = documentId.substring(0, colon)
        val relative = documentId.substring(colon + 1).replace('\\', '/').trim('/')
        if (relative.split('/').any { it == ".." }) return null
        val base =
            if (volumeId.equals("primary", ignoreCase = true)) {
                primaryRoot
            } else {
                volumeDirs.entries
                    .firstOrNull { it.key.equals(volumeId, ignoreCase = true) }
                    ?.value
            } ?: return null
        if (!requireDirectory && relative.isEmpty()) return null
        val target = if (relative.isEmpty()) base else File(base, relative)
        return try {
            val baseCanon = base.canonicalFile.toPath()
            val targetCanon = target.canonicalFile.toPath()
            val kindMatches = if (requireDirectory) target.isDirectory else target.isFile
            if (targetCanon.startsWith(baseCanon) && kindMatches) target else null
        } catch (_: IOException) {
            null
        }
    }
}
