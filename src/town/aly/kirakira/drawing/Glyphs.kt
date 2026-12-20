package town.aly.kirakira

import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import java.io.*
import java.util.*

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
        val icon = decodeAsset(context, "systems/" + portrait)
        try {
            // Fit the visible silhouette, not its transparent square, above the label.
            val radius = portraitRadius(portrait, icon)
            val shadowBlur = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                maskFilter = BlurMaskFilter(4f, BlurMaskFilter.Blur.NORMAL)
            }
            val offset = IntArray(2)
            val alpha = icon.extractAlpha(shadowBlur, offset)
            try {
                val sx = (2f * radius) / icon.width.coerceAtLeast(1)
                val sy = (2f * radius) / icon.height.coerceAtLeast(1)
                val left = -radius + offset[0] * sx
                val top = -radius + offset[1] * sy + 2.2f
                box.set(left, top, left + alpha.width * sx, top + alpha.height * sy)
                paint.colorFilter = null
                paint.color = 0x341a2638
                canvas.drawBitmap(alpha, null, box, paint)
            } finally {
                alpha.recycle()
            }
            box.set(-radius, -radius, radius, radius)
            paint.colorFilter = null
            paint.color = Color.WHITE
            canvas.drawBitmap(icon, null, box, paint)
        } finally {
            icon.recycle()
        }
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

    companion object {
        internal fun radius(height: Int, top: Int, bottom: Int): Float {
            val extent = maxOf(height / 2 - top, bottom - height / 2)
            return minOf(100f, 78f * height / (2 * extent.coerceAtLeast(1)))
        }

        private val portraitRadii = hashMapOf<String, Float>()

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

        private val cache = hashMapOf<String, Bitmap>()

        private fun decodeAsset(context: Context, file: String): Bitmap {
            try {
                context.assets.open(file + ".png").use { streamIn ->
                    return BitmapFactory.decodeStream(streamIn) ?: throw IOException(file)
                }
            } catch (invalid: IOException) {
                throw IllegalStateException("Missing packaged image " + file, invalid)
            }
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
