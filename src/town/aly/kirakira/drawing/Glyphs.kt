package town.aly.kirakira

import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import java.io.*
import java.util.*
import kotlin.math.ceil
import kotlin.math.floor

/** Tinted duotone masks. Phosphor Icons, MIT, see assets/Phosphor-MIT.txt. */
class Glyphs(context: Context) {
    private val context = context.applicationContext
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()
    private val tints = hashMapOf<Int, ColorFilter>()

    private fun tint(color: Int): ColorFilter =
        tints.getOrPut(color) { PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN) }

    fun system(canvas: Canvas, system: Platform) {
        portrait(canvas, requireNotNull(system.portrait).first)
    }

    internal fun portrait(canvas: Canvas, portrait: String) {
        val cached = cachedPortrait(context, portrait)
        box.set(cached.drawLeft, cached.drawTop, cached.drawRight, cached.drawBottom)
        paint.colorFilter = null
        paint.color = Color.WHITE
        canvas.drawBitmap(cached.bitmap, null, box, paint)
    }

    fun draw(c: Canvas, name: String, x: Float, y: Float, size: Float, color: Int) {
        box.set(x - size / 2, y - size / 2, x + size / 2, y + size / 2)
        // ALPHA_8 masks multiply directly by paint.color without a ColorFilter shader pass.
        paint.colorFilter = null
        paint.color = color
        c.drawBitmap(glyph(context, name), null, box, paint)
    }

    fun drawable(context: Context, name: String, color: Int, size: Int): BitmapDrawable {
        val result = BitmapDrawable(context.resources, glyph(context, name))
        result.colorFilter = tint(color)
        result.setBounds(0, 0, size, size)
        return result
    }

    internal data class PortraitLayout(
        val width: Int,
        val height: Int,
        val iconX: Int,
        val iconY: Int,
        val shadowX: Float,
        val shadowY: Float,
        val drawLeft: Float,
        val drawTop: Float,
        val drawRight: Float,
        val drawBottom: Float,
    )

    private class CachedPortrait(
        val bitmap: Bitmap,
        val drawLeft: Float,
        val drawTop: Float,
        val drawRight: Float,
        val drawBottom: Float,
    )

    companion object {
        private const val PORTRAIT_SHADOW_OFFSET_Y = 2.2f
        private const val PORTRAIT_SHADOW_COLOR = 0x341a2638
        private const val PORTRAIT_CACHE_BYTES = 6 * 1024 * 1024

        internal fun radius(height: Int, top: Int, bottom: Int): Float {
            val extent = maxOf(height / 2 - top, bottom - height / 2)
            return minOf(100f, 78f * height / (2 * extent.coerceAtLeast(1)))
        }

        internal fun portraitLayout(
            iconWidth: Int,
            iconHeight: Int,
            radius: Float,
            offsetX: Int,
            offsetY: Int,
            alphaWidth: Int,
            alphaHeight: Int,
        ): PortraitLayout {
            val safeW = iconWidth.coerceAtLeast(1)
            val safeH = iconHeight.coerceAtLeast(1)
            val sx = (2f * radius) / safeW
            val sy = (2f * radius) / safeH
            val shadowShiftY = offsetY + PORTRAIT_SHADOW_OFFSET_Y / sy
            val minPxX = minOf(0, offsetX)
            val minPxY = minOf(0, floor(shadowShiftY).toInt())
            val maxPxX = maxOf(safeW, offsetX + alphaWidth)
            val maxPxY = maxOf(safeH, ceil(shadowShiftY + alphaHeight).toInt())
            return PortraitLayout(
                width = (maxPxX - minPxX).coerceAtLeast(1),
                height = (maxPxY - minPxY).coerceAtLeast(1),
                iconX = -minPxX,
                iconY = -minPxY,
                shadowX = (offsetX - minPxX).toFloat(),
                shadowY = shadowShiftY - minPxY,
                drawLeft = -radius + minPxX * sx,
                drawTop = -radius + minPxY * sy,
                drawRight = -radius + maxPxX * sx,
                drawBottom = -radius + maxPxY * sy,
            )
        }

        private val portraitRadii = hashMapOf<String, Float>()
        private val portraitLock = Any()

        // Evicted portraits may still be referenced by HWUI RenderThread display lists;
        // let GC reclaim them rather than calling recycle().
        @Volatile private var portraitsInstance: LruCache<String, CachedPortrait>? = null

        private fun portraitCache(): LruCache<String, CachedPortrait> =
            portraitsInstance ?: synchronized(portraitLock) {
                portraitsInstance
                    ?: object : LruCache<String, CachedPortrait>(PORTRAIT_CACHE_BYTES) {
                        override fun sizeOf(key: String, value: CachedPortrait): Int =
                            value.bitmap.allocationByteCount.coerceAtLeast(1)
                    }.also { portraitsInstance = it }
            }

        @Synchronized
        private fun portraitRadius(key: String, icon: Bitmap): Float {
            portraitRadii[key]?.let { return it }
            val row = IntArray(icon.width)
            fun visible(y: Int): Boolean {
                icon.getPixels(row, 0, row.size, 0, y, row.size, 1)
                return row.any { it ushr 24 > 0 }
            }
            val top = (0 until icon.height).firstOrNull(::visible)
            val result =
                if (top == null) 84f
                else {
                    val bottom = (icon.height - 1 downTo top).first(::visible) + 1
                    radius(icon.height, top, bottom)
                }
            portraitRadii[key] = result
            return result
        }

        private fun cachedPortrait(context: Context, key: String): CachedPortrait {
            val store = portraitCache()
            store.get(key)?.let { return it }
            val built = compositePortrait(context, key)
            val winner =
                synchronized(portraitLock) {
                    val existing = store.get(key)
                    if (existing != null) {
                        existing
                    } else {
                        store.put(key, built)
                        built
                    }
                }
            if (winner !== built) {
                built.bitmap.recycle()
            }
            return winner
        }

        private fun compositePortrait(context: Context, key: String): CachedPortrait {
            val icon = decodeAsset(context, "systems/" + key)
            try {
                // Fit the visible silhouette, not its transparent square, above the label.
                val radius = portraitRadius(key, icon)
                val shadowBlur = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    maskFilter = BlurMaskFilter(4f, BlurMaskFilter.Blur.NORMAL)
                }
                val offset = IntArray(2)
                val alpha = icon.extractAlpha(shadowBlur, offset)
                try {
                    val layout =
                        portraitLayout(
                            iconWidth = icon.width,
                            iconHeight = icon.height,
                            radius = radius,
                            offsetX = offset[0],
                            offsetY = offset[1],
                            alphaWidth = alpha.width,
                            alphaHeight = alpha.height,
                        )
                    val composite =
                        Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(composite)
                    val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    drawPaint.color = PORTRAIT_SHADOW_COLOR
                    canvas.drawBitmap(alpha, layout.shadowX, layout.shadowY, drawPaint)
                    drawPaint.color = Color.WHITE
                    canvas.drawBitmap(icon, layout.iconX.toFloat(), layout.iconY.toFloat(), drawPaint)
                    composite.prepareToDraw()
                    return CachedPortrait(
                        bitmap = composite,
                        drawLeft = layout.drawLeft,
                        drawTop = layout.drawTop,
                        drawRight = layout.drawRight,
                        drawBottom = layout.drawBottom,
                    )
                } finally {
                    alpha.recycle()
                }
            } finally {
                icon.recycle()
            }
        }

        fun preloadPortrait(context: Context, portrait: String) {
            cachedPortrait(context.applicationContext, portrait)
        }

        fun trimPortraits() {
            portraitsInstance?.evictAll()
        }

        private val cache = hashMapOf<String, Bitmap>()

        private fun decodeAsset(context: Context, file: String): Bitmap {
            val assets = context.assets
            val extensions = arrayOf(".webp", ".png")
            var lastError: IOException? = null
            for (ext in extensions) {
                try {
                    assets.open(file + ext).use { streamIn ->
                        return BitmapFactory.decodeStream(streamIn) ?: throw IOException(file + ext)
                    }
                } catch (missing: IOException) {
                    lastError = missing
                }
            }
            throw IllegalStateException("Missing packaged image " + file, lastError)
        }

        @Synchronized
        fun glyph(context: Context, name: String): Bitmap {
            cache[name]?.let { return it }
            val decoded = decodeAsset(context, "glyphs/" + name)
            val mask = decoded.extractAlpha()
            decoded.recycle()
            mask.prepareToDraw()
            cache.put(name, mask)
            return mask
        }

        @Synchronized
        fun bitmap(context: Context, file: String): Bitmap {
            if (file.startsWith("glyphs/")) {
                return glyph(context, file.substring("glyphs/".length))
            }
            cache[file]?.let { return it }
            val result = decodeAsset(context, file)
            result.prepareToDraw()
            cache.put(file, result)
            return result
        }
    }
}
