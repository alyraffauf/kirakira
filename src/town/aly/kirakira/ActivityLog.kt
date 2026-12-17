package town.aly.kirakira

import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight play session history, play counts, and universal session tracking.
 *
 * Stored in the launcher's SharedPreferences so JSON backup export/import preserves history
 * without external dependencies.
 */
object ActivityLog {
    const val LOG_KEY = "activity.log.v1"
    const val FLUSHED_KEY = "activity.flushed.v1"
    const val PLAYTIME_PREFIX = "playtime/"
    const val PLAYS_PREFIX = "plays/"
    const val MAX_SESSIONS = 500
    const val MIN_SESSION_MS = 5_000L
    const val MAX_SESSION_MS = 24L * 60L * 60L * 1000L
    const val MAX_STALE_WALL_MS = 7L * 24L * 60L * 60L * 1000L

    data class Session(
        val key: String,
        val title: String,
        val system: String,
        val startedAt: Long,
        val durationMs: Long,
    )

    data class GameStat(
        val key: String,
        val title: String,
        val system: String,
        val playtimeMs: Long,
        val playCount: Int,
        val lastPlayedAt: Long,
    )

    data class Summary(
        val totalPlaytimeMs: Long,
        val gamesPlayed: Int,
        val totalSessions: Int,
        val mostPlayed: List<GameStat>,
        val recentSessions: List<Session>,
    )

    fun systemLabel(item: Entry): String =
        item.system?.title ?: if (item.app != null) "App" else ""

    fun readSessions(prefs: SharedPreferences): List<Session> {
        val raw = prefs.getString(LOG_KEY, null)
        if (raw.isNullOrBlank()) return emptyList()
        return parseSessions(raw)
    }

    internal fun parseSessions(raw: String): List<Session> {
        val array =
            try {
                JSONArray(raw)
            } catch (_: Exception) {
                return emptyList()
            }
        val out = ArrayList<Session>(minOf(array.length(), MAX_SESSIONS))
        for (i in 0 until array.length()) {
            if (out.size >= MAX_SESSIONS) break
            val obj = array.optJSONObject(i) ?: continue
            val key = obj.optString("key", "").trim()
            val durationMs = obj.optLong("durationMs", -1L)
            val startedAt = obj.optLong("startedAt", -1L)
            if (key.isEmpty() || durationMs <= 0L || startedAt < 0L) continue
            val title = obj.optString("title", "").ifBlank { fallbackTitle(key) }
            val system = obj.optString("system", "")
            out.add(Session(key, title, system, startedAt, durationMs))
        }
        return out
    }

    internal fun serializeSessions(sessions: List<Session>): String {
        val array = JSONArray()
        val limit = minOf(sessions.size, MAX_SESSIONS)
        for (i in 0 until limit) {
            val s = sessions[i]
            val obj = JSONObject()
            obj.put("key", s.key)
            obj.put("title", s.title)
            obj.put("system", s.system)
            obj.put("startedAt", s.startedAt)
            obj.put("durationMs", s.durationMs)
            array.put(obj)
        }
        return array.toString()
    }

    /**
     * Atomically commits a completed play session: adds any remaining playtime, increments play
     * count, and prepends the session to the bounded JSON log in a single SharedPreferences edit.
     */
    fun completeSession(
        prefs: SharedPreferences,
        session: Session,
        remainingPlaytimeMs: Long,
    ): Boolean {
        if (session.key.isBlank() || session.durationMs < MIN_SESSION_MS) return false
        val playsKey = PLAYS_PREFIX + session.key
        val currentPlays = prefs.getLong(playsKey, 0L).coerceAtLeast(0L)
        val nextPlays = if (currentPlays == Long.MAX_VALUE) Long.MAX_VALUE else currentPlays + 1L
        val existing = readSessions(prefs)
        // Guard against duplicate recovery of the exact same session.
        if (existing.any { it.key == session.key && it.startedAt == session.startedAt && session.startedAt > 0L }) {
            return false
        }
        val updated = ArrayList<Session>(minOf(existing.size + 1, MAX_SESSIONS))
        updated.add(session)
        val keep = minOf(existing.size, MAX_SESSIONS - 1)
        for (i in 0 until keep) {
            updated.add(existing[i])
        }
        val editor =
            prefs
                .edit()
                .putLong(playsKey, nextPlays)
                .putString(LOG_KEY, serializeSessions(updated))
                .remove(FLUSHED_KEY)
        if (remainingPlaytimeMs > 0L) {
            val playtimeKey = PLAYTIME_PREFIX + session.key
            val currentMs = prefs.getLong(playtimeKey, 0L).coerceAtLeast(0L)
            val totalMs =
                if (Long.MAX_VALUE - currentMs < remainingPlaytimeMs) Long.MAX_VALUE
                else currentMs + remainingPlaytimeMs
            editor.putLong(playtimeKey, totalMs)
        }
        editor.apply()
        return true
    }

