package town.aly.luma

import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import java.io.*
import java.util.*

/** Tinted duotone masks. Phosphor Icons, MIT, see assets/Phosphor-MIT.txt. */
class Glyphs {
    private val context: Context
    private val paint = Paint((Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    private val box = RectF()
    private val tints: MutableMap<Int, ColorFilter> = HashMap()

    constructor(context: Context) {
        this.context = context.applicationContext
    }

    private fun tint(color: Int): ColorFilter {
        return tints.computeIfAbsent(
            color,
            { c -> PorterDuffColorFilter(c, PorterDuff.Mode.SRC_IN) },
        )
    }

    fun system(canvas: Canvas, system: Platform) {
        val icon = bitmap(context, "systems/${system.folder}")
        // The source squares include the empty space above and below wide controllers.
        // Keep the actual hardware within the same height as the folder cover.
        val radius =
            when (system) {
                Platform.ADVANCE,
                Platform.SNES,
                Platform.NES -> 100f
                Platform.N64 -> 92f
                else -> 84f
            }
        box.set(-radius, -radius, radius, radius)
        paint.setColorFilter(null)
        canvas.drawBitmap(icon, null, box, paint)
    }

    fun draw(c: Canvas, name: String, x: Float, y: Float, size: Float, color: Int) {
        box.set(x - size / 2, y - size / 2, x + size / 2, y + size / 2)
        paint.setColorFilter(tint(color))
        c.drawBitmap(bitmap(context, "glyphs/" + name), null, box, paint)
    }

    fun drawable(context: Context, name: String, color: Int, size: Int): BitmapDrawable {
        val result = BitmapDrawable(context.resources, bitmap(context, "glyphs/" + name))
        result.setColorFilter(tint(color))
        result.setBounds(0, 0, size, size)
        return result
    }

    companion object {
        private val cache: MutableMap<String, Bitmap> = HashMap()

        @Synchronized
        @JvmStatic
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
