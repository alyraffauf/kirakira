package town.aly.kirakira

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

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
        Achievements.writeAtomic(target, bytes)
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

    fun metadataFile(systemFolder: String): File {
        requireValidSystem(systemFolder)
        return File(metaRoot, "$systemFolder.json")
    }

    fun readMetadata(systemFolder: String): Map<String, Map<String, String>> {
        if (!SystemCatalog.validId(systemFolder)) return emptyMap()
        val file = File(metaRoot, "$systemFolder.json")
        if (!file.isFile) return emptyMap()
        return synchronized(metaLock) { parseMetadataFile(file) }
    }

    fun saveMetadata(
        systemFolder: String,
        relativePath: String,
        fields: Map<String, String>,
    ): Map<String, String> {
        requireValidSystem(systemFolder)
        val filtered = filterScrapedFields(fields)
        if (filtered.isEmpty()) return emptyMap()
        val file = metadataFile(systemFolder)
        synchronized(metaLock) {
            val root =
                if (file.exists()) {
                    if (!file.isFile) {
                        throw IOException("Metadata sidecar is not a regular file")
                    }
                    val raw = String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
                    try {
                        JSONObject(raw)
                    } catch (_: JSONException) {
                        JSONObject()
                    }
                } else {
                    JSONObject()
                }
            val existing = root.optJSONObject(relativePath) ?: JSONObject()
            for ((k, v) in filtered) {
                existing.put(k, v)
            }
            root.put(relativePath, existing)
            Achievements.writeAtomic(file, root.toString().toByteArray(StandardCharsets.UTF_8))
        }
        return filtered
    }

    private fun parseMetadataFile(file: File): Map<String, Map<String, String>> {
        val raw =
            try {
                String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
            } catch (_: IOException) {
                return emptyMap()
            }
        val root =
            try {
                JSONObject(raw)
            } catch (_: JSONException) {
                return emptyMap()
            }
        val out = HashMap<String, Map<String, String>>()
        for (gameKey in root.keys()) {
            val obj = root.optJSONObject(gameKey) ?: continue
            val map = HashMap<String, String>()
            for (field in SCRAPED_META_FIELDS) {
                val value = obj.optString(field, "").trim()
                if (value.isNotEmpty()) {
                    map[field] = value
                }
            }
            if (map.isNotEmpty()) {
                out[gameKey] = map
            }
        }
        return out
    }

    companion object {
        const val MEDIA_DIR = "scraped_media"
        const val META_DIR = "scraped_meta"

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

        /**
         * Merges scraped metadata into [esde] without overriding any non-blank field
         * already present in ES-DE's gamelist.xml.
         */
        fun mergeMetadata(
            esde: Map<String, String>,
            scraped: Map<String, String>,
        ): Map<String, String> {
            if (scraped.isEmpty()) return esde
            var merged: LinkedHashMap<String, String>? = null
            for ((k, raw) in scraped) {
                if (k !in SCRAPED_META_FIELDS) continue
                val value = raw.trim()
                if (value.isEmpty()) continue
                if (!esde[k].isNullOrBlank()) continue
                if (merged == null) {
                    merged = LinkedHashMap(esde)
                }
                merged[k] = value
            }
            return merged ?: esde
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
