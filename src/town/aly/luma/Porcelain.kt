package town.aly.luma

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
        // Pre-baked Luma starlight motes tucked into quiet corners — zero runtime cost.
        val palette =
            if (colors.dark) {
                if (top) intArrayOf(0x3affffff, 0x30ffe8a8, 0x2ec8fff2, 0x2affd4e8)
                else intArrayOf(0x34ffffff, 0x2affe8a8, 0x28c8fff2, 0x24ffd4e8)
            } else {
                if (top) intArrayOf(0x88ffffff.toInt(), 0x58ff9ec8, 0x6245dec0, 0x5872c8ff)
                else intArrayOf(0x90ffffff.toInt(), 0x4cff9ec8, 0x5245dec0, 0x4c72c8ff)
            }
        val stars =
            if (top) TOP_STARS
            else BOTTOM_STARS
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
        if (colors.dark) {
            c.drawPaint(
                ramp(
                    0f,
                    1080f,
                    0xff0b0c10.toInt(),
                    0xff101217.toInt(),
                    0xff090a0d.toInt(),
                    0xff050608.toInt(),
                )
            )
            // Subtle neutral obsidian studio sheen — pure blacks and dark charcoals, no blue-green haze.
            wash(c, 960f, 180f, 1080f, 0x16ffffff)
            wash(c, 960f, 920f, 940f, 0x0ed4d8e2)
        } else {
            c.drawPaint(
                ramp(
                    0f,
                    1080f,
                    0xfffdfdff.toInt(),
                    0xffeaeef7.toInt(),
                    0xffe2e7f2.toInt(),
                    0xfff4f7fd.toInt(),
                )
            )
            // Pastel porcelain aurora: baby sky, cotton-candy lilac/blush, warm cream, mint dew.
            wash(c, 160f, 160f, 920f, 0x56a0e9ff)
            wash(c, 1750f, 720f, 920f, 0x4ccbb8ff)
            wash(c, 1620f, 210f, 740f, 0x48ffcce6)
            wash(c, 1210f, 90f, 660f, 0x52fff4d8)
            wash(c, 380f, 1050f, 760f, 0x4c9afbe6)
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
                    c.drawRoundRect(r, 36f, 36f, color(colors.color(0x22b5c0d8, 0x44000000)))
                }
            }
            if (colors.dark) {
                c.drawPaint(
                    ramp(
                        0f,
                        1080f,
                        0xe0060709.toInt(),
                        0x1807080b,
                        0x0007080b,
                        0x62060709,
                        0xf0050608.toInt(),
                    )
                )
                wash(c, 950f, 876f, 770f, 0xa806070a.toInt())
            } else {
                c.drawPaint(
                    ramp(
                        0f,
                        1080f,
                        0xeaffffff.toInt(),
                        0x34ffffff,
                        0x00ffffff,
                        0x20f8f7ff,
                        0xaeedf2fc.toInt(),
                    )
                )
                wash(c, 950f, 876f, 770f, 0xd8f6f7fd.toInt())
            }
        } else if (!colors.dark) {
            wash(c, 1030f, 320f, 880f, 0x99ffffff.toInt())
            c.drawPaint(
                ramp(0f, 1080f, 0x35ffffff, 0x00ffffff, 0x00ffffff, 0x06fff8fc, 0x92faffff.toInt())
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

    // Two-stage optical bloom at half resolution (240px): dreamy pastel aqua cloud + luminous mint core.
    fun halo(): Bitmap {
        val b = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        color(colors.color(0x5a24e0c8, 0x761ae8ce))
            .setShadowLayer(32f, 0f, 11f, colors.color(0x9014b5ac.toInt(), 0xc010ecd0.toInt()))
        c.drawRoundRect(42f, 42f, 198f, 198f, 39f, 39f, p)
        color(colors.color(0xff34ebd3.toInt(), 0xff38f6dc.toInt()))
            .setShadowLayer(16f, 0f, 5f, colors.color(0xae1cd0bc.toInt(), 0xd824f8da.toInt()))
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
            if (colors.dark) {
                ramp(
                    96f,
                    360f,
                    0xff2c3438.toInt(),
                    0xff1c2b2c.toInt(),
                    0xff123c38.toInt(),
                    0xff1d6c61.toInt(),
                )
            } else {
                ramp(
                    96f,
                    360f,
                    0xfff8ffff.toInt(),
                    0xffdffffa.toInt(),
                    0xffa0fae6.toInt(),
                    0xffb4fff0.toInt(),
                )
            }
        } else if (colors.dark) {
            ramp(
                235f,
                372f,
                0xff2e3139.toInt(),
                0xfc1f2128.toInt(),
                0xfa15171c.toInt(),
                0xf91b1d23.toInt(),
            )
        } else {
            ramp(
                330f,
                370f,
                0xffffffff.toInt(),
                0xd6ffffff.toInt(),
                0x68f6f8ff,
                0xe8ffffff.toInt(),
            )
        }
        c.drawRoundRect(r, 78f, 78f, p)

        // Clipped interior optical effects: pillow crown sheen, glaze, and subsurface mint glow.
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
                    if (colors.dark) intArrayOf(0x38ffffff, 0x10e0fff8, 0x00ffffff)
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
            if (active) colors.color(0x88ffffff.toInt(), 0x34e8fff8)
            else colors.color(0x64ffffff, 0x1cffffff),
        )
        if (active) {
            // Subsurface mint bounce rising from the halo pool beneath the lifted tile.
            wash(
                c,
                200f,
                355f,
                172f,
                colors.color(0x5616ecc8, 0x5c2ef8d8),
            )
            if (!colors.dark) {
                // Tiny pearlescent blush kiss on light-mode ceramic.
                wash(c, 326f, 74f, 110f, 0x28ffbae0)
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
                            0xb8ffffff.toInt(),
                            0x42d8e4e6,
                            0x20ffffff,
                            0x444ce8ce,
                            0x8e68ffe4.toInt(),
                        )
                    else
                        intArrayOf(
                            0xffffffff.toInt(),
                            0xf8ffffff.toInt(),
                            0x9cb4d6dc.toInt(),
                            0x90a4ece0.toInt(),
                            0xfcffffff.toInt(),
                        )
                } else if (colors.dark)
                    intArrayOf(
                        0x78ffffff,
                        0x28c8ccd4,
                        0x10ffffff,
                        0x1ec0c4cc,
                        0x44e2e6ee,
                    )
                else
                    intArrayOf(
                        0xffffffff.toInt(),
                        0xf4ffffff.toInt(),
                        0x8cb4c4da.toInt(),
                        0x7cccd4ee,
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
                if (active) colors.color(0xfaffffff.toInt(), 0x48e8fff8)
                else colors.color(0xf6ffffff.toInt(), 0x2affffff),
                if (active) colors.color(0x3ab8fff2, 0x3258ffe0) else 0x16ffffff,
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
