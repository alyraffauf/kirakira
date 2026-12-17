package town.aly.kirakira

import android.content.Intent
import java.io.File

object NowPlayingTest {
    @JvmStatic
    fun main(args: Array<String>) {
        verifyManifestShizukuDeclarations()
        verifyPackageValidation()
        verifyResumeFlags()
        verifyPersistenceAndRebootInvalidation()
        verifyDeduplicationAndCapacity()
        verifyCompanionTrackingAndStopPackages()
        verifyGenerationScopedPruneDead()
        verifyQueuedCloseAll()
        verifyFormattingAndStatusBarParity()
        verifyShizukuBridge()
        verifyBuiltInBridge()
        verifyBackupPolicy()
        println(
            "Now Playing manifest, task-aware resume, generation-scoped pruning, shared companion" +
                " cleanup, user-scoped Shizuku/built-in commands, and backup policy passed"
        )
    }

    private fun verifyManifestShizukuDeclarations() {
        val manifest = File("AndroidManifest.xml").readText()
        check("moe.shizuku.manager.permission.API_V23" in manifest) {
            "Missing Shizuku API_V23 permission in AndroidManifest.xml"
        }
        check("moe.shizuku.client.V3_SUPPORT" in manifest) {
            "Missing Shizuku V3_SUPPORT meta-data in AndroidManifest.xml"
        }
        check("town.aly.kirakira.shizuku" in manifest) {
            "Missing ShizukuProvider authority in AndroidManifest.xml"
        }
        check("android.permission.INTERACT_ACROSS_USERS_FULL" in manifest) {
            "Missing INTERACT_ACROSS_USERS_FULL guard on ShizukuProvider"
        }
    }

    private fun verifyPackageValidation() {
        check(NowPlaying.isValidPackageName("com.retroarch.aarch64"))
        check(NowPlaying.isValidPackageName("io.github.rfandango.azahar"))
        check(NowPlaying.isValidPackageName("a.b"))
        check(!NowPlaying.isValidPackageName(""))
        check(!NowPlaying.isValidPackageName(null))
        check(!NowPlaying.isValidPackageName("singleword"))
        check(!NowPlaying.isValidPackageName("com.retroarch; rm -rf /"))
        check(!NowPlaying.isValidPackageName("com.retroarch && id"))
        check(!NowPlaying.isValidPackageName("com.retroarch\ncom.other"))
        check(!NowPlaying.isValidPackageName("123.bad.pkg"))
        check(!NowPlaying.isValidPackageName("com..double"))
        check(!NowPlaying.isValidPackageName("a." + "b".repeat(260)))
    }

