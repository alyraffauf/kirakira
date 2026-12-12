package town.aly.kirakira

import android.graphics.*
import android.graphics.Shader.TileMode.CLAMP

/** A fourth-power squircle, approximated with two cubics per quadrant. */
internal fun Path.squircle(x: Float, y: Float, radius: Float) {
    val a = radius * .8408964f // 2^(-1/4) at the diagonal
    val b = radius * .438f
    val d = 2 * a - radius
    rewind()
    moveTo(x, y - radius)
    cubicTo(x + b, y - radius, x + d, y - radius, x + a, y - a)
    cubicTo(x + radius, y - d, x + radius, y - b, x + radius, y)
    cubicTo(x + radius, y + b, x + radius, y + d, x + a, y + a)
    cubicTo(x + d, y + radius, x + b, y + radius, x, y + radius)
    cubicTo(x - b, y + radius, x - d, y + radius, x - a, y + a)
    cubicTo(x - radius, y + d, x - radius, y + b, x - radius, y)
    cubicTo(x - radius, y - b, x - radius, y - d, x - a, y - a)
    cubicTo(x - d, y - radius, x - b, y - radius, x, y - radius)
    close()
}

/**
 * Home, Menu, Settings and the dock share a face and glass. Focus scales the whole tile as a unit.
 */
internal class SystemTile(private val studio: Studio) {
    private val path = Path()

    /**
     * Paint the foreground once at the requested resolution. Icon coordinates are center-relative.
     */
    fun face(
        label: String,
        size: Int,
        colors: Palette,
        accent: Int?,
        icon: (Canvas) -> Unit,
    ): Bitmap {
        val image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(image)
        c.scale(size / 320f, size / 320f)
        c.save()
        c.translate(160f, 119f)
        if (accent != null) {
            val tint = Palette.withAlpha(accent, if (colors.dark) 0x34 else 0x26)
            val wash = studio.fill(Color.WHITE)
            wash.shader = RadialGradient(0f, 2f, 102f, tint, tint and 0xffffff, CLAMP)
            c.drawCircle(0f, 2f, 102f, wash)
            wash.shader = null
        }
        icon(c)
        c.restore()
        studio.fit(c, label, 160f, 267f, 51f, 278f, colors.ink, Paint.Align.CENTER)
        image.prepareToDraw()
        return image
    }

    fun system(item: Entry, cover: Bitmap?, colors: Palette, size: Int): Bitmap {
        val system = item.system
        val label = if (system != null && item.title == system.title) system.label else item.title
        val accent =
            when {
                cover != null -> null
                system?.portrait != null -> studio.systemPillColors(system.folder, colors.dark)[0]
                else -> 0xff3ea4ff.toInt()
            }
        return face(label, size, colors, accent) { c ->
            when {
                cover != null -> {
                    path.squircle(0f, 0f, 84f)
                    c.clipPath(path)
                    studio.bitmap(c, cover, -84f, -84f, 84f, 84f, true)
                }
                system?.portrait != null -> studio.glyphs.system(c, system)
                else -> studio.glyphs.draw(c, "folder-open-fill", 0f, 0f, 166f, 0xff3ea4ff.toInt())
            }
        }
    }

    fun draw(
        c: Canvas,
        x: Float,
        y: Float,
        size: Float,
        colors: Palette,
        glass: Bitmap?,
        face: Bitmap?,
        inset: Float = 0f,
    ) {
        val r = size / 2
        if (glass != null) {
            val edge = r * 1.25f
            studio.bitmap(c, glass, x - edge, y - edge, x + edge, y + edge, false)
        } else {
            path.squircle(x, y, r)
            c.drawPath(path, studio.fill(colors.tile))
        }
        val half = r - inset
        studio.bitmap(c, face, x - half, y - half, x + half, y + half, false)
    }

    fun glow(c: Canvas, x: Float, y: Float, size: Float, halo: Bitmap?) {
        val r = size * TileLayout.HALO_RADIUS
        studio.bitmap(c, halo, x - r, y - r, x + r, y + r, false)
    }

    fun tick(
        c: Canvas,
        x: Float,
        y: Float,
        size: Float,
        colors: Palette,
        stretch: Float = 0f,
        moving: Boolean = false,
    ) {
        val bar = size * (TileLayout.TICK_HALF + stretch * .88f)
        val center = y + size * TileLayout.TICK_OFFSET
        studio.jellyPill(
            c,
            x - bar,
            center - 5.5f,
            x + bar,
            center + 5.5f,
            if (moving) colors.blue else colors.accent,
            if (moving) Palette.withAlpha(colors.blue, 0x3a) else colors.accentGlow,
        )
    }
}
