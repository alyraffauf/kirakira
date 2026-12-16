package town.aly.kirakira

import java.io.File
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

/**
 * Model-based property tests for universal playtime tracking (SessionTracker), bounded ActivityLog
 * persistence, flush-and-recover watermark reconciliation, and Most Played sorting invariants.
 */
object ActivityProperties {
    private enum class Op {
        BEGIN_HOME,
        BEGIN_COMPANION,
        PAUSE_HOME,
        ADVANCE_NORMAL,
        ADVANCE_SHORT,
        ADVANCE_REBOOT,
        ADVANCE_OVER_24H,
        ADVANCE_STALE_WALL,
        ADVANCE_NTP_BACKWARD,
        FLUSH_COMPANION,
        RECREATE_STALE_SAVE,
        FINISH_COMPANION,
        FINISH_HOME,
        CANCEL,
        CHECK_BROWSER_SORT,
    }

    private data class Step(val op: Op, val gameIdx: Int, val seconds: Int)

    private data class ModelActive(
        val id: Long,
        val key: String,
        val title: String,
        val system: String,
        val startedUptime: Long,
        val startedWall: Long,
        val companionManaged: Boolean,
        var paused: Boolean,
        var flushedMs: Long,
    )

    private data class PersistedWatermark(
        val key: String,
        val uptime: Long,
        val wall: Long,
        val flushedMs: Long,
    )

    fun run(seed: Long, cases: Int) {
        val op =
            arbitrary()
                .pick(
                    listOf(
                        Op.BEGIN_HOME,
                        Op.BEGIN_HOME,
                        Op.BEGIN_COMPANION,
                        Op.BEGIN_COMPANION,
                        Op.PAUSE_HOME,
                        Op.PAUSE_HOME,
                        Op.ADVANCE_NORMAL,
                        Op.ADVANCE_NORMAL,
                        Op.ADVANCE_NORMAL,
                        Op.ADVANCE_SHORT,
                        Op.ADVANCE_REBOOT,
                        Op.ADVANCE_OVER_24H,
                        Op.ADVANCE_STALE_WALL,
                        Op.ADVANCE_NTP_BACKWARD,
                        Op.FLUSH_COMPANION,
                        Op.FLUSH_COMPANION,
                        Op.RECREATE_STALE_SAVE,
                        Op.FINISH_COMPANION,
                        Op.FINISH_COMPANION,
                        Op.FINISH_HOME,
                        Op.FINISH_HOME,
                        Op.CANCEL,
                        Op.CHECK_BROWSER_SORT,
                    )
                )
        val step =
            op.zip(integers().between(0, 4), integers().between(1, 1800)) { a, b, c ->
                Step(a, b, c)
            }
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(lists().of(step).ofSizeBetween(1, 70))
            .checkAssert(::replay)
    }

