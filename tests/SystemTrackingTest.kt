package town.aly.kirakira

import org.json.JSONObject

object SystemTrackingTest {
    @JvmStatic
    fun main(args: Array<String>) {
        verifySnapshotParsing()
        verifyPercentDecodingAndMatching()
        verifyRecency()
        verifyHelperBridge()
        verifyProbeGate()
        verifyAdoptionPolicy()
        verifyMissingTasks()
        println(
            "System-wide task parsing, game matching, adoption policy, dismissal, and helper bridge passed"
        )
    }

    private fun verifySnapshotParsing() {
        val raw =
            """
            {
              "elapsed": 61050000,
              "tasks": [
                {
                  "id": 6500,
                  "display": 0,
                  "visible": false,
                  "focused": true,
                  "pkg": "com.retroarch.aarch64",
                  "top": "com.retroarch.aarch64/com.retroarch.browser.retroactivity.RetroActivityFuture",
                  "base": "com.retroarch.aarch64/com.retroarch.browser.retroactivity.RetroActivityFuture",
                  "action": "android.intent.action.VIEW",
                  "data": "content://com.android.externalstorage.documents/tree/primary%3ARoms/document/primary%3ARoms%2Fgba%2FAria.gba",
                  "label": "Aria of Sorrow",
                  "lastActive": 61041000
                },
                {"id": 2, "pkg": "not a package", "top": "x/y"},
                {"id": 3, "display": 4, "visible": true, "focused": false, "pkg": "io.github.rfandango.azahar", "top": "io.github.rfandango.azahar/.Main", "lastActive": 61000000}
              ]
            }
            """.trimIndent()
        val snapshot = checkNotNull(SystemTracking.parseSnapshot(raw))
        check(snapshot.elapsedRealtimeMs == 61050000L)
        check(snapshot.tasks.size == 2)
        val retro = snapshot.tasks[0]
        check(retro.taskId == 6500 && retro.displayId == 0)
        check(!retro.visible && retro.focused)
        check(retro.packageName == "com.retroarch.aarch64")
        check(retro.action == "android.intent.action.VIEW")
        check(retro.data.endsWith("primary%3ARoms%2Fgba%2FAria.gba"))
        check(retro.label == "Aria of Sorrow")
        check(retro.lastActiveMs == 61041000L)
        val azahar = snapshot.tasks[1]
        check(azahar.displayId == 4 && azahar.visible && !azahar.focused)
        check(azahar.baseComponent.isEmpty() && azahar.action.isEmpty())

        check(SystemTracking.parseSnapshot("{broken") == null)
        check(SystemTracking.parseSnapshot("{\"elapsed\":1}") == null)
        check(SystemTracking.parseSnapshot("") == null)
        check(SystemTracking.parseSnapshot("x".repeat(SystemTracking.MAX_SNAPSHOT_CHARS + 1)) == null)
        check(SystemTracking.parseSnapshot("{\"elapsed\":5,\"tasks\":[]}")?.tasks?.isEmpty() == true)
    }

