package town.aly.kirakira

import android.graphics.Canvas
import android.graphics.Paint.Align.*

/** Each rendering thread owns its own Studio and paints. Read only the supplied status snapshot. */
internal class StatusBar(private val draw: Studio, private val colors: Palette, wide: Boolean) {
    private val glass = Bloom(colors, if (wide) 82f else 72f)
    private val y = if (wide) 69f else 60f
    private val margin = if (wide) 40f else 26f

    fun draw(
        c: Canvas,
        width: Float,
        online: Boolean,
        date: String,
        clock: String,
        battery: Int,
        trophies: String = "",
        collection: String = "",
    ) {
        val network = if (online) "Internet" else "Offline"
        val end = width - margin
        val dateWidth = draw.measure(date, 40f, draw.regular)
        val timeWidth = draw.measure(clock, 41f, draw.bold)
        val divider = end - 174f - timeWidth
        val right = divider - dateWidth - 68f
        val nameEnd = margin + 86 + draw.measure(network, 40f, draw.bold)
        val extra = if (trophies.isEmpty()) 0f else 86 + draw.measure(trophies, 40f, draw.bold)
        val leftEnd = minOf(nameEnd + 59 + extra, right - 24)
        val ink = colors.ink
        glass.draw(c, (margin + leftEnd) / 2, y, leftEnd - margin)
        draw.glyphs.draw(
            c,
            "wifi-high-bold",
            margin + 46,
            y,
            52f,
            if (online) colors.accentInk else colors.muted,
        )
        draw.label(c, network, margin + 86, y + 14, 40f, ink, draw.bold, LEFT)
        if (extra > 0 && leftEnd - nameEnd > 135) {
            draw.glyphs.draw(c, "trophy-fill", nameEnd + 61, y, 50f, colors.starGold)
            draw.fit(c, trophies, nameEnd + 98, y + 14, 40f, leftEnd - nameEnd - 126, ink, LEFT)
        }
        if (collection.isNotEmpty()) {
            val space = 2 * minOf(width / 2 - leftEnd, right - width / 2) - 112f
            if (space > 50) {
                val textWidth = minOf(space, 630f, draw.measure(collection, 38f, draw.bold))
                glass.draw(c, width / 2, y, textWidth + 68)
                draw.fit(c, collection, width / 2, y + 13, 38f, textWidth, ink, CENTER)
            }
        }
        glass.draw(c, (right + end) / 2, y, end - right)
        draw.label(c, date, right + 34, y + 14, 40f, ink, draw.regular, LEFT)
        draw.box(c, divider - 1, y - 20, divider + 1, y + 20, 1f, Palette.withAlpha(ink, 55))
        draw.label(c, clock, end - 144, y + 14, 41f, ink, draw.bold, RIGHT)

        val x = end - 112
        draw.box(c, x, y - 19, x + 67, y + 19, 13f, Palette.withAlpha(ink, 19))
        draw.edge(c, x, y - 19, x + 67, y + 19, 13f, colors.muted, 3.4f)
        draw.box(c, x + 72, y - 7, x + 79, y + 7, 3f, colors.muted)
        val charge = maxOf(6f, minOf(battery, 100) * .53f)
        val tint =
            when {
                battery < 15 -> 0xffff5a72.toInt()
                battery < 30 -> colors.starGold
                else -> colors.accentInk
            }
        draw.box(c, x + 7, y - 12, x + 7 + charge, y + 12, 7f, tint)
        if (charge > 14) {
            draw.box(c, x + 11, y - 9, x + charge + 2, y - 4, 3f, 0x88ffffff.toInt())
        }
    }

    companion object {
        internal fun homeLabel(online: Boolean, progress: String, totalAchievements: Int): String {
            val network = if (online) "online" else "offline"
            val trophies =
                when {
                    progress.isNotEmpty() -> ", " + progress.replace(" / ", " of ")
                    totalAchievements > 0 -> ", $totalAchievements achievements on account"
                    else -> ""
                }
            return "Home, $network$trophies"
        }

        internal fun settingsLabel(date: String, clock: String, battery: Int): String =
            "Settings, $date, $clock, battery $battery percent"
    }
}