    private fun replay(trace: List<Step>) {
        val prefs = Preferences.create()
        var tracker = SessionTracker()
        val entries =
            listOf(
                Entry(Fixtures.ADVANCE, File("Aria.gba"), mapOf("name" to "Aria")),
                Entry(Fixtures.SNES, File("Chrono.sfc"), mapOf("name" to "Chrono")),
                Entry(Fixtures.SNES, File("Secret of Mana.sfc"), mapOf("name" to "Secret")),
                Entry.app("com.demo.one", "com.demo.one.Main", "Demo App"),
                Entry(Fixtures.ADVANCE, File("Metroid.gba"), mapOf("name" to "Metroid")),
            )
        val index = entries.associateBy { it.key }

        // Independent reference model state
        var uptimeMs = 1_000_000L
        var wallMs = 1_700_000_000_000L
        var active: ModelActive? = null
        var persistedWatermark: PersistedWatermark? = null
        var modelNextId = 0L
        val modelPlaytime = linkedMapOf<String, Long>()
        val modelPlays = linkedMapOf<String, Int>()
        val modelSessions = ArrayList<ActivityLog.Session>()

        fun validElapsed(a: ModelActive): Long {
            val delta = uptimeMs - a.startedUptime
            if (delta < 0L || delta > ActivityLog.MAX_SESSION_MS) return -1L
            val wallDelta = wallMs - a.startedWall
            if (wallDelta > ActivityLog.MAX_STALE_WALL_MS) return -1L
            return delta
        }

        fun checkState() {
            for (e in entries) {
                val expectedPt = modelPlaytime[e.key] ?: 0L
                val actualPt = PlaySession.playtime(e, prefs)
                check(actualPt == expectedPt) {
                    "Playtime mismatch for ${e.key}: expected=$expectedPt actual=$actualPt"
                }
                val expectedPlays = modelPlays[e.key] ?: 0
                val actualPlays = PlaySession.playCount(e, prefs)
                check(actualPlays == expectedPlays) {
                    "PlayCount mismatch for ${e.key}: expected=$expectedPlays actual=$actualPlays"
                }
            }
            val stored = ActivityLog.readSessions(prefs)
            check(stored.size <= ActivityLog.MAX_SESSIONS)
            check(stored == modelSessions.take(ActivityLog.MAX_SESSIONS)) {
                "Session history mismatch: expected=${modelSessions.size} actual=${stored.size}"
            }
            val summary = ActivityLog.summarize(prefs, index)
            check(summary.totalPlaytimeMs == modelPlaytime.values.sum()) {
                "Summary totalPlaytime mismatch"
            }
            check(summary.totalSessions == modelPlays.values.sum()) {
                "Summary totalSessions mismatch"
            }
            check(summary.gamesPlayed == modelPlaytime.values.count { it > 0L }) {
                "Summary gamesPlayed mismatch"
            }
            // Most played list is strictly sorted by playtime DESC, then playCount DESC.
            for (i in 0 until summary.mostPlayed.size - 1) {
                val a = summary.mostPlayed[i]
                val b = summary.mostPlayed[i + 1]
                check(
                    a.playtimeMs > b.playtimeMs ||
                        (a.playtimeMs == b.playtimeMs && a.playCount >= b.playCount)
                ) { "Summary mostPlayed out of order: $a before $b" }
            }
        }

        for (step in trace) {
            val e = entries[step.gameIdx]
            when (step.op) {
                Op.BEGIN_HOME,
                Op.BEGIN_COMPANION -> {
                    val comp = step.op == Op.BEGIN_COMPANION
                    val sid = tracker.begin(e, uptimeMs, wallMs, companionManaged = comp)
                    active =
                        ModelActive(
                            id = sid,
                            key = e.key,
                            title = e.title,
                            system = ActivityLog.systemLabel(e),
                            startedUptime = uptimeMs,
                            startedWall = wallMs,
                            companionManaged = comp,
                            paused = false,
                            flushedMs = 0L,
                        )
                    modelNextId = sid
                }
                Op.PAUSE_HOME -> {
                    tracker.markHomePaused()
                    active?.paused = true
                }
                Op.ADVANCE_NORMAL -> {
                    val delta = (step.seconds.coerceAtLeast(5)) * 1000L
                    uptimeMs += delta
                    wallMs += delta
                }
                Op.ADVANCE_SHORT -> {
                    val delta = ((step.seconds % 4) + 1) * 1000L
                    uptimeMs += delta
                    wallMs += delta
                }
                Op.ADVANCE_REBOOT -> {
                    // Simulate reboot where uptime drops below startedUptime.
                    uptimeMs = 10_000L
                    wallMs += 60_000L
                }
                Op.ADVANCE_OVER_24H -> {
                    val delta = ActivityLog.MAX_SESSION_MS + 60_000L
                    uptimeMs += delta
                    wallMs += delta
                }
                Op.ADVANCE_STALE_WALL -> {
                    uptimeMs += 60_000L
                    wallMs += ActivityLog.MAX_STALE_WALL_MS + 60_000L
                }
                Op.ADVANCE_NTP_BACKWARD -> {
                    uptimeMs += 30_000L
                    wallMs = (wallMs - 120_000L).coerceAtLeast(1_000L)
                }
                Op.FLUSH_COMPANION -> {
                    val cur = active
                    val id = cur?.id ?: modelNextId
                    val flushed = tracker.flush(id, prefs, uptimeMs, wallMs, e)
                    if (cur != null && cur.id == id) {
                        val total = validElapsed(cur)
                        val expectedDelta =
                            if (total >= ActivityLog.MIN_SESSION_MS && total > cur.flushedMs) {
                                total - cur.flushedMs
                            } else {
                                0L
                            }
                        check(flushed == expectedDelta) {
                            "Flush delta mismatch: expected=$expectedDelta actual=$flushed"
                        }
                        if (expectedDelta > 0L) {
                            cur.flushedMs = total
                            persistedWatermark =
                                PersistedWatermark(cur.key, cur.startedUptime, cur.startedWall, total)
                            modelPlaytime[cur.key] = (modelPlaytime[cur.key] ?: 0L) + expectedDelta
                        }
                    } else {
                        check(flushed == 0L)
                    }
                }
                Op.RECREATE_STALE_SAVE -> {
                    val cur = active
                    if (cur != null) {
                        // Simulate onSaveInstanceState capturing stale flushedMs = 0 before an extra flush,
                        // detaching/canceling the old tracker, and restoring a brand-new SessionTracker.
                        val staleSavedFlushed = 0L
                        val detachDelta = tracker.flush(cur.id, prefs, uptimeMs, wallMs, e)
                        val total = validElapsed(cur)
                        val expectedDetach =
                            if (total >= ActivityLog.MIN_SESSION_MS && total > cur.flushedMs) {
                                total - cur.flushedMs
                            } else {
                                0L
                            }
                        check(detachDelta == expectedDetach)
                        if (expectedDetach > 0L) {
                            cur.flushedMs = total
                            persistedWatermark =
                                PersistedWatermark(cur.key, cur.startedUptime, cur.startedWall, total)
                            modelPlaytime[cur.key] = (modelPlaytime[cur.key] ?: 0L) + expectedDetach
                        }
                        val oldTracker = tracker
                        oldTracker.cancel()
                        // Subsequent late callback on old tracker must be a complete no-op.
                        check(oldTracker.flush(cur.id, prefs, uptimeMs + 5_000L, wallMs + 5_000L) == 0L)
                        tracker = SessionTracker()
                        tracker.restore(
                            key = cur.key,
                            title = cur.title,
                            system = cur.system,
                            startedUptimeMs = cur.startedUptime,
                            startedWallMs = cur.startedWall,
                            flushedMs = staleSavedFlushed,
                            prefs = prefs,
                        )
                        val newId = checkNotNull(tracker.active).id
                        val matchedWatermark =
                            persistedWatermark
                                ?.takeIf {
                                    it.key == cur.key &&
                                        it.uptime == cur.startedUptime &&
                                        it.wall == cur.startedWall
                                }
                                ?.flushedMs ?: 0L
                        active =
                            cur.copy(
                                id = newId,
                                companionManaged = false,
                                paused = true,
                                flushedMs = maxOf(staleSavedFlushed, matchedWatermark),
                            )
                        modelNextId = newId
                    }
                }
                Op.FINISH_COMPANION,
                Op.FINISH_HOME -> {
                    val byCompanion = step.op == Op.FINISH_COMPANION
                    val cur = active
                    val reqId = if (byCompanion) cur?.id ?: modelNextId else null
                    val reqPaused = !byCompanion
                    val recorded =
                        tracker.finish(
                            id = reqId,
                            prefs = prefs,
                            nowUptimeMs = uptimeMs,
                            nowWallMs = wallMs,
                            requirePaused = reqPaused,
                            entryResolver = index::get,
                        )
                    if (cur != null && (reqId == null || cur.id == reqId)) {
                        if (!reqPaused || cur.paused) {
                            active = null
                            val elapsed = validElapsed(cur)
                            val total =
                                when {
                                    elapsed >= ActivityLog.MIN_SESSION_MS -> maxOf(elapsed, cur.flushedMs)
                                    cur.flushedMs >= ActivityLog.MIN_SESSION_MS -> cur.flushedMs
                                    else -> 0L
                                }
                            val dup =
                                cur.startedWall > 0L &&
                                    modelSessions.take(ActivityLog.MAX_SESSIONS).any {
                                        it.key == cur.key && it.startedAt == cur.startedWall
                                    }
                            if (total < ActivityLog.MIN_SESSION_MS || dup) {
                                check(recorded == null) { "Expected null recorded session, got $recorded" }
                            } else {
                                val expected =
                                    ActivityLog.Session(
                                        cur.key,
                                        cur.title,
                                        cur.system,
                                        cur.startedWall,
                                        total,
                                    )
                                check(recorded == expected) {
                                    "Recorded session mismatch: expected=$expected actual=$recorded"
                                }
                                val rem = (total - cur.flushedMs).coerceAtLeast(0L)
                                modelPlaytime[cur.key] = (modelPlaytime[cur.key] ?: 0L) + rem
                                modelPlays[cur.key] = (modelPlays[cur.key] ?: 0) + 1
                                persistedWatermark = null
                                modelSessions.add(0, expected)
                                if (modelSessions.size > ActivityLog.MAX_SESSIONS) {
                                    modelSessions.removeAt(modelSessions.lastIndex)
                                }
                            }
                        } else {
                            check(recorded == null)
                        }
                    } else {
                        check(recorded == null)
                    }
                }
                Op.CANCEL -> {
                    tracker.cancel()
                    active = null
                }
                Op.CHECK_BROWSER_SORT -> {
                    for (entry in entries) {
                        Library.readPreferences(entry, prefs)
                    }
                    val lib = Library()
                    lib.games.addAll(entries.filter { it.rom != null })
                    lib.apps.addAll(entries.filter { it.app != null })
                    lib.systems.add(Entry(Fixtures.ADVANCE.folder, Fixtures.ADVANCE.title, Fixtures.ADVANCE))
                    lib.systems.add(Entry(Fixtures.SNES.folder, Fixtures.SNES.title, Fixtures.SNES))
                    val browser = Browser()
                    for (entry in entries) browser.shelf.add(Shelf.TRAY, entry.key)
                    browser.rebuild(lib)
                    browser.sortOrder = Browser.SortOrder.PLAYTIME
                    browser.open(Browser.ALL)
                    browser.quick = 2
                    browser.refreshCollection(browser.tab)
                    check(browser.quick == 2) { "refreshCollection lost tray focus" }
                    for (i in 0 until browser.items.size - 1) {
                        val a = browser.items[i]
                        val b = browser.items[i + 1]
                        check(
                            a.playtime > b.playtime ||
                                (a.playtime == b.playtime && a.playCount >= b.playCount)
                        ) { "Browser PLAYTIME sort violated: ${a.title} before ${b.title}" }
                    }
                }
            }
            checkState()
        }
    }
}
