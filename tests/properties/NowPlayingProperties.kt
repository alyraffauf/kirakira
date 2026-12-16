package town.aly.kirakira

import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

/**
 * Model-based property tests for NowPlayingStore invariants across randomized launches, companion
 * tracking, stale async liveness probes, generation-gated kills, reloads, and reboots.
 */
object NowPlayingProperties {
    private enum class Op {
        LAUNCH,
        LAUNCH_FRESH,
        ADD_COMPANION,
        MARK_SUSPENDED,
        REMOVE_IF_GEN,
        QUEUE_CLOSE_ALL,
        RUN_CLOSE_ALL,
        START_PROBE,
        COMPLETE_PROBE,
        RELOAD_SAME_BOOT,
        REBOOT,
        CLEAR,
    }

    private data class Step(val op: Op, val gameIdx: Int, val pkgIdx: Int, val compIdx: Int)

    private val GAMES =
        listOf(
            "gba/Aria.gba" to "Aria",
            "snes/Chrono.sfc" to "Chrono",
            "n3ds/Bravely.3ds" to "Bravely",
            "nds/DragonQuest.nds" to "Dragon Quest",
            "psx/MetalGear.chd" to "Metal Gear",
            "gc/WindWaker.rvz" to "Wind Waker",
            "psp/Persona.iso" to "Persona",
            "app/com.android.deskclock" to "Clock",
        )

    private val EMULATORS =
        listOf(
            "com.retroarch.aarch64",
            "io.github.rfandango.azahar",
            "com.seedlessds.app",
            "com.github.stenzek.duckstation",
            "org.dolphinemu.dolphinemu",
            "org.ppsspp.ppsspp",
            "com.android.deskclock",
            NowPlaying.SELF_PACKAGE,
        )

    private val COMPANIONS =
        listOf(
            "com.android.chrome",
            "com.spotify.music",
            "com.discord",
            "org.mozilla.firefox",
            "com.retroarch.aarch64",
            NowPlaying.SELF_PACKAGE,
            "invalid pkg;rm",
        )

    fun run(seed: Long, cases: Int) {
        val step =
            arbitrary()
                .pick(Op.entries)
                .zip(
                    integers().between(0, GAMES.lastIndex),
                    integers().between(0, EMULATORS.lastIndex),
                    integers().between(0, COMPANIONS.lastIndex),
                ) { op, g, p, c ->
                    Step(op, g, p, c)
                }
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(lists().of(step).ofSizeBetween(1, 60))
            .checkAssert(::replay)
    }

