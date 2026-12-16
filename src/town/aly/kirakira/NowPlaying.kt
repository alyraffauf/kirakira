package town.aly.kirakira

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A game or app launched from KiraKira that may still be suspended in the background. */
data class SuspendedGame(
    val entryKey: String,
    val title: String,
    val systemLabel: String,
    val packageName: String,
    val componentName: String,
    val playerName: String,
    val companionPackages: List<String> = emptyList(),
    val startedWallMs: Long = 0L,
    val suspendedWallMs: Long = 0L,
    val usesCompanion: Boolean = false,
    val isRom: Boolean = true,
    val generation: Long = 1L,
    val external: Boolean = false,
    val taskId: Int = -1,
    val displayId: Int = -1,
    val taskLastActiveMs: Long = 0L,
) {
    fun toJson(): JSONObject =
        JSONObject().apply {
            put("key", entryKey)
            put("title", title)
            put("system", systemLabel)
            put("pkg", packageName)
            put("component", componentName)
            put("player", playerName)
            put("started", startedWallMs)
            put("suspended", suspendedWallMs)
            put("companion", usesCompanion)
            put("rom", isRom)
            put("gen", generation)
            if (external) {
                put("external", true)
                put("taskId", taskId)
                put("displayId", displayId)
                put("taskLastActive", taskLastActiveMs)
            }
            if (companionPackages.isNotEmpty()) {
                val arr = JSONArray()
                for (pkg in companionPackages) arr.put(pkg)
                put("companionPkgs", arr)
            }
        }

    companion object {
        fun fromJson(obj: JSONObject?): SuspendedGame? {
            if (obj == null) return null
            val key = obj.optString("key", "").trim()
            val title = obj.optString("title", "").trim()
            val pkg = obj.optString("pkg", "").trim()
            if (key.isEmpty() || title.isEmpty() || !NowPlaying.isValidPackageName(pkg)) return null
            val companions = ArrayList<String>()
            val seen = HashSet<String>()
            val arr = obj.optJSONArray("companionPkgs")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val c = arr.optString(i, "").trim()
                    if (
                        NowPlaying.isValidPackageName(c) &&
                            c != pkg &&
                            c != NowPlaying.SELF_PACKAGE &&
                            seen.add(c)
                    ) {
                        companions.add(c)
                        if (companions.size >= NowPlaying.MAX_COMPANION_PACKAGES) break
                    }
                }
            }
            return SuspendedGame(
                entryKey = key,
                title = title,
                systemLabel = obj.optString("system", "").trim(),
                packageName = pkg,
                componentName = obj.optString("component", "").trim(),
                playerName = obj.optString("player", "").trim(),
                companionPackages = companions,
                startedWallMs = obj.optLong("started", 0L).coerceAtLeast(0L),
                suspendedWallMs = obj.optLong("suspended", 0L).coerceAtLeast(0L),
                usesCompanion = obj.optBoolean("companion", false),
                isRom = obj.optBoolean("rom", true),
                generation = obj.optLong("gen", 1L).coerceAtLeast(1L),
                external = obj.optBoolean("external", false),
                taskId = obj.optInt("taskId", -1),
                displayId = obj.optInt("displayId", -1),
                taskLastActiveMs = obj.optLong("taskLastActive", 0L).coerceAtLeast(0L),
            )
        }
    }
}

/** Pure helpers, preferences and intent builders for Now Playing suspend/resume & Quick-Kill. */
object NowPlaying {
    const val SELF_PACKAGE = "town.aly.kirakira"
    const val PREF_SESSIONS = "nowPlaying.sessions"
    const val PREF_BOOT_COUNT = "nowPlaying.bootCount"
    const val PREF_AUTO_CLOSE_PREVIOUS = "nowPlaying.autoClosePrevious"
    const val PREF_CLOSE_COMPANION_ON_QUIT = "nowPlaying.closeCompanionOnQuit"
    const val MAX_SUSPENDED = 6
    const val MAX_COMPANION_PACKAGES = 12

    private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    fun isValidPackageName(pkg: String?): Boolean =
        !pkg.isNullOrEmpty() && pkg.length <= 255 && PACKAGE_REGEX.matches(pkg)

