package town.aly.kirakira

import android.content.Context
import android.graphics.*
import android.graphics.Paint.Align
import town.aly.kirakira.Palette.Companion.withAlpha

/** Shared porcelain tiles, illustrations and focus marks for the two halves of Settings. */
internal class PagePainter(private val draw: Studio, colors: Palette) {
    private val tilePainter = SystemTile(draw)
    val bold get() = draw.bold

    fun drawable(context: Context, name: String, color: Int, size: Int) =
        draw.drawable(context, name, color, size)

    var colors: Palette = colors
        private set

    val ink
        get() = colors.ink

    val muted
        get() = colors.muted

    val accent
        get() = colors.accent

    val highlight
        get() = colors.accentInk

    fun retheme(next: Palette, recycleDeferred: (List<Bitmap>) -> Unit = {}) {
        if (colors === next) return
        colors = next
        clearFaces(recycleDeferred)
    }

    fun clearFaces(recycleDeferred: (List<Bitmap>) -> Unit = {}) {
        if (faces.isEmpty()) return
        val stale = faces.values.toList()
        faces.clear()
        recycleDeferred(stale)
    }

    fun label(
        c: Canvas,
        text: String,
        x: Float,
        y: Float,
        size: Float,
        tint: Int = ink,
        align: Align = Align.CENTER,
        font: Typeface = draw.bold,
    ) = draw.label(c, text, x, y + size * .346f, size, tint, font, align)

    fun icon(c: Canvas, name: String, x: Float, y: Float, size: Float, tint: Int) =
        draw.glyph(c, name, x, y, size, tint)

    fun tick(c: Canvas, x: Float, y: Float, width: Float) {
        draw.jellyPill(c, x - width / 2, y - 5, x + width / 2, y + 5, accent, colors.accentGlow)
    }

    fun bitmap(c: Canvas, b: Bitmap?, x: Float, y: Float, size: Float) {
        val r = size / 2
        draw.bitmap(c, b, x - r, y - r, x + r, y + r, false)
    }

    private val faces = mutableMapOf<String, Bitmap>()

    fun section(
        c: Canvas,
        item: PageItem,
        x: Float,
        y: Float,
        size: Float,
        active: Boolean,
        art: Artwork,
    ) {
        val face =
            faces.getOrPut(item.label) {
                tilePainter.face(item.label, 264, colors, tone(item.icon)) {
                    symbol(it, item.icon, 0f, 0f, 166f)
                }
            }
        tilePainter.draw(c, x, y, size, colors, if (active) art.litGlass else art.glass, face)
    }

    fun tile(
        c: Canvas,
        x: Float,
        y: Float,
        size: Float,
        active: Boolean,
        glass: Bitmap?,
        lit: Bitmap?,
        halo: Bitmap?,
        face: Bitmap? = null,
    ) {
        if (active) tilePainter.glow(c, x, y, size, halo)
        tilePainter.draw(c, x, y, size, colors, if (active) lit else glass, face)
        if (active) tilePainter.tick(c, x, y, size / (1 + TileLayout.ZOOM), colors)
    }

    fun tone(glyph: String): Int =
        when (glyph) {
            "sparkle-duotone",
            "music-notes-duotone",
            "key-bold",
            "timer-duotone" -> accent
            "monitor-play-duotone",
            "moon-stars-duotone",
            "vibrate-duotone",
            "squares-four-fill",
            "swap" -> colors.toolbar[5]
            "folder-open",
            "folder-open-fill",
            "folder-simple-plus",
            "music-note-bold",
            "download-simple-bold",
            "arrows-clockwise",
            "magnifying-glass-bold" -> colors.toolbar[4]
            "trophy-fill",
            "sun-duotone",
            "speaker-high-duotone",
            "clock-counter-clockwise-bold" -> colors.toolbar[2]
            "arrows-out-simple-bold" -> colors.toolbar[6]
            "game-controller-fill",
            "grid-four-fill",
            "house-simple" -> colors.toolbar[3]
            "heart-fill",
            "minus-circle",
            "x-bold" -> colors.toolbar[1]
            "link-bold",
            "check-fat-duotone" -> highlight
            else -> muted
        }

    fun symbol(c: Canvas, glyph: String, x: Float, y: Float, size: Float) {
        val tint = tone(glyph)
        icon(c, glyph, x, y + size * .036f, size, withAlpha(tint, 56))
        icon(c, glyph, x, y, size, tint)
        if (glyph == "sparkle-duotone") {
            draw.sparkle(c, x - size * .06f, y + size * .08f, size * .32f, accent, 5f)
            draw.sparkle(c, x + size * .34f, y - size * .32f, size * .155f, colors.starGold, 9f)
            draw.sparkle(c, x - size * .37f, y - size * .30f, size * .093f, colors.blue, 18f)
        }
    }
}