    private fun replay(steps: List<Step>) {
        val prefs = Preferences.create()
        var bootCount = 1
        var store = NowPlayingStore(prefs, bootCount)
        var now = 10_000L
        var queuedClose: List<SuspendedGame>? = null
        var pendingProbe: ProbeSnapshot? = null
        var savedGenKey: String? = null
        var savedGenValue: Long = 0L

        for (step in steps) {
            now += 1500L
            val (key, title) = GAMES[step.gameIdx]
            val pkg = EMULATORS[step.pkgIdx]
            val comp = COMPANIONS[step.compIdx]
            val isRom = !key.startsWith("app/")

            when (step.op) {
                Op.LAUNCH,
                Op.LAUNCH_FRESH -> {
                    val created =
                        store.recordLaunch(
                            entryKey = key,
                            title = title,
                            systemLabel = if (isRom) "SYS" else "",
                            packageName = pkg,
                            componentName = "$pkg/.Main",
                            playerName = "Player",
                            nowWallMs = now,
                            usesCompanion = isRom,
                            isRom = isRom,
                            freshStart = step.op == Op.LAUNCH_FRESH,
                        )
                    if (created != null) {
                        savedGenKey = created.entryKey
                        savedGenValue = created.generation
                    }
                }
                Op.ADD_COMPANION -> store.recordCompanionApp(key, comp)
                Op.MARK_SUSPENDED -> store.markSuspended(key, now)
                Op.REMOVE_IF_GEN -> {
                    val targetKey = savedGenKey
                    if (targetKey != null) {
                        val before = store.findByKey(targetKey)
                        val removed = store.removeIfGeneration(targetKey, savedGenValue)
                        if (before != null && before.generation != savedGenValue) {
                            check(removed == null && store.findByKey(targetKey) == before) {
                                "Stale removeIfGeneration deleted a newer generation"
                            }
                        }
                    }
                }
                Op.QUEUE_CLOSE_ALL -> queuedClose = store.sessions()
                Op.RUN_CLOSE_ALL -> {
                    val snapshot = queuedClose ?: continue
                    queuedClose = null
                    val before = store.sessions()
                    val survivors = before.filter { live ->
                        snapshot.none { it.entryKey == live.entryKey && it.generation == live.generation }
                    }
                    val protected = survivors.flatMap { it.companionPackages + it.packageName }
                    val commands = mutableListOf<String>()
                    store.closeAll(snapshot, step.compIdx % 2 == 0, commands::add)
                    check(commands.none { it in protected || it == NowPlaying.SELF_PACKAGE })
                    check(commands.distinct() == commands)
                    check(store.sessions().containsAll(survivors))
                }
                Op.START_PROBE -> {
                    pendingProbe = store.captureProbeSnapshot()
                }
                Op.COMPLETE_PROBE -> {
                    val snap = pendingProbe ?: store.captureProbeSnapshot()
                    pendingProbe = null
                    val alive = HashSet<String>()
                    if (step.pkgIdx % 2 == 0) alive.add(pkg)
                    if (step.compIdx % 2 == 0) alive.add(comp)
                    val beforeByKey = store.sessions().associateBy { it.entryKey }
                    store.pruneDead(alive, snap.generations)
                    // Any session not in snapshot OR mutated since snapshot MUST survive untouched!
                    for ((k, prev) in beforeByKey) {
                        if (snap.generations[k] != prev.generation) {
                            check(store.findByKey(k) == prev) {
                                "Stale probe modified or deleted concurrent session $k"
                            }
                        }
                    }
                }
                Op.RELOAD_SAME_BOOT -> {
                    queuedClose = null
                    val before = store.sessions()
                    store = NowPlayingStore(prefs, bootCount)
                    check(store.sessions() == before) {
                        "Reload with same bootCount altered sessions"
                    }
                }
                Op.REBOOT -> {
                    queuedClose = null
                    bootCount++
                    pendingProbe = null
                    store = NowPlayingStore(prefs, bootCount)
                    check(store.isEmpty()) { "Reboot did not clear suspended sessions" }
                }
                Op.CLEAR -> {
                    store.clear()
                    check(store.isEmpty())
                }
            }

            assertInvariants(store)
        }
    }

    private fun assertInvariants(store: NowPlayingStore) {
        val list = store.sessions()
        check(list.size <= NowPlaying.MAX_SUSPENDED)
        val keys = HashSet<String>()
        val pkgs = HashSet<String>()
        for (s in list) {
            check(keys.add(s.entryKey)) { "Duplicate entryKey ${s.entryKey}" }
            check(pkgs.add(s.packageName)) { "Duplicate packageName ${s.packageName}" }
            check(NowPlaying.isValidPackageName(s.packageName)) { "Invalid pkg ${s.packageName}" }
            check(s.packageName != NowPlaying.SELF_PACKAGE) { "Self package tracked" }
            check(s.generation >= 1L)
            check(s.companionPackages.size <= NowPlaying.MAX_COMPANION_PACKAGES)
            val compSet = HashSet<String>()
            for (c in s.companionPackages) {
                check(compSet.add(c)) { "Duplicate companion $c" }
                check(c != s.packageName && c != NowPlaying.SELF_PACKAGE)
                check(NowPlaying.isValidPackageName(c))
            }
            val siblings = list.filter { it.entryKey != s.entryKey }
            val incoming = "com.android.chrome"
            val stopTargets =
                NowPlaying.packagesToStop(
                    session = s,
                    closeCompanionOnQuit = true,
                    otherSessions = siblings,
                    protectedPackages = listOf(incoming),
                )
            check(NowPlaying.SELF_PACKAGE !in stopTargets)
            check(incoming !in stopTargets)
            for (other in siblings) {
                check(other.packageName !in stopTargets)
                for (sharedComp in other.companionPackages) {
                    check(sharedComp !in stopTargets) {
                        "Shared companion $sharedComp was not protected"
                    }
                }
            }
        }
        // previousGamesToAutoClose never returns non-ROM entries.
        for (candidate in store.previousGamesToAutoClose("com.retroarch.aarch64")) {
            check(candidate.isRom && candidate.packageName != "com.retroarch.aarch64")
        }
    }
}
