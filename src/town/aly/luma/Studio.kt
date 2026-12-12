package town.aly.luma

import android.content.Context
import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.abs

/** Drawing primitives in display pixels, shared by both panels. */
class Studio(context: Context) {
    val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val regular: Typeface
    val bold: Typeface
    val heavy: Typeface
    private val path = Path()
    private val rect = RectF()
    private var hingeShader: Shader? = null
    private var hingeDark: Boolean? = null
    val glyphs = Glyphs(context)

    init {
        val faces = typefaces(context.applicationContext)
        regular = faces[0]
        bold = faces[1]
        heavy = faces[2]
        pen.strokeCap = Paint.Cap.ROUND
        pen.strokeJoin = Paint.Join.ROUND
    }

    fun fill(color: Int): Paint {
        pen.shader = null
        pen.color = color
        pen.style = Paint.Style.FILL
        return pen
    }

    fun stroke(color: Int, width: Float): Paint {
        fill(color).setStyle(Paint.Style.STROKE)
        pen.strokeWidth = width
        return pen
    }

    fun box(c: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float, color: Int) {
        c.drawRoundRect(l, t, r, b, radius, radius, fill(color))
    }

    fun edge(
        c: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        radius: Float,
        color: Int,
        line: Float,
    ) {
        c.drawRoundRect(l, t, r, b, radius, radius, stroke(color, line))
    }

    fun label(
        c: Canvas,
        value: String,
        x: Float,
        y: Float,
        size: Float,
        color: Int,
        face: Typeface,
        align: Paint.Align,
    ) {
        text.textAlign = align
        text.typeface = face
        text.letterSpacing = -.012f
        text.setTextSize(size)
        text.color = color
        c.drawText(value, x, y, text)
    }

    fun heart(c: Canvas, x: Float, y: Float, r: Float, colors: Palette) {
        c.drawCircle(x, y, r, fill(colors.color(0xf4ffffff.toInt(), 0xf4202430.toInt())))
        glyphs.draw(c, "heart-fill", x, y, r * 1.45f, 0xfff63960.toInt())
    }

    fun center(c: Canvas, value: String, x: Float, y: Float, size: Float, color: Int) {
        label(c, value, x, y, size, color, bold, Paint.Align.CENTER)
    }

    fun measure(value: String, size: Float, font: Typeface): Float {
        text.typeface = font
        text.letterSpacing = -.012f
        text.setTextSize(size)
        return text.measureText(value)
    }

    fun fit(
        c: Canvas,
        value: String,
        x: Float,
        y: Float,
        size: Float,
        max: Float,
        color: Int,
        align: Paint.Align,
    ) {
        val width = measure(value, size, bold)
        val fitted = if (width > max) size * maxOf(.70f, max / width) else size
        val visible =
            if (width > max) {
                text.textSize = fitted
                TextUtils.ellipsize(value, text, max, TextUtils.TruncateAt.END).toString()
            } else value
        label(c, visible, x, y, fitted, color, bold, align)
    }

    fun bitmap(c: Canvas, b: Bitmap?, l: Float, t: Float, r: Float, bottom: Float, crop: Boolean) {
        if (b == null) return
        val sx = (r - l) / b.width
        val sy = (bottom - t) / b.height
        val scale = if (crop) maxOf(sx, sy) else minOf(sx, sy)
        val w = b.width * scale
        val h = b.height * scale
        rect.set(
            (l + r - w) * .5f,
            (t + bottom - h) * .5f,
            (l + r + w) * .5f,
            (t + bottom + h) * .5f,
        )
        c.drawBitmap(b, null, rect, fill(WHITE))
    }

    fun pullHint(
        c: Canvas,
        colors: Palette,
        width: Float,
        top: Float,
        bottom: Float,
        dy: Float,
        back: String,
    ) {
        val y = if (dy > 0) top + dy - 64 else bottom + dy + 64
        val label = if (dy > 0) back else "Menu"
        val color =
            if (abs(dy) > 115) colors.color(0xff007966.toInt(), 0xff61e6c5.toInt())
            else colors.muted
        val x = (width - measure(label, 39f, bold) - 67) / 2
        glyphs.draw(c, if (dy > 0) "arrow-left-bold" else "gear-six-fill", x + 25, y, 52f, color)
        label(c, label, x + 67, y + 14, 39f, color, bold, Paint.Align.LEFT)
    }

