package town.aly.kirakira

import android.graphics.*
import android.graphics.Shader.TileMode.CLAMP

/** Build the two backgrounds and the tile materials once, off the animation thread. */
class Porcelain(private val colors: Palette) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val path = Path()
    private val r = RectF()

    private fun color(value: Int): Paint {
        p.shader = null
        p.color = value
        p.style = Paint.Style.FILL
        return p
    }

    private fun wash(c: Canvas, x: Float, y: Float, radius: Float, tint: Int) {
        color(WHITE).setShader(RadialGradient(x, y, radius, tint, tint and 0xffffff, CLAMP))
        c.drawCircle(x, y, radius, p)
    }

    private fun ramp(w: Float, h: Float, vararg colors: Int): Paint {
        color(WHITE).setShader(LinearGradient(0f, 0f, w, h, colors, null, CLAMP))
        return p
    }

    private fun starMote(c: Canvas, x: Float, y: Float, r: Float, tint: Int, angle: Float = 0f) {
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
        if (angle != 0f) {
            c.rotate(angle)
        }
        c.drawPath(path, color(tint))
        c.restore()
    }

    private fun scatterStars(c: Canvas, top: Boolean) {
        // Pre-baked KiraKira starlight motes tucked into quiet corners — zero runtime cost.
        val palette = if (top) colors.topStars else colors.bottomStars
        val stars = if (top) TOP_STARS else BOTTOM_STARS
        var i = 0
        while (i < stars.size) {
            val sx = stars[i]
            val sy = stars[i + 1]
            val sr = stars[i + 2]
            val rot = stars[i + 3]
            val tint = palette[(i / 4) % palette.size]
            starMote(c, sx, sy, sr, tint, rot)
            i += 4
        }
    }

    fun backdrop(w: Int, h: Int, top: Boolean): Bitmap {
        // The lower backdrop is purely smooth gradients; half resolution is visually identical
        // at 1/4 the RAM and GPU bandwidth. The upper backdrop composites in full 8-bit color
        // and converts once to RGB_565 to match Hero's RGB_565 surface at half the RAM.
        val bw = if (top) w else maxOf(1, w / 2)
        val bh = if (top) h else maxOf(1, h / 2)
        val bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        c.scale(bw / 1920f, bh / 1080f)
        c.drawPaint(ramp(0f, 1080f, *colors.backdropRamp))
        val w0 = colors.backdropWashes[0]
        val w1 = colors.backdropWashes[1]
        val w2 = colors.backdropWashes[2]
        val w3 = colors.backdropWashes[3]
        if (colors.dark) {
            if (w0 != 0) wash(c, 960f, 180f, 1080f, w0)
            if (w1 != 0) wash(c, 960f, 920f, 940f, w1)
        } else {
            if (w0 != 0) wash(c, 160f, 160f, 920f, w0)
            if (w1 != 0) wash(c, 1750f, 720f, 920f, w1)
            if (w2 != 0) wash(c, 1620f, 210f, 740f, w2)
            wash(c, 1210f, 90f, 660f, 0x46fff6e0)
            if (w3 != 0) wash(c, 380f, 1050f, 760f, w3)
        }
        if (top) {
            // Echo the staggered pillow rows on the top LCD with softer squircle corners.
            for (i in -1 until 6) {
                for (j in -1 until 10) {
                    val x = (j * 239 + (if (i % 2 == 0) 0 else 115) - 30).toFloat()
                    val y = (i * 225 - 55).toFloat()
                    r.set(x, y, x + 204, y + 199)
                    c.drawRoundRect(r, 52f, 52f, color(colors.color(0x68ffffff, 0x0bffffff)))
                    r.inset(15f, 15f)
                    c.drawRoundRect(
                        r,
                        36f,
                        36f,
                        color(
                            if (colors.dark) 0x44000000
                            else Palette.withAlpha(colors.ink, 0x16)
                        ),
                    )
                }
            }
            val veil = colors.backdropRamp[2]
            val lightTop = colors.backdropRamp[0]
            if (colors.dark) {
                c.drawPaint(
                    ramp(
                        0f,
                        1080f,
                        Palette.withAlpha(veil, 0xe0),
                        Palette.withAlpha(veil, 0x18),
                        Palette.withAlpha(veil, 0x00),
                        Palette.withAlpha(veil, 0x62),
                        Palette.withAlpha(colors.backdropRamp[3], 0xf0),
                    )
                )
                wash(c, 950f, 876f, 770f, Palette.withAlpha(veil, 0xa8))
            } else {
                c.drawPaint(
                    ramp(
                        0f,
                        1080f,
                        Palette.withAlpha(lightTop, 0xeb),
                        Palette.withAlpha(lightTop, 0x34),
                        0x00ffffff,
                        Palette.withAlpha(lightTop, 0x20),
                        Palette.withAlpha(colors.backdropRamp[3], 0xb2),
                    )
                )
                wash(c, 950f, 876f, 770f, Palette.withAlpha(lightTop, 0xd8))
            }
        } else if (!colors.dark) {
            val glow = colors.backdropRamp[0]
            wash(c, 1030f, 320f, 880f, Palette.withAlpha(glow, 0x99))
            c.drawPaint(
                ramp(
                    0f,
                    1080f,
                    Palette.withAlpha(glow, 0x35),
                    0x00ffffff,
                    0x00ffffff,
                    0x06ffffff,
                    Palette.withAlpha(glow, 0x92),
                )
            )
        }
        scatterStars(c, top)
        bitmap.setHasAlpha(false)
        if (top) {
            val compact = bitmap.copy(Bitmap.Config.RGB_565, false)
            if (compact != null) {
                bitmap.recycle()
                compact.setHasAlpha(false)
                return compact
            }
            return bitmap
        }
        bitmap.prepareToDraw()
        return bitmap
    }

    // Two-stage optical bloom at half resolution (240px) driven by the active theme.
    fun halo(): Bitmap {
        val b = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        color(colors.haloOuter).setShadowLayer(32f, 0f, 11f, colors.haloOuterShadow)
        c.drawRoundRect(42f, 42f, 198f, 198f, 39f, 39f, p)
        color(colors.haloCore).setShadowLayer(16f, 0f, 5f, colors.haloCoreShadow)
        c.drawRoundRect(44f, 44f, 196f, 196f, 38f, 38f, p)
        p.clearShadowLayer()
        b.prepareToDraw()
        return b
    }

    fun glass(active: Boolean, size: Int = 320): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val scale = size / 400f
        r.set(40f, 40f, 360f, 360f)
        // Wide ambient float shadow + crisp contact shadow (shadow radii are in bitmap pixels).
        c.save()
        c.scale(scale, scale)
        color(colors.color(0x88ffffff.toInt(), 0xe6111318.toInt()))
            .setShadowLayer(
                24f * scale,
                0f,
                14f * scale,
                colors.color(0x4034455d, 0xb8000000.toInt()),
            )
        c.drawRoundRect(r, 78f, 78f, p)
        color(colors.color(0x66ffffff, 0xc00c0d11.toInt()))
            .setShadowLayer(
                9f * scale,
                0f,
                4f * scale,
                colors.color(0x2c2d3e56, 0x90000000.toInt()),
            )
        c.drawRoundRect(r, 78f, 78f, p)
        p.clearShadowLayer()
        if (active) {
            ramp(96f, 360f, *colors.litRamp)
        } else {
            ramp(if (colors.dark) 235f else 330f, 370f, *colors.tileRamp)
        }
        c.drawRoundRect(r, 78f, 78f, p)

        // Clipped interior optical effects: pillow crown sheen, glaze, and subsurface accent glow.
        path.rewind()
        path.addRoundRect(r, 78f, 78f, Path.Direction.CW)
        c.save()
        c.clipPath(path)
        p.shader =
            LinearGradient(
                40f,
                40f,
                215f,
                215f,
                if (active) {
                    if (colors.dark)
                        intArrayOf(0x38ffffff, Palette.withAlpha(colors.accent, 0x16), 0x00ffffff)
                    else intArrayOf(0xa4ffffff.toInt(), 0x30ffffff, 0x00ffffff)
                } else {
                    if (colors.dark) intArrayOf(0x22ffffff, 0x08ffffff, 0x00ffffff)
                    else intArrayOf(0x82ffffff.toInt(), 0x1effffff, 0x00ffffff)
                },
                floatArrayOf(0f, .52f, 1f),
                CLAMP,
            )
        c.drawRect(40f, 40f, 360f, 225f, p)
        // Soft organic porcelain crown glaze along the upper-left shoulder.
        wash(
            c,
            112f,
            66f,
            92f,
            if (active) colors.color(0x88ffffff.toInt(), 0x34ffffff)
            else colors.color(0x64ffffff, 0x1cffffff),
        )
        if (active) {
            // Subsurface accent bounce rising from the halo pool beneath the lifted tile.
            wash(c, 200f, 355f, 172f, colors.litBounce)
            if (!colors.dark) {
                wash(c, 326f, 74f, 110f, 0x2effecc4)
            }
        }
        c.restore()

        // Outer directional specular bevel.
        p.setShader(
            LinearGradient(
                44f,
                39f,
                194f,
                375f,
                if (active) {
                    if (colors.dark)
                        intArrayOf(
                            0xbaffffff.toInt(),
                            Palette.withAlpha(colors.ink, 0x46),
                            0x20ffffff,
                            Palette.withAlpha(colors.accent, 0x56),
                            Palette.withAlpha(colors.accent, 0x9c),
                        )
                    else
                        intArrayOf(
                            0xffffffff.toInt(),
                            0xf8ffffff.toInt(),
                            Palette.withAlpha(colors.accent, 0x62),
                            Palette.withAlpha(colors.accent, 0x76),
                            0xfcffffff.toInt(),
                        )
                } else if (colors.dark)
                    intArrayOf(
                        0x78ffffff,
                        Palette.withAlpha(colors.ink, 0x28),
                        0x10ffffff,
                        Palette.withAlpha(colors.ink, 0x1e),
                        Palette.withAlpha(colors.ink, 0x44),
                    )
                else
                    intArrayOf(
                        0xffffffff.toInt(),
                        0xf4ffffff.toInt(),
                        Palette.withAlpha(colors.ink, 0x36),
                        Palette.withAlpha(colors.ink, 0x2c),
                        0xfcffffff.toInt(),
                    ),
                null,
                CLAMP,
            )
        )
        p.style = Paint.Style.STROKE
        p.strokeWidth = 5f
        c.drawRoundRect(r, 78f, 78f, p)

        // Inner luminous rim catchlight.
        r.inset(5f, 5f)
        p.setShader(
            LinearGradient(
                40f,
                52f,
                310f,
                350f,
                if (active) colors.color(0xfaffffff.toInt(), 0x4cffffff)
                else colors.color(0xf6ffffff.toInt(), 0x2affffff),
                if (active) Palette.withAlpha(colors.accent, 0x3c) else 0x16ffffff,
                CLAMP,
            )
        )
        p.strokeWidth = 3f
        c.drawRoundRect(r, 73f, 73f, p)
        c.restore()
        b.prepareToDraw()
        return b
    }

    /** System icons keep their short labels legible on both grid densities. */
    fun system(studio: Studio, e: Entry, cover: Bitmap?, size: Int = 264): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        if (size != 320) {
            c.scale(size / 320f, size / 320f)
        }
        val label = if (e.system != null && e.title == e.system.title) e.system.label else e.title
        c.save()
        // Artwork ends around y=203, leaving room before the label's cap line at y=230.
        c.translate(160f, 119f)
        if (cover != null) {
            path.rewind()
            path.addRoundRect(-89f, -83f, 89f, 84f, 40f, 40f, Path.Direction.CW)
            c.clipPath(path)
            studio.bitmap(c, cover, -89f, -83f, 89f, 84f, true)
        } else if (e.system?.portrait != null) {
            // Whisper-soft pastel cushion halo behind each collectible handheld portrait.
            val accent = studio.systemPillColors(e.system.folder, colors.dark)[0]
            val aura = (accent and 0x00ffffff) or (if (colors.dark) 0x34000000 else 0x26000000)
            wash(c, 0f, 2f, 102f, aura)
            studio.glyphs.system(c, e.system)
        } else {
            wash(c, 0f, 4f, 100f, colors.color(0x2246a6ff, 0x3446a6ff))
            studio.glyphs.draw(c, "folder-open-fill", 0f, 0f, 166f, 0xff3ea4ff.toInt())
        }
        c.restore()
        studio.fit(c, label, 160f, 267f, 51f, 278f, colors.ink, Paint.Align.CENTER)
        b.prepareToDraw()
        return b
    }

    companion object {
        private const val WHITE = 0xffffffff.toInt()
        // Tuples of (x, y, radius, rotationDeg) in 1920x1080 reference space.
        private val TOP_STARS =
            floatArrayOf(
                148f, 198f, 13f, 8f,
                268f, 924f, 11f, -10f,
                1770f, 212f, 14f, 14f,
                1670f, 916f, 12f, -6f,
                460f, 870f, 9f, 18f,
                1480f, 855f, 9.5f, -15f,
                84f, 540f, 8.5f, 6f,
                1840f, 560f, 9f, -12f,
            )
        private val BOTTOM_STARS =
            floatArrayOf(
                104f, 212f, 12f, 10f,
                1816f, 224f, 13f, -12f,
                138f, 885f, 11f, -8f,
                1782f, 872f, 12f, 15f,
                345f, 986f, 8.5f, 12f,
                1575f, 978f, 9f, -10f,
            )
    }
}
