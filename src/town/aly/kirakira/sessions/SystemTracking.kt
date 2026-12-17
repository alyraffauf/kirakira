package town.aly.kirakira

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale
import org.json.JSONObject

/**
 * Pure parsing and matching helpers for system-wide game tracking.
 *
 * A privileged helper ([TaskSnapshotHelper]) writes the current task stack as JSON; this file
 * turns that into candidates and matches them against the KiraKira library without touching
 * Android framework classes so it can be exercised by host JVM tests.
 */
/** Thread-safe retry gate for coalescing probe requests while a probe is running. */
class ProbeGate {
    private var running = false
    private var pending = false

    @Synchronized
    fun tryStart(): Boolean {
        if (running) {
            pending = true
            return false
        }
        running = true
        pending = false
        return true
    }

    @Synchronized
    fun finish(): Boolean {
        if (pending) {
            pending = false
            return true
        }
        running = false
        return false
    }

    @Synchronized
    fun clearPending() {
        pending = false
    }

    @Synchronized
    fun cancel() {
        running = false
        pending = false
    }
}

object SystemTracking {
    const val MAX_SNAPSHOT_CHARS = 256 * 1024
    const val MAX_TASKS = 128
    const val MAX_EXTERNAL_TASK_AGE_MS = 10 * 60 * 1000L

    private val COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    data class TaskSnapshot(
        val taskId: Int,
        val displayId: Int,
        val visible: Boolean,
        val focused: Boolean,
        val packageName: String,
        val topComponent: String,
        val baseComponent: String,
        val action: String,
        val data: String,
        val label: String,
        val lastActiveMs: Long,
    )

    data class Snapshot(
        val tasks: List<TaskSnapshot>,
        val elapsedRealtimeMs: Long,
        val complete: Boolean = false,
    ) {
        // The process may still be cached after the emulator's own Exit command.
        // A new task for the same package takes precedence over the old task ID.
        fun missingExternal(sessions: List<SuspendedGame>): List<SuspendedGame> {
            if (!complete || tasks.none { it.packageName == NowPlaying.SELF_PACKAGE }) return emptyList()
            return sessions.filter { session ->
                session.external && session.taskId > 0 &&
                    tasks.none { it.packageName == session.packageName || it.taskId == session.taskId }
            }
        }
    }

    data class GameCandidate(
        val entryKey: String,
        val title: String,
        val romName: String,
        val romPath: String,
        val systemLabel: String,
    )

