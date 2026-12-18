package town.aly.kirakira

import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

object ActivityLogTest {
    @JvmStatic
    fun main(args: Array<String>) {
        verifyHomeTrackedSessions()
        verifyCompanionSessionsNoDoubleCounting()
        verifyTrackerGuardsAndRecovery()
        verifySessionLogBoundsAndCorruptJson()
        verifySummaryAggregation()
        verifySessionTimeFormatting()
        verifyMostPlayedSorting()
        verifyBackupKeyPreservation()
        verifyMenuNavigationWithActivityLog()
        println("Activity log, universal playtime tracking, bounds, formatting and Most Played sorting passed")
    }

    private fun verifyHomeTrackedSessions() {
        val prefs = Preferences.create()
        val tracker = SessionTracker()
        val dsGame = Entry(Fixtures.DS, File("chrono.nds"), mapOf("name" to "Chrono Trigger"))
        val app = Entry.app("com.example.reader", "com.example.reader.Main", "Reader")
        val index = mapOf(dsGame.key to dsGame, app.key to app)

        // Dual-screen DS game (no Companion): begin -> pause -> Home.onStart finishes once.
        val wall0 = 1_700_000_000_000L
        tracker.begin(dsGame, uptimeMs = 10_000L, wallMs = wall0, companionManaged = false)
        // Before pause, requirePaused=true (onResume before pause) must not finalize.
        check(
            tracker.finish(
                prefs = prefs,
                nowUptimeMs = 70_000L,
                nowWallMs = wall0 + 60_000L,
                requirePaused = true,
                entryResolver = index::get,
            ) == null
        )
        tracker.markHomePaused()
        val recorded =
            tracker.finish(
                prefs = prefs,
                nowUptimeMs = 1_510_000L,
                nowWallMs = wall0 + 1_500_000L,
                requirePaused = true,
                entryResolver = index::get,
            )
        check(recorded != null)
        check(recorded.key == dsGame.key)
        check(recorded.title == "Chrono Trigger")
        check(recorded.system == Fixtures.DS.title)
        check(recorded.startedAt == wall0)
        check(recorded.durationMs == 1_500_000L)
        check(PlaySession.playtime(dsGame, prefs) == 1_500_000L)
        check(PlaySession.playCount(dsGame, prefs) == 1)
        check(dsGame.playtime == 1_500_000L)
        check(dsGame.playCount == 1)

        // Second finish (e.g. Home.onResume after Home.onStart) must be a no-op.
        check(
            tracker.finish(
                prefs = prefs,
                nowUptimeMs = 1_600_000L,
                nowWallMs = wall0 + 1_590_000L,
                requirePaused = false,
                entryResolver = index::get,
            ) == null
        )
        check(PlaySession.playtime(dsGame, prefs) == 1_500_000L)
        check(PlaySession.playCount(dsGame, prefs) == 1)

        // Android app without Companion also records playtime and session with system = "App".
        tracker.begin(app, uptimeMs = 2_000_000L, wallMs = wall0 + 2_000_000L, companionManaged = false)
        tracker.markHomePaused()
        val appSession =
            tracker.finish(
                prefs = prefs,
                nowUptimeMs = 2_120_000L,
                nowWallMs = wall0 + 2_120_000L,
                requirePaused = false,
                entryResolver = index::get,
            )
        check(appSession != null && appSession.system == "App" && appSession.durationMs == 120_000L)
        check(PlaySession.playtime(app, prefs) == 120_000L)
        check(PlaySession.playCount(app, prefs) == 1)
        check(app.playtime == 120_000L && app.playCount == 1)
    }

