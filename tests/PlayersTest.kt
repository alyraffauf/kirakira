package town.aly.kirakira

import java.io.File
import java.io.IOException

object PlayersTest {
    private fun expectIo(label: String, block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected IOException for $label")
        } catch (_: IOException) {}
    }

    @JvmStatic
    fun main(args: Array<String>) {
        // %BASENAME% containing '%' or '..' must expand cleanly while template tokens/traversal still fail.
        check(
            Players.expandValue("%BASENAME%", "pkg", "/sdcard", "Game #2 (50%)", "Emu") ==
                "Game #2 (50%)"
        )
        check(Players.expandValue("%BASENAME%", "pkg", "/sdcard", "..", "Emu") == "..")
        expectIo("unexpanded token") {
            Players.expandValue("%UNKNOWN%/%BASENAME%", "pkg", "/sdcard", "Ok", "Emu")
        }
        expectIo("template traversal") {
            Players.expandValue("%INTERNALDATA%/../secret", "pkg", "/sdcard", "Ok", "Emu")
        }

        // Malformed ES-DE command words without '=', '%...%', or non-empty extra keys must fail.
        check(Players.parseCommandWord("%EXTRA_game%=%BASENAME%", "Emu") == ("EXTRA_game" to "%BASENAME%"))
        check(Players.parseCommandWord("%EXTRA_opts%=a=b=c", "Emu") == ("EXTRA_opts" to "a=b=c"))
        expectIo("missing equals") { Players.parseCommandWord("EXTRA_foo", "Emu") }
        expectIo("missing percent delimiters") { Players.parseCommandWord("ACTION=foo", "Emu") }
        expectIo("empty parameter") { Players.parseCommandWord("%%=foo", "Emu") }
        expectIo("empty extra key") { Players.extraKey("EXTRA_", "Emu") }
        check(Players.extraKey("EXTRA_rom", "Emu") == "rom")

        // readShortcut strips UTF-8 BOM and rejects blank shortcuts.
        val dir = File(args[0], "players").apply { mkdirs() }
        val bomShortcut = File(dir, "id.steam").apply { writeText("\uFEFF12345\n") }
        check(Players.readShortcut(bomShortcut) == "12345")
        val blankBom = File(dir, "blank.steam").apply { writeText("\uFEFF   \n") }
        expectIo("blank BOM shortcut") { Players.readShortcut(blankBom) }

        // Removable storage with null UUID must throw instead of emitting "null:".
        check(Players.volumePrefix(isPrimary = true, uuid = null) == "primary:")
        check(Players.volumePrefix(isPrimary = false, uuid = "ABCD-1234") == "ABCD-1234:")
        expectIo("null removable uuid") { Players.volumePrefix(isPrimary = false, uuid = null) }

        // Quote-aware ES-DE command tokenization preserves spaces in single and double quotes.
        val cmd =
            Platform.Command(
                "Quoted",
                "%EMULATOR_EMU% %EXTRA_title%=\"Super Mario World\" %EXTRA_dir%='/sdcard/My Games/%ROMNAME%' " +
                    "\"%EXTRA_msg%=say \\\"hi\\\"\" %EXTRA_empty%=\"\"",
            )
        check(cmd.launcher == "%EMULATOR_EMU%")
        check(
            cmd.arguments ==
                listOf(
                    "%EXTRA_title%=Super Mario World",
                    "%EXTRA_dir%=/sdcard/My Games/%ROMNAME%",
                    "%EXTRA_msg%=say \"hi\"",
                    "%EXTRA_empty%=",
                )
        ) { "Unexpected quoted arguments: ${cmd.arguments}" }

        // Extended ES-DE tokens, inline %ROM%/%ROMRAW%, custom %INTERNALDATA%, and no double-expansion.
        check(
            Players.expandValue(
                "%INTERNALDATA%/%ANDROIDPACKAGE%/cores",
                "com.retroarch",
                "/sdcard",
                "Game",
                "RA",
                internalData = "/data/user/10",
            ) == "/data/user/10/com.retroarch/cores"
        )
        check(
            Players.expandValue(
                "file://%ROMRAW%",
                "pkg",
                "/sdcard",
                "Game #2 (50%)",
                "Emu",
                romPath = "/sdcard/roms/Game #2 (50%) %GAMEDIR%.gba",
                gameDir = "/sdcard/roms",
                fileName = "Game #2 (50%) %GAMEDIR%.gba",
            ) == "file:///sdcard/roms/Game #2 (50%) %GAMEDIR%.gba"
        )
        check(
            Players.expandValue(
                "%GAMEDIR%/%ROMNAME%|%GAMEDIRRAW%/%FILENAME%",
                "pkg",
                "/sdcard",
                "Game",
                "Emu",
                romPath = "/sdcard/roms/Game.gba",
                gameDir = "/sdcard/roms",
                fileName = "Game.gba",
            ) == "/sdcard/roms/Game.gba|/sdcard/roms/Game.gba"
        )

        // EXTRABOOL_, EXTRAFLOAT_, EXTRALONG_, EXTRASTRINGARRAY_, and file %DATA% detection.
        check(Players.parseBool("true", "Emu") && Players.parseBool("TRUE", "Emu") && Players.parseBool("1", "Emu"))
        check(!Players.parseBool("false", "Emu") && !Players.parseBool("FALSE", "Emu") && !Players.parseBool("0", "Emu"))
        expectIo("invalid bool") { Players.parseBool("yes", "Emu") }
        check(Players.parseFloat("1.5", "Emu") == 1.5f)
        expectIo("NaN float") { Players.parseFloat("NaN", "Emu") }
        check(Players.parseLong("9876543210", "Emu") == 9876543210L)
        expectIo("invalid long") { Players.parseLong("abc", "Emu") }
        check(Players.parseStringArray("a,b,c", "a,b,c").contentEquals(arrayOf("a", "b", "c")))
        check(Players.parseStringArray("", "").isEmpty())
        check(
            Players.parseStringArray("%ROM%", "/roms/Pokemon, Red.gba")
                .contentEquals(arrayOf("/roms/Pokemon, Red.gba"))
        )
        check(Players.fileDataPath("%ROM%", "/roms/Game #2.gba") == "/roms/Game #2.gba")
        check(Players.fileDataPath("file://%ROM%", "file:///roms/Game #2.gba") == "/roms/Game #2.gba")
        check(Players.fileDataPath("%ROMSAF%", "content://com.android.externalstorage.documents/tree/primary") == null)

        verifyEmulatorOverrides()
        verifyInstalledAndPickerOptions()
        verifyStandaloneMultiCommands()
        verifyBackupInclusion()

        println("Players argument expansion, overrides, picker options, backup inclusion and SAF checks passed")
    }

    private fun verifyEmulatorOverrides() {
        val catalog = Fixtures.catalog()
        val system =
            Platform(
                "snes",
                "Super Nintendo",
                "snes",
                ".sfc .smc",
                linkedMapOf(
                    "Snes9x" to "%EMULATOR_RETROARCH% %EXTRA_ROM%=%ROM%",
                    "bsnes" to "%EMULATOR_RETROARCH% %EXTRA_ROM%=%ROM%",
                    "Mesen-S" to "%EMULATOR_RETROARCH% %EXTRA_ROM%=%ROM%",
                    "Standalone (Standalone)" to "%EMULATOR_ALT% %DATA%=%ROMSAF%",
                ),
                catalog,
            )
        val otherSystem =
            Platform(
                "nes",
                "Nintendo Entertainment System",
                "nes",
                ".nes",
                linkedMapOf("Nestopia" to "%EMULATOR_RETROARCH% %EXTRA_ROM%=%ROM%"),
                catalog,
            )
        val gameA = Entry(system, File("Chrono Trigger.sfc"), mapOf("altemulator" to "Mesen-S"))
        val gameB = Entry(system, File("EarthBound.sfc"), emptyMap())
        val nesGame = Entry(otherSystem, File("Mario.nes"), emptyMap())
        val prefs = Preferences.create()

        // Default resolution without ES-DE preferred or KiraKira overrides.
        check(Players.resolveSystemPlayer(system, prefs)?.label == "Snes9x")
        check(Players.systemPlayerName(system, prefs) == "RetroArch  ·  Snes9x")
        check(Players.resolvePlayer(gameB, prefs)?.label == "Snes9x")
        check(Players.resolvePlayer(gameA, prefs)?.label == "Mesen-S") // ES-DE altemulator wins over default

        // ES-DE preferred wins over default, but ES-DE altemulator still wins over preferred.
        system.preferred = "bsnes"
        check(Players.resolveSystemPlayer(system, prefs)?.label == "bsnes")
        check(Players.resolvePlayer(gameB, prefs)?.label == "bsnes")
        check(Players.resolvePlayer(gameA, prefs)?.label == "Mesen-S")

        // Per-system KiraKira override wins over ES-DE altemulator and preferred, scoped to system.
        Players.setSystemOverride(system, prefs, "Standalone (Standalone)")
        check(prefs.getString(Players.systemPrefKey(system), null) == "Standalone (Standalone)")
        check(Players.systemOverride(system, prefs) == "Standalone (Standalone)")
        check(Players.resolveSystemPlayer(system, prefs)?.label == "Standalone (Standalone)")
        check(Players.systemPlayerName(system, prefs) == "Standalone")
        check(Players.resolvePlayer(gameA, prefs)?.label == "Standalone (Standalone)")
        check(Players.resolvePlayer(gameB, prefs)?.label == "Standalone (Standalone)")
        check(Players.playerName(gameA, prefs) == "Standalone")
        check(Players.resolvePlayer(nesGame, prefs)?.label == "Nestopia")

        // Per-game KiraKira override wins over per-system override, ES-DE altemulator, and preferred.
        Players.setGameOverride(gameA, prefs, "Snes9x")
        check(prefs.getString(Players.gamePrefKey(gameA), null) == "Snes9x")
        check(Players.gameOverride(gameA, prefs) == "Snes9x")
        check(Players.resolvePlayer(gameA, prefs)?.label == "Snes9x")
        check(Players.playerName(gameA, prefs) == "RetroArch  ·  Snes9x")
        // Other games on the same system continue using the per-system override.
        check(Players.resolvePlayer(gameB, prefs)?.label == "Standalone (Standalone)")

        // Clearing per-game override removes the key and restores per-system override.
        Players.setGameOverride(gameA, prefs, null)
        check(!prefs.contains(Players.gamePrefKey(gameA)))
        check(Players.gameOverride(gameA, prefs) == null)
        check(Players.resolvePlayer(gameA, prefs)?.label == "Standalone (Standalone)")

        // Clearing per-system override with blank text removes the key and restores ES-DE altemulator / preferred.
        Players.setSystemOverride(system, prefs, "   ")
        check(!prefs.contains(Players.systemPrefKey(system)))
        check(Players.systemOverride(system, prefs) == null)
        check(Players.resolveSystemPlayer(system, prefs)?.label == "bsnes")
        check(Players.resolvePlayer(gameA, prefs)?.label == "Mesen-S")
        check(Players.resolvePlayer(gameB, prefs)?.label == "bsnes")

        // Stale/missing per-game override gracefully falls back to per-system override.
        Players.setSystemOverride(system, prefs, "Standalone (Standalone)")
        Players.setGameOverride(gameA, prefs, "DeletedCore")
        check(Players.gameOverride(gameA, prefs) == null)
        check(Players.resolvePlayer(gameA, prefs)?.label == "Standalone (Standalone)")

        // Stale per-game and stale per-system overrides fall back to ES-DE altemulator -> preferred -> default.
        Players.setSystemOverride(system, prefs, "VanishedEmulator")
        check(Players.systemOverride(system, prefs) == null)
        check(Players.resolveSystemPlayer(system, prefs)?.label == "bsnes")
        check(Players.resolvePlayer(gameA, prefs)?.label == "Mesen-S")
        check(Players.resolvePlayer(gameB, prefs)?.label == "bsnes")

        system.preferred = null
        check(Players.resolveSystemPlayer(system, prefs)?.label == "Snes9x")
        check(Players.resolvePlayer(gameB, prefs)?.label == "Snes9x")

        // Empty-command system resolves safely without throwing.
        val emptySystem = Platform("empty", "Empty", "empty", ".rom", emptyMap(), catalog)
        val emptyGame = Entry(emptySystem, File("None.rom"), emptyMap())
        check(Players.resolveSystemPlayer(emptySystem, prefs) == null)
        check(Players.systemPlayerName(emptySystem, prefs) == "No emulator configured")
        check(Players.resolvePlayer(emptyGame, prefs) == null)
        check(Players.playerName(emptyGame, prefs) == "No emulator configured")
    }

    private fun verifyInstalledAndPickerOptions() {
        val catalog = Fixtures.catalog()
        val ds =
            Platform(
                "nds",
                "Nintendo DS",
                "nds",
                ".nds",
                linkedMapOf(
                    "SeedlessDS" to "%EMULATOR_SEEDLESSDS% %EXTRA_rom_path%=%ROM%",
                    "melonDS (Standalone)" to "%EMULATOR_MELONDS% %DATA%=%ROMSAF%",
                    "DraStic (Standalone)" to "%EMULATOR_DRASTIC% %DATA%=%ROMSAF%",
                    "melonDS DS" to "%EMULATOR_RETROARCH% %EXTRA_ROM%=%ROM%",
                ),
                catalog,
            )
        val game = Entry(ds, File("Chrono Trigger.nds"), emptyMap())
        val prefs = Preferences.create()
        val installedLabels = setOf("melonDS (Standalone)", "melonDS DS")
        val isInstalled: (Platform.Command) -> Boolean = { it.label in installedLabels }

        // Default resolution prefers the first installed command when no override or ES-DE preferred is set.
        check(Players.resolveSystemPlayer(ds, prefs, isInstalled)?.label == "melonDS (Standalone)")
        check(Players.systemPlayerName(ds, prefs, isInstalled) == "melonDS")
        check(Players.resolvePlayer(game, prefs, isInstalled)?.label == "melonDS (Standalone)")
        check(Players.playerName(game, prefs, isInstalled) == "melonDS")

        // When no emulators are installed, default gracefully falls back to the first command.
        check(Players.resolveSystemPlayer(ds, prefs) { false }?.label == "SeedlessDS")
        check(Players.resolvePlayer(game, prefs) { false }?.label == "SeedlessDS")

        // Explicit override for an uninstalled emulator is still respected so the user's choice isn't ignored.
        Players.setGameOverride(game, prefs, "DraStic (Standalone)")
        check(Players.resolvePlayer(game, prefs, isInstalled)?.label == "DraStic (Standalone)")
        check(Players.playerName(game, prefs, isInstalled) == "DraStic")

        // Game picker lists Default (System), then installed emulators in order, then not-installed emulators.
        val gameOpts = Players.gameOptions(game, prefs, isInstalled)
        check(gameOpts.map { it.commandLabel } == listOf(null, "melonDS (Standalone)", "melonDS DS", "SeedlessDS", "DraStic (Standalone)")) {
            "Unexpected game picker order: $gameOpts"
        }
        check(
            gameOpts.map { it.label } ==
                listOf(
                    "Default (System)",
                    "melonDS",
                    "RetroArch  ·  melonDS DS",
                    "SeedlessDS (not installed)",
                    "DraStic (not installed)",
                )
        ) { "Unexpected game picker labels: ${gameOpts.map { it.label }}" }
        check(gameOpts.map { it.installed } == listOf(true, true, true, false, false))
        check(gameOpts.map { it.active } == listOf(false, false, false, false, true))

        // Clearing game override moves active highlight back to Default (System).
        Players.setGameOverride(game, prefs, null)
        val defaultGameOpts = Players.gameOptions(game, prefs, isInstalled)
        check(defaultGameOpts.first().active)
        check(defaultGameOpts.drop(1).none { it.active })

        // System picker uses "Default (ES-DE / Auto)" and highlights active system override.
        val defaultSysOpts = Players.systemOptions(ds, prefs, isInstalled)
        check(defaultSysOpts.first().label == "Default (ES-DE / Auto)")
        check(defaultSysOpts.first().active)
        Players.setSystemOverride(ds, prefs, "melonDS DS")
        val customSysOpts = Players.systemOptions(ds, prefs, isInstalled)
        check(!customSysOpts.first().active)
        check(customSysOpts.single { it.active }.commandLabel == "melonDS DS")

        // Stale override reverts active highlight to Default.
        Players.setSystemOverride(ds, prefs, "MissingEmu")
        val staleSysOpts = Players.systemOptions(ds, prefs, isInstalled)
        check(staleSysOpts.first().active)
        check(staleSysOpts.drop(1).none { it.active })
    }

    private fun verifyStandaloneMultiCommands() {
        val catalog = Fixtures.catalog()
        val prefs = Preferences.create()

        // Multi-emulator standalone systems expose common choices while keeping primary defaults.
        for (id in listOf("n3ds", "nds", "gba", "gbc", "gb", "n64", "snes", "nes", "psx", "psp", "dreamcast")) {
            val system = checkNotNull(catalog.systems[id]) { "Missing standalone system $id" }
            check(system.commands.size > 1) { "Expected multiple commands for standalone $id, got ${system.commands.keys}" }
        }
        val nds = checkNotNull(catalog.systems["nds"])
        val dsGame = Entry(nds, File("SoulSilver.nds"), emptyMap())
        check(Players.playerName(dsGame, prefs) == "SeedlessDS")
        check(Players.playerName(dsGame, prefs) { it.label == "melonDS (Standalone)" } == "melonDS")
        Players.setGameOverride(dsGame, prefs, "DraStic (Standalone)")
        check(Players.playerName(dsGame, prefs) == "DraStic")

        // Single-command standalone systems still display and populate picker options cleanly.
        val ps2 = checkNotNull(catalog.systems["ps2"])
        check(ps2.commands.size == 1)
        check(Players.systemPlayerName(ps2, prefs) == "NetherSX2")
        val ps2Opts = Players.systemOptions(ps2, prefs)
        check(ps2Opts.size == 2)
        check(ps2Opts[0].label == "Default (ES-DE / Auto)" && ps2Opts[0].active)
        check(ps2Opts[1].label == "NetherSX2" && !ps2Opts[1].active)

        // Distinct Azahar RF vs Azahar package mappings (no reciprocal package cross-talk).
        val azaharRfPkgs = catalog.packages["AZAHAR-RF"].orEmpty()
        val azaharPkgs = catalog.packages["AZAHAR"].orEmpty()
        check(azaharRfPkgs.none { it in azaharPkgs }) {
            "AZAHAR-RF and AZAHAR must map to distinct packages: $azaharRfPkgs vs $azaharPkgs"
        }
        val n3ds = checkNotNull(catalog.systems["n3ds"])
        val game3ds = Entry(n3ds, File("Bravely.cci"), emptyMap())
        // Automatic selection falls back to Azahar when only Azahar is installed.
        check(
            Players.resolvePlayer(game3ds, prefs) { it.label == "Azahar (Standalone)" }?.label ==
                "Azahar (Standalone)"
        )
        val azaharOnly =
            Platform(
                "n3ds",
                "3DS",
                "n3ds",
                ".cci",
                linkedMapOf("Azahar (Standalone)" to "%EMULATOR_AZAHAR% %DATA%=%ROMSAF%"),
                catalog,
            )
        val azaharOnlyPkgs = Players.packagesForSystem(azaharOnly)
        val azaharRfOnly =
            Platform(
                "n3ds",
                "3DS",
                "n3ds",
                ".cci",
                linkedMapOf("Azahar RF" to "%EMULATOR_AZAHAR-RF% %DATA%=%ROMSAF%"),
                catalog,
            )
        val azaharRfOnlyPkgs = Players.packagesForSystem(azaharRfOnly)
        val azaharPackage = azaharPkgs.first().substringBefore('/')
        val azaharRfPackage = azaharRfPkgs.first().substringBefore('/')
        check(azaharPackage in azaharOnlyPkgs && azaharRfPackage in azaharOnlyPkgs)
        check(azaharPackage in azaharRfOnlyPkgs && azaharRfPackage in azaharRfOnlyPkgs)

        // Mixed shortcut system: system override must respect shortcut compatibility and gameOptions filters incompatible commands.
        val pc =
            Platform(
                "windows",
                "Windows",
                "windows",
                ".steam .desktop",
                linkedMapOf(
                    "GameNative Steam" to "%EMULATOR_GAMENATIVE% %EXTRA_game_source%=STEAM %EXTRA_app_id%=%INJECT%=%ROM%",
                    "Winlator" to "%EMULATOR_WINLATOR% %EXTRA_shortcut_path%=%ROM%",
                ),
                catalog,
            )
        val steamGame = Entry(pc, File("Hades.steam"), emptyMap())
        val desktopGame = Entry(pc, File("Balatro.desktop"), emptyMap())
        Players.setSystemOverride(pc, prefs, "GameNative Steam")
        check(Players.resolvePlayer(steamGame, prefs)?.label == "GameNative Steam")
        check(Players.resolvePlayer(desktopGame, prefs)?.label == "Winlator") {
            "System Steam override must not route .desktop files to Steam"
        }
        val desktopOpts = Players.gameOptions(desktopGame, prefs)
        check(desktopOpts.mapNotNull { it.commandLabel } == listOf("Winlator")) {
            "Incompatible Steam command leaked into .desktop game picker: $desktopOpts"
        }
        val steamOpts = Players.gameOptions(steamGame, prefs)
        check(steamOpts.mapNotNull { it.commandLabel } == listOf("GameNative Steam")) {
            "Incompatible Winlator command leaked into .steam game picker: $steamOpts"
        }

        // Mixed system with a generic player + Steam command (no .desktop shortcut command):
        // .desktop files must NOT accept or list Steam.
        val genericAndSteam =
            Platform(
                "windows",
                "Windows",
                "windows",
                ".steam .desktop",
                linkedMapOf(
                    "Generic Runner" to "%EMULATOR_WINLATOR% %DATA%=%ROM%",
                    "GameNative Steam" to "%EMULATOR_GAMENATIVE% %EXTRA_game_source%=STEAM %EXTRA_app_id%=%INJECT%=%ROM%",
                ),
                catalog,
            )
        val desktopInMixed = Entry(genericAndSteam, File("Balatro.desktop"), emptyMap())
        Players.setSystemOverride(genericAndSteam, prefs, "GameNative Steam")
        check(Players.resolvePlayer(desktopInMixed, prefs)?.label == "Generic Runner") {
            "Steam system override must not route .desktop when only generic + Steam commands exist"
        }
        Players.setGameOverride(desktopInMixed, prefs, "GameNative Steam")
        check(Players.resolvePlayer(desktopInMixed, prefs)?.label == "Generic Runner") {
            "Steam game override must not route .desktop files"
        }
        check(Players.gameOptions(desktopInMixed, prefs).mapNotNull { it.commandLabel } == listOf("Generic Runner")) {
            "Steam command must be filtered out of .desktop gameOptions"
        }

        // Steam listed first and/or only Steam installed must STILL never launch .desktop files.
        val steamFirst =
            Platform(
                "windows",
                "Windows",
                "windows",
                ".steam .desktop",
                linkedMapOf(
                    "GameNative Steam" to "%EMULATOR_GAMENATIVE% %EXTRA_game_source%=STEAM %EXTRA_app_id%=%INJECT%=%ROM%",
                    "Generic Runner" to "%EMULATOR_WINLATOR% %DATA%=%ROM%",
                ),
                catalog,
            )
        val desktopSteamFirst = Entry(steamFirst, File("Celeste.desktop"), emptyMap())
        check(Players.resolvePlayer(desktopSteamFirst, prefs)?.label == "Generic Runner") {
            "Steam listed first must not be chosen for .desktop automatic fallback"
        }
        check(
            Players.resolvePlayer(desktopSteamFirst, prefs) { it.label == "GameNative Steam" }?.label ==
                "Generic Runner"
        ) {
            "When only Steam is installed, fallback must still pick compatible Generic Runner over incompatible Steam"
        }
        val steamOnly =
            Platform(
                "windows",
                "Windows",
                "windows",
                ".steam .desktop",
                linkedMapOf(
                    "GameNative Steam" to "%EMULATOR_GAMENATIVE% %EXTRA_game_source%=STEAM %EXTRA_app_id%=%INJECT%=%ROM%",
                ),
                catalog,
            )
        check(Players.resolvePlayer(Entry(steamOnly, File("Celeste.desktop"), emptyMap()), prefs) == null) {
            "Incompatible Steam-only command must not launch .desktop files"
        }

        // Malformed non-string player/ prefs must not throw ClassCastException.
        prefs.edit().putBoolean(Players.systemPrefKey(nds), true).apply()
        prefs.edit().putLong(Players.gamePrefKey(dsGame), 42L).apply()
        check(Players.systemOverride(nds, prefs) == null)
        check(Players.gameOverride(dsGame, prefs) == null)
    }

    private fun verifyBackupInclusion() {
        val snes = Fixtures.SNES
        val secretGame = Entry(snes, File("Secret of Mana.sfc"), emptyMap())
        val passwordGame = Entry(snes, File("Password Token Account.sfc"), emptyMap())

        check(!Home.isExcludedBackupPref(Players.systemPrefKey(snes)))
        check(!Home.isExcludedBackupPref(Players.gamePrefKey(secretGame)))
        check(!Home.isExcludedBackupPref(Players.gamePrefKey(passwordGame)))

        // Existing sensitive and internal keys must stay excluded from backup export/import.
        for (excluded in listOf("shelf.v1", "shelf.v1.backup", "ra.token", "ra_user", "api_key", "account", "password", "secret", "key", "iv")) {
            check(Home.isExcludedBackupPref(excluded)) { "Expected $excluded to remain excluded from backup" }
        }
    }
}