    private fun verifyPercentDecodingAndMatching() {
        check(
            SystemTracking.percentDecode("primary%3ARoms%2Fgba%2FGame%20Boy.gba") ==
                "primary:Roms/gba/Game Boy.gba"
        )
        check(SystemTracking.percentDecode("a+b") == "a+b")
        check(SystemTracking.percentDecode("bad%2") == "bad%2")
        check(SystemTracking.percentDecode("%C3%A9") == "é")

        val aria =
            SystemTracking.GameCandidate(
                entryKey = "gba/Aria.gba",
                title = "Castlevania: Aria of Sorrow",
                romName = "Aria.gba",
                romPath = "/storage/emulated/0/ROMs/gba/Aria.gba",
                systemLabel = "GBA",
            )
        val pokemon =
            SystemTracking.GameCandidate(
                entryKey = "gb/Pokemon Gold.gb",
                title = "Pokémon Gold",
                romName = "Pokemon Gold.gb",
                romPath = "/storage/emulated/0/ROMs/gb/Pokemon Gold.gb",
                systemLabel = "GB",
            )
        val chrono =
            SystemTracking.GameCandidate(
                entryKey = "snes/Chrono.sfc",
                title = "Chrono Trigger",
                romName = "Chrono.sfc",
                romPath = "/storage/emulated/0/ROMs/snes/Chrono.sfc",
                systemLabel = "SNES",
            )
        val candidates = listOf(aria, pokemon, chrono)

        val byData =
            SystemTracking.TaskSnapshot(
                taskId = 1,
                displayId = 0,
                visible = false,
                focused = false,
                packageName = "io.github.rfandango.azahar",
                topComponent = "io.github.rfandango.azahar/.EmulationActivity",
                baseComponent = "",
                action = "android.intent.action.VIEW",
                data = "content://com.android.externalstorage.documents/tree/primary%3ARoms/document/primary%3ARoms%2Fgba%2FAria.gba",
                label = "",
                lastActiveMs = 1000L,
            )
        check(SystemTracking.matchGame(byData, candidates) == aria)

        val byFileUri =
            byData.copy(data = "file:///storage/emulated/0/ROMs/gba/Aria.gba?ignored=1#frag")
        check(SystemTracking.matchGame(byFileUri, candidates) == aria)

        val byLabel =
            byData.copy(
                data = "",
                label = "Pokémon Gold",
                packageName = "org.ppsspp.ppsspp",
            )
        check(SystemTracking.matchGame(byLabel, candidates) == pokemon)

        val byRomStem = byData.copy(data = "", label = "Chrono")
        check(SystemTracking.matchGame(byRomStem, candidates) == chrono)

        val unknown = byData.copy(data = "", label = "RetroArch")
        check(SystemTracking.matchGame(unknown, candidates) == null)

        val noCandidates = byData.copy(data = "", label = "Chrono Trigger")
        check(SystemTracking.matchGame(noCandidates, emptyList()) == null)

        val gameA = aria.copy(entryKey = "gba/sub/Game.gba", title = "Game A", romName = "Game.gba")
        val gameB = aria.copy(entryKey = "gbc/Game.gba", title = "Game B", romName = "Game.gba")
        val ambiguous =
            byData.copy(
                data = "content://com.android.externalstorage.documents/tree/primary%3ARoms/document/primary%3ARoms%2Fgba%2Fsub%2FGame.gba",
                label = "",
            )
        check(SystemTracking.matchGame(ambiguous, listOf(gameA, gameB)) == gameA)

        val tieWithLabel =
            byData.copy(
                data = "content://com.android.externalstorage.documents/tree/primary%3ARoms/document/primary%3ARoms%2Fother%2FGame.gba",
                label = "Game B",
            )
        check(SystemTracking.matchGame(tieWithLabel, listOf(gameA, gameB)) == gameB)

        val stillAmbiguous = tieWithLabel.copy(label = "")
        check(SystemTracking.matchGame(stillAmbiguous, listOf(gameA, gameB)) == null)

        // Multiple tasks for one emulator package prefer a task that identifies a game.
        val menuTask = byData.copy(taskId = 1, data = "", label = "", lastActiveMs = 2000L)
        val gameTask = byData.copy(taskId = 2, data = byData.data, label = "", lastActiveMs = 1000L)
        val best = SystemTracking.findBestMatch(listOf(menuTask, gameTask), candidates)
        check(best?.first == gameTask && best.second == aria)
        check(SystemTracking.findBestMatch(listOf(menuTask), candidates) == null)

        // Absolute ROM paths outrank a logical entry key whose system folder differs.
        val aliasGame =
            aria.copy(
                entryKey = "alias/Game.gba",
                title = "Alias Game",
                romName = "Game.gba",
                romPath = "/Roms/gba/Game.gba",
            )
        val wrongKeyGame =
            aria.copy(
                entryKey = "gba/Game.gba",
                title = "Wrong Key Game",
                romName = "Game.gba",
                romPath = "/Roms/other/Game.gba",
            )
        val absolutePathTask =
            byData.copy(
                data = "file:///Roms/gba/Game.gba",
                label = "",
            )
        check(SystemTracking.matchGame(absolutePathTask, listOf(aliasGame, wrongKeyGame)) == aliasGame)
    }

    private fun verifyRecency() {
        val base =
            SystemTracking.TaskSnapshot(
                taskId = 1,
                displayId = 0,
                visible = false,
                focused = false,
                packageName = "com.retroarch.aarch64",
                topComponent = "",
                baseComponent = "",
                action = "",
                data = "",
                label = "",
                lastActiveMs = 1_000_000L,
            )
        val maxAge = SystemTracking.MAX_EXTERNAL_TASK_AGE_MS
        check(SystemTracking.isRecentTask(base, 1_000_000L + maxAge))
        check(!SystemTracking.isRecentTask(base, 1_000_000L + maxAge + 1L))
        check(SystemTracking.isRecentTask(base.copy(visible = true), 99_000_000L))
        check(SystemTracking.isRecentTask(base.copy(focused = true), 99_000_000L))
        check(!SystemTracking.isRecentTask(base.copy(lastActiveMs = 0L), 1_000_000L))
        check(!SystemTracking.isRecentTask(base, 999_000L))
    }