    private fun verifyCompanionSessionsNoDoubleCounting() {
        val prefs = Preferences.create()
        val tracker = SessionTracker()
        val gba = Entry(Fixtures.ADVANCE, File("aria.gba"), mapOf("name" to "Aria of Sorrow"))
        val index = mapOf(gba.key to gba)
        val wall0 = 1_700_000_000_000L

        val sid = tracker.begin(gba, uptimeMs = 100_000L, wallMs = wall0, companionManaged = true)
        tracker.markHomePaused()

        // Companion.onStop while user opens a shortcut on the lower screen after 5 minutes:
        // flushes cumulative playtime without recording a session or play count.
        val flushed = tracker.flush(sid, prefs, nowUptimeMs = 400_000L, nowWallMs = wall0 + 300_000L, entry = gba)
        check(flushed == 300_000L)
        check(PlaySession.playtime(gba, prefs) == 300_000L)
        check(PlaySession.playCount(gba, prefs) == 0)
        check(ActivityLog.readSessions(prefs).isEmpty())

        // Companion.close() on Home.onStart after 12 minutes total:
        // adds ONLY the remaining 7 minutes and writes ONE session of 12 minutes.
        val finished =
            tracker.finish(
                id = sid,
                prefs = prefs,
                nowUptimeMs = 820_000L,
                nowWallMs = wall0 + 720_000L,
                requirePaused = false,
                entryResolver = index::get,
            )
        check(finished != null && finished.durationMs == 720_000L)
        check(PlaySession.playtime(gba, prefs) == 720_000L)
        check(PlaySession.playCount(gba, prefs) == 1)
        check(gba.playtime == 720_000L && gba.playCount == 1)
        check(ActivityLog.readSessions(prefs).size == 1)

        // Subsequent Companion.onStop, Companion.onDestroy, Home.onStart, Home.onResume must NOT double-count.
        check(tracker.flush(sid, prefs, nowUptimeMs = 830_000L, nowWallMs = wall0 + 730_000L, entry = gba) == 0L)
        check(tracker.finish(id = sid, prefs = prefs, nowUptimeMs = 840_000L, nowWallMs = wall0 + 740_000L) == null)
        check(tracker.finish(id = null, prefs = prefs, nowUptimeMs = 850_000L, nowWallMs = wall0 + 750_000L) == null)
        check(PlaySession.playtime(gba, prefs) == 720_000L)
        check(PlaySession.playCount(gba, prefs) == 1)
        check(ActivityLog.readSessions(prefs).size == 1)

        // A stale Companion session ID cannot finish a newer session.
        val sid2 = tracker.begin(gba, uptimeMs = 900_000L, wallMs = wall0 + 800_000L, companionManaged = true)
        check(tracker.finish(id = sid, prefs = prefs, nowUptimeMs = 960_000L, nowWallMs = wall0 + 860_000L) == null)
        check(tracker.active?.id == sid2)
        val finished2 = tracker.finish(id = sid2, prefs = prefs, nowUptimeMs = 960_000L, nowWallMs = wall0 + 860_000L)
        check(finished2 != null && finished2.durationMs == 60_000L)
        check(PlaySession.playtime(gba, prefs) == 780_000L)
        check(PlaySession.playCount(gba, prefs) == 2)
    }

