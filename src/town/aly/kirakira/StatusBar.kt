package town.aly.kirakira

import android.graphics.Canvas
import android.graphics.Paint.Align.*
import android.graphics.Path

/** Each rendering thread owns its own Studio and paints. Read only the supplied status snapshot. */
internal class StatusBar(private val draw: Studio, private val colors: Palette, private val wide: Boolean) {
    private val signalClip = Path()
    private val glass = Bloom(colors, if (wide) 82f else 72f)
    private val y = if (wide) 69f else 60f
    private val margin = if (wide) 40f else 26f

    fun draw(
        c: Canvas,
        width: Float,
        network: NetworkStatus,
        date: String,
        clock: String,
        battery: Int,
        trophies: String = "",
        collection: String = "",
        nowPlaying: String = "",
    ) {
        val end = width - margin
        val dateWidth = draw.measure(date, 40f, draw.regular)
        val timeWidth = draw.measure(clock, 41f, draw.bold)
        val divider = end - 174f - timeWidth
        val right = divider - dateWidth - 68f
        val nameEnd = margin + 86 + draw.measure(network.label, 40f, draw.bold)
        val extra = if (trophies.isEmpty()) 0f else 86 + draw.measure(trophies, 40f, draw.bold)
        val leftEnd = minOf(nameEnd + 59 + extra, right - 24)
        val ink = colors.ink
        glass.draw(c, (margin + leftEnd) / 2, y, leftEnd - margin)
        networkIcon(c, network)
        draw.label(c, network.label, margin + 86, y + 14, 40f, ink, draw.bold, LEFT)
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
        } else if (showsNowPlayingPill(collection, nowPlaying)) {
            val pill =
                measureNowPlayingPill(
                    draw = draw,
                    width = width,
                    wide = wide,
                    network = network,
                    date = date,
                    clock = clock,
                    trophies = trophies,
                    collection = collection,
                    nowPlaying = nowPlaying,
                )
            if (pill != null) {
                glass.draw(c, width / 2, y, pill.pillWidth)
                val startX = width / 2 - (pill.textWidth + pill.dotSpace) / 2
                c.drawCircle(
                    startX + 10f,
                    y,
                    9.5f,
                    draw.fill(colors.color(0xff00b36b.toInt(), 0xff36e89b.toInt())),
                )
                draw.fit(
                    c,
                    nowPlaying,
                    startX + pill.dotSpace,
                    y + 12,
                    36f,
                    pill.textWidth,
                    ink,
                    LEFT,
                )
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

    private fun networkIcon(c: Canvas, network: NetworkStatus) {
        val x = margin + 46
        val tint =
            when (network.access) {
                NetworkStatus.Access.OFFLINE -> colors.muted
                NetworkStatus.Access.ONLINE -> colors.accentInk
                else -> colors.starGold
            }
        val signal = network.signal
        if (signal == null) {
            val offline = network.access == NetworkStatus.Access.OFFLINE
            draw.glyphs.draw(c, if (offline) "link-break-bold" else "link-bold", x, y, 52f, tint)
            return
        }
        if (signal != NetworkStatus.Signal.STRONG) {
            draw.glyphs.draw(c, "wifi-high-bold", x, y, 52f, Palette.withAlpha(colors.ink, 55))
            // At 52 units the glyph's arcs are spaced 10 units apart around its bottom dot.
            signalClip.rewind()
            signalClip.addCircle(x, y + 15.5f, 5f + signal.bars * 10f, Path.Direction.CW)
            c.save()
            c.clipPath(signalClip)
        }
        draw.glyphs.draw(c, "wifi-high-bold", x, y, 52f, tint)
        if (signal != NetworkStatus.Signal.STRONG) c.restore()
    }

    internal data class NowPlayingPillLayout(
        val left: Float,
        val right: Float,
        val textWidth: Float,
        val dotSpace: Float,
        val pillWidth: Float,
    )

    companion object {
        internal fun showsNowPlayingPill(collection: String, nowPlaying: String): Boolean =
            collection.isEmpty() && nowPlaying.isNotEmpty()

        internal fun measureNowPlayingPill(
            draw: Studio,
            width: Float,
            wide: Boolean,
            network: NetworkStatus,
            date: String,
            clock: String,
            trophies: String,
            collection: String,
            nowPlaying: String,
        ): NowPlayingPillLayout? {
            if (!showsNowPlayingPill(collection, nowPlaying)) return null
            val margin = if (wide) 40f else 26f
            val end = width - margin
            val dateWidth = draw.measure(date, 40f, draw.regular)
            val timeWidth = draw.measure(clock, 41f, draw.bold)
            val divider = end - 174f - timeWidth
            val right = divider - dateWidth - 68f
            val nameEnd = margin + 86 + draw.measure(network.label, 40f, draw.bold)
            val extra = if (trophies.isEmpty()) 0f else 86 + draw.measure(trophies, 40f, draw.bold)
            val leftEnd = minOf(nameEnd + 59 + extra, right - 24)
            val space = 2 * minOf(width / 2 - leftEnd, right - width / 2) - 112f
            if (space <= 90f) return null
            val dotSpace = 34f
            val maxText = minOf(space - dotSpace, 600f)
            val textWidth = minOf(maxText, draw.measure(nowPlaying, 36f, draw.bold))
            val pillWidth = textWidth + dotSpace + 64f
            val left = (width / 2f - pillWidth / 2f).coerceAtLeast(leftEnd)
            val rightEdge = (width / 2f + pillWidth / 2f).coerceAtMost(right)
            return NowPlayingPillLayout(left, rightEdge, textWidth, dotSpace, pillWidth)
        }

        internal fun homeLabel(network: NetworkStatus, progress: String, totalAchievements: Int): String {
            val trophies =
                when {
                    progress.isNotEmpty() -> ", " + progress.replace(" / ", " of ")
                    totalAchievements > 0 -> ", $totalAchievements achievements on account"
                    else -> ""
                }
            return "Home, ${network.description}$trophies"
        }

        internal fun settingsLabel(date: String, clock: String, battery: Int): String =
            "Settings, $date, $clock, battery $battery percent"
    }
}