    fun autoClosePrevious(prefs: SharedPreferences): Boolean =
        try {
            prefs.getBoolean(PREF_AUTO_CLOSE_PREVIOUS, false)
        } catch (_: ClassCastException) {
            false
        }

    fun setAutoClosePrevious(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_AUTO_CLOSE_PREVIOUS, enabled).apply()
    }

    fun closeCompanionOnQuit(prefs: SharedPreferences): Boolean =
        try {
            prefs.getBoolean(PREF_CLOSE_COMPANION_ON_QUIT, true)
        } catch (_: ClassCastException) {
            true
        }

    fun setCloseCompanionOnQuit(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_CLOSE_COMPANION_ON_QUIT, enabled).apply()
    }

    fun readBootCount(context: Context): Int =
        try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
        } catch (_: Exception) {
            0
        }

    /**
     * Normalize flags for task-resumption intents: keep [Intent.FLAG_ACTIVITY_NEW_TASK] only,
     * stripping flags that clear the task or raise a root launcher activity over a running
     * emulation activity (e.g. Azahar's EmulationActivity or melonDS's EmulatorActivity).
     */
    internal fun resumeFlags(baseFlags: Int): Int {
        val disallowed =
            Intent.FLAG_ACTIVITY_CLEAR_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        return (baseFlags and disallowed.inv()) or Intent.FLAG_ACTIVITY_NEW_TASK
    }

    /**
     * Build a task-aware resume intent that brings the existing background task (and its top-most
     * emulation activity) back to the foreground without passing fresh ROM launch extras or
     * reordering the launcher root activity above an active emulation activity.
     */
    fun buildResumeIntent(context: Context, session: SuspendedGame): Intent? {
        if (!isValidPackageName(session.packageName)) return null
        val pm = context.packageManager
        val launch =
            try {
                pm.getLaunchIntentForPackage(session.packageName)
            } catch (_: Exception) {
                null
            }
        val base =
            launch
                ?: ComponentName.unflattenFromString(session.componentName)
                    ?.takeIf { it.packageName == session.packageName }
                    ?.let { Intent.makeMainActivity(it) }
                ?: return null
        base.flags = resumeFlags(base.flags)
        return base
    }

    /**
     * Compute the ordered list of packages to force-stop for [session].
     * Never stops [selfPackage], any package in [protectedPackages], or any emulator/companion
     * package still owned by another surviving session in [otherSessions].
     */
    fun packagesToStop(
        session: SuspendedGame,
        closeCompanionOnQuit: Boolean,
        otherSessions: Collection<SuspendedGame> = emptyList(),
        protectedPackages: Collection<String> = emptyList(),
        selfPackage: String = SELF_PACKAGE,
    ): List<String> {
        val protectedSet = HashSet<String>()
        protectedSet.add(selfPackage)
        for (pkg in protectedPackages) {
            if (isValidPackageName(pkg)) protectedSet.add(pkg)
        }
        for (other in otherSessions) {
            if (other.entryKey == session.entryKey) continue
            if (isValidPackageName(other.packageName)) {
                protectedSet.add(other.packageName)
            }
            for (comp in other.companionPackages) {
                if (isValidPackageName(comp)) protectedSet.add(comp)
            }
        }
        val out = ArrayList<String>(1 + session.companionPackages.size)
        val seen = HashSet<String>()
        if (
            isValidPackageName(session.packageName) &&
                session.packageName !in protectedSet &&
                seen.add(session.packageName)
        ) {
            out.add(session.packageName)
        }
        if (closeCompanionOnQuit) {
            for (pkg in session.companionPackages) {
                if (
                    isValidPackageName(pkg) &&
                        pkg !in protectedSet &&
                        seen.add(pkg)
                ) {
                    out.add(pkg)
                }
            }
        }
        return out
    }

    fun formatSuspendedAge(suspendedWallMs: Long, nowWallMs: Long): String {
        if (suspendedWallMs <= 0L || nowWallMs <= 0L) return ""
        val delta = nowWallMs - suspendedWallMs
        if (delta < 60_000L) return "Just now"
        val minutes = delta / 60_000L
        if (minutes < 60L) return "${minutes}m ago"
        val hours = minutes / 60L
        if (hours < 24L) return "${hours}h ago"
        val days = hours / 24L
        return "${days}d ago"
    }

    fun formatSessionSubtitle(session: SuspendedGame, nowWallMs: Long): String {
        val parts = ArrayList<String>(4)
        if (session.systemLabel.isNotEmpty()) parts.add(session.systemLabel)
        if (session.playerName.isNotEmpty() && session.playerName != session.title) {
            parts.add(session.playerName)
        }
        val companionCount = session.companionPackages.size
        if (companionCount == 1) parts.add("+1 app")
        else if (companionCount > 1) parts.add("+$companionCount apps")
        val age = formatSuspendedAge(session.suspendedWallMs, nowWallMs)
        if (age.isNotEmpty()) parts.add(age)
        return parts.joinToString("  ·  ")
    }

    fun formatStatusPill(sessions: List<SuspendedGame>): String {
        val top = sessions.firstOrNull() ?: return ""
        val extra = sessions.size - 1
        return if (extra > 0) "${top.title} (+$extra)" else top.title
    }

    data class ExternalAdoption(
        val entryKey: String,
        val title: String,
        val systemLabel: String,
        val packageName: String,
        val componentName: String,
        val playerName: String,
        val exact: Boolean,
        val taskId: Int,
        val displayId: Int,
        val taskLastActiveMs: Long,
        val nowWallMs: Long,
    )
}

