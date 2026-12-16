package town.aly.kirakira

object SystemTrackingTest {
    @JvmStatic
    fun main(args: Array<String>) {
        verifySnapshotParsing()
        verifyPercentDecodingAndMatching()
        verifyRecency()
        verifyHelperBridge()
        println("System-wide task snapshot parsing, game matching, recency, and helper bridge passed")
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
    }
}