    private fun verifyHelperBridge() {
        val snapshotJson =
            """{"elapsed":42,"tasks":[{"id":7,"display":0,"visible":true,"focused":true,"pkg":"com.retroarch.aarch64","top":"com.retroarch.aarch64/.Main","base":"","action":"","data":"","label":"","lastActive":40}]}"""
        var captured: List<String>? = null
        var capturedTimeout = 0L
        val readyBackend =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = true
                override fun runCommand(
                    cmd: Array<String>,
                    timeoutMs: Long,
                ): ShizukuBridge.CommandResult {
                    captured = cmd.toList()
                    capturedTimeout = timeoutMs
                    return ShizukuBridge.CommandResult(0, snapshotJson)
                }
            }
        val snapshot =
            checkNotNull(
                ShizukuBridge.queryTaskSnapshot(
                    sourceDir = "/data/app/example/base.apk",
                    backend = readyBackend,
                    timeoutMs = 4321L,
                )
            )
        check(snapshot.tasks.size == 1)
        check(snapshot.tasks[0].packageName == "com.retroarch.aarch64")
        val command = checkNotNull(captured)
        check(command[0] == "/system/bin/app_process")
        check(command[1] == "-Djava.class.path=/data/app/example/base.apk")
        check(command[2] == "/system/bin")
        check(command[3] == TaskSnapshotHelper.CLASS_NAME)
        check(capturedTimeout == 4321L)

