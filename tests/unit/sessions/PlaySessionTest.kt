package town.aly.kirakira

import java.io.File
import town.aly.kirakira.PlaySession.Destination.*
import town.aly.kirakira.PlaySession.Mode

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
                "org.citra.citra_emu.mmj",
                "io.github.lime3ds.android",
                "io.github.mandarine3ds.mandarine",
                "info.cemu.cemu",
                "me.magnum.melonds",
                "me.magnum.melondualds",
                "com.dsemu.drastic",
                "psplay.grill.com",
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
        verifyModes()
        verifyPlaytime()
        println("Companion launch policy, shortcut destinations, modes, playtime and session timer passed")
    }

    private fun verifyModes() {
        val prefs = Preferences.create()
        val dsGame = Entry(Fixtures.DS, File("chrono.nds"), emptyMap())
        val gbaGame = Entry(Fixtures.ADVANCE, File("aria.gba"), emptyMap())
        val chrome = Entry.app("com.android.chrome", "Main", "Chrome")
        val lime = Entry.app("io.github.lime3ds.android", "Main", "Lime3DS")
        val pxplay = Entry.app("psplay.grill.com", "Main", "PXPlay")
        val cemu = Entry.app("info.cemu.cemu", "Main", "Cemu")

        // Automatic defaults.
        check(PlaySession.mode(dsGame, prefs) == Mode.AUTO)
        check(PlaySession.usesBothScreens(dsGame, prefs))
        check(PlaySession.mode(gbaGame, prefs) == Mode.AUTO)
        check(!PlaySession.usesBothScreens(gbaGame, prefs))
        check(PlaySession.mode(chrome, prefs) == Mode.AUTO)
        check(!PlaySession.usesBothScreens(chrome, prefs))
        check(PlaySession.usesBothScreens(lime, prefs))
        check(PlaySession.usesBothScreens(cemu, prefs))
        check(PlaySession.usesBothScreens(pxplay, prefs))
        PlaySession.setMode(pxplay, prefs, Mode.COMPANION)
        check(!PlaySession.usesBothScreens(pxplay, prefs))
        PlaySession.setMode(pxplay, prefs, Mode.AUTO)
        check(PlaySession.usesBothScreens(pxplay, prefs))

        // Explicit Companion override on dual-screen game and emulator.
        PlaySession.setMode(dsGame, prefs, Mode.COMPANION)
        check(PlaySession.mode(dsGame, prefs) == Mode.COMPANION)
        check(!PlaySession.usesBothScreens(dsGame, prefs))
        PlaySession.setMode(lime, prefs, Mode.COMPANION)
        check(PlaySession.mode(lime, prefs) == Mode.COMPANION)
        check(!PlaySession.usesBothScreens(lime, prefs))

        // Explicit Both override on single-screen game and app.
        PlaySession.setMode(gbaGame, prefs, Mode.BOTH)
        check(PlaySession.mode(gbaGame, prefs) == Mode.BOTH)
        check(PlaySession.usesBothScreens(gbaGame, prefs))
        check(Library.dualScreen(gbaGame, prefs))

        PlaySession.setMode(chrome, prefs, Mode.BOTH)
        check(PlaySession.mode(chrome, prefs) == Mode.BOTH)
        check(PlaySession.usesBothScreens(chrome, prefs))
        check(Library.dualScreen(chrome, prefs))

        // Resetting back to Auto restores automatic detection and clears legacy key.
        PlaySession.setMode(chrome, prefs, Mode.AUTO)
        check(PlaySession.mode(chrome, prefs) == Mode.AUTO)
        check(!PlaySession.usesBothScreens(chrome, prefs))
        check(!Library.dualScreen(chrome, prefs))

        // Legacy dual/<key> fallback.
        val legacyPrefs = Preferences.create()
        legacyPrefs.edit().putBoolean("dual/" + chrome.key, true).apply()
        check(PlaySession.mode(chrome, legacyPrefs) == Mode.BOTH)
        check(PlaySession.usesBothScreens(chrome, legacyPrefs))
        legacyPrefs.edit().putBoolean("dual/" + chrome.key, false).apply()
        check(PlaySession.mode(chrome, legacyPrefs) == Mode.AUTO)
        check(!PlaySession.usesBothScreens(chrome, legacyPrefs))

        // Legacy dual/<package>/<class> fallback.
        val oldAppPrefs = Preferences.create()
        val legacyKey = requireNotNull(chrome.app).legacyKey
        oldAppPrefs.edit().putBoolean("dual/$legacyKey", true).apply()
        check(PlaySession.mode(chrome, oldAppPrefs) == Mode.BOTH)
        check(PlaySession.usesBothScreens(chrome, oldAppPrefs))
        PlaySession.setMode(chrome, oldAppPrefs, Mode.AUTO)
        check(PlaySession.mode(chrome, oldAppPrefs) == Mode.AUTO)
        check(!oldAppPrefs.contains("dual/$legacyKey"))

        // Unrecognized stored mode falls back gracefully.
        val badPrefs = Preferences.create()
        badPrefs.edit().putString("dualMode/" + gbaGame.key, "UNKNOWN").apply()
        check(PlaySession.mode(gbaGame, badPrefs) == Mode.AUTO)
        check(!PlaySession.usesBothScreens(gbaGame, badPrefs))
    }

    private fun verifyPlaytime() {
        val prefs = Preferences.create()
        val gbaGame = Entry(Fixtures.ADVANCE, File("aria.gba"), emptyMap())
        val snesGame = Entry(Fixtures.SNES, File("chrono.sfc"), emptyMap())

        check(PlaySession.playtime(gbaGame, prefs) == 0L)
        PlaySession.recordPlaytime(gbaGame, prefs, 0L)
        PlaySession.recordPlaytime(gbaGame, prefs, -5_000L)
        check(PlaySession.playtime(gbaGame, prefs) == 0L)

        PlaySession.recordPlaytime(gbaGame, prefs, 12_000L)
        PlaySession.recordPlaytime(gbaGame, prefs, 48_000L)
        check(PlaySession.playtime(gbaGame, prefs) == 60_000L)
        check(PlaySession.playtime(snesGame, prefs) == 0L)

        PlaySession.recordPlaytime(gbaGame, prefs, 3_600_000L)
        check(PlaySession.playtime(gbaGame, prefs) == 3_660_000L)

        check(PlaySession.formatPlaytime(-100L) == "<1m")
        check(PlaySession.formatPlaytime(0L) == "<1m")
        check(PlaySession.formatPlaytime(59_999L) == "<1m")
        check(PlaySession.formatPlaytime(60_000L) == "1m")
        check(PlaySession.formatPlaytime(119_999L) == "1m")
        check(PlaySession.formatPlaytime(3_599_999L) == "59m")
        check(PlaySession.formatPlaytime(3_600_000L) == "1h")
        check(PlaySession.formatPlaytime(3_660_000L) == "1h 1m")
        check(PlaySession.formatPlaytime(7_200_000L) == "2h")
        check(PlaySession.formatPlaytime(7_320_000L) == "2h 2m")
        check(PlaySession.formatPlaytime(86_400_000L) == "24h")

        check(PlaySession.playCount(gbaGame, prefs) == 0)
        check(PlaySession.formatPlayStats(0L, 0) == "")
        check(PlaySession.formatPlayStats(8_100_000L, 0) == "Played 2h 15m")
        check(PlaySession.formatPlayStats(8_100_000L, 1) == "Played 2h 15m · 1 session")
        check(PlaySession.formatPlayStats(8_100_000L, 4) == "Played 2h 15m · 4 sessions")
        check(PlaySession.formatPlayStats(30_000L, 1) == "Played <1m · 1 session")
        check(PlaySession.formatPlayStats(0L, 3) == "3 sessions")
    }
}