    private fun verifyTrackerGuardsAndRecovery() {
        val prefs = Preferences.create()
        val tracker = SessionTracker()
        val game = Entry(Fixtures.SNES, File("metroid.sfc"), mapOf("name" to "Super Metroid"))
        val wall0 = 1_700_000_000_000L

        // Sub-5-second accidental launches are excluded from session history, play count, and playtime.
        for (shortDelta in listOf(0L, 1_000L, 4_999L)) {
            val id = tracker.begin(game, uptimeMs = 50_000L, wallMs = wall0, companionManaged = false)
            check(tracker.flush(id, prefs, 50_000L + shortDelta, wall0 + shortDelta) == 0L)
            check(tracker.finish(prefs = prefs, nowUptimeMs = 50_000L + shortDelta, nowWallMs = wall0 + shortDelta) == null)
        }
        check(PlaySession.playtime(game, prefs) == 0L)
        check(PlaySession.playCount(game, prefs) == 0)
        check(ActivityLog.readSessions(prefs).isEmpty())

        // Negative delta (device rebooted) is rejected.
        tracker.begin(game, uptimeMs = 500_000L, wallMs = wall0, companionManaged = false)
        check(tracker.finish(prefs = prefs, nowUptimeMs = 20_000L, nowWallMs = wall0 + 60_000L) == null)

        // Absurd >24h awake delta is rejected.
        tracker.begin(game, uptimeMs = 1_000L, wallMs = wall0, companionManaged = false)
        check(
            tracker.finish(
                prefs = prefs,
                nowUptimeMs = 1_000L + ActivityLog.MAX_SESSION_MS + 1L,
                nowWallMs = wall0 + ActivityLog.MAX_SESSION_MS + 1L,
            ) == null
        )

        // Stale >7d wall-clock delta is rejected.
        tracker.begin(game, uptimeMs = 1_000L, wallMs = wall0, companionManaged = false)
        check(
            tracker.finish(
                prefs = prefs,
                nowUptimeMs = 61_000L,
                nowWallMs = wall0 + ActivityLog.MAX_STALE_WALL_MS + 1L,
            ) == null
        )

        // Launch failure cancel() prevents recording.
        tracker.begin(game, uptimeMs = 1_000L, wallMs = wall0, companionManaged = false)
        tracker.cancel()
        check(tracker.finish(prefs = prefs, nowUptimeMs = 61_000L, nowWallMs = wall0 + 60_000L) == null)
        check(PlaySession.playtime(game, prefs) == 0L)

        // Exact MIN_SESSION_MS (5_000ms) IS recorded, even if wall clock jumped backward (NTP).
        tracker.begin(game, uptimeMs = 10_000L, wallMs = wall0, companionManaged = false)
        val exact =
            tracker.finish(
                prefs = prefs,
                nowUptimeMs = 10_000L + ActivityLog.MIN_SESSION_MS,
                nowWallMs = wall0 - 30_000L,
            )
        check(exact != null && exact.durationMs == ActivityLog.MIN_SESSION_MS)
        check(PlaySession.playtime(game, prefs) == ActivityLog.MIN_SESSION_MS)
        check(PlaySession.playCount(game, prefs) == 1)

        // Process recreation restore() records a Home-tracked session cleanly.
        val restoredTracker = SessionTracker()
        restoredTracker.restore(
            key = game.key,
            title = game.title,
            system = Fixtures.SNES.title,
            startedUptimeMs = 100_000L,
            startedWallMs = wall0 + 100_000L,
            prefs = prefs,
        )
        val restoredSession =
            restoredTracker.finish(
                prefs = prefs,
                nowUptimeMs = 400_000L,
                nowWallMs = wall0 + 400_000L,
                requirePaused = true,
            )
        check(restoredSession != null && restoredSession.durationMs == 300_000L)
        check(PlaySession.playtime(game, prefs) == 305_000L)
        check(PlaySession.playCount(game, prefs) == 2)

        // Recovery after a Companion flush that occurred AFTER onSaveInstanceState (stale flushedMs=0):
        // A 6-minute session with a 5-minute flush must total 6 minutes (360_000ms), NOT 11 minutes.
        val flushPrefs = Preferences.create()
        val liveTracker = SessionTracker()
        val startUp = 500_000L
        val startWall = wall0 + 500_000L
        val compSid = liveTracker.begin(game, uptimeMs = startUp, wallMs = startWall, companionManaged = true)
        // Simulate onSaveInstanceState capturing flushedMs = 0 before Companion flushes at +5m.
        val savedFlushedMs = liveTracker.active!!.flushedMs
        check(savedFlushedMs == 0L)
        val flushedDelta =
            liveTracker.flush(compSid, flushPrefs, nowUptimeMs = startUp + 300_000L, nowWallMs = startWall + 300_000L)
        check(flushedDelta == 300_000L)
        check(PlaySession.playtime(game, flushPrefs) == 300_000L)
        // Detaching for recreation cancels the old tracker so later onStop/onDestroy callbacks cannot flush again.
        liveTracker.cancel()
        check(
            liveTracker.flush(
                compSid,
                flushPrefs,
                nowUptimeMs = startUp + 300_300L,
                nowWallMs = startWall + 300_300L,
            ) == 0L
        )
        // Simulate process death & Home recreation restoring with stale savedFlushedMs = 0.
        val recoveredTracker = SessionTracker()
        recoveredTracker.restore(
            key = game.key,
            title = game.title,
            system = Fixtures.SNES.title,
            startedUptimeMs = startUp,
            startedWallMs = startWall,
            flushedMs = savedFlushedMs,
            prefs = flushPrefs,
        )
        val recoveredSession =
            recoveredTracker.finish(
                prefs = flushPrefs,
                nowUptimeMs = startUp + 360_000L,
                nowWallMs = startWall + 360_000L,
                requirePaused = true,
            )
        check(recoveredSession != null && recoveredSession.durationMs == 360_000L)
        check(PlaySession.playtime(game, flushPrefs) == 360_000L) {
            "Expected 360_000ms after flush+recovery, got ${PlaySession.playtime(game, flushPrefs)}"
        }
        check(PlaySession.playCount(game, flushPrefs) == 1)
        check(flushPrefs.getString(ActivityLog.FLUSHED_KEY, null) == null)
    }

