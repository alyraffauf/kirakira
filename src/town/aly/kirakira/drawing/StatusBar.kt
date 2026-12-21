package town.aly.kirakira

import android.graphics.Canvas
import android.graphics.Paint.Align.*
import android.graphics.Path

internal enum class StatusAction(val label: String) {
    HOME("Home"),
    NOW_PLAYING("Now playing"),
    QUICK_CONTROLS("Quick controls"),
    SETTINGS("Settings"),
}

internal data class StatusTarget(val action: StatusAction, val left: Float, val right: Float) {
    val center get() = (left + right) / 2
}

/** Each rendering thread owns its own Studio and paints. Read only the supplied status snapshot. */
internal class StatusBar(private val draw: Studio, private val colors: Palette, private val wide: Boolean) {
    private val signalClip = Path()
    private val iconPath = Path()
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
        shortcuts: Boolean = false,
        hardware: HardwareStatus = HardwareStatus(battery = battery),
    ) {
        val layout = measure(draw, width, wide, network, date, clock, trophies, shortcuts, hardware)
        val (start, end, divider, right, nameEnd, leftEnd) = layout
        val ink = colors.ink
        glass.draw(c, (margin + leftEnd) / 2, y, leftEnd - margin)
        if (shortcuts) shortcut(c, "house-simple", margin + 43f)
        networkIcon(c, network, start + 46f)
        val hasTrophies = trophies.isNotEmpty() && leftEnd - nameEnd > 135
        val maxNetworkWidth = maxOf(56f, (if (hasTrophies) nameEnd else leftEnd - 24f) - (start + 86f))
        draw.fit(c, network.label, start + 86, y + 14, 40f, maxNetworkWidth, ink, LEFT)
        if (hasTrophies) {
            draw.glyph(c, "trophy-fill", nameEnd + 61, y, 50f, colors.starGold)
            draw.fit(c, trophies, nameEnd + 98, y + 14, 40f, leftEnd - nameEnd - 126, ink, LEFT)
        }
        if (collection.isNotEmpty()) {
            val space = layout.centerSpace
            if (space > 50) {
                val textWidth = minOf(space, 630f, draw.measure(collection, 38f, draw.bold))
                glass.draw(c, width / 2, y, textWidth + 68)
                draw.fit(c, collection, width / 2, y + 13, 38f, textWidth, ink, CENTER)
            }
        } else if (showsNowPlayingPill(collection, nowPlaying)) {
            val pill = layout.nowPlaying(draw.measure(nowPlaying, 36f, draw.bold))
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
        glass.draw(c, (right + width - margin) / 2, y, width - margin - right)
        if (shortcuts) shortcut(c, "gear-six-fill", width - margin - 43f)
        // Fit the hardware badges, full date and clock together on a swapped 4:3 panel.
        c.save()
        c.scale(layout.clockScale, layout.clockScale, end, y)
        if (layout.hardwareWidth > 0f) {
            drawHardwareBadges(c, layout.contentStart + 30f, hardware)
            draw.box(
                c,
                layout.dateStart + 3f,
                y - 18f,
                layout.dateStart + 5f,
                y + 18f,
                1f,
                Palette.withAlpha(ink, 55),
            )
        }
        draw.label(c, date, layout.dateStart + 34, y + 14, 40f, ink, draw.regular, LEFT)
        draw.box(c, divider - 1, y - 20, divider + 1, y + 20, 1f, Palette.withAlpha(ink, 55))
        draw.label(c, clock, end - 144, y + 14, 41f, ink, draw.bold, RIGHT)

        val level = hardware.battery
        val x = end - 112
        draw.box(c, x, y - 19, x + 67, y + 19, 13f, Palette.withAlpha(ink, 19))
        draw.edge(c, x, y - 19, x + 67, y + 19, 13f, colors.muted, 3.4f)
        draw.box(c, x + 72, y - 7, x + 79, y + 7, 3f, colors.muted)
        if (level in 0..100) {
            val charge = maxOf(6f, minOf(level, 100) * .53f)
            val tint =
                when {
                    hardware.charging -> colors.color(0xff00b36b.toInt(), 0xff36e89b.toInt())
                    level < 15 -> 0xffff5a72.toInt()
                    level < 30 -> colors.starGold
                    else -> colors.accentInk
                }
            draw.box(c, x + 7, y - 12, x + 7 + charge, y + 12, 7f, tint)
            if (charge > 14 && !hardware.charging) {
                draw.box(c, x + 11, y - 9, x + charge + 2, y - 4, 3f, 0x88ffffff.toInt())
            }
        }
        if (hardware.charging) {
            drawChargingBolt(c, x + 33.5f, y, 1f, colors, draw, iconPath)
        }
        c.restore()
    }

    private fun drawHardwareBadges(c: Canvas, startX: Float, hardware: HardwareStatus) {
        var cursor = startX
        var count = 0
        if (hardware.muted) {
            val muteTint = colors.color(0xffe23557.toInt(), 0xffff7694.toInt())
            drawMutedSpeaker(c, cursor + 20f, y, 1f, muteTint, draw, iconPath)
            cursor += MUTED_BADGE_WIDTH
            count++
        }
        if (hardware.bluetoothAudio) {
            if (count > 0) cursor += BADGE_GAP
            drawBluetoothIcon(c, cursor + 17f, y, 1f, colors.blue, draw, iconPath)
            cursor += BLUETOOTH_BADGE_WIDTH
            count++
        }
        if (hardware.hasExternalController) {
            if (count > 0) cursor += BADGE_GAP
            val ctrlTint =
                when {
                    hardware.controllerCharging -> colors.color(0xff00b36b.toInt(), 0xff36e89b.toInt())
                    hardware.controllerBattery in 0..14 -> 0xffff5a72.toInt()
                    hardware.controllerBattery in 15..29 -> colors.starGold
                    else -> colors.accentInk
                }
            draw.glyph(c, "game-controller-fill", cursor + 22f, y, 42f, ctrlTint)
            cursor += CONTROLLER_BADGE_WIDTH
            if (wide && hardware.hasControllerBattery) {
                val label = "${hardware.controllerBattery}%"
                draw.label(c, label, cursor + 6f, y + 10.5f, 30f, colors.ink, draw.bold, LEFT)
            }
        }
    }

    private fun shortcut(c: Canvas, glyph: String, x: Float) {
        c.drawCircle(x, y, 29f, draw.fill(Palette.withAlpha(colors.accentInk, 32)))
        draw.glyph(c, glyph, x, y, 46f, colors.accentInk)
    }

    private fun networkIcon(c: Canvas, network: NetworkStatus, x: Float) {
        val tint =
            when (network.access) {
                NetworkStatus.Access.OFFLINE -> colors.muted
                NetworkStatus.Access.ONLINE -> colors.accentInk
                else -> colors.starGold
            }
        val signal = network.signal
        if (signal == null) {
            val offline = network.access == NetworkStatus.Access.OFFLINE
            draw.glyph(c, if (offline) "link-break-bold" else "link-bold", x, y, 52f, tint)
            return
        }
        if (signal != NetworkStatus.Signal.STRONG) {
            draw.glyph(c, "wifi-high-bold", x, y, 52f, Palette.withAlpha(colors.ink, 55))
            // At 52 units the glyph's arcs are spaced 10 units apart around its bottom dot.
            signalClip.rewind()
            signalClip.addCircle(x, y + 15.5f, 5f + signal.bars * 10f, Path.Direction.CW)
            c.save()
            c.clipPath(signalClip)
        }
        draw.glyph(c, "wifi-high-bold", x, y, 52f, tint)
        if (signal != NetworkStatus.Signal.STRONG) c.restore()
    }

    internal data class NowPlayingPillLayout(
        val left: Float,
        val right: Float,
        val textWidth: Float,
        val dotSpace: Float,
        val pillWidth: Float,
    )

    // The renderer and Hero's touch/accessibility layer must reserve the same space.
    internal data class Layout(
        val start: Float,
        val end: Float,
        val divider: Float,
        val right: Float,
        val nameEnd: Float,
        val leftEnd: Float,
        val dateStart: Float,
        val width: Float,
        val hardwareWidth: Float = 0f,
    ) {
        val contentStart = dateStart - hardwareWidth
        val clockScale = (end - right) / (end - contentStart)
        val centerSpace = 2 * minOf(width / 2 - leftEnd, right - width / 2) - 112f

        fun targets(pill: NowPlayingPillLayout?): List<StatusTarget> = buildList {
            val margin = width - end - 66f
            add(StatusTarget(StatusAction.HOME, margin, leftEnd))
            if (pill != null) add(StatusTarget(StatusAction.NOW_PLAYING, pill.left, pill.right))
            add(StatusTarget(StatusAction.QUICK_CONTROLS, right, end - 12f))
            add(StatusTarget(StatusAction.SETTINGS, end - 12f, width - margin))
        }

        fun nowPlaying(labelWidth: Float): NowPlayingPillLayout? {
            if (centerSpace <= 90f) return null
            val dotSpace = 34f
            val textWidth = minOf(centerSpace - dotSpace, 600f, labelWidth)
            val pillWidth = textWidth + dotSpace + 64f
            return NowPlayingPillLayout(
                (width - pillWidth) / 2, (width + pillWidth) / 2, textWidth, dotSpace, pillWidth,
            )
        }
    }

    companion object {
        private const val MUTED_BADGE_WIDTH = 40f
        private const val BLUETOOTH_BADGE_WIDTH = 34f
        private const val CONTROLLER_BADGE_WIDTH = 44f
        private const val BADGE_GAP = 14f
        private const val BADGE_PADDING = 48f

        internal fun drawChargingBolt(
            c: Canvas,
            cx: Float,
            cy: Float,
            scale: Float,
            colors: Palette,
            draw: Studio,
            path: Path,
        ) {
            path.rewind()
            path.moveTo(cx + 3.2f * scale, cy - 13.5f * scale)
            path.lineTo(cx - 8.5f * scale, cy + 1.2f * scale)
            path.lineTo(cx - 0.8f * scale, cy + 1.2f * scale)
            path.lineTo(cx - 3.2f * scale, cy + 13.5f * scale)
            path.lineTo(cx + 8.5f * scale, cy - 1.2f * scale)
            path.lineTo(cx + 0.8f * scale, cy - 1.2f * scale)
            path.close()
            c.drawPath(
                path,
                draw.stroke(colors.color(0xb01b2432.toInt(), 0xcc080b10.toInt()), 4.2f * scale),
            )
            c.drawPath(path, draw.fill(0xffffffff.toInt()))
        }

        internal fun drawMutedSpeaker(
            c: Canvas,
            cx: Float,
            cy: Float,
            scale: Float,
            tint: Int,
            draw: Studio,
            path: Path,
        ) {
            path.rewind()
            path.moveTo(cx - 13f * scale, cy - 5.5f * scale)
            path.lineTo(cx - 6f * scale, cy - 5.5f * scale)
            path.lineTo(cx + 3f * scale, cy - 13f * scale)
            path.lineTo(cx + 3f * scale, cy + 13f * scale)
            path.lineTo(cx - 6f * scale, cy + 5.5f * scale)
            path.lineTo(cx - 13f * scale, cy + 5.5f * scale)
            path.close()
            c.drawPath(path, draw.fill(tint))
            c.drawLine(
                cx - 14f * scale,
                cy - 13f * scale,
                cx + 14f * scale,
                cy + 13f * scale,
                draw.stroke(tint, 3.8f * scale),
            )
        }

        internal fun drawBluetoothIcon(
            c: Canvas,
            cx: Float,
            cy: Float,
            scale: Float,
            tint: Int,
            draw: Studio,
            path: Path,
        ) {
            path.rewind()
            path.moveTo(cx - 7.5f * scale, cy - 6.5f * scale)
            path.lineTo(cx + 8f * scale, cy + 6.5f * scale)
            path.lineTo(cx, cy + 14f * scale)
            path.lineTo(cx, cy - 14f * scale)
            path.lineTo(cx + 8f * scale, cy - 6.5f * scale)
            path.lineTo(cx - 7.5f * scale, cy + 6.5f * scale)
            c.drawPath(path, draw.stroke(tint, 3.4f * scale))
        }

        internal fun hardwareWidth(
            wide: Boolean,
            muted: Boolean,
            bluetoothAudio: Boolean,
            controllerConnected: Boolean,
            controllerBatteryWidth: Float = 0f,
        ): Float {
            var width = 0f
            var count = 0
            if (muted) {
                width += MUTED_BADGE_WIDTH
                count++
            }
            if (bluetoothAudio) {
                if (count > 0) width += BADGE_GAP
                width += BLUETOOTH_BADGE_WIDTH
                count++
            }
            if (controllerConnected) {
                if (count > 0) width += BADGE_GAP
                width += CONTROLLER_BADGE_WIDTH
                if (wide && controllerBatteryWidth > 0f) {
                    width += 6f + controllerBatteryWidth
                }
                count++
            }
            return if (count == 0) 0f else width + BADGE_PADDING
        }

        internal fun showsNowPlayingPill(collection: String, nowPlaying: String): Boolean =
            collection.isEmpty() && nowPlaying.isNotEmpty()

        internal fun measure(
            draw: Studio,
            width: Float,
            wide: Boolean,
            network: NetworkStatus,
            date: String,
            clock: String,
            trophies: String,
            shortcuts: Boolean,
            hardware: HardwareStatus = HardwareStatus(),
        ): Layout {
            val ctrlBatWidth =
                if (wide && hardware.hasControllerBattery) {
                    draw.measure("${hardware.controllerBattery}%", 30f, draw.bold)
                } else 0f
            val badgesWidth =
                hardwareWidth(
                    wide = wide,
                    muted = hardware.muted,
                    bluetoothAudio = hardware.bluetoothAudio,
                    controllerConnected = hardware.hasExternalController,
                    controllerBatteryWidth = ctrlBatWidth,
                )
            return layout(
                width, wide, shortcuts,
                draw.measure(network.label, 40f, draw.bold),
                draw.measure(date, 40f, draw.regular),
                draw.measure(clock, 41f, draw.bold),
                if (trophies.isEmpty()) 0f else 86 + draw.measure(trophies, 40f, draw.bold),
                badgesWidth,
            )
        }

        internal fun layout(
            width: Float,
            wide: Boolean,
            shortcuts: Boolean,
            networkWidth: Float,
            dateWidth: Float,
            timeWidth: Float,
            extra: Float,
            hardwareWidth: Float = 0f,
        ): Layout {
            val margin = if (wide) 40f else 26f
            val start = margin + if (shortcuts) 66f else 0f
            val end = width - start
            val divider = end - 174f - timeWidth
            val dateStart = divider - dateWidth - 68f
            val contentStart = dateStart - hardwareWidth
            // Keep each shortcut on its own side and leave room for a live session on wide panels.
            val gap = if (wide) 144f else 12f
            val right = if (shortcuts) maxOf(contentStart, width / 2 + gap) else contentStart
            val nameEnd = start + 86 + networkWidth
            val limit = if (shortcuts) width / 2 - gap else right - 24
            val leftEnd = minOf(nameEnd + 59 + extra, limit)
            return Layout(start, end, divider, right, nameEnd, leftEnd, dateStart, width, hardwareWidth)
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

        internal fun statusDetails(
            date: String,
            clock: String,
            battery: Int,
            hardware: HardwareStatus = HardwareStatus(battery = battery),
        ): String = buildString {
            append("$date, $clock")
            if (battery in 0..100) append(", battery $battery percent")
            if (hardware.charging) append(", charging")
            for (desc in hardware.badgeDescriptions()) {
                append(", ").append(desc)
            }
        }

        internal fun settingsLabel(
            date: String,
            clock: String,
            battery: Int,
            hardware: HardwareStatus = HardwareStatus(battery = battery),
        ): String = "Settings, " + statusDetails(date, clock, battery, hardware)

        internal fun quickControlsLabel(
            date: String,
            clock: String,
            hardware: HardwareStatus,
        ): String = "Quick controls, " + statusDetails(date, clock, hardware.battery, hardware)
    }
}
