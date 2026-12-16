package town.aly.kirakira

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import kotlin.math.roundToInt
import town.aly.kirakira.Palette.Companion.withAlpha

/**
 * App-private custom wallpapers and per-entry cover/hero overrides under `filesDir/custom-art/`.
 * Never reads or modifies ROM or ES-DE directories.
 */
object CustomArt {
    enum class WallpaperSlot(val prefKey: String, val relativePath: String) {
        LOWER("customArt.wallpaper.lower", "wallpapers/lower.jpg"),
        UPPER("customArt.wallpaper.upper", "wallpapers/upper.jpg"),
    }

    enum class Kind(
        val prefPrefix: String,
        val folder: String,
        val extension: String,
        val maxWidth: Int,
        val maxHeight: Int,
        val format: Bitmap.CompressFormat,
        val quality: Int,
    ) {
        COVER("customArt.cover/", "covers", "png", 640, 640, Bitmap.CompressFormat.PNG, 100),
        HERO("customArt.hero/", "heroes", "jpg", 1920, 1080, Bitmap.CompressFormat.JPEG, 90);

        fun prefKey(entryKey: String): String = prefPrefix + entryKey

        fun relativePath(entryKey: String): String = "$folder/${keyHash(entryKey)}.$extension"
    }

    data class Dimensions(val width: Int, val height: Int)

    data class CropRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float
            get() = right - left