    private fun verifySessionLogBoundsAndCorruptJson() {
        val prefs = Preferences.create()

        // Corrupt JSON payloads fail safely without crashing.
        for (corrupt in listOf("", "   ", "not-json", "{\"a\":1}", "[1,2,3]")) {
            prefs.edit().putString(ActivityLog.LOG_KEY, corrupt).apply()
            check(ActivityLog.readSessions(prefs).isEmpty()) { "Corrupt input '$corrupt' should parse empty" }
        }

        // Mixed valid and malformed entries keep valid ones and drop invalid ones.
        val mixed =
            "[" +
                "{\"key\":\"gba/good.gba\",\"title\":\"Good Game\",\"system\":\"GBA\",\"startedAt\":1000,\"durationMs\":60000}," +
                "\"broken\"," +
                "{\"key\":\"\",\"title\":\"Blank Key\",\"system\":\"GBA\",\"startedAt\":1000,\"durationMs\":60000}," +
                "{\"key\":\"gba/zero.gba\",\"title\":\"Zero\",\"system\":\"GBA\",\"startedAt\":1000,\"durationMs\":0}," +
                "{\"key\":\"gba/neg.gba\",\"title\":\"Neg\",\"system\":\"GBA\",\"startedAt\":-5,\"durationMs\":60000}," +
                "{\"key\":\"snes/untitled.sfc\",\"startedAt\":2000,\"durationMs\":90000}" +
                "]"
        prefs.edit().putString(ActivityLog.LOG_KEY, mixed).apply()
        val parsed = ActivityLog.readSessions(prefs)
        check(parsed.size == 2) { "Expected 2 valid entries, got ${parsed.size}" }
        check(parsed[0].key == "gba/good.gba" && parsed[0].title == "Good Game")
        check(parsed[1].key == "snes/untitled.sfc" && parsed[1].title == "untitled")

        // Bounded at MAX_SESSIONS (500): recording 520 keeps newest 500 while plays/<key> tracks all 520.
        val boundPrefs = Preferences.create()
        val total = ActivityLog.MAX_SESSIONS + 20
        for (i in 1..total) {
            val ok =
                ActivityLog.recordSession(
                    boundPrefs,
                    ActivityLog.Session(
                        key = "gba/game.gba",
                        title = "Game",
                        system = "Game Boy Advance",
                        startedAt = i * 1000L,
                        durationMs = 60_000L,
                    ),
                )
            check(ok)
        }
        val stored = ActivityLog.readSessions(boundPrefs)
        check(stored.size == ActivityLog.MAX_SESSIONS) { "Expected ${ActivityLog.MAX_SESSIONS}, got ${stored.size}" }
        check(stored.first().startedAt == total * 1000L) { "Newest session must be first" }
        check(stored.last().startedAt == 21 * 1000L) { "Oldest 20 sessions must be evicted" }
        check(PlaySession.playCount("gba/game.gba", boundPrefs) == total)

        // Sub-5-second session rejected by ActivityLog.recordSession directly too.
        check(
            !ActivityLog.recordSession(
                boundPrefs,
                ActivityLog.Session("gba/game.gba", "Game", "GBA", 999_000L, 4_999L),
            )
        )
        check(PlaySession.playCount("gba/game.gba", boundPrefs) == total)
    }

    private fun verifySummaryAggregation() {
        val empty = ActivityLog.summarize(Preferences.create())
        check(empty.totalPlaytimeMs == 0L && empty.gamesPlayed == 0 && empty.totalSessions == 0)
        check(empty.mostPlayed.isEmpty() && empty.recentSessions.isEmpty())

        val prefs = Preferences.create()
        val live = Entry(Fixtures.ADVANCE, File("aria.gba"), mapOf("name" to "Castlevania: Aria"))
        val removedKey = "snes/Removed Game.sfc"
        val legacyKey = "gbc/Legacy Quest.gbc"

        // Live game: 2 sessions totaling 90m
        PlaySession.recordPlaytime(live, prefs, 5_400_000L)
        ActivityLog.recordSession(
            prefs,
            ActivityLog.Session(live.key, "Old Title", "GBA", 1_000L, 1_800_000L),
        )
        ActivityLog.recordSession(
            prefs,
            ActivityLog.Session(live.key, "Old Title", "GBA", 2_000L, 3_600_000L),
        )

        // Removed/unmounted ROM: 1 session of 120m (not in library index)
        PlaySession.recordPlaytime(removedKey, prefs, 7_200_000L)
        ActivityLog.recordSession(
            prefs,
            ActivityLog.Session(removedKey, "Chrono Trigger", "Super Nintendo", 3_000L, 7_200_000L),
        )

        // Legacy playtime recorded before Feature 2 (no plays/ count, no session log entry)
        PlaySession.recordPlaytime(legacyKey, prefs, 600_000L)

        val summary = ActivityLog.summarize(prefs, mapOf(live.key to live))
        check(summary.totalPlaytimeMs == 13_200_000L)
        check(summary.gamesPlayed == 3)
        check(summary.totalSessions == 3)
        check(summary.mostPlayed.map { it.key } == listOf(removedKey, live.key, legacyKey))
        // Live library title overrides stale session title.
        check(summary.mostPlayed[1].title == "Castlevania: Aria")
        check(summary.mostPlayed[1].system == Fixtures.ADVANCE.title)
        check(summary.mostPlayed[1].playCount == 2)
        // Removed ROM keeps its recorded session title & system.
        check(summary.mostPlayed[0].title == "Chrono Trigger")
        check(summary.mostPlayed[0].system == "Super Nintendo")
        // Legacy key derives readable fallback title.
        check(summary.mostPlayed[2].title == "Legacy Quest")
        check(summary.mostPlayed[2].playCount == 0)
        // Recent sessions are newest-first.
        check(summary.recentSessions.map { it.key } == listOf(removedKey, live.key, live.key))
    }

