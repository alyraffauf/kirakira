package town.aly.luma

import java.util.*

enum class Platform(
    @JvmField val folder: String,
    @JvmField val title: String,
    @JvmField val label: String,
    @JvmField val consoleId: Int,
    @JvmField val player: String,
    formats: String,
) {
    THREE_DS("n3ds", "Nintendo 3DS", "3DS", 0, "Azahar RF", "zcci cci 3ds 3dsx cxi zcxi"),
    DS("nds", "Nintendo DS", "DS", 18, "SeedlessDS", "nds zip"),
    ADVANCE("gba", "Game Boy Advance", "GBA", 5, "mgba", "gba zip"),
    COLOR("gbc", "Game Boy Color", "GBC", 6, "gambatte", "gbc zip"),
    GAME_BOY("gb", "Game Boy", "GB", 4, "gambatte", "gb zip"),
    N64("n64", "Nintendo 64", "N64", 2, "Joey64", "n64 z64 v64 zip"),
    SNES("snes", "Super Nintendo Entertainment System", "SNES", 3, "snes9x", "smc sfc zip"),
    NES("nes", "Nintendo Entertainment System", "NES", 7, "nestopia", "nes zip");

    private val extensions = formats.split(" ").toSet()

    fun playable(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        return dot > 0 &&
            !name.startsWith(".") &&
            extensions.contains(name.substring(dot + 1).lowercase(Locale.ROOT))
    }

    fun playerName(): String {
        return when (player) {
            "mgba" -> "RetroArch  ·  mGBA"
            "gambatte" -> "RetroArch  ·  Gambatte"
            "snes9x" -> "RetroArch  ·  Snes9x"
            "nestopia" -> "RetroArch  ·  Nestopia"
            else -> player
        }
    }
}
