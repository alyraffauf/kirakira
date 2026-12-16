package town.aly.kirakira

import java.io.File
import java.io.IOException
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * App-private cache for scraped artwork and metadata sidecars.
 * Writes strictly inside `filesDir/scraped_media/` and `filesDir/scraped_meta/`,
 * leaving ES-DE and ROM folders completely untouched.
 */
class ScraperStore(baseDir: File) {
    enum class Slot(val folder: String) {
        COVER("covers"),
        HERO("heroes"),
        LOGO("logos"),
    }

    private val metaLock = Any()
    private val normalizedBase: File = baseDir.toPath().toAbsolutePath().normalize().toFile()
    val mediaRoot: File = File(normalizedBase, MEDIA_DIR)
    val metaRoot: File = File(normalizedBase, META_DIR)

    fun mediaDir(systemFolder: String): File {
        requireValidSystem(systemFolder)
        return File(mediaRoot, systemFolder)
    }

    fun slotDir(systemFolder: String, slot: Slot): File =
        File(mediaDir(systemFolder), slot.folder)

    fun isScrapedFile(file: File?): Boolean {
        if (file == null) return false
        return try {
            val root = mediaRoot.toPath().toAbsolutePath().normalize()
            val candidate = file.toPath().toAbsolutePath().normalize()
            candidate.startsWith(root)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Atomically writes [bytes] to `filesDir/scraped_media/<system>/<slot>/<relStem>.<ext>`,
     * removing any stale file for the same game with a different image extension.
     */
    fun saveMedia(
        systemFolder: String,
        slot: Slot,
        relativeStem: String,
        extension: String,
        bytes: ByteArray,
    ): File {
        requireValidSystem(systemFolder)
        val ext = normalizeExtension(extension)
            ?: throw IllegalArgumentException("Unsupported image extension: $extension")
        val cleanStem = sanitizeRelativeStem(relativeStem)
        val root = slotDir(systemFolder, slot)
        val target = resolveSafe(root, "$cleanStem.$ext")
        writeAtomic(target, bytes)
        for (other in SUPPORTED_EXTENSIONS) {
            if (other == ext) continue
            val stale = resolveSafe(root, "$cleanStem.$other")
            if (stale.isFile) {
                stale.delete()
            }
        }
        return target
    }

    fun findMedia(systemFolder: String, slot: Slot, relativeStem: String): File? {
        if (!SystemCatalog.validId(systemFolder)) return null
        val cleanStem =
            try {
                sanitizeRelativeStem(relativeStem)
            } catch (_: IllegalArgumentException) {
                return null
            }
        val root = slotDir(systemFolder, slot)
        for (ext in SUPPORTED_EXTENSIONS) {
            val file = resolveSafe(root, "$cleanStem.$ext")
            if (file.isFile) return file
        }
        return null
    }

    private fun recordDirectory(systemFolder: String) = File(metaRoot, "records/$systemFolder")

    internal fun metadataFile(systemFolder: String, relativePath: String): File {
        requireValidSystem(systemFolder)
        return File(recordDirectory(systemFolder), "${CustomArt.keyHash(relativePath)}.json")
    }

    // Older builds kept every game in a single file. Leave that snapshot intact and
    // overlay individual records so each scrape commits only the game it changed.
    fun readMetadata(systemFolder: String): Map<String, Map<String, String>> {
        if (!SystemCatalog.validId(systemFolder)) return emptyMap()
        val records = HashMap<String, Map<String, String>>()
        fun load(file: File, limit: Int) {
            val root =
                try {
                    readSidecar(file, limit)
                } catch (_: IOException) {
                    return
                }
            for (game in root.keys()) {
                val obj = root.optJSONObject(game) ?: continue
                val fields = SCRAPED_META_FIELDS.mapNotNull { field ->
                    val value = (obj.opt(field) as? String)?.trim().orEmpty()
                    if (value.isEmpty()) null else field to value
                }
                if (fields.isNotEmpty()) records[game] = records[game].orEmpty() + fields
            }
        }
        val legacy = File(metaRoot, "$systemFolder.json")
        if (legacy.isFile) load(legacy, MAX_LEGACY_BYTES)
        for (file in recordDirectory(systemFolder).listFiles().orEmpty()) {
            if (file.extension == "json") load(file, MAX_RECORD_BYTES)
        }
        return records
    }

    private fun readSidecar(file: File, limit: Int): JSONObject =
        try {
            val input = JSONTokener(file.readCacheText(limit))
            val root = input.nextValue()
            if (root !is JSONObject || input.nextClean() != '\u0000') {
                throw IOException("Expected a single metadata object")
            }
            root
        } catch (failure: JSONException) {
            throw IOException("Invalid metadata sidecar: ${file.name}", failure)
        }

    fun saveMetadata(
        systemFolder: String,
        relativePath: String,
        fields: Map<String, String>,
    ): Map<String, String> {
        val file = metadataFile(systemFolder, relativePath)
        val filtered = filterScrapedFields(fields)
        if (filtered.isEmpty()) return emptyMap()
        synchronized(metaLock) {
            val record =
                if (file.exists()) {
                    val root = readSidecar(file, MAX_RECORD_BYTES)
                    if (root.length() != 1) throw IOException("Invalid metadata sidecar")
                    root.optJSONObject(relativePath)
                        ?: throw IOException("Unexpected game in metadata sidecar")
                } else {
                    JSONObject()
                }
            for ((field, value) in filtered) record.put(field, value)
            val bytes = JSONObject().put(relativePath, record).toString().toByteArray()
            if (bytes.size > MAX_RECORD_BYTES) throw IOException("Metadata sidecar too large")
            writeAtomic(file, bytes)
        }
        return filtered
    }

    companion object {
        const val MEDIA_DIR = "scraped_media"
        const val META_DIR = "scraped_meta"
        private const val MAX_LEGACY_BYTES = 32 * 1024 * 1024
        private const val MAX_RECORD_BYTES = Scraper.MAX_API_BYTES

        private val SUPPORTED_EXTENSIONS = listOf("png", "jpg", "jpeg", "webp")

        val SCRAPED_META_FIELDS =
            setOf(
                "desc",
                "genre",
                "developer",
                "publisher",
                "releasedate",
                "rating",
                "players",
            )

        fun normalizeExtension(ext: String): String? =
            when (ext.trim().lowercase(Locale.ROOT).removePrefix(".")) {
                "png" -> "png"
                "jpg",
                "jpeg" -> "jpg"
                "webp" -> "webp"
                else -> null
            }

        fun filterScrapedFields(fields: Map<String, String>): Map<String, String> {
            if (fields.isEmpty()) return emptyMap()
            val out = LinkedHashMap<String, String>(fields.size)
            for ((k, v) in fields) {
                if (k in SCRAPED_META_FIELDS) {
                    val trimmed = v.trim()
                    if (trimmed.isNotEmpty()) out[k] = trimmed
                }
            }
            return out
        }

        fun relativePathFor(entry: Entry): String {
            val system = entry.system
            if (system != null) {
                val prefix = "${system.folder}/"
                if (entry.key.startsWith(prefix)) {
                    return entry.key.substring(prefix.length)
                }
            }
            return entry.rom?.name ?: entry.key
        }

        fun relativeStemFor(entry: Entry): String {
            val rel = relativePathFor(entry)
            val slash = rel.lastIndexOf('/')
            val dot = rel.lastIndexOf('.')
            return if (dot > slash + 1) rel.substring(0, dot) else rel
        }

        private fun requireValidSystem(systemFolder: String) {
            if (!SystemCatalog.validId(systemFolder)) {
                throw IllegalArgumentException("Invalid system folder: $systemFolder")
            }
        }

        internal fun sanitizeRelativeStem(relativeStem: String): String {
            val normalized = relativeStem.replace('\\', '/')
            if (
                normalized.isBlank() ||
                    normalized.startsWith("/") ||
                    normalized.endsWith("/") ||
                    '\u0000' in normalized
            ) {
                throw IllegalArgumentException("Invalid relative stem")
            }
            val segments = normalized.split('/')
            for (seg in segments) {
                if (seg.isBlank() || seg == "." || seg == ".." || seg.startsWith(".")) {
                    throw IllegalArgumentException("Unsafe path segment in relative stem")
                }
            }
            return normalized
        }

        private fun resolveSafe(root: File, relative: String): File {
            val rootPath = root.toPath().toAbsolutePath().normalize()
            val targetPath = rootPath.resolve(relative).normalize()
            if (!targetPath.startsWith(rootPath) || targetPath == rootPath) {
                throw IllegalArgumentException("Resolved media path escapes store root")
            }
            return targetPath.toFile()
        }
    }
}