    fun parseSnapshot(raw: String): Snapshot? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > MAX_SNAPSHOT_CHARS) return null
        return try {
            val root = JSONObject(text)
            val elapsed = root.optLong("elapsed", 0L).coerceAtLeast(0L)
            val array = root.optJSONArray("tasks") ?: return null
            if (array.length() > MAX_TASKS) return null
            val tasks = ArrayList<TaskSnapshot>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val pkg = obj.optString("pkg", "").trim()
                if (!NowPlaying.isValidPackageName(pkg)) continue
                val top = obj.optString("top", "").trim().take(256)
                val base = obj.optString("base", "").trim().take(256)
                val action = obj.optString("action", "").trim().take(256)
                val data = obj.optString("data", "").trim().take(4096)
                val label = obj.optString("label", "").trim().take(256)
                val taskId = obj.optInt("id", -1)
                val displayId = obj.optInt("display", -1)
                tasks.add(
                    TaskSnapshot(
                        taskId = taskId,
                        displayId = displayId,
                        visible = obj.optBoolean("visible", false),
                        focused = obj.optBoolean("focused", false),
                        packageName = pkg,
                        topComponent = top,
                        baseComponent = base,
                        action = action,
                        data = data,
                        label = label,
                        lastActiveMs = obj.optLong("lastActive", 0L).coerceAtLeast(0L),
                    )
                )
            }
            val complete = root.optBoolean("complete", false) && tasks.size == array.length()
            Snapshot(tasks, elapsed, complete)
        } catch (_: Exception) {
            null
        }
    }

    internal fun percentDecode(input: String): String {
        if ('%' !in input) return input
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            if (input[i] != '%' || i + 2 >= input.length) {
                out.append(input[i])
                i++
                continue
            }
            val hi = Character.digit(input[i + 1], 16)
            val lo = Character.digit(input[i + 2], 16)
            if (hi < 0 || lo < 0) {
                out.append(input[i])
                i++
                continue
            }
            val bytes = ByteArrayOutputStream()
            while (i + 2 < input.length && input[i] == '%') {
                val h = Character.digit(input[i + 1], 16)
                val l = Character.digit(input[i + 2], 16)
                if (h < 0 || l < 0) break
                bytes.write((h shl 4) or l)
                i += 3
            }
            out.append(String(bytes.toByteArray(), StandardCharsets.UTF_8))
        }
        return out.toString()
    }

    private fun fold(text: String): String =
        COMBINING_MARKS
            .replace(Normalizer.normalize(text, Normalizer.Form.NFD), "")
            .lowercase(Locale.ROOT)

    private fun normalizeLabel(text: String): String = NON_ALNUM.replace(fold(text), "")

    private fun matchesLabel(candidate: GameCandidate, labelNorm: String): Boolean {
        if (labelNorm.length < 2) return false
        if (normalizeLabel(candidate.title) == labelNorm) return true
        val stem = candidate.romName.substringBeforeLast('.', candidate.romName)
        return normalizeLabel(stem) == labelNorm
    }

    fun isRecentTask(
        task: TaskSnapshot,
        elapsedRealtimeMs: Long,
        maxAgeMs: Long = MAX_EXTERNAL_TASK_AGE_MS,
    ): Boolean {
        if (task.visible || task.focused) return true
        if (task.lastActiveMs <= 0L) return false
        val age = elapsedRealtimeMs - task.lastActiveMs
        return age in 0..maxAgeMs
    }

    /** Pick the highest-priority task in [tasks] that resolves to a game candidate. */
    fun findBestMatch(
        tasks: List<TaskSnapshot>,
        candidates: List<GameCandidate>,
    ): Pair<TaskSnapshot, GameCandidate>? {
        for (task in tasks) {
            val match = matchGame(task, candidates) ?: continue
            return task to match
        }
        return null
    }

    /**
     * Resolve a foreground task to a library game. Intent data URIs are the strongest signal,
     * followed by a task label matching a title or ROM stem; ambiguous matches return null so
     * the caller can fall back to an emulator app session rather than guessing a wrong game.
     */
    fun matchGame(task: TaskSnapshot, candidates: List<GameCandidate>): GameCandidate? {
        if (candidates.isEmpty()) return null
        val labelNorm = normalizeLabel(task.label)
        val rawData = task.data.trim().substringBefore('?').substringBefore('#')
        var bestScore = 0
        var tied = ArrayList<GameCandidate>()
        if (rawData.isNotEmpty()) {
            val decoded = fold(percentDecode(rawData)).replace('\\', '/')
            val decodedTail = decoded.substringAfterLast(':')
            for (candidate in candidates) {
                val romPath = fold(candidate.romPath).replace('\\', '/')
                val romName = fold(candidate.romName)
                val key = fold(candidate.entryKey).replace('\\', '/')
                var score = 0
                val pathMatches =
                    romPath.isNotEmpty() &&
                        (decoded.endsWith(romPath) ||
                            decoded.endsWith(":$romPath") ||
                            (decodedTail.contains('/') && romPath.endsWith("/$decodedTail")))
                if (pathMatches) {
                    score = 4
                } else if (key.isNotEmpty() && (decoded.endsWith("/$key") || decoded.endsWith(":$key"))) {
                    score = 2
                } else if (
                    romName.isNotEmpty() &&
                        (decoded.endsWith("/$romName") || decoded.endsWith(":$romName") || decoded == romName)
                ) {
                    score = 1
                }
                if (score <= 0) continue
                if (score > bestScore) {
                    bestScore = score
                    tied = arrayListOf(candidate)
                } else if (score == bestScore) {
                    tied.add(candidate)
                }
            }
        }
        if (bestScore > 0) {
            val unique = tied.distinctBy { it.entryKey }
            if (unique.size == 1) return unique[0]
            if (labelNorm.length >= 2) {
                val byLabel = unique.filter { matchesLabel(it, labelNorm) }
                if (byLabel.size == 1) return byLabel[0]
            }
            return null
        }
        if (labelNorm.length >= 2) {
            val matches = candidates.filter { matchesLabel(it, labelNorm) }.distinctBy { it.entryKey }
            if (matches.size == 1) return matches[0]
        }
        return null
    }
}
