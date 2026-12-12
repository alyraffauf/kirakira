package town.aly.luma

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
    private val tints: MutableMap<Int, ColorFilter> = HashMap()

    private fun tint(color: Int): ColorFilter =
        tints.getOrPut(color) { PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN) }

    fun system(canvas: Canvas, system: Platform) {
        val icon = bitmap(context, "systems/" + requireNotNull(system.portrait).first)
        // Fit the visible silhouette, not its transparent square, above the label.
        val radius = portraitRadius(icon)
        box.set(-radius, -radius, radius, radius)
        paint.colorFilter = null
        canvas.drawBitmap(icon, null, box, paint)
    }

    fun draw(c: Canvas, name: String, x: Float, y: Float, size: Float, color: Int) {
        box.set(x - size / 2, y - size / 2, x + size / 2, y + size / 2)
        paint.colorFilter = tint(color)
        c.drawBitmap(bitmap(context, "glyphs/" + name), null, box, paint)
    }

    fun drawable(context: Context, name: String, color: Int, size: Int): BitmapDrawable {
        val result = BitmapDrawable(context.resources, bitmap(context, "glyphs/" + name))
        result.colorFilter = tint(color)
        result.setBounds(0, 0, size, size)
        return result
    }

    companion object {
        internal fun radius(height: Int, top: Int, bottom: Int): Float {
            val extent = maxOf(height / 2 - top, bottom - height / 2)
            return minOf(100f, 78f * height / (2 * extent.coerceAtLeast(1)))
        }

        private fun portraitRadius(icon: Bitmap): Float {
            val row = IntArray(icon.width)
            fun visible(y: Int): Boolean {
                icon.getPixels(row, 0, row.size, 0, y, row.size, 1)
                return row.any { it ushr 24 > 0 }
            }
            val top = (0 until icon.height).firstOrNull(::visible) ?: return 84f
            val bottom = (icon.height - 1 downTo top).first(::visible) + 1
            return radius(icon.height, top, bottom)
        }

        private val cache: MutableMap<String, Bitmap> = HashMap()

        @Synchronized
        fun bitmap(context: Context, file: String): Bitmap {
            cache[file]?.let {
                return it
            }
            try {
                context.assets.open(file + ".png").use { streamIn ->
                    val result = BitmapFactory.decodeStream(streamIn) ?: throw IOException(file)
                    result.prepareToDraw()
                    cache.put(file, result)
                    return result
                }
            } catch (invalid: IOException) {
                throw IllegalStateException("Missing packaged image " + file, invalid)
            }
        }
    }
}
