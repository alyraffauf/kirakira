package town.aly.kirakira

import android.app.*
import android.content.*
import android.hardware.display.DisplayManager
import android.net.*
import android.os.*
import android.util.Log
import android.view.*
import android.view.KeyEvent.*
import java.io.IOException
import java.util.*
import java.util.concurrent.*
import town.aly.kirakira.Companion as GameCompanion

/** Serializes launches, quits and task probes so an older operation cannot stop a new game. */
internal class GameSessions(private val home: Home) {
    private val processWorker: ExecutorService =
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "KiraKira-Session") }
    private val probeQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private val systemProbeGate = ProbeGate()
    @Volatile private var systemProbeGeneration: Long = 0L

    var launchingCompanion = false
        private set
    private var launching = false

    fun onStart() {
        launchingCompanion = false
        launching = false
    }

    fun onPause() {
        systemProbeGeneration++
    }

    fun close() {
        processWorker.shutdownNow()
    }

    private fun failLaunch(errorMessage: String) {
        home.cancelLaunch()
        launchingCompanion = false
        home.sessionTracker.cancel()
        GameCompanion.close(home)
        home.message(errorMessage)
    }

    fun launchFresh(item: Entry) {
        if (item.folder() || launching) return
        launching = true
        home.beginLaunch(item)
        val autoClose = item.rom != null && NowPlaying.autoClosePrevious(home.prefs)
        val closeCompanions = NowPlaying.closeCompanionOnQuit(home.prefs)
        // Serialize launches with kills/probes on processWorker so an in-flight kill never races a new launch.
        try {
            processWorker.execute {
                val resolved =
                    try {
                        Result.success(Players.intent(home, item, home.prefs))
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                val targetPkg = resolved.getOrNull()?.component?.packageName
                if (
                    autoClose &&
                        targetPkg != null &&
                        ShizukuBridge.defaultBackend.isReady()
                ) {
                    val previous = home.nowPlaying.previousGamesToAutoClose(targetPkg)
                    val remaining = home.nowPlaying.sessions().toMutableList()
                    for (old in previous) {
                        val surviving = remaining.filter { it.entryKey != old.entryKey }
                        val result =
                            ShizukuBridge.quitSession(
                                session = old,
                                closeCompanionOnQuit = closeCompanions,
                                otherSessions = surviving,
                                protectedPackages = listOf(targetPkg),
                            )
                        if (result.usedEnhancedAccess && result.stoppedGame) {
                            home.nowPlaying.removeIfGeneration(old.entryKey, old.generation)
                            remaining.removeAll { it.entryKey == old.entryKey }
                        }
                    }
                }
                val done = CountDownLatch(1)
                val posted =
                    home.main.post {
                        try {
                            launching = false
                            if (!home.isDestroyed() && home.visible) {
                                launchResolved(item, resolved, freshStart = true)
                            }
                        } finally {
                            done.countDown()
                        }
                    }
                if (posted) {
                    try {
                        done.await(5, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                } else {
                    launching = false
                }
            }
        } catch (_: RejectedExecutionException) {
            home.cancelLaunch()
            launching = false
        }
    }

    fun resumeSuspended(session: SuspendedGame) {
        if (launching) return
        launching = true
        home.beginLaunch(home.browser.find(session.entryKey))
        try {
            processWorker.execute {
                val alive =
                    if (ShizukuBridge.defaultBackend.isReady()) {
                        ShizukuBridge.queryRunningPackages(listOf(session.packageName))
                    } else {
                        null
                    }
                val confirmedDead = alive != null && session.packageName !in alive
                val resumeIntent =
                    if (!confirmedDead) NowPlaying.buildResumeIntent(home, session) else null
                val done = CountDownLatch(1)
                val posted =
                    home.main.post {
                        try {
                            launching = false
                            if (home.isDestroyed() || !home.visible) return@post
                            val liveEntry =
                                if (home.browser.loaded()) home.browser.find(session.entryKey) else null
                            if (confirmedDead || resumeIntent == null) {
                                home.cancelLaunch()
                                home.nowPlaying.removeIfGeneration(session.entryKey, session.generation)
                                home.changed()
                                if (home.pages.showing) home.pages.refresh()
                                if (liveEntry != null) {
                                    home.message("Relaunching ${session.title}…")
                                    launchFresh(liveEntry)
                                } else {
                                    home.message("${session.title} is no longer running.")
                                }
                                return@post
                            }
                            startResumedActivity(session, liveEntry, resumeIntent)
                        } finally {
                            done.countDown()
                        }
                    }
                if (posted) {
                    try {
                        done.await(5, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                } else {
                    launching = false
                }
            }
        } catch (_: RejectedExecutionException) {
            home.cancelLaunch()
            launching = false
        }
    }

    private fun handleFailedResume(session: SuspendedGame, liveEntry: Entry?) {
        home.cancelLaunch()
        home.nowPlaying.removeIfGeneration(session.entryKey, session.generation)
        if (launchingCompanion) {
            launchingCompanion = false
            GameCompanion.close(home)
        }
        home.changed()
        if (home.pages.showing) home.pages.refresh()
        if (liveEntry != null) {
            home.message("Relaunching ${session.title}…")
            launchFresh(liveEntry)
        } else {
            failLaunch("Could not resume ${session.title}.")
        }
    }

    private fun startResumedActivity(
        session: SuspendedGame,
        liveEntry: Entry?,
        resumeIntent: Intent,
    ) {
        try {
            val second = home.secondaryDisplay()
            val nowUptime = SystemClock.uptimeMillis()
            val nowWall = System.currentTimeMillis()
            val useCompanion =
                liveEntry != null &&
                    second != null &&
                    home.prefs.getBoolean("companion", true) &&
                    !PlaySession.usesBothScreens(liveEntry, home.prefs)
            val trackerId =
                if (liveEntry != null) {
                    home.sessionTracker.begin(liveEntry, nowUptime, nowWall, useCompanion)
                } else {
                    0L
                }
            if (useCompanion) {
                val companionEntry = requireNotNull(liveEntry)
                launchingCompanion = true
                val started =
                    GameCompanion.start(
                        home,
                        companionEntry,
                        session.packageName,
                        second,
                        nowUptime,
                        trackerId,
                    )
                if (!started) {
                    launchingCompanion = false
                    home.sessionTracker.setCompanionManaged(trackerId, false)
                }
            }
            home.beforeGameStart()
            home.nowPlaying.markSuspended(session.entryKey, nowWall)
            if (session.external && session.taskId > 0 && ShizukuBridge.isReadyCached()) {
                val sourceDir = home.applicationInfo.sourceDir
                try {
                    processWorker.execute {
                        val focused =
                            ShizukuBridge.focusTask(session.taskId, sourceDir, session.packageName)
                        if (!focused) {
                            home.main.post {
                                if (!home.isDestroyed()) startResumeIntent(session, liveEntry, resumeIntent)
                            }
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    startResumeIntent(session, liveEntry, resumeIntent)
                }
                return
            }
            startResumeIntent(session, liveEntry, resumeIntent)
        } catch (_: ActivityNotFoundException) {
            handleFailedResume(session, liveEntry)
        } catch (_: SecurityException) {
            handleFailedResume(session, liveEntry)
        }
    }

    private fun startResumeIntent(
        session: SuspendedGame,
        liveEntry: Entry?,
        resumeIntent: Intent,
    ) {
        try {
            val displayId =
                if (session.external && session.displayId >= 0) {
                    val manager = home.getSystemService(DisplayManager::class.java)
                    if (manager?.getDisplay(session.displayId) != null) session.displayId
                    else Display.DEFAULT_DISPLAY
                } else {
                    Display.DEFAULT_DISPLAY
                }
            val options = GameTransition.options(home, session.isRom, displayId)
            home.startActivity(resumeIntent, options.toBundle())
            home.nowPlaying.markSuspended(session.entryKey, System.currentTimeMillis())
        } catch (_: ActivityNotFoundException) {
            handleFailedResume(session, liveEntry)
        } catch (_: SecurityException) {
            handleFailedResume(session, liveEntry)
        }
    }

    fun quickKill(session: SuspendedGame, onComplete: (() -> Unit)? = null) {
        systemProbeGeneration++
        if (!ShizukuBridge.isReadyCached()) {
            home.panels.closeGameFallback(session)
            return
        }
        val originToken = home.uiInteractionToken
        val originPages = home.pages.showing
        val closeCompanions = NowPlaying.closeCompanionOnQuit(home.prefs)
        try {
            processWorker.execute {
                val live = home.nowPlaying.findByKey(session.entryKey)
                if (live == null || live.generation != session.generation) {
                    return@execute
                }
                val others = home.nowPlaying.sessions().filter { it.entryKey != live.entryKey }
                val result = ShizukuBridge.quitSession(live, closeCompanions, others)
                if (result.usedEnhancedAccess && result.stoppedGame) {
                    home.nowPlaying.removeIfGeneration(live.entryKey, live.generation)
                }
                home.main.post {
                    if (home.isDestroyed()) return@post
                    if (home.visible) {
                        home.changed()
                        if (home.pages.showing) home.pages.refresh()
                    }
                    val sameContext =
                        home.visible &&
                            !home.panels.open() &&
                            home.uiInteractionToken == originToken &&
                            home.pages.showing == originPages
                    if (!result.usedEnhancedAccess) {
                        if (sameContext) {
                            home.panels.closeGameFallback(live)
                        } else {
                            home.message("Game management is unavailable.")
                        }
                        return@post
                    }
                    val summary =
                        when {
                            !result.stoppedGame -> "Could not close ${live.title}"
                            result.stoppedCompanions == 1 ->
                                "Closed ${live.title} and 1 companion app"
                            result.stoppedCompanions > 1 ->
                                "Closed ${live.title} and ${result.stoppedCompanions} companion apps"
                            else -> "Closed ${live.title}"
                        }
                    home.message(summary)
                    if (result.stoppedGame && sameContext) {
                        onComplete?.invoke()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {}
    }

    fun quickKillAll(snapshot: List<SuspendedGame>, enhanced: Boolean) {
        systemProbeGeneration++
        if (snapshot.isEmpty()) return
        if (!enhanced) {
            for (session in snapshot) {
                home.nowPlaying.removeIfGeneration(session.entryKey, session.generation)
            }
            if (home.visible) {
                home.changed()
                if (home.pages.showing) home.pages.refresh()
            }
            home.message("Cleared Now Playing")
            return
        }
        val closeCompanions = NowPlaying.closeCompanionOnQuit(home.prefs)
        try {
            processWorker.execute {
                if (!ShizukuBridge.defaultBackend.isReady()) {
                    home.main.post {
                        if (!home.isDestroyed()) home.message("Game management is unavailable.")
                    }
                    return@execute
                }
                val (closedGames, closedCompanions, failedGames) =
                    home.nowPlaying.closeAll(snapshot, closeCompanions) { ShizukuBridge.forceStopPackage(it) }
                home.main.post {
                    if (home.isDestroyed()) return@post
                    if (home.visible) {
                        home.changed()
                        if (home.pages.showing) home.pages.refresh()
                    }
                    val gameWord = if (closedGames == 1) "game" else "games"
                    val extra =
                        when (closedCompanions) {
                            0 -> ""
                            1 -> " and 1 companion app"
                            else -> " and $closedCompanions companion apps"
                        }
                    val msg =
                        when {
                            closedGames > 0 && failedGames > 0 ->
                                "Closed $closedGames $gameWord$extra ($failedGames failed)"
                            closedGames > 0 -> "Closed $closedGames $gameWord$extra"
                            failedGames > 0 -> "Could not close running games"
                            else -> "No matching sessions to close"
                        }
                    home.message(msg)
                }
            }
        } catch (_: RejectedExecutionException) {}
    }

    fun dismissSuspended(entryKey: String) {
        systemProbeGeneration++
        val removed = home.nowPlaying.dismiss(entryKey, SystemClock.elapsedRealtime()) ?: return
        if (home.visible) {
            home.changed()
            if (home.pages.showing) home.pages.refresh()
        }
        home.message("Dismissed ${removed.title}")
    }

    fun probeRunningGames() {
        if (!ShizukuBridge.isReadyCached() || home.nowPlaying.isEmpty()) return
        if (!probeQueued.compareAndSet(false, true)) return
        try {
            processWorker.execute {
                try {
                    val snapshot = home.nowPlaying.captureProbeSnapshot()
                    if (snapshot.packages.isEmpty()) return@execute
                    val alive = ShizukuBridge.queryRunningPackages(snapshot.packages) ?: return@execute
                    val pruned = home.nowPlaying.pruneDead(alive, snapshot.generations)
                    if (pruned.isNotEmpty()) {
                        home.main.post {
                            if (!home.isDestroyed() && home.visible) {
                                home.changed()
                                home.panels.sessionsChanged()
                                if (home.pages.showing) home.pages.refresh()
                            }
                        }
                    }
                } finally {
                    probeQueued.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            probeQueued.set(false)
        }
    }

    private data class ResolvedExternalTask(
        val task: SystemTracking.TaskSnapshot,
        val entryKey: String,
        val title: String,
        val systemLabel: String,
        val playerName: String,
        val exact: Boolean,
    )

    fun probeSystemGames() {
        if (!ShizukuBridge.isReadyCached() || !home.browser.loaded()) return
        systemProbeGeneration++
        if (!systemProbeGate.tryStart()) return
        startSystemProbe()
    }

    private fun startSystemProbe() {
        val generation = systemProbeGeneration
        val library = home.browser.library
        val tracked = home.nowPlaying.sessions()
        val sourceDir = home.applicationInfo.sourceDir
        try {
            processWorker.execute {
                try {
                    val snapshot = ShizukuBridge.queryTaskSnapshot(sourceDir) ?: return@execute
                    val resolved = resolveExternalTasks(snapshot, library)
                    val missing = snapshot.missingExternal(tracked)
                    if (resolved.isEmpty() && missing.isEmpty()) return@execute
                    home.main.post {
                        if (generation != systemProbeGeneration) return@post
                        if (!home.isActiveForeground() || launching) return@post
                        if (!home.browser.loaded() || home.browser.library !== library) return@post
                        adoptExternalTasks(resolved)
                        if (missing.isNotEmpty()) {
                            home.main.postDelayed({ confirmMissingTasks(generation, missing) }, 750L)
                        }
                    }
                } finally {
                    val retry = systemProbeGate.finish()
                    if (retry) {
                        home.main.post {
                            if (home.isDestroyed() || !ShizukuBridge.isReadyCached() || !home.browser.loaded()) {
                                systemProbeGate.cancel()
                                return@post
                            }
                            systemProbeGate.clearPending()
                            systemProbeGeneration++
                            startSystemProbe()
                        }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            systemProbeGate.cancel()
        }
    }

    private fun confirmMissingTasks(generation: Long, missing: List<SuspendedGame>) {
        fun valid() = generation == systemProbeGeneration && home.isActiveForeground() && !launching
        if (!valid()) return
        val sourceDir = home.applicationInfo.sourceDir
        processWorker.execute {
            val snapshot = ShizukuBridge.queryTaskSnapshot(sourceDir) ?: return@execute
            val gone = snapshot.missingExternal(missing)
            home.main.post {
                if (!valid()) return@post
                var removed = false
                for (session in gone) {
                    if (home.nowPlaying.removeIfGeneration(session.entryKey, session.generation) != null) {
                        removed = true
                    }
                }
                if (removed) {
                    home.changed()
                    home.panels.sessionsChanged()
                    if (home.pages.showing) home.pages.refresh()
                }
            }
        }
    }

    private fun resolveExternalTasks(
        snapshot: SystemTracking.Snapshot,
        library: Library,
    ): List<ResolvedExternalTask> {
        val eligible =
            snapshot.tasks
                .asSequence()
                .filter { it.packageName != NowPlaying.SELF_PACKAGE }
                .filter { SystemTracking.isRecentTask(it, snapshot.elapsedRealtimeMs) }
                .sortedWith(
                    compareByDescending<SystemTracking.TaskSnapshot> { it.focused }
                        .thenByDescending { it.visible }
                        .thenByDescending { it.lastActiveMs }
                )
                .toList()
        if (eligible.isEmpty()) return emptyList()
        val taskPackages = eligible.mapTo(HashSet()) { it.packageName }
        val alive = ShizukuBridge.queryRunningPackages(taskPackages) ?: return emptyList()
        if (alive.isEmpty()) return emptyList()
        val gamePackages = alive.filterTo(HashSet()) { it in library.supportedGamePackages }
        val candidatesByPackage =
            if (gamePackages.isEmpty()) emptyMap() else buildExternalCandidates(library, gamePackages)
        val tasksByPackage = LinkedHashMap<String, MutableList<SystemTracking.TaskSnapshot>>()
        for (task in eligible) {
            if (task.packageName !in alive) continue
            tasksByPackage.getOrPut(task.packageName) { ArrayList() }.add(task)
        }
        val labels = HashMap<String, String>()
        val out = ArrayList<ResolvedExternalTask>()
        for ((pkg, tasks) in tasksByPackage) {
            val candidates = candidatesByPackage[pkg].orEmpty()
            val appEntry = library.appForPackage(pkg)
            if (candidates.isEmpty() && pkg !in library.supportedGamePackages) continue
            val best = SystemTracking.findBestMatch(tasks, candidates)
            val task = best?.first ?: tasks.first()
            val matched = best?.second
            val label = labels.getOrPut(pkg) { applicationLabel(pkg) }
            if (matched != null) {
                out.add(
                    ResolvedExternalTask(
                        task = task,
                        entryKey = matched.entryKey,
                        title = matched.title,
                        systemLabel = matched.systemLabel,
                        playerName = label,
                        exact = true,
                    )
                )
                continue
            }
            val systemLabels = candidates.map { it.systemLabel }.filter { it.isNotBlank() }.distinct()
            val systemLabel = if (systemLabels.size == 1) systemLabels[0] else ""
            val topClass = task.topComponent.substringAfter('/', "").ifBlank { "activity" }
            out.add(
                ResolvedExternalTask(
                    task = task,
                    entryKey = appEntry?.key ?: ("app:" + pkg + "/" + topClass),
                    title = appEntry?.title?.ifBlank { null } ?: label.ifBlank { pkg },
                    systemLabel = systemLabel,
                    playerName = label.ifBlank { pkg },
                    exact = false,
                )
            )
        }
        return out
    }

    private fun buildExternalCandidates(
        library: Library,
        packages: Set<String>,
    ): Map<String, List<SystemTracking.GameCandidate>> {
        if (packages.isEmpty()) return emptyMap()
        val out = HashMap<String, MutableList<SystemTracking.GameCandidate>>()
        val systemPackages = HashMap<String, Set<String>>()
        for (game in library.games) {
            val system = game.system ?: continue
            val supported =
                systemPackages.getOrPut(system.folder) { Players.packagesForSystem(system) }
            if (supported.isEmpty()) continue
            for (pkg in packages) {
                if (pkg !in supported) continue
                out.getOrPut(pkg) { ArrayList() }.add(
                    SystemTracking.GameCandidate(
                        entryKey = game.key,
                        title = game.title,
                        romName = game.rom?.name.orEmpty(),
                        romPath = game.rom?.absolutePath.orEmpty(),
                        systemLabel = system.label,
                    )
                )
            }
        }
        return out
    }

    private fun applicationLabel(packageName: String): String =
        try {
            val info = home.packageManager.getApplicationInfo(packageName, 0)
            home.packageManager.getApplicationLabel(info).toString().trim().take(80)
        } catch (_: Exception) {
            ""
        }

    private fun adoptExternalTasks(resolved: List<ResolvedExternalTask>) {
        val now = System.currentTimeMillis()
        var changedAny = false
        // Resolved tasks are ordered most-important first; record least-important first so the
        // most recently focused game ends up at the top of Now playing.
        for (item in resolved.asReversed()) {
            val task = item.task
            val pkg = task.packageName
            val recorded =
                home.nowPlaying.adoptExternal(
                    NowPlaying.ExternalAdoption(
                        entryKey = item.entryKey,
                        title = item.title,
                        systemLabel = item.systemLabel,
                        packageName = pkg,
                        componentName = task.topComponent.ifBlank { task.baseComponent },
                        playerName = item.playerName,
                        exact = item.exact,
                        taskId = task.taskId,
                        displayId = task.displayId,
                        taskLastActiveMs = task.lastActiveMs,
                        nowWallMs = now,
                    )
                )
            if (recorded != null) {
                changedAny = true
                Log.i("KiraKira-Session", "Adopted external game: ${item.title} (${pkg})")
            }
        }
        if (changedAny) {
            home.changed()
            home.panels.sessionsChanged()
            if (home.pages.showing) home.pages.refresh()
        }
    }

    fun refreshShizukuStatus(onComplete: (() -> Unit)? = null) {
        ShizukuBridge.refreshStatusAsync(home, processWorker, onComplete)
    }

    fun openShizukuManager() {
        val launch =
            try {
                home.packageManager.getLaunchIntentForPackage(ShizukuBridge.MANAGER_PACKAGE)
            } catch (_: Exception) {
                null
            }
        if (launch == null) {
            home.message("Install Shizuku to enable Game management.")
            return
        }
        try {
            home.startActivity(launch)
        } catch (_: ActivityNotFoundException) {
            home.message("Could not open Shizuku.")
        } catch (_: SecurityException) {
            home.message("Android blocked opening Shizuku.")
        }
    }

    fun requestShizukuPermission() {
        if (!ShizukuBridge.pingBinder()) {
            openShizukuManager()
            return
        }
        if (ShizukuBridge.hasPermission()) {
            home.message("Game management is already connected.")
            home.pages.statusChanged(Page.SYSTEM)
            if (home.pages.showing) home.pages.refresh()
            return
        }
        if (!ShizukuBridge.requestPermission()) {
            home.message("Could not request Shizuku permission. Open Shizuku to check its status.")
        }
    }

    private fun launchResolved(item: Entry, resolved: Result<Intent>, freshStart: Boolean = false) {
        try {
            val intent = resolved.getOrThrow()
            val component =
                intent.component
                    ?: throw IllegalArgumentException("Could not resolve launch component")
            val second = home.secondaryDisplay()
            val player = component.packageName
            val playerLabel =
                if (item.app == null) Players.playerName(home, item, home.prefs) else item.title
            val nowUptime = SystemClock.uptimeMillis()
            val nowWall = System.currentTimeMillis()
            val useCompanion =
                second != null &&
                    home.prefs.getBoolean("companion", true) &&
                    !PlaySession.usesBothScreens(item, home.prefs)
            val trackerId = home.sessionTracker.begin(item, nowUptime, nowWall, useCompanion)
            if (useCompanion) {
                launchingCompanion = true
                val started =
                    GameCompanion.start(home, item, player, second, nowUptime, trackerId)
                if (!started) {
                    launchingCompanion = false
                    home.sessionTracker.setCompanionManaged(trackerId, false)
                }
            }
            home.beforeGameStart()
            val options = GameTransition.options(home, item.rom != null, Display.DEFAULT_DISPLAY)
            home.startActivity(intent, options.toBundle())
            home.nowPlaying.recordLaunch(
                entryKey = item.key,
                title = item.title,
                systemLabel = item.systemLabel(),
                packageName = player,
                componentName = component.flattenToString(),
                playerName = playerLabel,
                nowWallMs = nowWall,
                usesCompanion = useCompanion,
                isRom = item.rom != null,
                freshStart = freshStart,
            )
            if (item.rom != null) {
                item.recordLaunch(home.prefs, System.currentTimeMillis())
                home.browser.refreshFoldersFor(item)
                if (home.browser.tab == Browser.RECENT) {
                    home.browser.refreshCollection(Browser.RECENT)
                    home.changed()
                } else if (home.browser.overview()) {
                    home.changed()
                }
                home.entryEdited(item)
            }
        } catch (e: IOException) {
            failLaunch(e.message ?: "Could not open home game")
        } catch (e: IllegalArgumentException) {
            failLaunch(e.message ?: "Could not open home game")
        } catch (_: ActivityNotFoundException) {
            failLaunch(
                "Could not start " +
                    (if (item.app == null) Players.playerName(home, item, home.prefs)
                    else item.title) +
                    ". Check the app and folder permissions."
            )
        } catch (_: SecurityException) {
            failLaunch(
                "Could not start " +
                    (if (item.app == null) Players.playerName(home, item, home.prefs)
                    else item.title) +
                    ". Check the app and folder permissions."
            )
        }
    }
}