/** Snapshot of sessions and packages taken before an asynchronous liveness probe. */
data class ProbeSnapshot(
    val generations: Map<String, Long>,
    val packages: Set<String>,
)

/**
 * Boot-aware, bounded store of games and apps currently suspended in Android's task stack.
 * Deduplicated by package name so switching ROMs inside the same emulator replaces its prior entry.
 * Each state mutation bumps a monotonic generation counter so stale async probes or failed kills
 * never discard newer sessions or newly added companion apps.
 */
class NowPlayingStore(
    private val prefs: SharedPreferences,
    private val bootCount: Int = 0,
) {
    private val lock = Any()
    private val entries = ArrayList<SuspendedGame>()
    private val dismissedExternal = HashMap<String, Long>()
    private var nextGeneration: Long = 1L

    init {
        load()
    }

    private fun allocateGenerationLocked(): Long {
        val gen = nextGeneration
        nextGeneration = if (gen == Long.MAX_VALUE) 1L else gen + 1L
        return gen
    }

    private fun load() {
        synchronized(lock) {
            entries.clear()
            val savedBoot =
                try {
                    prefs.getInt(NowPlaying.PREF_BOOT_COUNT, Int.MIN_VALUE)
                } catch (_: ClassCastException) {
                    Int.MIN_VALUE
                }
            if (savedBoot != bootCount) {
                prefs
                    .edit()
                    .remove(NowPlaying.PREF_SESSIONS)
                    .putInt(NowPlaying.PREF_BOOT_COUNT, bootCount)
                    .apply()
                return
            }
            val raw =
                try {
                    prefs.getString(NowPlaying.PREF_SESSIONS, null)
                } catch (_: ClassCastException) {
                    null
                }
            if (raw.isNullOrBlank()) return
            val seenPackages = HashSet<String>()
            val seenKeys = HashSet<String>()
            var maxGen = 0L
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val parsed = SuspendedGame.fromJson(arr.optJSONObject(i)) ?: continue
                    if (seenPackages.add(parsed.packageName) && seenKeys.add(parsed.entryKey)) {
                        entries.add(parsed)
                        if (parsed.generation > maxGen) maxGen = parsed.generation
                        if (entries.size >= NowPlaying.MAX_SUSPENDED) break
                    }
                }
            } catch (_: JSONException) {
                entries.clear()
                prefs.edit().remove(NowPlaying.PREF_SESSIONS).apply()
            }
            nextGeneration = if (maxGen >= Long.MAX_VALUE) 1L else maxGen + 1L
        }
    }

    private fun saveLocked() {
        val arr = JSONArray()
        for (item in entries) {
            arr.put(item.toJson())
        }
        prefs
            .edit()
            .putInt(NowPlaying.PREF_BOOT_COUNT, bootCount)
            .putString(NowPlaying.PREF_SESSIONS, arr.toString())
            .apply()
    }

    fun sessions(): List<SuspendedGame> = synchronized(lock) { entries.toList() }

    fun top(): SuspendedGame? = synchronized(lock) { entries.firstOrNull() }

    fun count(): Int = synchronized(lock) { entries.size }

    fun isEmpty(): Boolean = synchronized(lock) { entries.isEmpty() }

    fun findByKey(entryKey: String): SuspendedGame? =
        synchronized(lock) { entries.firstOrNull { it.entryKey == entryKey } }

    fun findByPackage(packageName: String): SuspendedGame? =
        synchronized(lock) { entries.firstOrNull { it.packageName == packageName } }

    fun isSuspended(entryKey: String): Boolean =
        synchronized(lock) { entries.any { it.entryKey == entryKey } }

    fun recordLaunch(
        entryKey: String,
        title: String,
        systemLabel: String,
        packageName: String,
        componentName: String,
        playerName: String,
        nowWallMs: Long,
        usesCompanion: Boolean,
        isRom: Boolean,
        freshStart: Boolean = false,
    ): SuspendedGame? {
        if (entryKey.isBlank() || title.isBlank() || !NowPlaying.isValidPackageName(packageName)) {
            return null
        }
        if (packageName == NowPlaying.SELF_PACKAGE) return null
        synchronized(lock) {
            val existingSame = entries.firstOrNull {
                it.entryKey == entryKey && it.packageName == packageName
            }
            entries.removeAll { it.packageName == packageName || it.entryKey == entryKey }
            val preservedCompanions =
                if (!freshStart && existingSame != null) existingSame.companionPackages
                else emptyList()
            val started =
                if (!freshStart && existingSame != null && existingSame.startedWallMs > 0L) {
                    existingSame.startedWallMs
                } else {
                    nowWallMs.coerceAtLeast(0L)
                }
            val updated =
                SuspendedGame(
                    entryKey = entryKey,
                    title = title,
                    systemLabel = systemLabel,
                    packageName = packageName,
                    componentName = componentName,
                    playerName = playerName,
                    companionPackages = preservedCompanions,
                    startedWallMs = started,
                    suspendedWallMs = nowWallMs.coerceAtLeast(0L),
                    usesCompanion = usesCompanion,
                    isRom = isRom,
                    generation = allocateGenerationLocked(),
                )
            entries.add(0, updated)
            while (entries.size > NowPlaying.MAX_SUSPENDED) {
                entries.removeAt(entries.lastIndex)
            }
            saveLocked()
            return updated
        }
    }

    /**
     * Add a game or emulator detected outside KiraKira. Existing KiraKira-owned sessions stay
     * authoritative, replacements require newer task activity, and sessions for the same game in
     * another emulator are never evicted by an external probe.
     */
    fun adoptExternal(item: NowPlaying.ExternalAdoption): SuspendedGame? {
        val pkg = item.packageName
        if (item.entryKey.isBlank() || item.title.isBlank() || !NowPlaying.isValidPackageName(pkg)) {
            return null
        }
        if (pkg == NowPlaying.SELF_PACKAGE) return null
        val taskLastActive = item.taskLastActiveMs.coerceAtLeast(0L)
        val now = item.nowWallMs.coerceAtLeast(0L)
        synchronized(lock) {
            val dismissedAt = dismissedExternal[pkg]
            if (dismissedAt != null && taskLastActive <= dismissedAt) return null
            val existingByPackage = entries.firstOrNull { it.packageName == pkg }
            if (existingByPackage != null) {
                if (!existingByPackage.external) return null
                if (existingByPackage.entryKey == item.entryKey) {
                    val newTaskId =
                        if (item.taskId > 0) item.taskId else existingByPackage.taskId
                    val newDisplayId =
                        if (item.displayId >= 0) item.displayId else existingByPackage.displayId
                    val newLastActive =
                        maxOf(existingByPackage.taskLastActiveMs, taskLastActive)
                    val metadataChanged =
                        newTaskId != existingByPackage.taskId ||
                            newDisplayId != existingByPackage.displayId
                    val idx = entries.indexOfFirst { it.entryKey == item.entryKey }
                    if (idx < 0) return null
                    if (metadataChanged) {
                        val refreshed =
                            existingByPackage.copy(
                                taskId = newTaskId,
                                displayId = newDisplayId,
                                taskLastActiveMs = newLastActive,
                                generation = allocateGenerationLocked(),
                            )
                        entries[idx] = refreshed
                        saveLocked()
                        return refreshed
                    }
                    if (newLastActive != existingByPackage.taskLastActiveMs) {
                        entries[idx] = existingByPackage.copy(taskLastActiveMs = newLastActive)
                        saveLocked()
                    }
                    return null
                }
                if (taskLastActive <= existingByPackage.taskLastActiveMs) return null
            }
            if (entries.any { it.entryKey == item.entryKey && it.packageName != pkg }) return null
            entries.removeAll { it.packageName == pkg }
            if (entries.size >= NowPlaying.MAX_SUSPENDED) {
                val evictIndex = entries.indexOfLast { it.external }
                if (evictIndex < 0) return null
                entries.removeAt(evictIndex)
            }
            if (dismissedAt != null && taskLastActive > dismissedAt) dismissedExternal.remove(pkg)
            val updated =
                SuspendedGame(
                    entryKey = item.entryKey,
                    title = item.title,
                    systemLabel = item.systemLabel,
                    packageName = pkg,
                    componentName = item.componentName,
                    playerName = item.playerName,
                    companionPackages = emptyList(),
                    startedWallMs = now,
                    suspendedWallMs = now,
                    usesCompanion = false,
                    isRom = item.exact,
                    generation = allocateGenerationLocked(),
                    external = true,
                    taskId = item.taskId,
                    displayId = item.displayId,
                    taskLastActiveMs = taskLastActive,
                )
            entries.add(0, updated)
            saveLocked()
            return updated
        }
    }

    /** Remove a session on explicit user dismissal and suppress re-adoption until new activity. */
    fun dismiss(entryKey: String, nowElapsedMs: Long): SuspendedGame? {
        synchronized(lock) {
            val idx = entries.indexOfFirst { it.entryKey == entryKey }
            if (idx < 0) return null
            val removed = entries.removeAt(idx)
            val dismissedAt = nowElapsedMs.coerceAtLeast(0L)
            val previous = dismissedExternal[removed.packageName] ?: 0L
            if (dismissedAt > previous) dismissedExternal[removed.packageName] = dismissedAt
            if (dismissedExternal.size > 32) {
                dismissedExternal.entries.minByOrNull { it.value }?.key?.let(dismissedExternal::remove)
            }
            saveLocked()
            return removed
        }
    }

    fun recordCompanionApp(gameKey: String, companionPackage: String): Boolean {
        if (
            gameKey.isBlank() ||
                !NowPlaying.isValidPackageName(companionPackage) ||
                companionPackage == NowPlaying.SELF_PACKAGE
        ) {
            return false
        }
        synchronized(lock) {
            val idx = entries.indexOfFirst { it.entryKey == gameKey }
            if (idx < 0) return false
            val current = entries[idx]
            if (companionPackage == current.packageName) return false
            if (companionPackage in current.companionPackages) return false
            val next = ArrayList(current.companionPackages)
            next.add(companionPackage)
            while (next.size > NowPlaying.MAX_COMPANION_PACKAGES) {
                next.removeAt(0)
            }
            entries[idx] =
                current.copy(
                    companionPackages = next,
                    generation = allocateGenerationLocked(),
                )
            saveLocked()
            return true
        }
    }

    fun markSuspended(gameKey: String, nowWallMs: Long): Boolean {
        if (gameKey.isBlank()) return false
        synchronized(lock) {
            val idx = entries.indexOfFirst { it.entryKey == gameKey }
            if (idx < 0) return false
            val current = entries[idx]
            val ts = nowWallMs.coerceAtLeast(0L)
            if (current.suspendedWallMs == ts && idx == 0) return false
            entries.removeAt(idx)
            entries.add(0, current.copy(suspendedWallMs = ts))
            saveLocked()
            return true
        }
    }

    fun remove(entryKey: String): SuspendedGame? {
        synchronized(lock) {
            val idx = entries.indexOfFirst { it.entryKey == entryKey }
            if (idx < 0) return null
            val removed = entries.removeAt(idx)
            saveLocked()
            return removed
        }
    }

    fun removeIfGeneration(entryKey: String, expectedGeneration: Long): SuspendedGame? {
        synchronized(lock) {
            val idx = entries.indexOfFirst {
                it.entryKey == entryKey && it.generation == expectedGeneration
            }
            if (idx < 0) return null
            val removed = entries.removeAt(idx)
            saveLocked()
            return removed
        }
    }

    fun removeByPackage(packageName: String): SuspendedGame? {
        synchronized(lock) {
            val idx = entries.indexOfFirst { it.packageName == packageName }
            if (idx < 0) return null
            val removed = entries.removeAt(idx)
            saveLocked()
            return removed
        }
    }

    fun clear(): List<SuspendedGame> {
        synchronized(lock) {
            if (entries.isEmpty()) return emptyList()
            val removed = entries.toList()
            entries.clear()
            saveLocked()
            return removed
        }
    }

    fun captureProbeSnapshot(): ProbeSnapshot =
        synchronized(lock) {
            val gens = HashMap<String, Long>(entries.size)
            val pkgs = HashSet<String>(entries.size * 2)
            for (s in entries) {
                gens[s.entryKey] = s.generation
                pkgs.add(s.packageName)
                pkgs.addAll(s.companionPackages)
            }
            ProbeSnapshot(gens, pkgs)
        }

    /**
     * Remove sessions whose emulator/app package is no longer running according to [alivePackages],
     * scoped strictly to entries matching [snapshotGenerations] when provided so concurrent
     * launches or companion additions are never discarded by an older probe.
     */
    fun pruneDead(
        alivePackages: Set<String>,
        snapshotGenerations: Map<String, Long>? = null,
    ): List<SuspendedGame> {
        synchronized(lock) {
            if (entries.isEmpty()) return emptyList()
            val removed = ArrayList<SuspendedGame>()
            var changed = false
            val kept = ArrayList<SuspendedGame>(entries.size)
            for (session in entries) {
                if (
                    snapshotGenerations != null &&
                        snapshotGenerations[session.entryKey] != session.generation
                ) {
                    kept.add(session)
                    continue
                }
                if (session.packageName !in alivePackages) {
                    removed.add(session)
                    changed = true
                } else {
                    val aliveCompanions = session.companionPackages.filter { it in alivePackages }
                    if (aliveCompanions.size != session.companionPackages.size) {
                        kept.add(
                            session.copy(
                                companionPackages = aliveCompanions,
                                generation = allocateGenerationLocked(),
                            )
                        )
                        changed = true
                    } else {
                        kept.add(session)
                    }
                }
            }
            if (changed) {
                entries.clear()
                entries.addAll(kept)
                saveLocked()
            }
            return removed
        }
    }

    internal data class CloseResult(val games: Int, val companions: Int, val failed: Int)

    /** Run on the session worker. Never hold the store lock across a remote stop. */
    internal fun closeAll(
        snapshot: List<SuspendedGame>,
        closeCompanions: Boolean,
        stop: (String) -> Boolean,
    ): CloseResult {
        val pending = snapshot.associateTo(mutableMapOf()) { it.entryKey to it.generation }
        val closed = mutableListOf<SuspendedGame>()
        var failed = 0
        for (session in snapshot) {
            val live = findByKey(session.entryKey)
            if (live == null || live.generation != session.generation) continue
            // A probe queued before this request may have changed the owners of a package.
            val survivors = sessions().filter { pending[it.entryKey] != it.generation }
            val targets = NowPlaying.packagesToStop(live, false, survivors)
            pending.remove(live.entryKey)
            if (targets.isEmpty() || !stop(live.packageName)) {
                failed++
            } else {
                removeIfGeneration(live.entryKey, live.generation)?.let(closed::add)
            }
        }

        // Count each stopped package in one role only.
        val companions = linkedSetOf<String>()
        if (closeCompanions) {
            for (game in closed) companions += NowPlaying.packagesToStop(game, true)
            companions.removeAll(closed.map { it.packageName }.toSet())
        }
        // A game can relaunch under the same key during any remote stop.
        val stopped = companions.count { it !in allTrackedPackages() && stop(it) }
        return CloseResult(closed.size, stopped, failed)
    }

    /** Only previous ROM sessions using a different emulator are candidates for auto-close. */
    fun previousGamesToAutoClose(launchingPackage: String): List<SuspendedGame> =
        synchronized(lock) { entries.filter { it.isRom && it.packageName != launchingPackage } }

    fun allTrackedPackages(): Set<String> =
        synchronized(lock) {
            val out = HashSet<String>()
            for (s in entries) {
                out.add(s.packageName)
                out.addAll(s.companionPackages)
            }
            out
        }
}