    private fun verifyResumeFlags() {
        val dirty =
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        val normalized = NowPlaying.resumeFlags(dirty)
        check((normalized and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        check((normalized and Intent.FLAG_ACTIVITY_CLEAR_TASK) == 0)
        check((normalized and Intent.FLAG_ACTIVITY_CLEAR_TOP) == 0)
        check((normalized and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT) == 0)
        check((normalized and Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED) == 0)
    }

    private fun verifyPersistenceAndRebootInvalidation() {
        val prefs = Preferences.create()
        val store = NowPlayingStore(prefs, bootCount = 7)
        check(store.isEmpty())

        val launched =
            store.recordLaunch(
                entryKey = "gba/Aria.gba",
                title = "Castlevania: Aria of Sorrow",
                systemLabel = "GBA",
                packageName = "com.retroarch.aarch64",
                componentName = "com.retroarch.aarch64/com.retroarch.browser.retroactivity.RetroActivityFuture",
                playerName = "RetroArch",
                nowWallMs = 1_000_000L,
                usesCompanion = true,
                isRom = true,
            )
        check(launched != null && launched.generation == 1L)
        check(store.count() == 1)
        check(store.isSuspended("gba/Aria.gba"))
        check(store.recordCompanionApp("gba/Aria.gba", "com.android.chrome"))
        val afterComp = checkNotNull(store.top())
        check(afterComp.generation > launched.generation)

        // Same boot count preserves suspended sessions & generations across launcher restarts.
        val reloaded = NowPlayingStore(prefs, bootCount = 7)
        check(reloaded.count() == 1)
        val top = checkNotNull(reloaded.top())
        check(top.entryKey == "gba/Aria.gba")
        check(top.companionPackages == listOf("com.android.chrome"))
        check(top.generation == afterComp.generation)
        check(top.usesCompanion)

        // Superseded removeIfGeneration must not remove newer generation.
        check(reloaded.removeIfGeneration("gba/Aria.gba", launched.generation) == null)
        check(reloaded.count() == 1)
        check(reloaded.removeIfGeneration("gba/Aria.gba", afterComp.generation) != null)
        check(reloaded.isEmpty())

        // Reboot increments bootCount and automatically clears stale sessions.
        store.recordLaunch(
            entryKey = "gba/Aria.gba",
            title = "Aria",
            systemLabel = "GBA",
            packageName = "com.retroarch.aarch64",
            componentName = "com.retroarch.aarch64/.Main",
            playerName = "RetroArch",
            nowWallMs = 2_000_000L,
            usesCompanion = true,
            isRom = true,
        )
        val afterReboot = NowPlayingStore(prefs, bootCount = 8)
        check(afterReboot.isEmpty())

        // Corrupted JSON is cleared cleanly instead of crashing.
        prefs.edit().putString(NowPlaying.PREF_SESSIONS, "{corrupt json").apply()
        val recovered = NowPlayingStore(prefs, bootCount = 8)
        check(recovered.isEmpty())
    }

    private fun verifyDeduplicationAndCapacity() {
        val prefs = Preferences.create()
        val store = NowPlayingStore(prefs, bootCount = 1)

        store.recordLaunch(
            entryKey = "gba/Aria.gba",
            title = "Aria of Sorrow",
            systemLabel = "GBA",
            packageName = "com.retroarch.aarch64",
            componentName = "com.retroarch.aarch64/.Main",
            playerName = "RetroArch",
            nowWallMs = 1000L,
            usesCompanion = true,
            isRom = true,
        )
        store.recordCompanionApp("gba/Aria.gba", "com.android.chrome")

        // Relaunching the same game (non-fresh) preserves companion packages and startedWallMs.
        store.recordLaunch(
            entryKey = "gba/Aria.gba",
            title = "Aria of Sorrow",
            systemLabel = "GBA",
            packageName = "com.retroarch.aarch64",
            componentName = "com.retroarch.aarch64/.Main",
            playerName = "RetroArch",
            nowWallMs = 2000L,
            usesCompanion = true,
            isRom = true,
            freshStart = false,
        )
        check(store.top()?.startedWallMs == 1000L)
        check(store.top()?.companionPackages == listOf("com.android.chrome"))

        // Fresh restart resets companion list and start time.
        store.recordLaunch(
            entryKey = "gba/Aria.gba",
            title = "Aria of Sorrow",
            systemLabel = "GBA",
            packageName = "com.retroarch.aarch64",
            componentName = "com.retroarch.aarch64/.Main",
            playerName = "RetroArch",
            nowWallMs = 3000L,
            usesCompanion = true,
            isRom = true,
            freshStart = true,
        )
        check(store.top()?.startedWallMs == 3000L)
        check(store.top()?.companionPackages.isNullOrEmpty())

        // Different game on same emulator replaces previous RetroArch game.
        store.recordLaunch(
            entryKey = "snes/Chrono.sfc",
            title = "Chrono Trigger",
            systemLabel = "SNES",
            packageName = "com.retroarch.aarch64",
            componentName = "com.retroarch.aarch64/.Main",
            playerName = "RetroArch",
            nowWallMs = 4000L,
            usesCompanion = true,
            isRom = true,
        )
        check(store.count() == 1)
        check(store.findByKey("gba/Aria.gba") == null)
        check(store.findByKey("snes/Chrono.sfc") != null)

        for (i in 1..8) {
            store.recordLaunch(
                entryKey = "sys$i/Game$i.rom",
                title = "Game $i",
                systemLabel = "SYS$i",
                packageName = "com.emu.pkg$i",
                componentName = "com.emu.pkg$i/.Main",
                playerName = "Emu $i",
                nowWallMs = 5000L + i * 100L,
                usesCompanion = false,
                isRom = true,
            )
        }
        check(store.count() == NowPlaying.MAX_SUSPENDED)
        check(store.top()?.entryKey == "sys8/Game8.rom")

        check(store.markSuspended("sys4/Game4.rom", 99_000L))
        check(store.top()?.entryKey == "sys4/Game4.rom")
        check(store.top()?.suspendedWallMs == 99_000L)

        check(
            store.recordLaunch(
                entryKey = "app/kirakira",
                title = "KiraKira",
                systemLabel = "",
                packageName = NowPlaying.SELF_PACKAGE,
                componentName = "${NowPlaying.SELF_PACKAGE}/.Home",
                playerName = "KiraKira",
                nowWallMs = 100_000L,
                usesCompanion = false,
                isRom = false,
            ) == null
        )
    }

    private fun verifyCompanionTrackingAndStopPackages() {
        val prefs = Preferences.create()
        val store = NowPlayingStore(prefs, bootCount = 2)
        store.recordLaunch(
            entryKey = "gba/Aria.gba",
            title = "Aria of Sorrow",
            systemLabel = "GBA",
            packageName = "com.retroarch.aarch64",
            componentName = "com.retroarch.aarch64/.Main",
            playerName = "RetroArch",
            nowWallMs = 1000L,
            usesCompanion = true,
            isRom = true,
        )
        store.recordLaunch(
            entryKey = "n3ds/Bravely.3ds",
            title = "Bravely Second",
            systemLabel = "3DS",
            packageName = "io.github.rfandango.azahar",
            componentName = "io.github.rfandango.azahar/.Main",
            playerName = "Azahar",
            nowWallMs = 2000L,
            usesCompanion = false,
            isRom = true,
        )
        store.recordLaunch(
            entryKey = "app/com.android.deskclock",
            title = "Clock",
            systemLabel = "",
            packageName = "com.android.deskclock",
            componentName = "com.android.deskclock/.DeskClock",
            playerName = "Clock",
            nowWallMs = 2500L,
            usesCompanion = false,
            isRom = false,
        )

        check(!store.recordCompanionApp("gba/Aria.gba", NowPlaying.SELF_PACKAGE))
        check(!store.recordCompanionApp("gba/Aria.gba", "com.retroarch.aarch64"))
        check(!store.recordCompanionApp("gba/Aria.gba", "bad pkg"))
        check(store.recordCompanionApp("gba/Aria.gba", "com.android.chrome"))
        check(store.recordCompanionApp("gba/Aria.gba", "com.spotify.music"))
        check(store.recordCompanionApp("n3ds/Bravely.3ds", "com.spotify.music"))
        check(store.recordCompanionApp("gba/Aria.gba", "io.github.rfandango.azahar"))

        val aria = checkNotNull(store.findByKey("gba/Aria.gba"))
        val brav = checkNotNull(store.findByKey("n3ds/Bravely.3ds"))

        // Shared companion (com.spotify.music) and sibling emulator (azahar) are protected.
        val withCompanions =
            NowPlaying.packagesToStop(
                session = aria,
                closeCompanionOnQuit = true,
                otherSessions = listOf(brav),
                protectedPackages = listOf("com.incoming.emu"),
            )
        check(withCompanions == listOf("com.retroarch.aarch64", "com.android.chrome")) {
            "Unexpected stop targets: $withCompanions"
        }

        // Incoming package protected even if previously opened as a companion app.
        val incomingProtected =
            NowPlaying.packagesToStop(
                session = aria,
                closeCompanionOnQuit = true,
                otherSessions = listOf(brav),
                protectedPackages = listOf("com.android.chrome"),
            )
        check(incomingProtected == listOf("com.retroarch.aarch64"))

        // Primary package is also protected when another surviving session owns it as a companion.
        val primaryUsedAsSiblingCompanion =
            NowPlaying.packagesToStop(
                session = brav,
                closeCompanionOnQuit = true,
                otherSessions = listOf(aria),
            )
        check(primaryUsedAsSiblingCompanion.isEmpty()) {
            "Expected azahar to be protected while owned as aria's companion, got $primaryUsedAsSiblingCompanion"
        }

        // Auto-close targets only ROM sessions using a different emulator (never ordinary Android apps).
        val toClose = store.previousGamesToAutoClose("io.github.rfandango.azahar")
        check(toClose.map { it.entryKey } == listOf("gba/Aria.gba"))
    }

    private fun verifyQueuedCloseAll() {
        fun games(): NowPlayingStore {
            val store = NowPlayingStore(Preferences.create())
            for (key in listOf("first", "second")) {
                store.recordLaunch(key, key, "", "org.$key", "", "", 1L, true, true)
                store.recordCompanionApp(key, "org.shared")
            }
            return store
        }

        val store = games()
        store.recordCompanionApp("first", "org.exited")
        val snapshot = store.sessions()
        store.pruneDead(setOf("org.first", "org.second", "org.shared"))
        val commands = mutableListOf<String>()
        val result = store.closeAll(snapshot, true, commands::add)
        check(commands == listOf("org.second"))
        check(result == NowPlayingStore.CloseResult(1, 0, 0))
        check(store.sessions().single().entryKey == "first")

        val both = games()
        both.recordCompanionApp("first", "org.second")
        commands.clear()
        val all = both.closeAll(both.sessions(), true, commands::add)
        check(all == NowPlayingStore.CloseResult(2, 1, 0))
        check(commands.size == 3 && commands.toSet() == setOf("org.first", "org.second", "org.shared"))

        val partial = games()
        commands.clear()
        val some = partial.closeAll(partial.sessions(), true) { commands.add(it) && it != "org.first" }
        check(some == NowPlayingStore.CloseResult(1, 0, 1))
        check("org.shared" !in commands)
        check(partial.sessions().single().entryKey == "first")

        // The second game closes first. Its launch callback can run during a later remote stop.
        for (relaunchDuring in listOf("org.first", "org.shared")) {
            val relaunched = games()
            relaunched.recordCompanionApp("second", "org.reused")
            commands.clear()
            val closed = relaunched.closeAll(relaunched.sessions(), true) { pkg ->
                commands.add(pkg)
                if (pkg == relaunchDuring) {
                    relaunched.recordLaunch("second", "second", "", "org.second", "", "", 2L, true, true)
                    check(relaunched.recordCompanionApp("second", "org.reused"))
                }
                true
            }
            check(commands == listOf("org.second", "org.first", "org.shared")) {
                "Relaunch during $relaunchDuring stopped $commands"
            }
            check(closed == NowPlayingStore.CloseResult(2, 1, 0))
            check(relaunched.sessions().single().entryKey == "second")
        }
    }

    private fun verifyGenerationScopedPruneDead() {
        val prefs = Preferences.create()
        val store = NowPlayingStore(prefs, bootCount = 3)
        store.recordLaunch(
            entryKey = "gba/Aria.gba",
            title = "Aria",
            systemLabel = "GBA",
            packageName = "com.retroarch.aarch64",
            componentName = "com.retroarch.aarch64/.Main",
            playerName = "RetroArch",
            nowWallMs = 1000L,
            usesCompanion = true,
            isRom = true,
        )
        store.recordCompanionApp("gba/Aria.gba", "com.android.chrome")
        store.recordLaunch(
            entryKey = "n3ds/Bravely.3ds",
            title = "Bravely",
            systemLabel = "3DS",
            packageName = "io.github.rfandango.azahar",
            componentName = "io.github.rfandango.azahar/.Main",
            playerName = "Azahar",
            nowWallMs = 2000L,
            usesCompanion = false,
            isRom = true,
        )

        // Capture probe snapshot BEFORE a concurrent launch + companion addition!
        val snapshot = store.captureProbeSnapshot()

        // While probe is running, user launches a new game AND opens a new companion app on Aria.
        store.recordLaunch(
            entryKey = "psp/Persona.iso",
            title = "Persona 3 Portable",
            systemLabel = "PSP",
            packageName = "org.ppsspp.ppsspp",
            componentName = "org.ppsspp.ppsspp/.PpssppActivity",
            playerName = "PPSSPP",
            nowWallMs = 3000L,
            usesCompanion = true,
            isRom = true,
        )
        store.recordCompanionApp("gba/Aria.gba", "com.discord")

        // Stale probe says only retroarch is alive (azahar is dead, ppsspp/discord weren't in snapshot).
        val removed = store.pruneDead(setOf("com.retroarch.aarch64"), snapshot.generations)
        check(removed.map { it.entryKey } == listOf("n3ds/Bravely.3ds"))
        check(store.isSuspended("psp/Persona.iso")) { "Newly launched session was pruned by stale probe!" }
        check(store.findByKey("gba/Aria.gba")?.companionPackages == listOf("com.android.chrome", "com.discord")) {
            "Updated session companion list was clobbered by stale probe!"
        }
    }

    private fun verifyFormattingAndStatusBarParity() {
        check(NowPlaying.formatSuspendedAge(100_000L, 120_000L) == "Just now")
        check(NowPlaying.formatSuspendedAge(100_000L, 400_000L) == "5m ago")
        check(NowPlaying.formatSuspendedAge(100_000L, 7_300_000L) == "2h ago")
        check(NowPlaying.formatSuspendedAge(0L, 7_300_000L) == "")

        check(StatusBar.showsNowPlayingPill("", "Aria"))
        check(!StatusBar.showsNowPlayingPill("Favorites", "Aria"))
        check(!StatusBar.showsNowPlayingPill("", ""))

        // Long localized dates and trophy counts must leave a tappable, centered session.
        for (dateWidth in listOf(220f, 510f)) {
            val bar = StatusBar.layout(
                width = 1920f, wide = true, shortcuts = true, networkWidth = 180f,
                dateWidth = dateWidth, timeWidth = 200f, extra = 580f,
            )
            val pill = checkNotNull(bar.nowPlaying(800f))
            check(pill.left > bar.leftEnd && pill.right < bar.right)
            check(pill.left + pill.right == 1920f && pill.textWidth > 0f)
            check(bar.clockScale in .7f..1f)
        }
        val narrow = StatusBar.layout(1280f, false, true, 180f, 260f, 200f, 320f)
        check(narrow.leftEnd < 640f && narrow.right > 640f && narrow.clockScale in 0.7f..0.9f)
        check(narrow.nowPlaying(120f) == null)

        val session =
            SuspendedGame(
                entryKey = "gba/Aria.gba",
                title = "Aria of Sorrow",
                systemLabel = "GBA",
                packageName = "com.retroarch.aarch64",
                componentName = "",
                playerName = "RetroArch",
                companionPackages = listOf("com.android.chrome"),
                startedWallMs = 100_000L,
                suspendedWallMs = 100_000L,
            )
        for ((buttons, confirm) in listOf(ControllerButtons.STANDARD to "A", ControllerButtons.SWAPPED to "B")) {
            val game = ResumeHint(session, buttons)
            val app = ResumeHint(session.copy(isRom = false), buttons)
            check(game.button == confirm && game.action == "Resume")
            check(app.button == confirm && app.action == "Return to app")
        }
        val sub = NowPlaying.formatSessionSubtitle(session, 280_000L)
        check(sub == "GBA  ·  RetroArch  ·  +1 app  ·  3m ago") { "Unexpected subtitle: $sub" }
        check(NowPlaying.formatStatusPill(emptyList()) == "")
        check(NowPlaying.formatStatusPill(listOf(session)) == "Aria of Sorrow")
        check(
            NowPlaying.formatStatusPill(listOf(session, session.copy(entryKey = "other"))) ==
                "Aria of Sorrow (+1)"
        )
    }

    private fun verifyShizukuBridge() {
        check(
            ShizukuBridge.forceStopCommand("com.retroarch.aarch64", userId = 0)!!.toList() ==
                listOf("am", "force-stop", "--user", "0", "com.retroarch.aarch64")
        )
        check(
            ShizukuBridge.forceStopCommand("com.retroarch.aarch64", userId = 10)!!.toList() ==
                listOf("am", "force-stop", "--user", "10", "com.retroarch.aarch64")
        )
        check(ShizukuBridge.forceStopCommand("com.retroarch.aarch64", userId = -1) == null)
        check(ShizukuBridge.forceStopCommand(NowPlaying.SELF_PACKAGE, userId = 0) == null)
        check(ShizukuBridge.forceStopCommand("com.bad;id", userId = 0) == null)

        val psSample =
            """
            UID ARGS
            0 /system/bin/init second_stage
            10148 com.retroarch.aarch64
            10150 com.android.chrome:sandboxed_process0
            1010199 org.ppsspp.ppsspp
            10160 io.github.rfandango.azahar
            """.trimIndent()
        // User 0 sees retroarch & chrome, NOT work-profile user 10's ppsspp (UID 1010199).
        val parsedUser0 =
            ShizukuBridge.parseRunningPackages(
                psSample,
                listOf("com.retroarch.aarch64", "com.android.chrome", "org.ppsspp.ppsspp"),
                userId = 0,
            )
        check(parsedUser0 == setOf("com.retroarch.aarch64", "com.android.chrome"))
        // User 10 sees only its own ppsspp.
        val parsedUser10 =
            ShizukuBridge.parseRunningPackages(
                psSample,
                listOf("com.retroarch.aarch64", "org.ppsspp.ppsspp"),
                userId = 10,
            )
        check(parsedUser10 == setOf("org.ppsspp.ppsspp"))
        // Header-only or malformed ps output returns null so callers never prune valid sessions.
        check(ShizukuBridge.parseRunningPackages("UID ARGS\n", listOf("com.retroarch.aarch64"), 0) == null)
        check(ShizukuBridge.parseRunningPackages("", listOf("com.retroarch.aarch64"), 0) == null)

        // Truncated or incomplete ps results return null.
        val truncatedBackend =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = true
                override fun runCommand(
                    cmd: Array<String>,
                    timeoutMs: Long,
                ): ShizukuBridge.CommandResult =
                    ShizukuBridge.CommandResult(0, psSample, truncated = true)
            }
        check(
            ShizukuBridge.queryRunningPackages(
                listOf("com.retroarch.aarch64"),
                truncatedBackend,
                userId = 0,
            ) == null
        )

        val offlineBackend =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = false
                override fun runCommand(
                    cmd: Array<String>,
                    timeoutMs: Long,
                ): ShizukuBridge.CommandResult? = error("Should not run when not ready")
            }
        check(
            ShizukuBridge.queryRunningPackages(
                listOf("com.retroarch.aarch64"),
                offlineBackend,
                userId = 0,
            ) == null
        )
        val session =
            SuspendedGame(
                entryKey = "gba/Aria.gba",
                title = "Aria",
                systemLabel = "GBA",
                packageName = "com.retroarch.aarch64",
                componentName = "",
                playerName = "RetroArch",
                companionPackages = listOf("com.android.chrome", "com.spotify.music"),
            )
        val offlineQuit = ShizukuBridge.quitSession(session, true, emptyList(), emptyList(), offlineBackend, 0)
        check(!offlineQuit.usedEnhancedAccess && !offlineQuit.stoppedGame && offlineQuit.stoppedCompanions == 0)

        val executed = ArrayList<List<String>>()
        val readyBackend =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = true
                override fun runCommand(
                    cmd: Array<String>,
                    timeoutMs: Long,
                ): ShizukuBridge.CommandResult {
                    executed.add(cmd.toList())
                    return when {
                        cmd.firstOrNull() == "ps" -> ShizukuBridge.CommandResult(0, psSample)
                        cmd.lastOrNull() == "com.spotify.music" -> ShizukuBridge.CommandResult(1, "", "denied")
                        else -> ShizukuBridge.CommandResult(0)
                    }
                }
            }
        val alive =
            ShizukuBridge.queryRunningPackages(
                listOf("com.retroarch.aarch64", "org.ppsspp.ppsspp"),
                readyBackend,
                userId = 0,
            )
        check(alive == setOf("com.retroarch.aarch64"))