    /** Records a completed play session: increments play count and prepends to bounded log. */
    fun recordSession(prefs: SharedPreferences, session: Session): Boolean =
        completeSession(prefs, session, remainingPlaytimeMs = 0L)

    fun summarize(prefs: SharedPreferences, index: Map<String, Entry> = emptyMap()): Summary {
        val sessions = readSessions(prefs)
        val playtimeByKey = LinkedHashMap<String, Long>()
        val playsByKey = LinkedHashMap<String, Int>()
        val lastPlayedByKey = LinkedHashMap<String, Long>()
        val sessionMeta = LinkedHashMap<String, Pair<String, String>>()

        for (session in sessions) {
            if (!sessionMeta.containsKey(session.key)) {
                sessionMeta[session.key] = session.title to session.system
            }
            val prev = lastPlayedByKey[session.key] ?: 0L
            if (session.startedAt > prev) {
                lastPlayedByKey[session.key] = session.startedAt
            }
        }

        val allPrefs =
            try {
                prefs.all
            } catch (_: UnsupportedOperationException) {
                emptyMap<String, Any?>()
            }
        for ((prefKey, rawValue) in allPrefs) {
            val number = (rawValue as? Number)?.toLong() ?: continue
            if (number <= 0L) continue
            when {
                prefKey.startsWith(PLAYTIME_PREFIX) -> {
                    val key = prefKey.removePrefix(PLAYTIME_PREFIX)
                    if (key.isNotEmpty()) playtimeByKey[key] = number
                }
                prefKey.startsWith(PLAYS_PREFIX) -> {
                    val key = prefKey.removePrefix(PLAYS_PREFIX)
                    if (key.isNotEmpty()) {
                        playsByKey[key] = number.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    }
                }
                prefKey.startsWith("play/") -> {
                    val key = prefKey.removePrefix("play/")
                    if (key.isNotEmpty()) {
                        val prev = lastPlayedByKey[key] ?: 0L
                        if (number > prev) lastPlayedByKey[key] = number
                    }
                }
            }
        }

        // Include keys present in sessions even if prefs.all was unavailable.
        val allKeys = LinkedHashSet<String>()
        allKeys.addAll(playtimeByKey.keys)
        allKeys.addAll(playsByKey.keys)
        for (session in sessions) {
            allKeys.add(session.key)
            if (!playtimeByKey.containsKey(session.key)) {
                val ms = PlaySession.playtime(session.key, prefs)
                if (ms > 0L) playtimeByKey[session.key] = ms
            }
            if (!playsByKey.containsKey(session.key)) {
                val count = PlaySession.playCount(session.key, prefs)
                if (count > 0) playsByKey[session.key] = count
            }
        }

        var totalPlaytimeMs = 0L
        var totalPlays = 0L
        val stats = ArrayList<GameStat>(allKeys.size)
        for (key in allKeys) {
            val ms = playtimeByKey[key] ?: 0L
            val count = playsByKey[key] ?: 0
            if (ms <= 0L && count <= 0) continue
            totalPlaytimeMs =
                if (Long.MAX_VALUE - totalPlaytimeMs < ms) Long.MAX_VALUE
                else totalPlaytimeMs + ms
            totalPlays += count
            val live = index[key]
            val meta = sessionMeta[key]
            val title = live?.title ?: meta?.first ?: fallbackTitle(key)
            val system =
                when {
                    live != null -> systemLabel(live)
                    meta != null -> meta.second
                    key.startsWith(Entry.APP_PREFIX) -> "App"
                    else -> ""
                }
            val lastAt = maxOf(live?.lastPlayed ?: 0L, lastPlayedByKey[key] ?: 0L)
            stats.add(GameStat(key, title, system, ms, count, lastAt))
        }

        stats.sortWith(
            compareByDescending<GameStat> { it.playtimeMs }
                .thenByDescending { it.playCount }
                .thenByDescending { it.lastPlayedAt }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        )

        val totalSessions =
            maxOf(totalPlays, sessions.size.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return Summary(
            totalPlaytimeMs = totalPlaytimeMs,
            gamesPlayed = stats.size,
            totalSessions = totalSessions,
            mostPlayed = stats,
            recentSessions = sessions,
        )
    }

    internal fun fallbackTitle(key: String): String {
        val stripped = key.removePrefix(Entry.APP_PREFIX)
        val leaf = stripped.substringAfterLast('/')
        val dot = leaf.lastIndexOf('.')
        val stem = if (dot > 0 && !key.startsWith(Entry.APP_PREFIX)) leaf.substring(0, dot) else leaf
        return stem.ifBlank { stripped }
    }

    fun formatSessionTime(
        epochMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        zone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        if (epochMs <= 0L) return ""
        val thenCal = Calendar.getInstance(zone, locale).apply { timeInMillis = epochMs }
        val nowCal = Calendar.getInstance(zone, locale).apply { timeInMillis = nowMs }
        val timeFmt = SimpleDateFormat("h:mm a", locale).apply { timeZone = zone }
        val date = Date(epochMs)
        val sameYear = thenCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)
        val dayDiff =
            if (sameYear) {
                nowCal.get(Calendar.DAY_OF_YEAR) - thenCal.get(Calendar.DAY_OF_YEAR)
            } else {
                val yesterday =
                    (nowCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
                if (
                    thenCal.get(Calendar.YEAR) == yesterday.get(Calendar.YEAR) &&
                        thenCal.get(Calendar.DAY_OF_YEAR) == yesterday.get(Calendar.DAY_OF_YEAR)
                ) {
                    1
                } else {
                    Int.MAX_VALUE
                }
            }
        return when {
            dayDiff == 0 -> "Today, ${timeFmt.format(date)}"
            dayDiff == 1 -> "Yesterday, ${timeFmt.format(date)}"
            sameYear -> {
                val fmt = SimpleDateFormat("MMM d, h:mm a", locale).apply { timeZone = zone }
                fmt.format(date)
            }
            else -> {
                val fmt = SimpleDateFormat("MMM d, yyyy", locale).apply { timeZone = zone }
                fmt.format(date)
            }
        }
    }
}

/**
 * Coordinates a single active play session across Home and Companion without double-counting.
 */
class SessionTracker {
    fun flushedMs(trackerId: Long): Long = active?.takeIf { it.id == trackerId }?.flushedMs ?: 0L