        val height: Float
            get() = bottom - top
    }

    const val DIR_NAME = "custom-art"
    const val PREF_PREFIX = "customArt."
    const val WALLPAPER_MAX_WIDTH = 1920
    const val WALLPAPER_MAX_HEIGHT = 1080
    private const val WALLPAPER_QUALITY = 90
    private val SUBDIRS = arrayOf("wallpapers", "covers", "heroes")
    private val fileLock = Any()

    fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR_NAME)

    /** Deterministic, filesystem-safe 32-hex-char SHA-256 key hash (API 33+ safe). */
    fun keyHash(entryKey: String): String {
        val digest =
            try {
                MessageDigest.getInstance("SHA-256")
                    .digest(entryKey.toByteArray(StandardCharsets.UTF_8))
            } catch (impossible: NoSuchAlgorithmException) {
                throw AssertionError(impossible)
            }
        val hex = StringBuilder(32)
        for (i in 0 until 16) {
            hex.append(Integer.toHexString((digest[i].toInt() and 0xff) + 0x100).substring(1))
        }
        return hex.toString()
    }

    /** Scale down to fit inside [maxW] × [maxH] without upscaling, preserving aspect ratio. */
    fun fitWithinBounds(srcW: Int, srcH: Int, maxW: Int, maxH: Int): Dimensions {
        require(srcW > 0 && srcH > 0) { "Source dimensions must be positive: ${srcW}x$srcH" }
        require(maxW > 0 && maxH > 0) { "Max dimensions must be positive: ${maxW}x$maxH" }
        val scale = minOf(1f, maxW.toFloat() / srcW.toFloat(), maxH.toFloat() / srcH.toFloat())
        val tw = (srcW * scale).roundToInt().coerceIn(1, minOf(srcW, maxW))
        val th = (srcH * scale).roundToInt().coerceIn(1, minOf(srcH, maxH))
        return Dimensions(tw, th)
    }

    /** Compute centered cover-crop destination rectangle matching [dstW] × [dstH]. */
    fun centerCropRect(srcW: Int, srcH: Int, dstW: Int, dstH: Int): CropRect {
        require(srcW > 0 && srcH > 0) { "Source dimensions must be positive: ${srcW}x$srcH" }
        require(dstW > 0 && dstH > 0) { "Destination dimensions must be positive: ${dstW}x$dstH" }
        val scale = maxOf(dstW.toDouble() / srcW.toDouble(), dstH.toDouble() / srcH.toDouble())
        val scaledW = srcW * scale
        val scaledH = srcH * scale
        val left = (dstW - scaledW) * 0.5
        val top = (dstH - scaledH) * 0.5
        return CropRect(
            left.toFloat(),
            top.toFloat(),
            (left + scaledW).toFloat(),
            (top + scaledH).toFloat(),
        )
    }

    internal fun safeResolve(baseDir: File, relativePath: String?): File? {
        if (relativePath.isNullOrBlank()) return null
        val trimmed = relativePath.trim()
        if (trimmed.startsWith("/") || trimmed.contains('\\') || trimmed.contains('\u0000')) {
            return null
        }
        val segments = trimmed.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        val basePath = baseDir.toPath().toAbsolutePath().normalize()
        val resolvedPath = basePath.resolve(trimmed).normalize()
        if (!resolvedPath.startsWith(basePath) || resolvedPath == basePath) return null
        return File(baseDir, trimmed)
    }

    private fun existingFile(baseDir: File, relativePath: String?): File? {
        val file = safeResolve(baseDir, relativePath) ?: return null
        return if (file.isFile && file.length() > 0L) file else null
    }

    fun resolveWallpaper(slot: WallpaperSlot, prefs: SharedPreferences, baseDir: File): File? =
        existingFile(baseDir, prefs.getString(slot.prefKey, null))

    fun hasWallpaper(slot: WallpaperSlot, prefs: SharedPreferences, baseDir: File): Boolean =
        resolveWallpaper(slot, prefs, baseDir) != null

    fun hasAnyWallpaper(prefs: SharedPreferences, baseDir: File): Boolean =
        WallpaperSlot.entries.any { hasWallpaper(it, prefs, baseDir) }

    fun resolveEntryArt(
        entryKey: String,
        kind: Kind,
        prefs: SharedPreferences,
        baseDir: File,
    ): File? = existingFile(baseDir, prefs.getString(kind.prefKey(entryKey), null))

    fun hasCustomArt(entryKey: String, prefs: SharedPreferences, baseDir: File): Boolean =
        resolveEntryArt(entryKey, Kind.COVER, prefs, baseDir) != null ||
            resolveEntryArt(entryKey, Kind.HERO, prefs, baseDir) != null

    /**
     * Apply stored custom cover/hero overrides onto [item], preserving [Entry.originalCover] and
     * [Entry.originalHero] for instant fallback when files are missing or restored.
     */
    fun apply(item: Entry, prefs: SharedPreferences, baseDir: File) {
        if (!item.originalsCaptured) {
            item.captureOriginalArtwork()
        }
        item.cover = resolveEntryArt(item.key, Kind.COVER, prefs, baseDir) ?: item.originalCover
        item.hero = resolveEntryArt(item.key, Kind.HERO, prefs, baseDir) ?: item.originalHero
    }

    /** Record a saved wallpaper path in [prefs], deleting any prior replaced file. */
    internal fun recordWallpaper(
        slot: WallpaperSlot,
        relativePath: String,
        prefs: SharedPreferences,
        baseDir: File,
    ) {
        synchronized(fileLock) {
            val previous = prefs.getString(slot.prefKey, null)
            prefs.edit().putString(slot.prefKey, relativePath).apply()
            if (previous != null && previous != relativePath) {
                safeResolve(baseDir, previous)?.delete()
            }
        }
    }

    /** Record a saved per-entry artwork path in [prefs], deleting any prior replaced file. */
    internal fun recordEntryArt(
        entryKey: String,
        kind: Kind,
        relativePath: String,
        prefs: SharedPreferences,
        baseDir: File,
    ) {
        synchronized(fileLock) {
            val prefKey = kind.prefKey(entryKey)
            val previous = prefs.getString(prefKey, null)
            prefs.edit().putString(prefKey, relativePath).apply()
            if (previous != null && previous != relativePath) {
                safeResolve(baseDir, previous)?.delete()
            }
        }
    }

    fun clearWallpaper(slot: WallpaperSlot, prefs: SharedPreferences, baseDir: File): Boolean =
        synchronized(fileLock) {
            val previous = prefs.getString(slot.prefKey, null)
            var removed = false
            if (previous != null) {
                if (safeResolve(baseDir, previous)?.delete() == true) removed = true
                prefs.edit().remove(slot.prefKey).apply()
            }
            val defaultFile = safeResolve(baseDir, slot.relativePath)
            if (defaultFile != null && defaultFile.exists() && defaultFile.delete()) {
                removed = true
            }
            removed || previous != null
        }

    fun clearAllWallpapers(prefs: SharedPreferences, baseDir: File): Boolean =
        synchronized(fileLock) {
            var changed = false
            for (slot in WallpaperSlot.entries) {
                if (clearWallpaper(slot, prefs, baseDir)) changed = true
            }
            val wallpaperDir = File(baseDir, "wallpapers")
            if (wallpaperDir.isDirectory) {
                for (file in wallpaperDir.listFiles().orEmpty()) {
                    if (file.isFile && file.delete()) changed = true
                }
            }
            changed
        }

    fun restoreEntryArt(entryKey: String, prefs: SharedPreferences, baseDir: File): Boolean =
        synchronized(fileLock) {
            var changed = false
            val editor = prefs.edit()
            for (kind in Kind.entries) {
                val prefKey = kind.prefKey(entryKey)
                val previous = prefs.getString(prefKey, null)
                if (previous != null) {
                    safeResolve(baseDir, previous)?.delete()
                    editor.remove(prefKey)
                    changed = true
                }
                val canonical = safeResolve(baseDir, kind.relativePath(entryKey))
                if (canonical != null && canonical.exists() && canonical.delete()) {
                    changed = true
                }
            }
            if (changed) editor.apply()
            changed
        }

    /** Delete any unreferenced or temporary files under `custom-art/` subdirectories. */
    fun pruneOrphans(prefs: SharedPreferences, baseDir: File): Int =
        synchronized(fileLock) {
            if (!baseDir.isDirectory) return 0
            val active = HashSet<File>()
            for ((key, value) in prefs.all) {
                if (!key.startsWith(PREF_PREFIX) || value !is String) continue
                safeResolve(baseDir, value)?.let {
                    active.add(it.toPath().toAbsolutePath().normalize().toFile())
                }
            }
            var deleted = 0
            for (sub in SUBDIRS) {
                val dir = File(baseDir, sub)
                if (!dir.isDirectory) continue
                for (file in dir.listFiles().orEmpty()) {
                    if (!file.isFile) continue
                    val normalized = file.toPath().toAbsolutePath().normalize().toFile()
                    if (normalized !in active && file.delete()) {
                        deleted++
                    }
                }
            }
            deleted
        }

    /**
     * Decode [uri] safely on a background thread, downscale within wallpaper bounds, write
     * atomically into `custom-art/wallpapers/`, and persist the active relative path in [prefs].
     */
    @Throws(IOException::class)
    fun saveWallpaper(
        resolver: ContentResolver,
        uri: Uri,
        slot: WallpaperSlot,
        prefs: SharedPreferences,
        baseDir: File,
    ): File {
        val target =
            safeResolve(baseDir, slot.relativePath)
                ?: throw IOException("Invalid wallpaper destination")
        val decoded = decodeBounded(resolver, uri, WALLPAPER_MAX_WIDTH, WALLPAPER_MAX_HEIGHT)
        return synchronized(fileLock) {
            try {
                writeBitmapAtomically(decoded, target, Bitmap.CompressFormat.JPEG, WALLPAPER_QUALITY)
            } finally {
                decoded.recycle()
            }
            recordWallpaper(slot, slot.relativePath, prefs, baseDir)
            pruneOrphans(prefs, baseDir)
            target
        }
    }

    /**
     * Decode [uri] safely on a background thread, downscale within cover/hero bounds, write
     * atomically into `custom-art/covers/<hash>.png` or `heroes/<hash>.jpg`, and update [prefs].
     */
    @Throws(IOException::class)
    fun saveEntryArt(
        resolver: ContentResolver,
        uri: Uri,
        entryKey: String,
        kind: Kind,
        prefs: SharedPreferences,
        baseDir: File,
    ): File {
        val relativePath = kind.relativePath(entryKey)
        val target =
            safeResolve(baseDir, relativePath) ?: throw IOException("Invalid artwork destination")
        val decoded = decodeBounded(resolver, uri, kind.maxWidth, kind.maxHeight)
        return synchronized(fileLock) {
            try {
                writeBitmapAtomically(decoded, target, kind.format, kind.quality)
            } finally {
                decoded.recycle()
            }
            recordEntryArt(entryKey, kind, relativePath, prefs, baseDir)
            pruneOrphans(prefs, baseDir)
            target
        }
    }

    @Throws(IOException::class)
    private fun decodeBounded(
        resolver: ContentResolver,
        uri: Uri,
        maxW: Int,
        maxH: Int,
    ): Bitmap {
        val source = ImageDecoder.createSource(resolver, uri)
        val decoded =
            try {
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val width = info.size.width
                    val height = info.size.height
                    if (width <= 0 || height <= 0) {
                        throw IOException("Image has empty dimensions")
                    }
                    val target = fitWithinBounds(width, height, maxW, maxH)
                    val (tw, th) = Artwork.boundedDecodeSize(target.width, target.height, 1f)
                    if (tw != width || th != height) {
                        decoder.setTargetSize(tw, th)
                    }
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
                    decoder.isMutableRequired = false
                }
            } catch (e: IOException) {
                throw e
            } catch (e: RuntimeException) {
                throw IOException("Could not decode selected image", e)
            } catch (e: OutOfMemoryError) {
                throw IOException("Selected image is too large for available memory", e)
            }
        if (decoded.width <= 0 || decoded.height <= 0) {
            decoded.recycle()
            throw IOException("Decoded image is empty")
        }
        return decoded
    }

    @Throws(IOException::class)
    private fun writeBitmapAtomically(
        bitmap: Bitmap,
        target: File,
        format: Bitmap.CompressFormat,
        quality: Int,
    ) {
        val parent = target.parentFile ?: throw IOException("Missing destination directory")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Could not create ${parent.path}")
        }
        val tmp = File(parent, target.name + ".tmp")
        var flattened: Bitmap? = null
        try {
            val toWrite =
                if (format == Bitmap.CompressFormat.JPEG && bitmap.hasAlpha()) {
                    Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also {
                        flattened = it
                        val canvas = Canvas(it)
                        canvas.drawColor(0xff101217.toInt())
                        canvas.drawBitmap(bitmap, 0f, 0f, null)
                    }
                } else {
                    bitmap
                }
            FileOutputStream(tmp).use { out ->
                if (!toWrite.compress(format, quality, out)) {
                    throw IOException("Failed to encode image")
                }
                out.fd.sync()
            }
            if (!tmp.isFile || tmp.length() <= 0L) {
                throw IOException("Encoded image is empty")
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: IOException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: IOException) {
            tmp.delete()
            throw e
        } catch (e: RuntimeException) {
            tmp.delete()
            throw IOException("Failed to save custom image", e)
        } catch (e: OutOfMemoryError) {
            tmp.delete()
            throw IOException("Not enough memory to save custom image", e)
        } finally {
            flattened?.recycle()
        }
    }

    /**
     * Render a custom wallpaper center-cropped to [widthPx] × [heightPx] with a theme-appropriate
     * legibility scrim/vignette. Returns null if the file is missing or corrupt so callers can
     * fall back seamlessly to [Porcelain].
     */
    fun renderWallpaper(
        file: File?,
        widthPx: Int,
        heightPx: Int,
        top: Boolean,
        palette: Palette,
        lowRam: Boolean = false,
    ): Bitmap? {
        if (file == null || !file.isFile || file.length() <= 0L) return null
        val dims =
            fitWithinBounds(
                widthPx.coerceAtLeast(1),
                heightPx.coerceAtLeast(1),
                WALLPAPER_MAX_WIDTH,
                WALLPAPER_MAX_HEIGHT,
            )
        val src =
            try {
                Artwork.decodeCover(file, dims.width, dims.height, lowRam)
            } catch (_: OutOfMemoryError) {
                null
            } ?: return null
        var out: Bitmap? = null
        try {
            val canvasBitmap = Bitmap.createBitmap(dims.width, dims.height, Bitmap.Config.ARGB_8888)
            out = canvasBitmap
            val canvas = Canvas(canvasBitmap)
            canvas.drawColor(palette.canvas)
            val crop = centerCropRect(src.width, src.height, dims.width, dims.height)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            canvas.drawBitmap(
                src,
                null,
                RectF(crop.left, crop.top, crop.right, crop.bottom),
                paint,
            )
            drawWallpaperScrim(canvas, dims.width.toFloat(), dims.height.toFloat(), top, palette)
            canvasBitmap.setHasAlpha(false)
            val compact =
                try {
                    canvasBitmap.copy(Bitmap.Config.RGB_565, false)
                } catch (_: OutOfMemoryError) {
                    null
                }
            if (compact != null) {
                canvasBitmap.recycle()
                out = null
                compact.setHasAlpha(false)
                if (!top) compact.prepareToDraw()
                return compact
            }
            if (!top) canvasBitmap.prepareToDraw()
            out = null
            return canvasBitmap
        } catch (_: RuntimeException) {
            out?.recycle()
            return null
        } catch (_: OutOfMemoryError) {
            out?.recycle()
            return null
        } finally {
            src.recycle()
        }
    }

    private fun drawWallpaperScrim(
        canvas: Canvas,
        width: Float,
        height: Float,
        top: Boolean,
        palette: Palette,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        val base = if (palette.dark) palette.canvas else palette.backdropRamp[0]
        val edge = if (palette.dark) palette.backdropRamp[3] else palette.canvas
        val verticalColors =
            if (palette.dark) {
                if (top) {
                    intArrayOf(
                        withAlpha(base, 0xaa),
                        withAlpha(base, 0x4c),
                        withAlpha(base, 0x3a),
                        withAlpha(edge, 0x7a),
                        withAlpha(edge, 0xbd),
                    )
                } else {
                    intArrayOf(
                        withAlpha(base, 0xa4),
                        withAlpha(base, 0x58),
                        withAlpha(base, 0x52),
                        withAlpha(edge, 0x9a),
                        withAlpha(edge, 0xbc),
                    )
                }
            } else {
                if (top) {
                    intArrayOf(
                        withAlpha(base, 0xa8),
                        withAlpha(base, 0x52),
                        withAlpha(base, 0x3e),
                        withAlpha(edge, 0x76),
                        withAlpha(edge, 0xb8),
                    )
                } else {
                    intArrayOf(
                        withAlpha(base, 0xa4),
                        withAlpha(base, 0x5c),
                        withAlpha(base, 0x58),
                        withAlpha(edge, 0x98),
                        withAlpha(edge, 0xb8),
                    )
                }
            }
        val stops =
            if (top) floatArrayOf(0f, 0.16f, 0.56f, 0.80f, 1f)
            else floatArrayOf(0f, 0.16f, 0.72f, 0.86f, 1f)
        paint.shader =
            LinearGradient(0f, 0f, 0f, height, verticalColors, stops, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width, height, paint)

        // Subtle outer vignette keeps corners calm behind status pills and dock badges.
        val radius = maxOf(width, height) * 0.78f
        paint.shader =
            RadialGradient(
                width * 0.5f,
                height * 0.48f,
                radius,
                intArrayOf(0x00000000, 0x00000000, withAlpha(edge, if (palette.dark) 0x38 else 0x26)),
                floatArrayOf(0f, 0.62f, 1f),
                Shader.TileMode.CLAMP,
            )
        canvas.drawRect(0f, 0f, width, height, paint)
    }
}
