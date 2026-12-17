package town.aly.kirakira

import java.io.File
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

/**
 * Model-based property tests for per-system and per-game emulator overrides, shortcut-source
 * compatibility filtering, picker option ordering, and malformed preference resilience.
 */
object PlayerProperties {
    private enum class Op {
        SET_SYSTEM_OVERRIDE,
        CLEAR_SYSTEM_OVERRIDE,
        SET_GAME_OVERRIDE,
        CLEAR_GAME_OVERRIDE,
        SET_ESDE_PREFERRED,
        CLEAR_ESDE_PREFERRED,
        TOGGLE_INSTALLED,
        WRITE_STALE_PREF,
        WRITE_MALFORMED_PREF,
        CHECK_BACKUP_FILTER,
    }

    private data class Step(val op: Op, val target: Int, val choice: Int)

    private val LABELS = listOf("GenericA", "GenericB", "Steam", "Desktop", "Epic")
    private val TEMPLATES =
        linkedMapOf(
            "GenericA" to "%EMULATOR_GA% %DATA%=%ROMSAF%",
            "GenericB" to "%EMULATOR_GB% %DATA%=%ROMSAF%",
            "Steam" to "%EMULATOR_GH% %EXTRA_game_source%=STEAM %EXTRA_game_id%=%ROM%",
            "Desktop" to "%EMULATOR_WL% %EXTRA_shortcut_path%=%ROM%",
            "Epic" to "%EMULATOR_GH% %EXTRA_game_source%=EPIC %EXTRA_game_id%=%ROM%",
        )

    private data class GameSpec(
        val fileName: String,
        val fileSource: String?,
        val altEmulator: String?,
    )

    private val GAME_SPECS =
        listOf(
            GameSpec("Normal.bin", "BIN", null),
            GameSpec("Portal 2.steam", "STEAM", null),
            GameSpec("Half-Life.steamappid", "STEAM", "GenericB"),
            GameSpec("WinApp.desktop", "DESKTOP", null),
            GameSpec("Secret of Mana.bin", "BIN", "GenericA"),
            GameSpec("Password Game.steam", "STEAM", "StaleMissing"),
        )

    private fun requiredSource(label: String): String? =
        when (label) {
            "Steam" -> "STEAM"
            "Desktop" -> "DESKTOP"
            "Epic" -> "EPIC"
            else -> null
        }

    private fun modelCompatible(game: GameSpec, label: String): Boolean {
        val req = requiredSource(label) ?: return true
        return game.fileSource == req
    }

    fun run(seed: Long, cases: Int) {
        val op =
            arbitrary()
                .pick(
                    listOf(
                        Op.SET_SYSTEM_OVERRIDE,
                        Op.SET_SYSTEM_OVERRIDE,
                        Op.CLEAR_SYSTEM_OVERRIDE,
                        Op.SET_GAME_OVERRIDE,
                        Op.SET_GAME_OVERRIDE,
                        Op.CLEAR_GAME_OVERRIDE,
                        Op.SET_ESDE_PREFERRED,
                        Op.CLEAR_ESDE_PREFERRED,
                        Op.TOGGLE_INSTALLED,
                        Op.TOGGLE_INSTALLED,
                        Op.WRITE_STALE_PREF,
                        Op.WRITE_MALFORMED_PREF,
                        Op.CHECK_BACKUP_FILTER,
                    )
                )
        val step =
            op.zip(integers().between(0, GAME_SPECS.lastIndex), integers().between(0, LABELS.lastIndex)) {
                a,
                b,
                c ->
                Step(a, b, c)
            }
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(integers().between(0, (1 shl LABELS.size) - 1), lists().of(step).ofSizeBetween(1, 50))
            .checkAssert(::replay)
    }

