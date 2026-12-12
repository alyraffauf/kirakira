package town.aly.kirakira

import java.io.File

object ShortcutTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val catalog = Fixtures.catalog()
        val commands =
            linkedMapOf(
                "Cmod" to "%EMULATOR_CMOD% %EXTRA_shortcut_path%=%ROM%",
                "Other variant" to "%EMULATOR_OTHER% %EXTRA_shortcut_path%=%ROM%",
            )
        for (source in listOf("STEAM", "EPIC", "AMAZON", "GOG", "CUSTOM_GAME")) {
            commands[source] =
                "%EMULATOR_GAMENATIVE%\t%ACTION%=app.gamenative.LAUNCH_GAME " +
                    "%EXTRA_game_source%=$source\n  %EXTRAINTEGER_app_id%=%INJECT%=%ROM%"
        }
        val pc = Platform("custom", "Computer", "custom", "", commands, catalog)
        fun game(extension: String, choice: String = "") =
            Entry(pc, File("Example.$extension"), mapOf("altemulator" to choice))
        for ((ext, source) in
            mapOf(
                "steam" to "STEAM",
                "steamappid" to "STEAM",
                "Epic" to "EPIC",
                "amazon" to "AMAZON",
                "gog" to "GOG",
                "PCGAME" to "CUSTOM_GAME",
                "desktop" to "Cmod",
            )) {
            check(pc.playerName(game(ext)) == source)
        }
        val installed = pc.player(game("desktop")) { it.launcher == "%EMULATOR_OTHER%" }
        check(installed?.label == "Other variant")
        check(pc.playerName(game("desktop")) { it.launcher == "%EMULATOR_OTHER%" } == "Other variant")
        check(pc.player(game("steam"))?.launcher == "%EMULATOR_GAMENATIVE%")
        pc.preferred = "Cmod"
        check(pc.playerName(game("gog")) == "GOG")
        check(pc.playerName(game("desktop")) == "Cmod")
        check(pc.playerName(game("desktop", "Other variant")) == "Other variant")
        check(pc.player(game("steam", "Uninstalled")) == null)
        check(pc.player(game("steam")) { false }?.label == "STEAM")

        // Empty %EXTRA_game_source%= must not hijack extensionless files.
        val emptySource =
            Platform(
                "custom",
                "Computer",
                "custom",
                "",
                linkedMapOf(
                    "Main" to "%EMULATOR_MAIN%",
                    "Bad" to "%EMULATOR_BAD% %EXTRA_game_source%=",
                ),
                catalog,
            )
        val extensionless = Entry(emptySource, File("README"), emptyMap())
        check(emptySource.player(extensionless)?.label == "Main")
        println("Mixed PC storefronts, desktop shortcuts and player overrides passed")
    }
}
