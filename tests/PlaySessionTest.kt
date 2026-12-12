package town.aly.kirakira

import town.aly.kirakira.PlaySession.Destination.*

object PlaySessionTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val game = "com.joeysretro.joey64"
        for (system in Fixtures.values()) {
            val single = system !== Fixtures.DS && system !== Fixtures.THREE_DS
            check(PlaySession.supported(system, game) == single) { system }
        }
        // The grid and the tray must both respect apps that take over the two displays.
        for (dual in
            listOf(
                "com.pokedaisy.app",
                "com.seedlessds.app",
                "io.github.rfandango.azahar",
                "org.azahar_emu.azahar",
                "org.citra.citra_emu",
                "me.magnum.melonds",
                "me.magnum.melondualds",
                "com.dsemu.drastic",
                "rip.moth.cocoonshell",
                "com.retroidpocket.dualscreen.assistant",
            )) {
            check(!PlaySession.supported(null, dual)) { dual }
            check(PlaySession.shortcut(game, dual, false) === LIBRARY) { dual }
        }
        val app = "com.android.chrome"
        check(PlaySession.supported(null, app))
        check(PlaySession.shortcut(game, app, false) === LOWER)
        check(PlaySession.shortcut(game, app, true) === LIBRARY)
        check(PlaySession.shortcut(game, game, false) === ALREADY_RUNNING)
        check(PlaySession.shortcut(game, null, false) === LIBRARY)
        check((PlaySession.elapsed(-1000L) == "0:00"))
        check((PlaySession.elapsed(0L) == "0:00"))
        check((PlaySession.elapsed(59_999.toLong()) == "0:59"))
        check((PlaySession.elapsed(60_000.toLong()) == "1:00"))
        check((PlaySession.elapsed(3_599_999.toLong()) == "59:59"))
        check((PlaySession.elapsed(3_600_000.toLong()) == "1:00:00"))
        check((PlaySession.elapsed(86_400_000.toLong()) == "24:00:00"))
        println("Companion launch policy, shortcut destinations and session timer passed")
    }
}
