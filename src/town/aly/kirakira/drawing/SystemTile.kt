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
 * Rectangular retail-box outline with straight spines and G2 fourth-power squircle corners.
 * Degenerates to [squircle] when `rx == ry` and `corner >= rx`.
 */
internal fun Path.boxSquircle(x: Float, y: Float, rx: Float, ry: Float, corner: Float) {
    val cr = corner.coerceIn(0f, minOf(rx, ry))
    val sx = rx - cr
    val sy = ry - cr
    val a = cr * .8408964f
    val b = cr * .438f
    val d = 2 * a - cr
    rewind()
    moveTo(x - sx, y - ry)
    if (sx > 0f) lineTo(x + sx, y - ry)
    cubicTo(x + sx + b, y - ry, x + sx + d, y - ry, x + sx + a, y - sy - a)
    cubicTo(x + rx, y - sy - d, x + rx, y - sy - b, x + rx, y - sy)
    if (sy > 0f) lineTo(x + rx, y + sy)
    cubicTo(x + rx, y + sy + b, x + rx, y + sy + d, x + sx + a, y + sy + a)
    cubicTo(x + sx + d, y + ry, x + sx + b, y + ry, x + sx, y + ry)
    if (sx > 0f) lineTo(x - sx, y + ry)
    cubicTo(x - sx - b, y + ry, x - sx - d, y + ry, x - sx - a, y + sy + a)
    cubicTo(x - rx, y + sy + d, x - rx, y + sy + b, x - rx, y + sy)
    if (sy > 0f) lineTo(x - rx, y - sy)
    cubicTo(x - rx, y - sy - b, x - rx, y - sy - d, x - sx - a, y - sy - a)
    cubicTo(x - sx - d, y - ry, x - sx - b, y - ry, x - sx, y - ry)
    close()
}

internal const val BOX_CORNER_RATIO = .38f

/**
 * Home, Menu, Settings and the dock share a face and glass. Focus scales the whole tile as a unit.
 */
internal class SystemTile(private val studio: Studio) {
    private val squirclePath = Path()
    private var cachedSquircleR = Float.NaN
    private val boxPath = Path()
    private var cachedBoxRx = Float.NaN
    private var cachedBoxRy = Float.NaN
    private var cachedBoxCorner = Float.NaN

    private fun cachedSquircle(radius: Float): Path {
        if (radius != cachedSquircleR) {
            squirclePath.squircle(0f, 0f, radius)
            cachedSquircleR = radius
        }
        return squirclePath
    }

    private fun cachedBox(rx: Float, ry: Float, corner: Float): Path {
        if (rx != cachedBoxRx || ry != cachedBoxRy || corner != cachedBoxCorner) {
            boxPath.boxSquircle(0f, 0f, rx, ry, corner)
            cachedBoxRx = rx
            cachedBoxRy = ry
            cachedBoxCorner = corner
        }
        return boxPath
    }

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
                    c.clipPath(cachedSquircle(84f))
                    studio.bitmap(c, cover, -84f, -84f, 84f, 84f, true)
                }
                system?.portrait != null -> studio.portrait(c, system)
                else -> studio.glyph(c, "folder-open-fill", 0f, 0f, 166f, 0xff3ea4ff.toInt())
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
            c.save()
            c.translate(x, y)
            c.drawPath(cachedSquircle(r), studio.fill(colors.tile))
            c.restore()
        }
        val half = r - inset
        studio.bitmap(c, face, x - half, y - half, x + half, y + half, false)
    }

    fun drawBox(
        c: Canvas,
        x: Float,
        y: Float,
        boxWidth: Float,
        boxHeight: Float,
        colors: Palette,
        box: Studio.GameBox?,
        active: Boolean,
    ) {
        val rx = boxWidth * .5f
        val ry = boxHeight * .5f
        val corner = minOf(rx, ry) * BOX_CORNER_RATIO
        if (box != null) {
            val bmpW = boxWidth / box.bodyFractionX
            val bmpH = boxHeight / box.bodyFractionY
            val halfBmpW = bmpW * .5f
            val halfBmpH = bmpH * .5f
            val bmpCenterY = y + box.bodyOffsetY * bmpH
            studio.stretchBitmap(
                c,
                box.bitmap,
                x - halfBmpW,
                bmpCenterY - halfBmpH,
                x + halfBmpW,
                bmpCenterY + halfBmpH,
            )
        } else {
            val outline = cachedBox(rx, ry, corner)
            c.save()
            c.translate(x, y)
            c.drawPath(outline, studio.fill(colors.tile))
            c.drawPath(outline, studio.stroke(colors.hairline, 2f))
            c.restore()
        }
        if (active) {
            val outline = cachedBox(rx, ry, corner)
            val rimWidth = maxOf(2.8f, minOf(rx, ry) * .044f)
            c.save()
            c.translate(x, y)
            c.drawPath(
                outline,
                studio.stroke(
                    Palette.withAlpha(colors.accent, if (colors.dark) 0xbe else 0x92),
                    rimWidth,
                ),
            )
            c.drawPath(
                outline,
                studio.stroke(colors.color(0xe8ffffff.toInt(), 0x5cffffff), 1.4f),
            )
            c.restore()
        }
    }

    fun glow(c: Canvas, x: Float, y: Float, size: Float, halo: Bitmap?) =
        glow(c, x, y, size, size, halo)

    fun glow(c: Canvas, x: Float, y: Float, width: Float, height: Float, halo: Bitmap?) {
        val rx = width * TileLayout.HALO_RADIUS
        val ry = height * TileLayout.HALO_RADIUS
        studio.stretchBitmap(c, halo, x - rx, y - ry, x + rx, y + ry)
    }

    fun tick(
        c: Canvas,
        x: Float,
        y: Float,
        size: Float,
        colors: Palette,
        stretch: Float = 0f,
        moving: Boolean = false,
        boxHeight: Float = size,
    ) {
        val bar = size * (TileLayout.TICK_HALF + stretch * .88f)
        val gap = size * (TileLayout.TICK_OFFSET - .5f * (1f + TileLayout.ZOOM))
        val center = y + boxHeight * .5f * (1f + TileLayout.ZOOM) + gap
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