        val quit =
            ShizukuBridge.quitSession(
                session = session,
                closeCompanionOnQuit = true,
                backend = readyBackend,
                userId = 0,
            )
        check(quit.usedEnhancedAccess)
        check(quit.stoppedGame)
        check(quit.stoppedCompanions == 1)
        check(quit.failedPackages == listOf("com.spotify.music"))
        check(
            executed.drop(1) ==
                listOf(
                    listOf("am", "force-stop", "--user", "0", "com.retroarch.aarch64"),
                    listOf("am", "force-stop", "--user", "0", "com.android.chrome"),
                    listOf("am", "force-stop", "--user", "0", "com.spotify.music"),
                )
        )
    }

    private fun verifyBuiltInBridge() {
        // Host JVM has no ServiceManager; probing must fail closed without throwing.
        check(!BuiltInBridge.isAvailable())

        // Vendor detection distinguishes AYN and Retroid firmware while failing safe.
        check(BuiltInBridge.vendorFor("AYN", "AYN_Thor", "AYN") == BuiltInBridge.Vendor.AYN)
        check(
            BuiltInBridge.vendorFor("Moorechip", "Retroid Pocket Duo Lite", "qti") ==
                BuiltInBridge.Vendor.RETROID
        )
        check(BuiltInBridge.vendorFor("Unknown", "Generic", null) == BuiltInBridge.Vendor.GENERIC)
        check(BuiltInBridge.vendorFor("Wayne", "Wayne Phone", null) == BuiltInBridge.Vendor.GENERIC)
        check(
            ShizukuBridge.providerForVendor(BuiltInBridge.Vendor.AYN) ==
                ShizukuBridge.Provider.AYN
        )
        check(
            ShizukuBridge.providerForVendor(BuiltInBridge.Vendor.RETROID) ==
                ShizukuBridge.Provider.RETROID
        )
        check(
            ShizukuBridge.providerForVendor(BuiltInBridge.Vendor.GENERIC) ==
                ShizukuBridge.Provider.BUILT_IN
        )

        check(BuiltInBridge.shellQuote("com.retroarch.aarch64") == "com.retroarch.aarch64")
        check(BuiltInBridge.shellQuote("UID,ARGS") == "UID,ARGS")
        check(BuiltInBridge.shellQuote("bad pkg") == "'bad pkg'")
        check(BuiltInBridge.shellQuote("a'b") == "'a'\\''b'")

        val psInvocation =
            checkNotNull(
                BuiltInBridge.buildInvocation(
                    arrayOf("ps", "-A", "-o", "UID,ARGS"),
                    timeoutMs = 3500L,
                )
            )
        check(psInvocation == "/system/bin/timeout 4 ps -A -o UID,ARGS")

        val stopInvocation =
            checkNotNull(
                BuiltInBridge.buildInvocation(
                    checkNotNull(ShizukuBridge.forceStopCommand("com.retroarch.aarch64", userId = 0)),
                    timeoutMs = 3500L,
                )
            )
        check(stopInvocation == "/system/bin/timeout 4 am force-stop --user 0 com.retroarch.aarch64")

        check(BuiltInBridge.buildInvocation(emptyArray(), 1000L) == null)
        check(
            BuiltInBridge.buildInvocation(arrayOf("a b", "it's"), 100L) ==
                "/system/bin/timeout 1 'a b' 'it'\\''s'"
        )

        val script =
            BuiltInBridge.buildScript(
                invocation = psInvocation,
                outPath = "/data/user/0/town.aly.kirakira/cache/builtin-access/o-abc",
                errPath = "/data/user/0/town.aly.kirakira/cache/builtin-access/e-abc",
                rcPath = "/data/user/0/town.aly.kirakira/cache/builtin-access/r-abc",
                uid = 10138,
            )
        check("umask 077\n" in script)
        check("$psInvocation >/data/user/0/town.aly.kirakira/cache/builtin-access/o-abc" in script)
        check(" 2>/data/user/0/town.aly.kirakira/cache/builtin-access/e-abc\n" in script)
        check(
            "printf '%s\\n' \"\$builtin_rc\" > " +
                "/data/user/0/town.aly.kirakira/cache/builtin-access/r-abc\n" in script
        )
        check(
            "/system/bin/chown 10138 /data/user/0/town.aly.kirakira/cache/builtin-access/o-abc" in
                script
        )
        check(
            "/system/bin/chmod 600 /data/user/0/town.aly.kirakira/cache/builtin-access/o-abc" in
                script
        )

        // Script paths with quotes or spaces must stay safely single-quoted.
        val quotedScript =
            BuiltInBridge.buildScript(
                invocation = psInvocation,
                outPath = "/tmp/with space/o'b",
                errPath = "/tmp/with space/e'b",
                rcPath = "/tmp/with space/r'b",
                uid = 10138,
            )
        check(">/tmp/with\\ space" !in quotedScript)
        check(">'/tmp/with space/o'\\''b'" in quotedScript)

        check(
            ShizukuBridge.statusLabel(
                ShizukuBridge.Status.READY,
                ShizukuBridge.Provider.AYN,
                root = false,
            ) == "Connected (AYN)"
        )
        check(
            ShizukuBridge.statusLabel(
                ShizukuBridge.Status.READY,
                ShizukuBridge.Provider.RETROID,
                root = false,
            ) == "Connected (Retroid)"
        )
        check(
            ShizukuBridge.statusLabel(
                ShizukuBridge.Status.READY,
                ShizukuBridge.Provider.BUILT_IN,
                root = false,
            ) == "Connected (built-in)"
        )
        check(
            ShizukuBridge.statusLabel(
                ShizukuBridge.Status.READY,
                ShizukuBridge.Provider.SHIZUKU,
                root = false,
            ) == "Connected (Shizuku)"
        )
        check(
            ShizukuBridge.statusLabel(
                ShizukuBridge.Status.READY,
                ShizukuBridge.Provider.SHIZUKU,
                root = true,
            ) == "Connected (Root)"
        )
        check(
            ShizukuBridge.statusLabel(
                ShizukuBridge.Status.READY,
                ShizukuBridge.Provider.NONE,
                root = false,
            ) == "Connected"
        )
        check(
            ShizukuBridge.statusLabel(
                ShizukuBridge.Status.NOT_INSTALLED,
                ShizukuBridge.Provider.NONE,
                root = false,
            ) == "Optional (Shizuku)"
        )

        // Multi-line built-in output flows into the shared running-package parser.
        val psOutput = "UID ARGS\n10148 com.retroarch.aarch64\n10150 com.android.chrome\n"
        check(
            ShizukuBridge.parseRunningPackages(
                psOutput,
                listOf("com.retroarch.aarch64", "com.android.chrome"),
                userId = 0,
            ) == setOf("com.retroarch.aarch64", "com.android.chrome")
        )
    }

    private fun verifyBackupPolicy() {
        check(Home.isExcludedBackupPref(NowPlaying.PREF_SESSIONS))
        check(Home.isExcludedBackupPref(NowPlaying.PREF_BOOT_COUNT))
        check(!Home.isExcludedBackupPref(NowPlaying.PREF_AUTO_CLOSE_PREVIOUS))
        check(!Home.isExcludedBackupPref(NowPlaying.PREF_CLOSE_COMPANION_ON_QUIT))

        val prefs = Preferences.create()
        check(!NowPlaying.autoClosePrevious(prefs))
        check(NowPlaying.closeCompanionOnQuit(prefs))
        NowPlaying.setAutoClosePrevious(prefs, true)
        NowPlaying.setCloseCompanionOnQuit(prefs, false)
        check(NowPlaying.autoClosePrevious(prefs))
        check(!NowPlaying.closeCompanionOnQuit(prefs))
    }
}
