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

        println("Players argument expansion, shortcut BOM and SAF volume checks passed")
    }
}