    private fun verifySessionTimeFormatting() {
        val utc = TimeZone.getTimeZone("UTC")
        fun epoch(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
            Calendar.getInstance(utc, Locale.US).apply {
                clear()
                set(year, month - 1, day, hour, minute, 0)
            }.timeInMillis

        val now = epoch(2026, 6, 15, 19, 30)
        check(ActivityLog.formatSessionTime(0L, now, utc, Locale.US) == "")
        check(ActivityLog.formatSessionTime(-10L, now, utc, Locale.US) == "")
        check(ActivityLog.formatSessionTime(epoch(2026, 6, 15, 14, 5), now, utc, Locale.US) == "Today, 2:05 PM")
        check(ActivityLog.formatSessionTime(epoch(2026, 6, 14, 9, 45), now, utc, Locale.US) == "Yesterday, 9:45 AM")
        check(ActivityLog.formatSessionTime(epoch(2026, 3, 2, 21, 0), now, utc, Locale.US) == "Mar 2, 9:00 PM")
        check(ActivityLog.formatSessionTime(epoch(2025, 12, 31, 23, 59), now, utc, Locale.US) == "Dec 31, 2025")

        // Cross-year boundary: Dec 31 is "Yesterday" on Jan 1.
        val jan1 = epoch(2026, 1, 1, 10, 0)
        check(ActivityLog.formatSessionTime(epoch(2025, 12, 31, 22, 15), jan1, utc, Locale.US) == "Yesterday, 10:15 PM")
    }

    private fun verifyMostPlayedSorting() {
        val prefs = Preferences.create()
        val a = Entry(Fixtures.ADVANCE, File("Alpha.gba"), emptyMap())
        val b = Entry(Fixtures.ADVANCE, File("Beta.gba"), emptyMap())
        val c = Entry(Fixtures.ADVANCE, File("Gamma.gba"), emptyMap())
        val pinned = Entry(Fixtures.ADVANCE, File("Pinned.gba"), emptyMap())
        val app = Entry.app("test.app", "test.app.Main", "App")

        PlaySession.recordPlaytime(a, prefs, 120_000L)
        PlaySession.recordPlaytime(b, prefs, 600_000L)
        PlaySession.recordPlaytime(c, prefs, 600_000L)
        PlaySession.recordPlaytime(app, prefs, 900_000L)
        // Give Gamma more sessions than Beta to test tie-breaking.
        ActivityLog.recordSession(prefs, ActivityLog.Session(b.key, b.title, "GBA", 10L, 600_000L))
        ActivityLog.recordSession(prefs, ActivityLog.Session(c.key, c.title, "GBA", 10L, 300_000L))
        ActivityLog.recordSession(prefs, ActivityLog.Session(c.key, c.title, "GBA", 20L, 300_000L))
        ActivityLog.recordSession(prefs, ActivityLog.Session(app.key, app.title, "App", 30L, 900_000L))

        for (entry in listOf(a, b, c, pinned, app)) {
            Library.readPreferences(entry, prefs)
        }
        check(app.playtime == 900_000L && app.playCount == 1)
        check(c.playtime == 600_000L && c.playCount == 2)
        check(b.playtime == 600_000L && b.playCount == 1)

        val library = Library()
        library.games.addAll(listOf(a, b, c, pinned))
        library.systems.add(Entry(Fixtures.ADVANCE.folder, Fixtures.ADVANCE.title, Fixtures.ADVANCE))
        library.apps.add(app)
        a.favorite = true
        b.favorite = true
        app.favorite = true

        val browser = Browser()
        browser.shelf.add(Fixtures.ADVANCE.folder, pinned.key)
        browser.rebuild(library)

        browser.sortOrder = Browser.SortOrder.PLAYTIME
        // ALL: Gamma (600s, 2 plays), Beta (600s, 1 play), Alpha (120s), Pinned (0s)
        browser.open(Browser.ALL)
        check(browser.items == listOf(c, b, a, pinned)) {
            "ALL playtime sort wrong: ${browser.items.map { it.title }}"
        }

        // System folder: pinned stays first, remaining games sorted by playtime DESC.
        browser.open(Fixtures.ADVANCE.folder)
        check(browser.items == listOf(pinned, c, b, a)) {
            "Folder playtime sort wrong: ${browser.items.map { it.title }}"
        }

        // FAVORITES includes apps sorted by playtime too.
        browser.open(Browser.FAVORITES)
        check(browser.items == listOf(app, b, a)) {
            "FAVORITES playtime sort wrong: ${browser.items.map { it.title }}"
        }

        // SortOrder cycle order: TITLE -> RECENT -> PLAYTIME -> TITLE.
        check(Browser.SortOrder.entries == listOf(Browser.SortOrder.TITLE, Browser.SortOrder.RECENT, Browser.SortOrder.PLAYTIME))
        check(Browser.SortOrder.PLAYTIME.label == "Most played")
    }

    private fun verifyBackupKeyPreservation() {
        // Activity log, playtime, play counts, and game keys containing words like "secret" or "token" MUST be kept.
        val included =
            listOf(
                ActivityLog.LOG_KEY,
                "playtime/gba/aria.gba",
                "plays/gba/aria.gba",
                "playtime/snes/Secret of Mana.sfc",
                "plays/snes/Secret of Mana.sfc",
                "play/snes/Secret of Mana.sfc",
                "star/rom:snes/Secret of Mana.sfc",
                "dualMode/nds/Token Quest.nds",
                "hideLogo/psx/Password Game.chd",
                "sortOrder",
            )
        for (key in included) {
            check(!Home.isExcludedBackupPref(key)) { "Backup unexpectedly excluded key: $key" }
        }

        // Credentials, transient state, and shelf keys remain excluded.
        val excluded =
            listOf(
                ActivityLog.FLUSHED_KEY,
                "shelf.v1",
                "shelf.v1.backup",
                "ra_apikey",
                "ra.username",
                "accountName",
                "authToken",
                "userSecret",
                "password",
                "key",
                "iv",
            )
        for (key in excluded) {
            check(Home.isExcludedBackupPref(key)) { "Backup failed to exclude sensitive key: $key" }
        }
    }

    private fun verifyMenuNavigationWithActivityLog() {
        // Page.MENU now has 7 tiles (including Activity log at index 5) + 1 Settings dock (index 7).
        val layouts =
            listOf(
                TileLayout.forPanel(wide = false, dense = false, overview = true),
                TileLayout.forPanel(wide = true, dense = false, overview = true),
                TileLayout.forPanel(wide = false, dense = true, overview = true),
                TileLayout.forPanel(wide = true, dense = true, overview = true),
            )
        for (layout in layouts) {
            val nav = PageNavigation()
            nav.push(Page.MENU, 2)
            // Pressing Up from row 0 reaches the Menu dock (Quick controls = 7, Settings = 8).
            nav.move(0, -1, 9, layout)
            check(nav.index in 7..8) { "Expected dock index 7 or 8, got ${nav.index}" }
            // Pressing Down from dock wraps back to row 0.
            nav.move(0, 1, 9, layout)
            check(nav.index in 0..6) { "Expected tile index after leaving dock, got ${nav.index}" }
            // Focusing Activity log (index 5) and stepping right stays on the same row.
            nav.focus(5)
            nav.move(1, 0, 9, layout)
            val expected = if (layout.columns == 6) 0 else 6
            check(nav.index == expected) {
                "Expected horizontal neighbor $expected for ${layout.columns} cols, got ${nav.index}"
            }
        }
    }
}
