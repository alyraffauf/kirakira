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
                    0xff101521.toInt(),
                    0xff141a28.toInt(),
                    0xff0c101a.toInt(),
                    0xff090c13.toInt(),
                )
            )
            wash(c, 55f, 245f, 1000f, 0x49276b85)
            wash(c, 1740f, 675f, 945f, 0x403f3c95)
            wash(c, 490f, 1040f, 787f, 0x25285d69)
        } else {
            c.drawPaint(
                ramp(
                    0f,
                    1080f,
                    0xfffafcfe.toInt(),
                    0xffe4e8ef.toInt(),
                    0xffdbe0e9.toInt(),
                    0xffeff3f8.toInt(),
                )
            )
            wash(c, 160f, 170f, 909f, 0x54a5e9ff)
            wash(c, 1740f, 740f, 900f, 0x47c4b3ff)
            wash(c, 1330f, 100f, 680f, 0x52fff7e2)
            wash(c, 390f, 1060f, 700f, 0x449ef9e4)
        }
        if (top) {
            // Echo the staggered rows on the top LCD, with a light fade under the status line.
            for (i in -1 until 6) {
                for (j in -1 until 10) {
                    val x = (j * 239 + (if (i % 2 == 0) 0 else 115) - 30).toFloat()
                    val y = (i * 225 - 55).toFloat()
                    r.set(x, y, x + 204, y + 199)
                    c.drawRoundRect(r, 45f, 45f, color(colors.color(0x61ffffff, 0x0cffffff)))
                    r.inset(15f, 15f)
                    c.drawRoundRect(r, 31f, 31f, color(colors.color(0x27b0bdd2, 0x32080e1c)))
                }
            }
            if (colors.dark) {
                c.drawPaint(
                    ramp(
                        0f,
                        1080f,
                        0xdd0d111b.toInt(),
                        0x130c121b,
                        0x000c111b,
                        0x600b0d19,
                        0xee0c1019.toInt(),
                    )
                )
                wash(c, 950f, 876f, 770f, 0x9f0c101b.toInt())
            } else {
                c.drawPaint(
                    ramp(
                        0f,
                        1080f,
                        0xebffffff.toInt(),
                        0x35ffffff,
                        0x00ffffff,
                        0x20f6f8ff,
                        0xafedf2fa.toInt(),
                    )
                )
                wash(c, 950f, 876f, 770f, 0xd9f3f7fc.toInt())
            }
        } else if (!colors.dark) {
            wash(c, 1030f, 330f, 866f, 0x99ffffff.toInt())
            c.drawPaint(
                ramp(0f, 1080f, 0x35ffffff, 0x00ffffff, 0x00ffffff, 0x05ffffff, 0x90faffff.toInt())
            )
        }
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

    // Pure Gaussian blur: half resolution (240px) is indistinguishable at 1/4 the RAM and cost.
    fun halo(): Bitmap {
        val b = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        color(0xff26d9c4.toInt())
            .setShadowLayer(25.5f, 0f, 10.5f, colors.color(0x9913aca4.toInt(), 0xb00bdfc5.toInt()))
        c.drawRoundRect(42.5f, 42.5f, 197.5f, 197.5f, 33.5f, 33.5f, p)
        p.clearShadowLayer()
        b.prepareToDraw()
        return b
    }

    fun glass(active: Boolean): Bitmap {
        val b = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        r.set(40f, 40f, 360f, 360f)
        color(colors.color(0x88ffffff.toInt(), 0xe01c2535.toInt()))
            .setShadowLayer(22f, 0f, 13f, colors.color(0x40304357, 0x9303060e.toInt()))
        c.drawRoundRect(r, 69f, 69f, p)
        p.clearShadowLayer()
        if (active) {
            if (colors.dark) {
                ramp(
                    104f,
                    360f,
                    0xff498794.toInt(),
                    0xff27515e.toInt(),
                    0xff18645e.toInt(),
                    0xff289a88.toInt(),
                )
            } else {
                ramp(
                    104f,
                    360f,
                    0xfff3fffe.toInt(),
                    0xffd7fff8.toInt(),
                    0xff94f5de.toInt(),
                    0xffa4ffed.toInt(),
                )
            }
        } else if (colors.dark) {
            ramp(
                245f,
                371f,
                0xff485367.toInt(),
                0xfa303a4d.toInt(),
                0xf9242b3b.toInt(),
                0xf82c3246.toInt(),
            )
        } else {
            ramp(330f, 370f, 0xffffffff.toInt(), 0xc9ffffff.toInt(), 0x55f4f8ff, 0xddffffff.toInt())
        }
        c.drawRoundRect(r, 69f, 69f, p)
        p.setShader(
            LinearGradient(
                44f,
                39f,
                184f,
                375f,
                if (colors.dark)
                    intArrayOf(0x79e2efff, 0x318da3b1, 0x10b7bad4, 0x2195a4b7, 0x4aaee3ff)
                else
                    intArrayOf(
                        0xffffffff.toInt(),
                        0xeeffffff.toInt(),
                        0x88afc0d4.toInt(),
                        0x77c6d2e9,
                        0xfaffffff.toInt(),
                    ),
                null,
                CLAMP,
            )
        )
        p.style = Paint.Style.STROKE
        p.strokeWidth = 5f
        c.drawRoundRect(r, 69f, 69f, p)
        r.inset(5f, 5f)
        p.setShader(
            LinearGradient(
                40f,
                60f,
                310f,
                350f,
                colors.color(0xefffffff.toInt(), 0x30ffffff),
                0x1bffffff,
                CLAMP,
            )
        )
        p.strokeWidth = 3f
        c.drawRoundRect(r, 65f, 65f, p)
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
            path.addRoundRect(-89f, -83f, 89f, 84f, 36f, 36f, Path.Direction.CW)
            c.clipPath(path)
            studio.bitmap(c, cover, -89f, -83f, 89f, 84f, true)
        } else if (e.system?.portrait != null) {
            studio.glyphs.system(c, e.system)
        } else {
            studio.glyphs.draw(c, "folder-open-fill", 0f, 0f, 166f, 0xff329aff.toInt())
        }
        c.restore()
        studio.fit(c, label, 160f, 267f, 51f, 278f, colors.ink, Paint.Align.CENTER)
        b.prepareToDraw()
        return b
    }

    companion object {
        private const val WHITE = 0xffffffff.toInt()
    }
}
