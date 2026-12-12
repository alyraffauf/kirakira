package town.aly.luma;

import java.util.*;

enum Platform {
    THREE_DS("n3ds", "Nintendo 3DS", "3DS", 0, "Azahar RF", "zcci cci 3ds 3dsx cxi zcxi"),
    DS("nds", "Nintendo DS", "DS", 18, "SeedlessDS", "nds zip"),
    ADVANCE("gba", "Game Boy Advance", "GBA", 5, "mgba", "gba zip"),
    COLOR("gbc", "Game Boy Color", "GBC", 6, "gambatte", "gbc zip"),
    GAME_BOY("gb", "Game Boy", "GB", 4, "gambatte", "gb zip"),
    N64("n64", "Nintendo 64", "N64", 2, "Joey64", "n64 z64 v64 zip"),
    SNES("snes", "Super Nintendo Entertainment System", "SNES", 3, "snes9x", "smc sfc zip"),
    NES("nes", "Nintendo Entertainment System", "NES", 7, "nestopia", "nes zip");
    final String folder, title, label, player;
    final int consoleId;
    private final Set<String> extensions;

    Platform(
            String folder,
            String title,
            String label,
            int consoleId,
            String player,
            String formats) {
        this.folder = folder;
        this.title = title;
        this.label = label;

        this.consoleId = consoleId;
        this.player = player;
        extensions = Set.of(formats.split(" "));
    }

    boolean playable(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0
                && !name.startsWith(".")
                && extensions.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    String playerName() {
        return switch (player) {
            case "mgba" -> "RetroArch  ·  mGBA";
            case "gambatte" -> "RetroArch  ·  Gambatte";
            case "snes9x" -> "RetroArch  ·  Snes9x";
            case "nestopia" -> "RetroArch  ·  Nestopia";
            default -> player;
        };
    }
}
