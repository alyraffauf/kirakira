package town.aly.kirakira

import android.content.Context
import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.abs

/** Drawing primitives in display pixels, shared by both panels. */
class Studio(context: Context) {
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val regular: Typeface
    val bold: Typeface
    val heavy: Typeface
    private val path = Path()
    private val rect = RectF()
    private val boxOuterPath = Path()
    private val boxInnerPath = Path()
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val boxRect = RectF()
    private var hingeShader: Shader? = null
    private var hingeTheme: Palette.Theme? = null
    private val glyphs = Glyphs(context)
    private val systemTile = SystemTile(this)

    fun glyph(c: Canvas, name: String, x: Float, y: Float, size: Float, color: Int) =
        glyphs.draw(c, name, x, y, size, color)

    fun drawable(context: Context, name: String, color: Int, size: Int) =
        glyphs.drawable(context, name, color, size)

    fun portrait(c: Canvas, system: Platform) = glyphs.system(c, system)

    internal fun portrait(c: Canvas, name: String) = glyphs.portrait(c, name)

    fun ellipsize(value: String, size: Float, width: Float): String {
        text.typeface = bold
        text.letterSpacing = -.012f
        text.textSize = size
        return TextUtils.ellipsize(value, text, width, TextUtils.TruncateAt.END).toString()
    }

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
        // Soft cushion shadow + porcelain charm ring + glossy berry-rose heart.
        c.drawCircle(x, y + r * .16f, r * 1.06f, fill(colors.color(0x28344c68, 0x6202060e)))
        c.drawCircle(x, y, r * 1.04f, fill(colors.color(0xf8fffcff.toInt(), 0xf4222838.toInt())))
        c.drawCircle(
            x,
            y,
            r * 1.01f,
            stroke(colors.color(0xffffd4e2.toInt(), 0x58ff95b6), maxOf(1.6f, r * .12f)),
        )
        glyphs.draw(c, "heart-fill", x, y + r * .05f, r * 1.46f, 0xffff4574.toInt())
        // Tiny jelly specular dot on the upper-left heart lobe.
        c.drawCircle(x - r * .24f, y - r * .20f, maxOf(1.8f, r * .15f), fill(0xd8ffffff.toInt()))
    }

    /** Glossy porcelain charm dot indicating a game or app is currently suspended/running. */
    fun liveBadge(c: Canvas, x: Float, y: Float, r: Float, colors: Palette) {
        c.drawCircle(x, y + r * .16f, r * 1.06f, fill(colors.color(0x28344c68, 0x6202060e)))
        c.drawCircle(x, y, r * 1.04f, fill(colors.color(0xf8fffcff.toInt(), 0xf4222838.toInt())))
        c.drawCircle(
            x,
            y,
            r * 1.01f,
            stroke(colors.color(0xffb7f5d8.toInt(), 0x664ef0a8), maxOf(1.6f, r * .12f)),
        )
        c.drawCircle(
            x,
            y,
            r * .60f,
            fill(colors.color(0xff00b36b.toInt(), 0xff36e89b.toInt())),
        )
        c.drawCircle(x - r * .20f, y - r * .20f, maxOf(1.6f, r * .15f), fill(0xd8ffffff.toInt()))
    }

    /** Zero-allocation four-point KiraKira star sparkle. */
    fun sparkle(c: Canvas, x: Float, y: Float, r: Float, color: Int, rotation: Float = 0f) {
        if (r < .8f) return
        val waist = r * .24f
        path.rewind()
        path.moveTo(0f, -r)
        path.quadTo(waist * .55f, -waist * .55f, r, 0f)
        path.quadTo(waist * .55f, waist * .55f, 0f, r)
        path.quadTo(-waist * .55f, waist * .55f, -r, 0f)
        path.quadTo(-waist * .55f, -waist * .55f, 0f, -r)
        path.close()
        c.save()
        c.translate(x, y)
        if (rotation != 0f) {
            c.rotate(rotation)
        }
        c.drawPath(path, fill(color))
        // Crisp bright starlight core.
        val coreAlpha = (((color ushr 24) * 210) / 255).coerceIn(0, 255)
        c.drawCircle(0f, 0f, r * .22f, fill((coreAlpha shl 24) or 0x00ffffff))
        c.restore()
    }

    /** Glossy jelly-bean indicator pill with soft bloom and crisp top specular strip. */
    fun jellyPill(
        c: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        color: Int,
        glow: Int,
    ) {
        val h = b - t
        val rad = h * .5f
        box(c, l - 7f, t - 4f, r + 7f, b + 4f, rad + 4f, glow)
        box(c, l, t, r, b, rad, color)
        if (r - l > h * 1.15f) {
            box(
                c,
                l + rad * .65f,
                t + h * .16f,
                r - rad * .65f,
                t + h * .44f,
                h * .14f,
                0x88ffffff.toInt(),
            )
        }
    }

    /** Harmonized pastel accent per console family (bg, border, ink). Zero allocations. */
    fun systemPillColors(id: String, dark: Boolean): IntArray {
        val family =
            when (id.lowercase()) {
                "n3ds",
                "3ds",
                "nes",
                "famicom",
                "fds",
                "snes",
                "snesna",
                "switch",
                "virtualboy" -> 0
                "gba",
                "gbc",
                "gc",
                "gamecube",
                "wonderswan",
                "wonderswancolor",
                "pokemini" -> 1
                "gb",
                "n64",
                "xbox",
                "xbox360",
                "pico8",
                "tic80" -> 2
                "nds",
                "ds",
                "wii",
                "wiiu",
                "psx",
                "ps2",
                "ps3",
                "ps4",
                "psp",
                "psvita",
                "dreamcast",
                "genesis",
                "megadrive",
                "saturn",
                "gamegear",
                "mastersystem",
                "segacd",
                "sega32x" -> 3
                else -> 4
            }
        return (if (dark) PILL_DARK else PILL_LIGHT)[family]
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
        // Leave a little room for glyph rounding when Android rasterizes the smaller type.
        val scale = if (width > max) .97f * max / width else 1f
        val fitted = size * maxOf(.70f, scale)
        val visible =
            if (scale < .70f) {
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

    fun stretchBitmap(c: Canvas, b: Bitmap?, l: Float, t: Float, r: Float, bottom: Float) {
        if (b == null) return
        rect.set(l, t, r, bottom)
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
        val color = if (abs(dy) > 115) colors.accentInk else colors.muted
        val x = (width - measure(label, 39f, bold) - 67) / 2
        glyphs.draw(c, if (dy > 0) "arrow-left-bold" else "gear-six-fill", x + 25, y, 52f, color)
        label(c, label, x + 67, y + 14, 39f, color, bold, Paint.Align.LEFT)
    }

    fun hinge(c: Canvas, width: Float, colors: Palette) {
        if (hingeShader == null || hingeTheme != colors.theme) {
            hingeTheme = colors.theme
            hingeShader =
                LinearGradient(
                    0f,
                    0f,
                    0f,
                    128f,
                    colors.hingeRamp,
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
        c.drawRect(0f, 124.5f, width, 127f, fill(colors.color(0xf0ffffff.toInt(), 0x1cffffff)))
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
        val inset = if (item.folder()) 0f else r * .068f
        systemTile.draw(c, x, y, r * 2, colors, base, art.tile(item), inset)
    }

    internal data class GameBoxMetrics(
        val bmpW: Int,
        val bmpH: Int,
        val cx: Float,
        val cy: Float,
        val bodyW: Float,
        val bodyH: Float,
        val innerW: Float,
        val innerH: Float,
        val outerAspect: Float,
        val bodyFractionX: Float,
        val bodyFractionY: Float,
        val bodyOffsetY: Float,
    )

    internal class GameBox(
        val bitmap: Bitmap,
        val outerAspect: Float,
        val bodyFractionX: Float,
        val bodyFractionY: Float,
        val bodyOffsetY: Float = 0f,
    ) {
        fun recycle() = bitmap.recycle()
    }

    internal fun gameIcon(
        c: Canvas,
        box: GameBox?,
        colors: Palette,
        x: Float,
        y: Float,
        boxWidth: Float,
        boxHeight: Float,
        active: Boolean,
    ) {
        systemTile.drawBox(c, x, y, boxWidth, boxHeight, colors, box, active)
    }

    internal fun gameIcon(
        c: Canvas,
        art: Artwork,
        item: Entry,
        colors: Palette,
        x: Float,
        y: Float,
        boxWidth: Float,
        boxHeight: Float,
        active: Boolean,
    ) {
        systemTile.drawBox(c, x, y, boxWidth, boxHeight, colors, art.gameBox(item), active)
    }

    internal fun drawStageGlass(
        c: Canvas,
        x: Float,
        y: Float,
        size: Float,
        colors: Palette,
        glass: Bitmap?,
        halo: Bitmap?,
    ) {
        if (halo != null) systemTile.glow(c, x, y, size, halo)
        systemTile.draw(c, x, y, size, colors, glass, null, 0f)
    }

    internal fun drawCartridgeFace(
        c: Canvas,
        rawTitle: String,
        cx: Float,
        cy: Float,
        size: Float,
        palette: Palette,
        showTitle: Boolean = true,
    ) {
        val half = size * .5f
        c.save()
        c.translate(cx - half, cy - half)
        c.scale(size / 244f, size / 244f)
        path.squircle(122f, 122f, 122f)
        c.clipPath(path)
        val idx = Math.floorMod(rawTitle.hashCode(), CARTRIDGE_LIGHT.size)
        val pair = (if (palette.dark) CARTRIDGE_DARK else CARTRIDGE_LIGHT)[idx]
        pen.shader = LinearGradient(0f, 0f, 244f, 244f, pair[0], pair[1], Shader.TileMode.CLAMP)
        pen.color = Color.WHITE
        pen.style = Paint.Style.FILL
        c.drawRect(0f, 0f, 244f, 244f, pen)
        pen.shader = null
        // Soft milky crown sheen + tiny KiraKira sparkle accent.
        c.drawCircle(52f, 44f, 92f, fill(palette.color(0x32ffffff, 0x16ffffff)))
        sparkle(c, 184f, 62f, 13f, palette.color(0xccffffff.toInt(), 0x99ffffff.toInt()), 12f)
        sparkle(c, 64f, 70f, 7.5f, palette.color(0x99ffffff.toInt(), 0x70ffffff), -8f)
        val fg = palette.color(INK, WHITE)
        if (showTitle) {
            glyphs.draw(c, "game-controller-fill", 122f, 94f, 82f, fg)
            fit(c, displayFallbackTitle(rawTitle), 122f, 174f, 26f, 200f, fg, Paint.Align.CENTER)
        } else {
            glyphs.draw(c, "game-controller-fill", 122f, 124f, 108f, fg)
        }
        c.restore()
    }

    private fun drawBoxCartridgeFace(
        c: Canvas,
        rawTitle: String,
        cx: Float,
        cy: Float,
        innerRx: Float,
        innerRy: Float,
        palette: Palette,
    ) {
        val idx = Math.floorMod(rawTitle.hashCode(), CARTRIDGE_LIGHT.size)
        val pair = (if (palette.dark) CARTRIDGE_DARK else CARTRIDGE_LIGHT)[idx]
        val l = cx - innerRx
        val t = cy - innerRy
        val r = cx + innerRx
        val b = cy + innerRy
        pen.shader = LinearGradient(l, t, r, b, pair[0], pair[1], Shader.TileMode.CLAMP)
        pen.color = Color.WHITE
        pen.style = Paint.Style.FILL
        c.drawRect(l, t, r, b, pen)
        pen.shader = null
        val unit = minOf(innerRx, innerRy) / 112f
        c.drawCircle(
            l + innerRx * .44f,
            t + innerRy * .38f,
            88f * unit,
            fill(palette.color(0x32ffffff, 0x16ffffff)),
        )
        sparkle(
            c,
            cx + innerRx * .52f,
            cy - innerRy * .48f,
            12.5f * unit,
            palette.color(0xccffffff.toInt(), 0x99ffffff.toInt()),
            12f,
        )
        sparkle(
            c,
            cx - innerRx * .48f,
            cy - innerRy * .42f,
            7.2f * unit,
            palette.color(0x99ffffff.toInt(), 0x70ffffff),
            -8f,
        )
        val fg = palette.color(INK, WHITE)
        glyphs.draw(c, "game-controller-fill", cx, cy - innerRy * .22f, 76f * unit, fg)
        fit(
            c,
            displayFallbackTitle(rawTitle),
            cx,
            cy + innerRy * .46f,
            24f * unit,
            innerRx * 2f - 28f,
            fg,
            Paint.Align.CENTER,
        )
    }

    internal fun gameBox(
        e: Entry,
        cover: Bitmap?,
        palette: Palette,
        maxInner: Int = 224,
    ): GameBox {
        val coverAspect =
            if (cover != null && cover.width > 0 && cover.height > 0) {
                TileLayout.clampBoxAspect(cover.width.toFloat() / cover.height.toFloat())
            } else {
                TileLayout.clampBoxAspect(e.system?.boxAspect ?: 1f)
            }
        val m = gameBoxMetrics(coverAspect, maxInner)
        val bmp = Bitmap.createBitmap(m.bmpW, m.bmpH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = m.cx
        val cy = m.cy
        val bodyRx = m.bodyW * .5f
        val bodyRy = m.bodyH * .5f
        val innerRx = m.innerW * .5f
        val innerRy = m.innerH * .5f
        val outerCorner = minOf(bodyRx, bodyRy) * BOX_CORNER_RATIO
        val innerCorner = maxOf(5f, outerCorner - BOX_BEZEL * .72f)
        boxOuterPath.boxSquircle(cx, cy, bodyRx, bodyRy, outerCorner)
        boxInnerPath.boxSquircle(cx, cy, innerRx, innerRy, innerCorner)
        val p = boxPaint
        p.shader = null
        p.clearShadowLayer()
        p.alpha = 255

        p.style = Paint.Style.FILL
        p.color = palette.color(0x88ffffff.toInt(), 0xe6111318.toInt())
        p.setShadowLayer(18f, 0f, 10f, palette.color(0x4034455d, 0xb8000000.toInt()))
        c.drawPath(boxOuterPath, p)
        p.color = palette.color(0x66ffffff, 0xc00c0d11.toInt())
        p.setShadowLayer(7f, 0f, 3.5f, palette.color(0x2c2d3e56, 0x90000000.toInt()))
        c.drawPath(boxOuterPath, p)
        p.clearShadowLayer()

        p.color = Color.WHITE
        p.shader =
            LinearGradient(
                0f,
                cy - bodyRy,
                0f,
                cy + bodyRy,
                palette.tileRamp,
                null,
                Shader.TileMode.CLAMP,
            )
        c.drawPath(boxOuterPath, p)
        c.save()
        c.clipPath(boxOuterPath)
        p.shader =
            LinearGradient(
                0f,
                cy - bodyRy,
                0f,
                cy + bodyRy * .15f,
                if (palette.dark) intArrayOf(0x24ffffff, 0x09ffffff, 0x00ffffff)
                else intArrayOf(0x84ffffff.toInt(), 0x20ffffff, 0x00ffffff),
                floatArrayOf(0f, .52f, 1f),
                Shader.TileMode.CLAMP,
            )
        c.drawRect(cx - bodyRx, cy - bodyRy, cx + bodyRx, cy + bodyRy * .2f, p)
        c.restore()
        p.shader = null

        c.save()
        c.clipPath(boxInnerPath)
        if (cover != null) {
            val sx = m.innerW / cover.width.coerceAtLeast(1)
            val sy = m.innerH / cover.height.coerceAtLeast(1)
            val scale = maxOf(sx, sy)
            val dw = cover.width * scale * .5f
            val dh = cover.height * scale * .5f
            boxRect.set(cx - dw, cy - dh, cx + dw, cy + dh)
            c.drawBitmap(cover, null, boxRect, p)
        } else {
            drawBoxCartridgeFace(c, e.title, cx, cy, innerRx, innerRy, palette)
        }
        val glazeBottom = cy - innerRy + m.innerH * .28f
        p.shader =
            LinearGradient(
                0f,
                cy - innerRy,
                0f,
                glazeBottom,
                if (palette.dark) intArrayOf(0x16ffffff, 0x00ffffff)
                else intArrayOf(0x22ffffff, 0x00ffffff),
                null,
                Shader.TileMode.CLAMP,
            )
        c.drawRect(cx - innerRx, cy - innerRy, cx + innerRx, glazeBottom, p)
        p.shader = null
        c.restore()

        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.4f
        p.color = palette.color(0x24263548, 0x30ffffff)
        c.drawPath(boxInnerPath, p)

        val side = palette.color(0xe8ffffff.toInt(), 0x3affffff)
        val top = palette.color(Color.WHITE, 0x7affffff)
        p.color = Color.WHITE
        p.shader =
            LinearGradient(
                0f,
                cy - bodyRy,
                0f,
                cy + bodyRy,
                intArrayOf(top, side, side, side),
                floatArrayOf(0f, .25f, .75f, 1f),
                Shader.TileMode.CLAMP,
            )
        p.strokeWidth = 3.2f
        c.drawPath(boxOuterPath, p)
        p.shader = null
        // GameBox is drawn only on hardware-accelerated Grid views; promoting to HARDWARE on the
        // worker frees the CPU ARGB_8888 copy immediately.
        val hardwareBmp =
            try {
                bmp.copy(Bitmap.Config.HARDWARE, false)?.also { bmp.recycle() } ?: bmp
            } catch (_: RuntimeException) {
                bmp
            }
        if (hardwareBmp === bmp) bmp.prepareToDraw()
        return GameBox(hardwareBmp, m.outerAspect, m.bodyFractionX, m.bodyFractionY, m.bodyOffsetY)
    }

    fun tile(e: Entry, cover: Bitmap?, palette: Palette): Bitmap {
        val size = 224
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.scale(size / 244f, size / 244f)
        path.squircle(122f, 122f, 122f)
        c.save()
        c.clipPath(path)
        if (cover != null) {
            // Keep the whole cover readable on wide SNES boxes and tall DVD keep-cases while
            // deriving the surrounding matte from the cover's own colors so cached tiles never
            // leak bright light-mode slabs into the dark in-game companion.
            val square =
                e.rom != null &&
                    cover.width <= 1.23f * cover.height &&
                    cover.height < 1.2f * cover.width
            if (!square && e.rom != null) {
                val matte = Bitmap.createScaledBitmap(cover, 12, 12, true)
                try {
                    bitmap(c, matte, -18f, -18f, 262f, 262f, true)
                } finally {
                    if (matte !== cover) matte.recycle()
                }
                c.drawColor(0x5810141c)
                val sx = 232f / cover.width.coerceAtLeast(1)
                val sy = 232f / cover.height.coerceAtLeast(1)
                val fitScale = minOf(sx, sy)
                val cw = cover.width * fitScale
                val ch = cover.height * fitScale
                val cl = (244f - cw) * .5f
                val ct = (244f - ch) * .5f
                c.save()
                boxInnerPath.rewind()
                boxInnerPath.addRoundRect(cl, ct, cl + cw, ct + ch, 14f, 14f, Path.Direction.CW)
                c.clipPath(boxInnerPath)
                bitmap(c, cover, cl, ct, cl + cw, ct + ch, false)
                c.restore()
                edge(c, cl, ct, cl + cw, ct + ch, 14f, 0x34ffffff, 1.8f)
            } else {
                bitmap(c, cover, 0f, 0f, 244f, 244f, square)
            }
        } else {
            drawCartridgeFace(c, e.title, 122f, 122f, 244f, palette, showTitle = true)
        }
        c.restore()
        b.prepareToDraw()
        return b
    }

    companion object {
        internal const val BOX_BEZEL = 9.5f
        internal const val BOX_PAD_TOP = 14f
        internal const val BOX_PAD_SIDE = 24f
        internal const val BOX_PAD_BOTTOM = 34f

        internal fun gameBoxMaxInner(
            density: TileLayout.Density,
            wideGrid: Boolean,
            lowRam: Boolean,
        ): Int =
            when (density) {
                TileLayout.Density.COMPACT -> 160
                TileLayout.Density.MEDIUM -> 200
                TileLayout.Density.LARGE -> if (wideGrid && !lowRam) 256 else 224
            }

        internal fun gameBoxMetrics(coverAspect: Float, maxInner: Int): GameBoxMetrics {
            val aspect = TileLayout.clampBoxAspect(coverAspect)
            val limit = maxInner.coerceAtLeast(32).toFloat()
            val innerW = if (aspect >= 1f) limit else limit * aspect
            val innerH = if (aspect >= 1f) limit / aspect else limit
            val bodyW = innerW + BOX_BEZEL * 2f
            val bodyH = innerH + BOX_BEZEL * 2f
            val bmpW = maxOf(1, Math.round(bodyW + BOX_PAD_SIDE * 2f))
            val bmpH = maxOf(1, Math.round(bodyH + BOX_PAD_TOP + BOX_PAD_BOTTOM))
            val cx = bmpW * .5f
            val extraY = (bmpH - (bodyH + BOX_PAD_TOP + BOX_PAD_BOTTOM)) * .5f
            val cy = BOX_PAD_TOP + extraY + bodyH * .5f
            val bodyOffsetY = (bmpH * .5f - cy) / bmpH
            return GameBoxMetrics(
                bmpW = bmpW,
                bmpH = bmpH,
                cx = cx,
                cy = cy,
                bodyW = bodyW,
                bodyH = bodyH,
                innerW = innerW,
                innerH = innerH,
                outerAspect = TileLayout.clampBoxAspect(bodyW / bodyH),
                bodyFractionX = bodyW / bmpW,
                bodyFractionY = bodyH / bmpH,
                bodyOffsetY = bodyOffsetY,
            )
        }

        internal fun displayFallbackTitle(raw: String): String =
            if ('_' in raw) raw.replace('_', ' ').replace(Regex("\\s+"), " ").trim().ifEmpty { raw }
            else raw
        const val INK = 0xff283241.toInt()
        const val WHITE = 0xfff7fcff.toInt()

        private val PILL_LIGHT =
            arrayOf(
                intArrayOf(0x28ff5c8a, 0x54ff88ab, 0xffa43056.toInt()),
                intArrayOf(0x288d6cf5, 0x54ab92ff, 0xff5a3ea8.toInt()),
                intArrayOf(0x2612c29d, 0x504ce0c2, 0xff0d7664.toInt()),
                intArrayOf(0x261890f0, 0x5060bcff, 0xff1a63a6.toInt()),
                intArrayOf(0x28eb9420, 0x50ffc062, 0xff92560c.toInt()),
            )
        private val PILL_DARK =
            arrayOf(
                intArrayOf(0x3aff7ca2, 0x5effacc7, 0xffffc4d8.toInt()),
                intArrayOf(0x3ab094ff, 0x5ecdbaff, 0xffdcd0ff.toInt()),
                intArrayOf(0x3644ebc4, 0x5884ffe2, 0xffa2ffea.toInt()),
                intArrayOf(0x3864bfff, 0x5c9cdcff, 0xffc0e6ff.toInt()),
                intArrayOf(0x38ffb864, 0x5affd69a, 0xffffe2b4.toInt()),
            )
        private val CARTRIDGE_LIGHT =
            arrayOf(
                intArrayOf(0xff6bc8e8.toInt(), 0xff539ee0.toInt()),
                intArrayOf(0xff59d6b8.toInt(), 0xff3ab2a6.toInt()),
                intArrayOf(0xffa48ff4.toInt(), 0xff7e72de.toInt()),
                intArrayOf(0xfff58ca9.toInt(), 0xffe06b95.toInt()),
                intArrayOf(0xfff4b06b.toInt(), 0xffe48b63.toInt()),
            )
        private val CARTRIDGE_DARK =
            arrayOf(
                intArrayOf(0xff385778.toInt(), 0xff283c59.toInt()),
                intArrayOf(0xff2b5e63.toInt(), 0xff1f434c.toInt()),
                intArrayOf(0xff4c4378.toInt(), 0xff342e59.toInt()),
                intArrayOf(0xff6b3e5a.toInt(), 0xff4b2c43.toInt()),
                intArrayOf(0xff684e3b.toInt(), 0xff48362a.toInt()),
            )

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
