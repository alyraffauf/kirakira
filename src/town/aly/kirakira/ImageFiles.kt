package town.aly.kirakira

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.File
import java.io.IOException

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