    data class Active(
        val id: Long,
        val key: String,
        val title: String,
        val system: String,
        val startedUptimeMs: Long,
        val startedWallMs: Long,
        var companionManaged: Boolean,
        var paused: Boolean = false,
        var flushedMs: Long = 0L,
    )

    private var nextId = 0L
    var active: Active? = null
        private set

    fun begin(
        item: Entry,
        uptimeMs: Long,
        wallMs: Long,
        companionManaged: Boolean,
    ): Long {
        val id = ++nextId
        active =
            Active(
                id = id,
                key = item.key,
                title = item.title,
                system = ActivityLog.systemLabel(item),
                startedUptimeMs = uptimeMs,
                startedWallMs = wallMs,
                companionManaged = companionManaged,
            )
        return id
    }

    fun setCompanionManaged(id: Long, managed: Boolean) {
        val current = active ?: return
        if (current.id == id) {
            current.companionManaged = managed
        }
    }

    fun markHomePaused() {
        active?.paused = true
    }

    fun cancel(id: Long? = null) {
        val current = active ?: return
        if (id == null || current.id == id) {
            active = null
        }
    }

    internal fun encodeFlushed(
        key: String,
        startedUptimeMs: Long,
        startedWallMs: Long,
        flushedMs: Long,
    ): String {
        val obj = JSONObject()
        obj.put("key", key)
        obj.put("uptime", startedUptimeMs)
        obj.put("wall", startedWallMs)
        obj.put("flushed", flushedMs)
        return obj.toString()
    }

    internal fun readFlushedFor(
        prefs: SharedPreferences,
        key: String,
        startedUptimeMs: Long,
        startedWallMs: Long,
    ): Long {
        val raw =
            try {
                prefs.getString(ActivityLog.FLUSHED_KEY, null)
            } catch (_: ClassCastException) {
                null
            } ?: return 0L
        return try {
            val obj = JSONObject(raw)
            if (
                obj.optString("key") == key &&
                    obj.optLong("uptime", -1L) == startedUptimeMs &&
                    obj.optLong("wall", -1L) == startedWallMs
            ) {
                obj.optLong("flushed", 0L).coerceAtLeast(0L)
            } else {
                0L
            }
        } catch (_: Exception) {
            0L
        }
    }