    private fun replay(initialInstalledMask: Int, trace: List<Step>) {
        val prefs = Preferences.create()
        val system =
            Platform(
                folder = "pc",
                title = "PC",
                directory = "pc",
                formats = "bin steam steamappid desktop",
                templates = TEMPLATES,
                catalog = Fixtures.catalog(),
            )
        val games =
            GAME_SPECS.map { spec ->
                val meta = if (spec.altEmulator != null) mapOf("altemulator" to spec.altEmulator) else emptyMap()
                Entry(system, File(spec.fileName), meta)
            }

        // Independent reference model state
        var systemOverride: String? = null
        val gameOverrides = arrayOfNulls<String>(games.size)
        var esdePreferred: String? = null
        val installed = BooleanArray(LABELS.size) { ((initialInstalledMask ushr it) and 1) != 0 }

        fun isInstalled(cmd: Platform.Command): Boolean {
            val idx = LABELS.indexOf(cmd.label)
            return idx >= 0 && installed[idx]
        }

        fun modelInstalled(label: String): Boolean {
            val idx = LABELS.indexOf(label)
            return idx >= 0 && installed[idx]
        }

        fun modelResolveGame(idx: Int): String? {
            val spec = GAME_SPECS[idx]
            val gOver = gameOverrides[idx]
            if (gOver != null && gOver in TEMPLATES && modelCompatible(spec, gOver)) return gOver
            val sOver = systemOverride
            if (sOver != null && sOver in TEMPLATES && modelCompatible(spec, sOver)) return sOver
            val alt = spec.altEmulator
            if (!alt.isNullOrBlank()) return if (alt in TEMPLATES) alt else null
            val pref = esdePreferred
            val prefValid =
                if (pref.isNullOrBlank()) null
                else if (pref in TEMPLATES) pref
                else return null
            val shortcutMatches =
                LABELS.filter { lbl ->
                    val req = requiredSource(lbl)
                    req != null && req == spec.fileSource
                }
            if (shortcutMatches.isEmpty()) {
                val compatible = LABELS.filter { modelCompatible(spec, it) }
                if (prefValid != null && modelCompatible(spec, prefValid)) return prefValid
                return compatible.firstOrNull(::modelInstalled) ?: compatible.firstOrNull()
            }
            if (prefValid != null && (requiredSource(prefValid) == null || prefValid in shortcutMatches)) {
                return prefValid
            }
            return shortcutMatches.firstOrNull(::modelInstalled) ?: shortcutMatches.first()
        }

        fun modelResolveSystem(): String? {
            val sOver = systemOverride
            if (sOver != null && sOver in TEMPLATES) return sOver
            val pref = esdePreferred
            if (!pref.isNullOrBlank()) return if (pref in TEMPLATES) pref else null
            return LABELS.firstOrNull(::modelInstalled) ?: LABELS.firstOrNull()
        }

        fun verify() {
            // 1. System player & options invariants
            val actualSys = Players.resolveSystemPlayer(system, prefs, ::isInstalled)?.label
            val expectedSys = modelResolveSystem()
            check(actualSys == expectedSys) {
                "System player mismatch: expected=$expectedSys actual=$actualSys (sysOver=$systemOverride pref=$esdePreferred)"
            }
            val sysOpts = Players.systemOptions(system, prefs, ::isInstalled)
            check(sysOpts.first().commandLabel == null) { "First system option must be Default" }
            check(sysOpts.count { it.active } == 1) { "Exactly one system option must be active: $sysOpts" }
            val sysExplicit = sysOpts.drop(1)
            val expectedSysOrder =
                LABELS.filter(::modelInstalled) + LABELS.filterNot(::modelInstalled)
            check(sysExplicit.map { it.commandLabel } == expectedSysOrder) {
                "System picker ordering mismatch: expected=$expectedSysOrder actual=${sysExplicit.map { it.commandLabel }}"
            }
            val activeSysLabel = sysOpts.first { it.active }.commandLabel
            val expectedActiveSys = systemOverride?.takeIf { it in TEMPLATES }
            check(activeSysLabel == expectedActiveSys) {
                "Active system option mismatch: expected=$expectedActiveSys actual=$activeSysLabel"
            }

            // 2. Per-game resolution & picker invariants
            for (i in games.indices) {
                val game = games[i]
                val spec = GAME_SPECS[i]
                val actual = Players.resolvePlayer(game, prefs, ::isInstalled)?.label
                val expected = modelResolveGame(i)
                check(actual == expected) {
                    "Game ${spec.fileName} mismatch: expected=$expected actual=$actual " +
                        "(gOver=${gameOverrides[i]} sOver=$systemOverride pref=$esdePreferred)"
                }
                // Never resolve an incompatible shortcut command unless explicitly set by ES-DE altemulator.
                if (actual != null && spec.altEmulator != actual) {
                    check(modelCompatible(spec, actual)) {
                        "Incompatible command $actual resolved for ${spec.fileName}"
                    }
                }
                val opts = Players.gameOptions(game, prefs, ::isInstalled)
                check(opts.first().commandLabel == null) { "First game option must be Default" }
                check(opts.count { it.active } == 1) { "Exactly one game option must be active" }
                val explicit = opts.drop(1)
                val compatLabels = LABELS.filter { modelCompatible(spec, it) }
                val expectedOrder =
                    compatLabels.filter(::modelInstalled) + compatLabels.filterNot(::modelInstalled)
                check(explicit.map { it.commandLabel } == expectedOrder) {
                    "Game ${spec.fileName} picker mismatch: expected=$expectedOrder actual=${explicit.map { it.commandLabel }}"
                }
                val expectedActiveGame =
                    gameOverrides[i]?.takeIf { it in TEMPLATES && modelCompatible(spec, it) }
                check(opts.first { it.active }.commandLabel == expectedActiveGame) {
                    "Active game option mismatch for ${spec.fileName}"
                }
            }
        }

        verify()
        for (step in trace) {
            val gameIdx = step.target % games.size
            val label = LABELS[step.choice % LABELS.size]
            when (step.op) {
                Op.SET_SYSTEM_OVERRIDE -> {
                    Players.setSystemOverride(system, prefs, label)
                    systemOverride = label
                }
                Op.CLEAR_SYSTEM_OVERRIDE -> {
                    Players.setSystemOverride(system, prefs, null)
                    systemOverride = null
                }
                Op.SET_GAME_OVERRIDE -> {
                    Players.setGameOverride(games[gameIdx], prefs, label)
                    gameOverrides[gameIdx] = label
                }
                Op.CLEAR_GAME_OVERRIDE -> {
                    Players.setGameOverride(games[gameIdx], prefs, null)
                    gameOverrides[gameIdx] = null
                }
                Op.SET_ESDE_PREFERRED -> {
                    val chosen = if (step.choice == LABELS.lastIndex) "MissingEmu" else label
                    system.preferred = chosen
                    esdePreferred = chosen
                }
                Op.CLEAR_ESDE_PREFERRED -> {
                    system.preferred = null
                    esdePreferred = null
                }
                Op.TOGGLE_INSTALLED -> {
                    val idx = step.choice % LABELS.size
                    installed[idx] = !installed[idx]
                }
                Op.WRITE_STALE_PREF -> {
                    if (step.choice % 2 == 0) {
                        Players.setSystemOverride(system, prefs, "RemovedEmulator")
                        systemOverride = null
                    } else {
                        Players.setGameOverride(games[gameIdx], prefs, "RemovedEmulator")
                        gameOverrides[gameIdx] = null
                    }
                }
                Op.WRITE_MALFORMED_PREF -> {
                    if (step.choice % 2 == 0) {
                        prefs.edit().putBoolean(Players.systemPrefKey(system), true).apply()
                        systemOverride = null
                    } else {
                        prefs.edit().putLong(Players.gamePrefKey(games[gameIdx]), 42L).apply()
                        gameOverrides[gameIdx] = null
                    }
                }
                Op.CHECK_BACKUP_FILTER -> {
                    check(!Home.isExcludedBackupPref(Players.systemPrefKey(system)))
                    check(!Home.isExcludedBackupPref(Players.gamePrefKey(games[gameIdx])))
                    check(Home.isExcludedBackupPref("ra_apikey"))
                    check(Home.isExcludedBackupPref("authToken"))
                }
            }
            verify()
        }
    }
}
