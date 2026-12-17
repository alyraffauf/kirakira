package town.aly.kirakira

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** Shared size and memory policy for disk images, independent of the live artwork cache. */
internal object ImageFiles {
    fun decode(file: File?, max: Int, lowRam: Boolean = false): Bitmap? =
        decode(file, lowRam) { width, height -> max.toFloat() / maxOf(width, height) }

    fun decodeCover(file: File?, targetW: Int, targetH: Int, lowRam: Boolean = false): Bitmap? =
        decode(file, lowRam) { width, height ->
            maxOf(targetW.toFloat() / width, targetH.toFloat() / height)
        }

    private const val MAX_DECODE_PIXELS = 4_194_304L

    internal fun boundedDecodeSize(width: Int, height: Int, scale: Float): Pair<Int, Int> {
        val s = minOf(1f, scale)
        var tw = maxOf(1, Math.round(width * s))
        var th = maxOf(1, Math.round(height * s))
        val pixels = tw.toLong() * th.toLong()
        if (pixels > MAX_DECODE_PIXELS) {
            val cap = kotlin.math.sqrt(MAX_DECODE_PIXELS.toDouble() / pixels.toDouble())
            // Round down to stay inside the budget. If one side clamps to a single
            // pixel, the other side cannot exceed the entire budget on its own.
            tw = (tw * cap).toInt().coerceIn(1, MAX_DECODE_PIXELS.toInt())
            th = (th * cap).toInt().coerceIn(1, MAX_DECODE_PIXELS.toInt())
        }
        return tw to th
    }

    const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    private const val MAX_DOWNLOAD_DIMENSION = 16384
    private const val MAX_PNG_CHUNKS = 4096

    fun encodeIcon(pixels: IntArray, size: Int, target: Int): ByteArray? {
        val icon = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        try {
            val scaled = Bitmap.createScaledBitmap(icon, target, target, false)
            try {
                val output = ByteArrayOutputStream()
                if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, output)) return null
                return output.toByteArray()
            } finally {
                scaled.recycle()
            }
        } finally {
            icon.recycle()
        }
    }

    fun decodeMimeType(bytes: ByteArray): String? {
        var mime: String? = null
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            if (info.isAnimated || width !in 1..MAX_DOWNLOAD_DIMENSION || height !in 1..MAX_DOWNLOAD_DIMENSION ||
                info.mimeType !in setOf("image/png", "image/jpeg", "image/webp")) {
                throw IOException("Unsupported artwork")
            }
            val (w, h) = boundedDecodeSize(width, height, 256f / maxOf(width, height))
            decoder.setTargetSize(w, h)
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
            mime = info.mimeType
        }
        bitmap.recycle()
        return mime
    }

    // A sampled decode can succeed without consuming the end of a truncated file.
    fun downloadExtension(bytes: ByteArray, decode: (ByteArray) -> String?): String? {
        if (bytes.size !in 12..MAX_IMAGE_BYTES) return null
        return try {
            when (decode(bytes)) {
                "image/png" -> "png".takeIf { completePng(bytes, MAX_DOWNLOAD_DIMENSION) }
                "image/jpeg" -> "jpg".takeIf {
                    bytes[bytes.size - 2] == 0xff.toByte() && bytes.last() == 0xd9.toByte()
                }
                "image/webp" -> "webp".takeIf {
                    val length = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                    length in 12..(bytes.size - 8)
                }
                else -> null
            }
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    // Check chunk boundaries and checksums before caching downloaded or embedded PNGs.
    fun completePng(bytes: ByteArray, maxDimension: Int): Boolean {
        val data = ByteBuffer.wrap(bytes)
        if (bytes.size < 57 || data.long != 0x89504E470D0A1A0AuL.toLong()) return false
        val crc = CRC32()
        var hasPixels = false
        repeat(MAX_PNG_CHUNKS) { index ->
            if (data.remaining() < 12) return false
            val length = data.int
            if (length !in 0..(data.remaining() - 8)) return false
            crc.reset()
            crc.update(bytes, data.position(), length + 4)
            val type = data.int
            val start = data.position()
            data.position(start + length)
            if (data.int != crc.value.toInt()) return false
            when {
                index == 0 -> {
                    if (type != 0x49484452 || length != 13) return false // IHDR
                    if (data.getInt(start) !in 1..maxDimension || data.getInt(start + 4) !in 1..maxDimension) return false
                }
                type == 0x49444154 && length > 0 -> hasPixels = true // IDAT
                type == 0x49454E44 -> return length == 0 && hasPixels // IEND
            }
        }
        return false
    }

    private inline fun decode(
        file: File?,
        lowRam: Boolean,
        crossinline scaleFor: (Int, Int) -> Float,
    ): Bitmap? {
        if (file == null) return null
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                val (tw, th) = boundedDecodeSize(width, height, scaleFor(width, height))
                if (tw != width || th != height) {
                    decoder.setTargetSize(tw, th)
                }
                if (lowRam) decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM)
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
            }
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }
}
