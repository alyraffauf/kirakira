package town.aly.luma

import android.content.Context
import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.abs

/** Drawing primitives in display pixels, shared by both panels. */
class Studio {
    @JvmField val text = TextPaint((Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG))
    @JvmField val pen = Paint((Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    @JvmField val regular: Typeface
    @JvmField val bold: Typeface
    @JvmField val heavy: Typeface
    private val path = Path()
    private val rect = RectF()
    @JvmField val glyphs: Glyphs

    constructor(context: Context) {
        glyphs = Glyphs(context)
        regular = font(context, 450)
        bold = font(context, 560)
        heavy = font(context, 675)
        pen.setStrokeCap(Paint.Cap.ROUND)
        pen.setStrokeJoin(Paint.Join.ROUND)
    }

    private fun font(context: Context, weight: Int): Typeface =
        Typeface.Builder(context.assets, "inter.ttf")
            .setFontVariationSettings("'opsz' 28, 'wght' " + weight)
            .setWeight(weight)
            .build()

    fun fill(color: Int): Paint {
        pen.setShader(null)
        pen.setColor(color)
        pen.setStyle(Paint.Style.FILL)
        return pen
    }

    fun stroke(color: Int, width: Float): Paint {
        fill(color).setStyle(Paint.Style.STROKE)
        pen.setStrokeWidth(width)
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
        text.setTextAlign(align)
        text.setTypeface(face)
        text.setLetterSpacing(-.012f)
        text.setTextSize(size)
        text.setColor(color)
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
        text.setTypeface(font)
        text.setLetterSpacing(-.012f)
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
        var value = value
        var size = size
        val width = measure(value, size, bold)
        if (width > max) {
            size *= maxOf(.70f, max / width)
            text.setLetterSpacing(-.012f)
            text.setTextSize(size)
            value = TextUtils.ellipsize(value, text, max, TextUtils.TruncateAt.END).toString()
        }
        label(c, value, x, y, size, color, bold, align)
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
        glyphs.draw(c, (if (dy > 0) "arrow-left-bold" else "gear-six-fill"), x + 25, y, 52f, color)
        label(c, label, x + 67, y + 14, 39f, color, bold, Paint.Align.LEFT)
    }

    fun hinge(c: Canvas, width: Float, colors: Palette) {
        c.drawRect(0f, 0f, width, 128f, fill(colors.color(0x9dffffff.toInt(), 0x990b0e17.toInt())))
        c.drawRect(0f, 127f, width, 130f, fill(colors.hairline))
        c.drawRect(0f, 124f, width, 127f, fill(colors.color(0xe6ffffff.toInt(), 0x13ffffff)))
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
        val b = Bitmap.createBitmap(244, 244, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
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
    }
}
