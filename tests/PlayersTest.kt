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

        println("Players argument expansion, shortcut BOM and SAF volume checks passed")
    }
}