    /** Restores a pending Home or Companion-tracked session across process recreation. */
    fun restore(
        key: String,
        title: String,
        system: String,
        startedUptimeMs: Long,
        startedWallMs: Long,
        flushedMs: Long = 0L,
        prefs: SharedPreferences? = null,
    ) {
        if (key.isBlank() || startedUptimeMs <= 0L) return
        val persistedFlushed =
            prefs?.let { readFlushedFor(it, key, startedUptimeMs, startedWallMs) } ?: 0L
        val reconciledFlushed = maxOf(flushedMs.coerceAtLeast(0L), persistedFlushed)
        val id = ++nextId
        active =
            Active(
                id = id,
                key = key,
                title = title.ifBlank { ActivityLog.fallbackTitle(key) },
                system = system,
                startedUptimeMs = startedUptimeMs,
                startedWallMs = startedWallMs,
                companionManaged = false,
                paused = true,
                flushedMs = reconciledFlushed,
            )
    }

    /**
     * Flushes incremental awake playtime while a session is still running (e.g. Companion.onStop).
     * Never records a session entry or increments play count. Persists the flushed watermark
     * atomically alongside playtime so process-death recovery never double-counts.
     */
    fun flush(
        id: Long,
        prefs: SharedPreferences,
        nowUptimeMs: Long,
        nowWallMs: Long,
        entry: Entry? = null,
    ): Long {
        val current = active ?: return 0L
        if (current.id != id) return 0L
        val total = validElapsed(current, nowUptimeMs, nowWallMs)
        if (total < ActivityLog.MIN_SESSION_MS) return 0L
        val delta = total - current.flushedMs
        if (delta <= 0L) return 0L
        current.flushedMs = total
        val playtimeKey = ActivityLog.PLAYTIME_PREFIX + current.key
        val existingMs = prefs.getLong(playtimeKey, 0L).coerceAtLeast(0L)
        val nextMs =
            if (Long.MAX_VALUE - existingMs < delta) Long.MAX_VALUE else existingMs + delta
        prefs
            .edit()
            .putLong(playtimeKey, nextMs)
            .putString(
                ActivityLog.FLUSHED_KEY,
                encodeFlushed(current.key, current.startedUptimeMs, current.startedWallMs, total),
            )
            .apply()
        if (entry != null && entry.key == current.key) {
            entry.playtime = PlaySession.playtime(current.key, prefs)
        }
        return delta
    }

    /**
     * Finalizes the active session at most once. Clears active state before persisting so
     * overlapping Companion.onStop / onDestroy / Home.onStart / Home.onResume never double-count.
     */
    fun finish(
        id: Long? = null,
        prefs: SharedPreferences,
        nowUptimeMs: Long,
        nowWallMs: Long,
        requirePaused: Boolean = false,
        entryResolver: ((String) -> Entry?)? = null,
    ): ActivityLog.Session? {
        val current = active ?: return null
        if (id != null && current.id != id) return null
        if (requirePaused && !current.paused) return null
        active = null

        val elapsed = validElapsed(current, nowUptimeMs, nowWallMs)
        // If a previously flushed session later trips a stale/duration guard, reconcile using the
        // already-validated flushed duration so playtime, play count, and session history agree.
        val total =
            when {
                elapsed >= ActivityLog.MIN_SESSION_MS -> maxOf(elapsed, current.flushedMs)
                current.flushedMs >= ActivityLog.MIN_SESSION_MS -> current.flushedMs
                else -> return null
            }
        val remaining = (total - current.flushedMs).coerceAtLeast(0L)
        val session =
            ActivityLog.Session(
                key = current.key,
                title = current.title,
                system = current.system,
                startedAt = maxOf(0L, current.startedWallMs),
                durationMs = total,
            )
        if (!ActivityLog.completeSession(prefs, session, remaining)) return null
        val live = entryResolver?.invoke(current.key)
        if (live != null) {
            live.playtime = PlaySession.playtime(live.key, prefs)
            live.playCount = PlaySession.playCount(live.key, prefs)
        }
        return session
    }

    private fun validElapsed(current: Active, nowUptimeMs: Long, nowWallMs: Long): Long {
        val raw = nowUptimeMs - current.startedUptimeMs
        if (raw <= 0L || raw > ActivityLog.MAX_SESSION_MS) return 0L
        if (
            current.startedWallMs > 0L &&
                nowWallMs > current.startedWallMs &&
                nowWallMs - current.startedWallMs > ActivityLog.MAX_STALE_WALL_MS
        ) {
            return 0L
        }
        return raw
    }
}