    fun hinge(c: Canvas, width: Float, colors: Palette) {
        if (hingeShader == null || hingeDark != colors.dark) {
            hingeDark = colors.dark
            hingeShader =
                LinearGradient(
                    0f,
                    0f,
                    0f,
                    128f,
                    if (colors.dark)
                        intArrayOf(0xb8141c2c.toInt(), 0xa00d121f.toInt(), 0x8e090c15.toInt())
                    else intArrayOf(0xb8ffffff.toInt(), 0x9ef7faff.toInt(), 0x8aeef4fc.toInt()),
                    floatArrayOf(0f, .55f, 1f),
                    Shader.TileMode.CLAMP,
                )
        }
        pen.shader = hingeShader
        pen.color = Color.WHITE
        pen.style = Paint.Style.FILL
        c.drawRect(0f, 0f, width, 128f, pen)
        pen.shader = null
        c.drawRect(0f, 127f, width, 130f, fill(colors.hairline))
        c.drawRect(0f, 124.5f, width, 127f, fill(colors.color(0xf0ffffff.toInt(), 0x24d4e8ff)))
    }

    fun icon(
        c: Canvas,
        art: Artwork,
        item: Entry,
        base: Bitmap?,
        colors: Palette,
        x: Float,
        y: Float,
        r: Float,
    ) {
        val s = r * 1.25f
        if (base != null) {
            bitmap(c, base, x - s, y - s, x + s, y + s, false)
        } else {
            box(c, x - r, y - r, x + r, y + r, r * .43f, colors.tile)
        }
        val b = art.tile(item)
        val inset = if (item.folder()) 0f else r * .068f
        if (b != null) {
            bitmap(c, b, x - r + inset, y - r + inset, x + r - inset, y + r - inset, false)
        }
    }

    fun tile(e: Entry, cover: Bitmap?, palette: Palette): Bitmap {
        val size = 224
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.scale(size / 244f, size / 244f)
        path.rewind()
        rect.set(0f, 0f, 244f, 244f)
        path.addRoundRect(rect, 48f, 48f, Path.Direction.CW)
        c.save()
        c.clipPath(path)
        if (cover != null) {
            // Keep the whole cover readable on wide SNES boxes.
            val square =
                e.rom != null &&
                    cover.width <= 1.23f * cover.height &&
                    cover.height < 1.2f * cover.width
            if (!square && e.rom != null) {
                c.drawColor(palette.color(0xffedf0f4.toInt(), 0xff222a39.toInt()))
            }
            bitmap(c, cover, 0f, 0f, 244f, 244f, square)
        } else {
            c.drawColor(palette.color(0xff6b7c91.toInt(), 0xff344158.toInt()))
            glyphs.draw(c, "game-controller", 122f, 91f, 79f, WHITE)
            fit(c, e.title, 122f, 171f, 26f, 204f, WHITE, Paint.Align.CENTER)
        }
        c.restore()
        b.prepareToDraw()
        return b
    }

    companion object {
        const val MINT = 0xff19dcad.toInt()
        const val INK = 0xff283241.toInt()
        const val WHITE = 0xfff7fcff.toInt()

        @Volatile private var cachedFaces: Array<Typeface>? = null

        private fun typefaces(context: Context): Array<Typeface> {
            cachedFaces?.let { return it }
            synchronized(this) {
                cachedFaces?.let { return it }
                fun build(weight: Int): Typeface =
                    Typeface.Builder(context.assets, "inter.ttf")
                        .setFontVariationSettings("'opsz' 28, 'wght' " + weight)
                        .setWeight(weight)
                        .build()
                return arrayOf(build(450), build(560), build(675)).also { cachedFaces = it }
            }
        }
    }
}