        val notReady =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = false
                override fun runCommand(
                    cmd: Array<String>,
                    timeoutMs: Long,
                ): ShizukuBridge.CommandResult? = error("Should not run")
            }
        check(ShizukuBridge.queryTaskSnapshot("/data/app/example/base.apk", notReady) == null)
        check(ShizukuBridge.queryTaskSnapshot("", readyBackend) == null)

        val truncated =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = true
                override fun runCommand(
                    cmd: Array<String>,
                    timeoutMs: Long,
                ): ShizukuBridge.CommandResult =
                    ShizukuBridge.CommandResult(0, snapshotJson, truncated = true)
            }
        check(ShizukuBridge.queryTaskSnapshot("/data/app/example/base.apk", truncated) == null)

        check(Players.launcherKey("%EMULATOR_RETROARCH%") == "RETROARCH")
        check(Players.launcherKey("%EMULATOR_AZAHAR-RF%") == "AZAHAR-RF")
        check(Players.launcherKey(StreamingShortcuts.LAUNCHER_ARTEMIS) == "ARTEMIS")
        check(Players.launcherKey(StreamingShortcuts.LAUNCHER_MOONLIGHT) == "MOONLIGHT")
        check(Players.launcherKey(StreamingShortcuts.LAUNCHER_GAMEHUB) == "GAMEHUB")

        var focusArgs: List<String>? = null
        val focusBackend =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = true
                override fun runCommand(
                    cmd: Array<String>,
                    timeoutMs: Long,
                ): ShizukuBridge.CommandResult {
                    focusArgs = cmd.toList()
                    return ShizukuBridge.CommandResult(0)
                }
            }
        check(
            ShizukuBridge.focusTask(
                42,
                "/data/app/example/base.apk",
                "com.retroarch.aarch64",
                focusBackend,
            )
        )
        check(
            focusArgs ==
                listOf(
                    "/system/bin/app_process",
                    "-Djava.class.path=/data/app/example/base.apk",
                    "/system/bin",
                    TaskSnapshotHelper.CLASS_NAME,
                    "focus",
                    "42",
                    "com.retroarch.aarch64",
                )
        )
        check(
            !ShizukuBridge.focusTask(
                0,
                "/data/app/example/base.apk",
                "com.retroarch.aarch64",
                focusBackend,
            )
        )
        check(
            !ShizukuBridge.focusTask(
                42,
                "/data/app/example/base.apk",
                "bad package",
                focusBackend,
            )
        )
        val focusFailure =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = true
                override fun runCommand(
                    cmd: Array<String>,
                    timeoutMs: Long,
                ): ShizukuBridge.CommandResult =
                    ShizukuBridge.CommandResult(1, "", "denied")
            }
        check(
            !ShizukuBridge.focusTask(
                42,
                "/data/app/example/base.apk",
                "com.retroarch.aarch64",
                focusFailure,
            )
        )
    }

    private fun verifyProbeGate() {
        val gate = ProbeGate()
        check(gate.tryStart())
        check(!gate.tryStart())
        check(!gate.tryStart())
        check(gate.finish())
        gate.clearPending()
        check(!gate.tryStart())
        check(gate.finish())
        gate.clearPending()
        check(!gate.finish())
        check(gate.tryStart())
        gate.cancel()
        check(gate.tryStart())
    }

    private fun adoption(
        entryKey: String,
        title: String,
        packageName: String,
        exact: Boolean,
        taskId: Int,
        displayId: Int = 0,
        taskLastActiveMs: Long,
        nowWallMs: Long = 5000L,
    ): NowPlaying.ExternalAdoption =
        NowPlaying.ExternalAdoption(
            entryKey = entryKey,
            title = title,
            systemLabel = "GBA",
            packageName = packageName,
            componentName = "$packageName/.Main",
            playerName = "RetroArch",
            exact = exact,
            taskId = taskId,
            displayId = displayId,
            taskLastActiveMs = taskLastActiveMs,
            nowWallMs = nowWallMs,
        )

    private fun verifyMissingTasks() {
        val store = NowPlayingStore(Preferences.create(), bootCount = 1)
        val pkg = "org.ppsspp.ppsspp"
        val launch = adoption("app:$pkg", "PPSSPP", pkg, false, 42, taskLastActiveMs = 400L)
        val external = checkNotNull(store.adoptExternal(launch))
        val local = external.copy(external = false)
        val snapshot = checkNotNull(SystemTracking.parseSnapshot(
            """{"complete":true,"tasks":[{"id":1,"pkg":"town.aly.kirakira"}]}"""
        ))
        val missing = snapshot.missingExternal(listOf(external, local))
        check(missing == listOf(external))
        check(snapshot.copy(complete = false).missingExternal(missing).isEmpty())
        check(snapshot.copy(tasks = emptyList()).missingExternal(missing).isEmpty())
        val replacement = snapshot.tasks.single().copy(packageName = pkg, taskId = 51)
        check(snapshot.copy(tasks = snapshot.tasks + replacement).missingExternal(missing).isEmpty())
        val current = checkNotNull(store.adoptExternal(launch.copy(taskId = 51, taskLastActiveMs = 500L)))
        check(store.removeIfGeneration(external.entryKey, external.generation) == null)
        check(store.top() == current)
    }

    private fun verifyAdoptionPolicy() {
        val prefs = Preferences.create()
        val store = NowPlayingStore(prefs, bootCount = 1)
        store.recordLaunch(
            entryKey = "gba/GameB.gba",
            title = "Game B",
            systemLabel = "GBA",
            packageName = "com.retroarch.aarch64",
            componentName = "com.retroarch.aarch64/.Retro",
            playerName = "RetroArch",
            nowWallMs = 1000L,
            usesCompanion = true,
            isRom = true,
        )
        store.recordCompanionApp("gba/GameB.gba", "com.spotify.music")
        val ownedBefore = checkNotNull(store.findByKey("gba/GameB.gba"))

        // A stale task intent must not replace a KiraKira-owned session or its companion state.
        val stale =
            store.adoptExternal(
                adoption(
                    entryKey = "gba/GameA.gba",
                    title = "Game A",
                    packageName = "com.retroarch.aarch64",
                    exact = true,
                    taskId = 10,
                    taskLastActiveMs = 5000L,
                    nowWallMs = 2000L,
                )
            )
        check(stale == null)
        val afterStale = checkNotNull(store.findByKey("gba/GameB.gba"))
        check(afterStale.generation == ownedBefore.generation)
        check(afterStale.companionPackages == listOf("com.spotify.music"))
        check(afterStale.startedWallMs == 1000L)

        // Same game key in another emulator must not evict the existing owner.
        val conflict =
            store.adoptExternal(
                adoption(
                    entryKey = "gba/GameB.gba",
                    title = "Game B",
                    packageName = "org.ppsspp.ppsspp",
                    exact = true,
                    taskId = 11,
                    taskLastActiveMs = 6000L,
                    nowWallMs = 2100L,
                )
            )
        check(conflict == null)
        check(store.findByKey("gba/GameB.gba")?.packageName == "com.retroarch.aarch64")

        // Fallback emulator sessions are not ROM sessions and must never be auto-closed.
        val fallback =
            checkNotNull(
                store.adoptExternal(
                    adoption(
                        entryKey = "app:com.joeysretro.joey64/.Main",
                        title = "Joey64",
                        packageName = "com.joeysretro.joey64",
                        exact = false,
                        taskId = 20,
                        displayId = 2,
                        taskLastActiveMs = 7000L,
                        nowWallMs = 2200L,
                    )
                )
            )
        check(!fallback.isRom)
        check(fallback.external && fallback.taskId == 20 && fallback.displayId == 2)
        check(fallback.taskLastActiveMs == 7000L)
        check(
            store.previousGamesToAutoClose("io.github.rfandango.azahar").none {
                it.packageName == "com.joeysretro.joey64"
            }
        )

        // External replacement requires newer task activity.
        val olderReplacement =
            store.adoptExternal(
                adoption(
                    entryKey = "n64/Other.z64",
                    title = "Other",
                    packageName = "com.joeysretro.joey64",
                    exact = true,
                    taskId = 20,
                    displayId = 2,
                    taskLastActiveMs = 6500L,
                    nowWallMs = 2300L,
                )
            )
        check(olderReplacement == null)
        check(store.findByPackage("com.joeysretro.joey64")?.entryKey == "app:com.joeysretro.joey64/.Main")

        val newerReplacement =
            checkNotNull(
                store.adoptExternal(
                    adoption(
                        entryKey = "n64/Other.z64",
                        title = "Other",
                        packageName = "com.joeysretro.joey64",
                        exact = true,
                        taskId = 21,
                        displayId = 2,
                        taskLastActiveMs = 8000L,
                        nowWallMs = 2400L,
                    )
                )
            )
        check(newerReplacement.external && newerReplacement.isRom)
        val autoClose = store.previousGamesToAutoClose("io.github.rfandango.azahar")
        check(autoClose.any { it.packageName == "com.joeysretro.joey64" })
        check(autoClose.any { it.packageName == "com.retroarch.aarch64" })

        // Dismissal suppresses re-adoption until the task records newer activity.
        check(store.dismiss("n64/Other.z64", nowElapsedMs = 9000L)?.entryKey == "n64/Other.z64")
        check(
            store.adoptExternal(
                adoption(
                    entryKey = "n64/Other.z64",
                    title = "Other",
                    packageName = "com.joeysretro.joey64",
                    exact = true,
                    taskId = 21,
                    displayId = 2,
                    taskLastActiveMs = 9000L,
                )
            ) == null
        )
        check(
            store.adoptExternal(
                adoption(
                    entryKey = "n64/Other.z64",
                    title = "Other",
                    packageName = "com.joeysretro.joey64",
                    exact = true,
                    taskId = 21,
                    displayId = 2,
                    taskLastActiveMs = 8999L,
                )
            ) == null
        )
        val readopted =
            checkNotNull(
                store.adoptExternal(
                    adoption(
                        entryKey = "n64/Other.z64",
                        title = "Other",
                        packageName = "com.joeysretro.joey64",
                        exact = true,
                        taskId = 21,
                        displayId = 2,
                        taskLastActiveMs = 9001L,
                    )
                )
            )
        check(readopted.generation > newerReplacement.generation)
        check(store.recordCompanionApp("n64/Other.z64", "com.spotify.music"))
        val withCompanion = checkNotNull(store.findByPackage("com.joeysretro.joey64"))

        // Same task and game: newer activity updates the activity watermark without churn.
        check(
            store.adoptExternal(
                adoption(
                    entryKey = "n64/Other.z64",
                    title = "Other",
                    packageName = "com.joeysretro.joey64",
                    exact = true,
                    taskId = 21,
                    displayId = 2,
                    taskLastActiveMs = 10000L,
                )
            ) == null
        )
        val watermarkUpdated = checkNotNull(store.findByPackage("com.joeysretro.joey64"))
        check(watermarkUpdated.generation == withCompanion.generation)
        check(watermarkUpdated.taskLastActiveMs == 10000L)

        // Same game in a new task/display refreshes metadata while preserving session state.
        val refreshed =
            checkNotNull(
                store.adoptExternal(
                    adoption(
                        entryKey = "n64/Other.z64",
                        title = "Other",
                        packageName = "com.joeysretro.joey64",
                        exact = true,
                        taskId = 22,
                        displayId = 4,
                        taskLastActiveMs = 10001L,
                    )
                )
            )
        check(refreshed.taskId == 22 && refreshed.displayId == 4)
        check(refreshed.companionPackages == listOf("com.spotify.music"))
        check(refreshed.startedWallMs == withCompanion.startedWallMs)
        check(refreshed.generation > watermarkUpdated.generation)
        check(
            store.adoptExternal(
                adoption(
                    entryKey = "n64/Other.z64",
                    title = "Other",
                    packageName = "com.joeysretro.joey64",
                    exact = true,
                    taskId = 22,
                    displayId = 4,
                    taskLastActiveMs = 10001L,
                )
            ) == null
        )
        check(store.findByPackage("com.joeysretro.joey64")?.generation == refreshed.generation)

        // External task metadata survives persistence; legacy JSON defaults safely.
        val roundtrip = checkNotNull(SuspendedGame.fromJson(refreshed.toJson()))
        check(roundtrip.external && roundtrip.taskId == 22 && roundtrip.displayId == 4)
        check(roundtrip.taskLastActiveMs == 10001L)
        check(roundtrip.companionPackages == listOf("com.spotify.music"))
        val legacy =
            checkNotNull(
                SuspendedGame.fromJson(
                    JSONObject()
                        .put("key", "gba/Old.gba")
                        .put("title", "Old")
                        .put("pkg", "com.emu.old")
                        .put("gen", 3)
                )
            )
        check(!legacy.external && legacy.taskId == -1 && legacy.displayId == -1)
        check(legacy.taskLastActiveMs == 0L)

        verifyCapacityProtection()
    }

    private fun verifyCapacityProtection() {
        val fullOwned = NowPlayingStore(Preferences.create(), bootCount = 1)
        for (i in 0 until NowPlaying.MAX_SUSPENDED) {
            fullOwned.recordLaunch(
                entryKey = "sys$i/Game$i.rom",
                title = "Game $i",
                systemLabel = "SYS",
                packageName = "com.emu.owned$i",
                componentName = "com.emu.owned$i/.Main",
                playerName = "Emu $i",
                nowWallMs = 1000L + i,
                usesCompanion = false,
                isRom = true,
            )
        }
        fullOwned.recordCompanionApp("sys0/Game0.rom", "com.spotify.music")
        val blocked =
            fullOwned.adoptExternal(
                adoption(
                    entryKey = "gba/Extra.gba",
                    title = "Extra",
                    packageName = "com.ext.extra",
                    exact = true,
                    taskId = 90,
                    taskLastActiveMs = 2000L,
                    nowWallMs = 2000L,
                )
            )
        check(blocked == null)
        check(fullOwned.count() == NowPlaying.MAX_SUSPENDED)
        check(fullOwned.sessions().none { it.external })
        check(fullOwned.findByKey("sys0/Game0.rom")?.companionPackages == listOf("com.spotify.music"))

        val withExternal = NowPlayingStore(Preferences.create(), bootCount = 1)
        for (i in 0 until NowPlaying.MAX_SUSPENDED - 1) {
            withExternal.recordLaunch(
                entryKey = "sys$i/Game$i.rom",
                title = "Game $i",
                systemLabel = "SYS",
                packageName = "com.emu.owned$i",
                componentName = "com.emu.owned$i/.Main",
                playerName = "Emu $i",
                nowWallMs = 1000L + i,
                usesCompanion = false,
                isRom = true,
            )
        }
        withExternal.recordCompanionApp("sys0/Game0.rom", "com.spotify.music")
        check(
            withExternal.adoptExternal(
                adoption(
                    entryKey = "gba/One.gba",
                    title = "One",
                    packageName = "com.ext.one",
                    exact = true,
                    taskId = 80,
                    taskLastActiveMs = 1000L,
                    nowWallMs = 1000L,
                )
            ) != null
        )
        check(withExternal.count() == NowPlaying.MAX_SUSPENDED)
        check(
            withExternal.adoptExternal(
                adoption(
                    entryKey = "gba/Two.gba",
                    title = "Two",
                    packageName = "com.ext.two",
                    exact = true,
                    taskId = 81,
                    taskLastActiveMs = 2000L,
                    nowWallMs = 2000L,
                )
            ) != null
        )
        check(withExternal.findByPackage("com.ext.one") == null)
        check(withExternal.findByPackage("com.ext.two") != null)
        check(withExternal.sessions().count { !it.external } == NowPlaying.MAX_SUSPENDED - 1)
        check(withExternal.findByKey("sys0/Game0.rom")?.companionPackages == listOf("com.spotify.music"))
    }
}
