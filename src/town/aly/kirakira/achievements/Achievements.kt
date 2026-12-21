package town.aly.kirakira

import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.*
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.*
import java.util.concurrent.*
import javax.net.ssl.HttpsURLConnection
import org.json.*

class Achievements(
    private val context: Context,
    private val browser: Browser,
    private val main: Handler,
    private val updateProgress: () -> Unit,
    private val message: (String) -> Unit,
) {
    private val account = Account(context)

    fun username() = account.username()

    private val ids = context.getSharedPreferences("sets", Context.MODE_PRIVATE)
    private val hashes = context.getSharedPreferences("hashes", Context.MODE_PRIVATE)
    private val earned = context.getSharedPreferences("earned", Context.MODE_PRIVATE)
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val userAgent: String by lazy { buildUserAgent(context) }
    @Volatile private var generation = 0
    @Volatile private var rateLimitedUntilMs = 0L
    private var busy = false
    private var pendingRefresh = false
    private var pendingManual = false
    private var nextRequest = 0L
    var status = accountStatus()
        private set

    private fun accountStatus(): String {
        val user = account.username()
        return if (user.isEmpty()) "Connect RetroAchievements" else "RetroAchievements  ·  $user"
    }

    fun total(): Int = if (account.username().isEmpty()) 0 else earned.getInt("total", 0)

    internal fun savedTotal(): Int? =
        if (earned.contains("total") && username().isNotEmpty()) total() else null

    internal fun recentUnlocks(): List<String> =
        if (username().isEmpty()) emptyList()
        else listOfNotNull(earned.getString("recent/0", null), earned.getString("recent/1", null))

    data class Score(
        val earned: Int,
        val total: Int,
        val hardcore: Int = 0,
        val award: String = "",
    )

    internal data class RomStamp(val key: String, val length: Long, val modified: Long)

    internal data class GameProgress(
        val awarded: Int,
        val hardcore: Int = 0,
        val award: String = "",
        val lastUnlock: String? = null,
    )

    internal data class SyncPlan(val syncProgress: Boolean, val matchLibrary: Boolean)

    internal enum class HttpStatus {
        OK,
        DENIED,
        LIMITED,
        UNAVAILABLE,
    }

    fun score(e: Entry?): Score? {
        if (e?.rom == null || account.username().isEmpty()) return null
        val id = ids.getInt(e.key, 0)
        if (id == 0) return null
        return Score(
            earned.getInt("game/$id", 0),
            ids.getInt("total/$id", 0),
            earned.getInt("hc/$id", 0),
            earned.getString("award/$id", "").orEmpty(),
        )
    }

    fun hasMatchedSet(e: Entry?): Boolean {
        if (e?.rom == null || account.username().isEmpty()) return false
        return ids.getInt(e.key, 0) != 0
    }

    fun matchedKeySnapshot(): Set<String> {
        if (account.username().isEmpty()) return emptySet()
        val matched = HashSet<String>()
        for ((key, value) in ids.all) {
            if (key == "fingerprint" || key == "matchTime" || key.startsWith("total/")) continue
            if (((value as? Number)?.toInt() ?: 0) != 0) matched.add(key)
        }
        return matched
    }

    fun progress(e: Entry?): String {
        val score = score(e) ?: return ""
        return formatProgress(score)
    }

    // Account changes and progress writes share the main thread with disconnect().
    private fun publish(ticket: Int, action: () -> Unit) {
        main.post { if (ticket == generation) action() }
    }

    private fun postMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            main.post(action)
        }
    }

    fun connect(user: String, key: String) {
        if (user.isEmpty() || key.isEmpty()) {
            message("Could not save account. Check both fields.")
            return
        }
        val ticket = ++generation
        busy = true
        pendingRefresh = false
        pendingManual = false
        status = "Checking RetroAchievements…"
        updateProgress()
        try {
            worker.execute {
                try {
                    val candidate = Account.Credentials(user, key)
                    val probe =
                        JSONObject(requestWith(candidate, "GetUserCompletionProgress", "c=1&o=0"))
                    validateCompletionProbe(probe)
                    val change = account.prepareSave(user, key)
                    publish(ticket) {
                        val previous = account.username()
                        generation++
                        account.applySave(change)
                        if (previous.isEmpty() || !previous.equals(user, ignoreCase = true)) {
                            earned.edit().clear().apply()
                            clearBadgeCache(previous)
                        }
                        busy = false
                        pendingRefresh = false
                        pendingManual = false
                        status = accountStatus()
                        updateProgress()
                        refresh(true)
                    }
                } catch (failure: Exception) {
                    val feedback = connectError(failure)
                    publish(ticket) {
                        busy = false
                        pendingRefresh = false
                        pendingManual = false
                        status = accountStatus()
                        updateProgress()
                        message(feedback)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            busy = false
            status = accountStatus()
        }
    }

    fun disconnect() {
        val previous = account.username()
        generation++
        busy = false
        pendingRefresh = false
        pendingManual = false
        account.clear()
        earned.edit().clear().apply()
        clearBadgeCache(previous)
        status = accountStatus()
        updateProgress()
    }

    fun refresh(manual: Boolean) {
        if (account.username().isEmpty() || !browser.loaded()) return
        if (busy) {
            pendingRefresh = true
            if (manual) pendingManual = true
            return
        }
        val library = browser.library
        val fingerprint = library.fingerprint.ifEmpty { fingerprint(emptyList()) }
        val now = System.currentTimeMillis()
        val plan =
            syncPlan(
                manual = manual,
                nowMs = now,
                progressTime = earned.getLong("progressTime", earned.getLong("time", 0L)),
                matchTime = ids.getLong("matchTime", earned.getLong("time", 0L)),
                savedFingerprint = ids.getString("fingerprint", null),
                currentFingerprint = fingerprint,
            )
        if (!plan.syncProgress && !plan.matchLibrary) return
        busy = true
        val ticket = generation
        status = "Syncing RetroAchievements…"
        try {
            worker.execute {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                try {
                    val played =
                        if (plan.syncProgress) syncProgress(ticket)
                        else earned.getInt("played", 0)
                    var matched = 0
                    for (system in library.systems) {
                        if (ticket != generation) return@execute
                        val platform = system.system ?: continue
                        val consoleId = RomHash.consoleId(platform)
                        if (consoleId == 0) continue
                        matched +=
                            match(ticket, platform, consoleId, library.games, forceRehash = manual)
                        publish(ticket, updateProgress)
                    }
                    if (ticket != generation) return@execute
                    val result = "RetroAchievements  ·  $matched matched  ·  $played played"
                    publish(ticket) {
                        pruneAfterMatches(ticket, library.games) { failure ->
                            if (failure == null) {
                                val finishedAt = System.currentTimeMillis()
                                ids.edit()
                                    .putString("fingerprint", fingerprint)
                                    .putLong("matchTime", finishedAt)
                                    .apply()
                                earned.edit().putLong("time", finishedAt).apply()
                            }
                            finishRefresh(failure?.let(::error) ?: result, manual)
                        }
                    }
                } catch (failure: Exception) {
                    val result = error(failure)
                    publish(ticket) { finishRefresh(result, manual) }
                }
            }
        } catch (_: RejectedExecutionException) {
            busy = false
            status = accountStatus()
        }
    }

    // Schedule from main after match() has published all IDs. Only the final edits need
    // the main-thread generation check. Scanning ROM stamps and preferences can be slow.
    private fun pruneAfterMatches(ticket: Int, games: List<Entry>, done: (Exception?) -> Unit) {
        worker.execute {
            if (ticket != generation) return@execute
            val prune =
                try {
                    prepareCachePrune(games, hashes, ids)
                } catch (failure: Exception) {
                    publish(ticket) { done(failure) }
                    return@execute
                }
            publish(ticket) {
                prune()
                done(null)
            }
        }
    }

    private fun finishRefresh(result: String, manual: Boolean) {
        busy = false
        status = result
        Log.i("KiraKira", result)
        updateProgress()
        if (manual) message(result)
        if (pendingRefresh) {
            val runManual = pendingManual
            pendingRefresh = false
            pendingManual = false
            refresh(runManual)
        }
    }

    private fun syncProgress(ticket: Int): Int {
        val (seen, totalAwarded) =
            fetchCompletionDetails(
                fetchPage = { offset ->
                    JSONObject(request("GetUserCompletionProgress", "c=500&o=" + offset))
                },
                shouldContinue = { ticket == generation },
            )
        if (ticket != generation) return 0
        val syncedAt = System.currentTimeMillis()
        val updates = earned.edit().clear()
        for ((gameId, detail) in seen) {
            updates.putInt("game/$gameId", detail.awarded)
            if (detail.hardcore > 0) updates.putInt("hc/$gameId", detail.hardcore)
            if (detail.award.isNotEmpty()) updates.putString("award/$gameId", detail.award)
        }
        // Completion pages arrive newest first. Keep only the two latest games in this account's cache.
        seen.values.asSequence().mapNotNull { it.lastUnlock }.take(2).forEachIndexed { i, unlock ->
            updates.putString("recent/$i", unlock)
        }
        updates.putInt("total", totalAwarded)
        updates.putInt("played", seen.size)
        updates.putLong("progressTime", syncedAt)
        publish(ticket) { updates.apply() }
        return seen.size
    }

    private fun match(
        ticket: Int,
        system: Platform,
        consoleId: Int,
        games: List<Entry>,
        forceRehash: Boolean,
    ): Int {
        val local = hashMapOf<String, MutableList<Entry>>()
        var hashEdits: SharedPreferences.Editor? = null
        try {
            for (item in games) {
                if (item.system !== system || item.rom == null) continue
                if (ticket != generation) return 0
                if (Thread.interrupted()) throw InterruptedException()
                val hash =
                    resolveRomHash(
                        system = system,
                        key = item.key,
                        rom = item.rom,
                        hashes = hashes,
                        forceRehash = forceRehash,
                        romSize = item.resolvedRomSize(),
                        romLastModified = item.resolvedRomLastModified(),
                        batchEditor = { hashEdits ?: hashes.edit().also { hashEdits = it } },
                    ) ?: continue
                local.getOrPut(hash) { ArrayList() }.add(item)
            }
        } finally {
            hashEdits?.apply()
        }
        if (ticket != generation) return 0
        val save = ids.edit()
        for (e in games) {
            if (e.system === system) {
                save.remove(e.key)
            }
        }
        if (local.isEmpty()) {
            publish(ticket) { save.apply() }
            return 0
        }
        val catalog = catalog(consoleId)
        if (ticket != generation) return 0
        var matched = 0
        for (i in 0 until catalog.length()) {
            val game = catalog.getJSONObject(i)
            val id = game.optInt("ID", 0)
            if (id == 0) continue
            val list = game.optJSONArray("Hashes") ?: continue
            for (j in 0 until list.length()) {
                val items = local.remove(list.getString(j).lowercase(Locale.ROOT)) ?: continue
                for (item in items) {
                    save.putInt(item.key, id)
                }
                save.putInt("total/" + id, game.optInt("NumAchievements", 0))
                matched += items.size
            }
        }
        if (ticket != generation) return 0
        publish(ticket) { save.apply() }
        Log.i("KiraKira", system.label + " matched " + matched + " sets")
        return matched
    }

    private fun catalog(console: Int): JSONArray {
        val cache = File(context.filesDir, "catalog-" + console + ".json")
        return loadCatalog(cache, System.currentTimeMillis()) {
            request("GetGameList", "i=" + console + "&f=1&h=1")
        }
    }

    private fun badgeCacheFile(username: String, gameId: Int): File =
        File(File(context.filesDir, "badges"), "${accountHash(username)}-$gameId.json")

    private fun clearBadgeCache(username: String) {
        if (username.isEmpty()) return
        val prefix = "${accountHash(username)}-"
        val dir = File(context.filesDir, "badges")
        try {
            worker.execute {
                val files = dir.listFiles() ?: return@execute
                for (file in files) {
                    if (file.name.startsWith(prefix)) {
                        file.delete()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {}
    }

    fun list(game: Entry, done: (String) -> Unit) {
        listChecked(game) { ok, text ->
            if (ok || text.isNotEmpty()) done(text)
        }
    }

    fun listChecked(game: Entry, done: (ok: Boolean, text: String) -> Unit) {
        val user = account.username()
        if (user.isEmpty()) {
            postMain { done(false, "Connect RetroAchievements.") }
            return
        }
        val id = ids.getInt(game.key, 0)
        if (id == 0) {
            postMain { done(false, "No matched set for this ROM.") }
            return
        }
        val ticket = generation
        val task = Runnable {
            if (ticket != generation) {
                main.post { done(false, "") }
                return@Runnable
            }
            val cacheFile = badgeCacheFile(user, id)
            try {
                val raw = request("GetGameInfoAndUserProgress", "g=" + id)
                val response = JSONObject(raw)
                val parsed = parseBadgeList(response)
                try {
                    writeAtomic(cacheFile, raw.toByteArray(StandardCharsets.UTF_8))
                } catch (_: IOException) {}
                main.post {
                    if (ticket != generation) {
                        done(false, "")
                        return@post
                    }
                    val before = earned.getInt("game/$id", 0)
                    val edit =
                        earned.edit()
                            .putInt("game/$id", parsed.awarded)
                            .putInt("hc/$id", parsed.hardcore)
                            .putInt(
                                "total",
                                maxOf(0, earned.getInt("total", 0) + parsed.awarded - before),
                            )
                    if (parsed.award.isNotEmpty()) edit.putString("award/$id", parsed.award)
                    else edit.remove("award/$id")
                    edit.apply()
                    ids.edit().putInt("total/$id", parsed.total).apply()
                    done(true, parsed.text)
                    updateProgress()
                }
            } catch (failure: Exception) {
                if (ticket != generation) {
                    main.post { done(false, "") }
                    return@Runnable
                }
                val cached =
                    if (isCacheableFailure(failure)) readCachedBadges(cacheFile) else null
                if (cached != null) {
                    val offlineText = formatOfflineBadges(cached.text)
                    main.post {
                        if (ticket != generation) done(false, "")
                        else done(true, offlineText)
                    }
                } else {
                    val message = error(failure)
                    main.post {
                        if (ticket != generation) done(false, "")
                        else done(false, message)
                    }
                }
            }
        }
        try {
            worker.execute(task)
        } catch (_: RejectedExecutionException) {
            main.post { done(false, "") }
        }
    }

    internal class Denied : IOException()

    internal class Limited : IOException()

    internal class Unavailable(val code: Int = 0) : IOException()

    private fun request(api: String, args: String): String {
        val creds =
            account.snapshot()
                ?: throw Account.KeystoreException(IllegalStateException("Account not signed in"))
        return requestWith(creds, api, args)
    }

    private fun requestWith(creds: Account.Credentials, api: String, args: String): String {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < rateLimitedUntilMs) {
            throw Limited()
        }
        val delay = nextRequest - now
        if (delay > 0) {
            Thread.sleep(delay)
        }
        nextRequest = android.os.SystemClock.elapsedRealtime() + 1250
        var query = args + "&y=" + Uri.encode(creds.apiKey)
        if (api != "GetGameList") {
            query += "&u=" + Uri.encode(creds.username)
        }
        val url =
            java.net.URI.create("https://retroachievements.org/API/API_" + api + ".php?" + query)
                .toURL()
        val connection = url.openConnection() as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10000
        connection.readTimeout = 20000
        connection.setRequestProperty("User-Agent", userAgent)
        try {
            val code = connection.responseCode
            when (classifyHttpStatus(code)) {
                HttpStatus.OK -> {}
                HttpStatus.DENIED -> throw Denied()
                HttpStatus.LIMITED -> {
                    val retryMs = parseRetryAfterMs(connection.getHeaderField("Retry-After"))
                    rateLimitedUntilMs = android.os.SystemClock.elapsedRealtime() + retryMs
                    throw Limited()
                }
                HttpStatus.UNAVAILABLE -> throw Unavailable(code)
            }
            connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16384)
                while (true) {
                    val n = input.read(buffer)
                    if (n == -1) break
                    if (out.size() + n > MAX_RESPONSE_BYTES) throw IOException()
                    out.write(buffer, 0, n)
                }
                return out.toString("UTF-8")
            }
        } finally {
            connection.disconnect()
        }
    }

    fun close() {
        generation++
        worker.shutdownNow()
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 32 * 1024 * 1024
        private const val WEEK: Long = 7L * 86400000
        private const val FRESH_MS: Long = 300_000L
        private const val DEFAULT_RETRY_AFTER_MS: Long = 60_000L
        private const val MIN_RETRY_AFTER_MS: Long = 1_000L
        private const val MAX_RETRY_AFTER_MS: Long = 3_600_000L
        private const val MAX_PAGES = 200
        private const val FALLBACK_VERSION = "0.7.3"
        private const val OFFLINE_HEADER = "Showing cached achievements (offline)"
        private val HEX = "0123456789abcdef".toCharArray()

        internal data class BadgeList(
            val text: String,
            val awarded: Int,
            val total: Int,
            val hardcore: Int = 0,
            val award: String = "",
        )

        internal fun isFresh(now: Long, last: Long): Boolean =
            now >= last && (now - last) in 0 until FRESH_MS

        internal fun syncPlan(
            manual: Boolean,
            nowMs: Long,
            progressTime: Long,
            matchTime: Long,
            savedFingerprint: String?,
            currentFingerprint: String,
        ): SyncPlan {
            if (manual) return SyncPlan(syncProgress = true, matchLibrary = true)
            val progressFresh = isFresh(nowMs, progressTime)
            val matchFresh =
                savedFingerprint == currentFingerprint &&
                    matchTime > 0L &&
                    nowMs >= matchTime
            return SyncPlan(
                syncProgress = !progressFresh,
                matchLibrary = !matchFresh || !progressFresh,
            )
        }

        internal fun classifyHttpStatus(code: Int): HttpStatus =
            when (code) {
                200 -> HttpStatus.OK
                401,
                403 -> HttpStatus.DENIED
                429 -> HttpStatus.LIMITED
                else -> HttpStatus.UNAVAILABLE
            }

        internal fun parseRetryAfterMs(
            header: String?,
            nowMs: Long = System.currentTimeMillis(),
        ): Long {
            val trimmed = header?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT_RETRY_AFTER_MS
            trimmed.toLongOrNull()?.let { seconds ->
                if (seconds <= 0L) return DEFAULT_RETRY_AFTER_MS
                return (seconds * 1000L).coerceIn(MIN_RETRY_AFTER_MS, MAX_RETRY_AFTER_MS)
            }
            return try {
                val targetMs =
                    ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant()
                        .toEpochMilli()
                val delta = targetMs - nowMs
                if (delta <= 0L) DEFAULT_RETRY_AFTER_MS
                else delta.coerceIn(MIN_RETRY_AFTER_MS, MAX_RETRY_AFTER_MS)
            } catch (_: DateTimeParseException) {
                DEFAULT_RETRY_AFTER_MS
            }
        }

        internal fun buildUserAgent(context: Context): String {
            val version =
                try {
                    context.packageManager
                        .getPackageInfo(
                            context.packageName,
                            PackageManager.PackageInfoFlags.of(0L),
                        )
                        .versionName
                        ?.takeIf { it.isNotBlank() }
                } catch (_: Exception) {
                    null
                } ?: FALLBACK_VERSION
            return "KiraKira/$version (Android handheld frontend)"
        }

        // Validate the whole response before it can replace a working offline catalog.
        private fun parseCatalog(raw: String): JSONArray {
            val catalog = JSONArray(raw)
            var hasHashes = false
            for (i in 0 until catalog.length()) {
                val game = catalog.getJSONObject(i)
                if (game.optInt("ID") <= 0) throw JSONException("Invalid game ID")
                if (game.isNull("Hashes")) continue
                val hashes = game.getJSONArray("Hashes")
                for (j in 0 until hashes.length()) {
                    if ((hashes.opt(j) as? String).isNullOrBlank()) throw JSONException("Invalid hash")
                    hasHashes = true
                }
            }
            if (!hasHashes) throw IOException("No hashes in catalog")
            return catalog
        }

        private fun readCachedCatalog(cache: File): JSONArray? {
            if (!cache.isFile) return null
            return try {
                parseCatalog(cache.readCacheText(MAX_RESPONSE_BYTES))
            } catch (_: JSONException) {
                null
            } catch (_: IOException) {
                null
            }
        }

        internal fun loadCatalog(cache: File, nowMs: Long, fetch: () -> String): JSONArray {
            val age = nowMs - cache.lastModified()
            if (cache.isFile && age in 0 until WEEK) {
                readCachedCatalog(cache)?.let { return it }
            }
            try {
                val response = fetch()
                val catalog = parseCatalog(response)
                try {
                    writeAtomic(cache, response.toByteArray(StandardCharsets.UTF_8))
                } catch (_: IOException) {}
                return catalog
            } catch (failure: Exception) {
                if (!isCacheableFailure(failure)) throw failure
                readCachedCatalog(cache)?.let { return it }
                throw failure
            }
        }

        internal fun accountHash(username: String): String {
            val digest =
                try {
                    MessageDigest.getInstance("SHA-256")
                } catch (impossible: NoSuchAlgorithmException) {
                    throw AssertionError(impossible)
                }
            val bytes =
                digest.digest(username.lowercase(Locale.ROOT).toByteArray(StandardCharsets.UTF_8))
            val out = StringBuilder(16)
            for (i in 0 until 8) {
                val v = bytes[i].toInt() and 0xff
                out.append(HEX[v ushr 4])
                out.append(HEX[v and 0x0f])
            }
            return out.toString()
        }

        internal fun readCachedBadges(cacheFile: File): BadgeList? {
            if (!cacheFile.isFile) return null
            return try {
                val raw = cacheFile.readCacheText(MAX_RESPONSE_BYTES)
                parseBadgeList(JSONObject(raw))
            } catch (_: IOException) {
                null
            } catch (_: JSONException) {
                null
            }
        }

        internal fun formatOfflineBadges(text: String): String =
            if (text.isEmpty()) OFFLINE_HEADER else "$OFFLINE_HEADER\n\n$text"

        internal fun prepareCachePrune(
            games: List<Entry>,
            hashes: SharedPreferences,
            ids: SharedPreferences,
        ): () -> Unit {
            val activeStamps = HashSet<String>(games.size)
            val activeKeys = HashSet<String>(games.size)
            for (game in games) {
                val rom = game.rom ?: continue
                activeKeys.add(game.key)
                activeStamps.add(hashStamp(game.system, game.key, rom))
            }
            var hashEdits: SharedPreferences.Editor? = null
            for (key in hashes.all.keys) {
                if (key !in activeStamps) {
                    hashEdits = (hashEdits ?: hashes.edit()).remove(key)
                }
            }

            val allIds = ids.all
            val referencedIds = HashSet<Int>()
            var idEdits: SharedPreferences.Editor? = null
            for ((key, value) in allIds) {
                if (key == "fingerprint" || key == "matchTime" || key.startsWith("total/")) continue
                if (key in activeKeys) {
                    val gameId = (value as? Number)?.toInt() ?: 0
                    if (gameId != 0) referencedIds.add(gameId)
                } else {
                    idEdits = (idEdits ?: ids.edit()).remove(key)
                }
            }
            for (key in allIds.keys) {
                if (!key.startsWith("total/")) continue
                val gameId = key.removePrefix("total/").toIntOrNull()
                if (gameId == null || gameId !in referencedIds) {
                    idEdits = (idEdits ?: ids.edit()).remove(key)
                }
            }
            return {
                hashEdits?.apply()
                idEdits?.apply()
            }
        }

        internal fun libraryFingerprint(games: List<Entry>): String =
            fingerprint(
                games.map { game ->
                    RomStamp(game.key, game.resolvedRomSize(), game.resolvedRomLastModified())
                }
            )

        internal fun fingerprint(stamps: List<RomStamp>): String {
            val digest =
                try {
                    MessageDigest.getInstance("SHA-256")
                } catch (impossible: NoSuchAlgorithmException) {
                    throw AssertionError(impossible)
                }
            val sorted =
                stamps.sortedWith(compareBy<RomStamp>({ it.key }, { it.length }, { it.modified }))
            val buf = ByteBuffer.allocate(8)
            buf.putInt(0, sorted.size)
            digest.update(buf.array(), 0, 4)
            for (stamp in sorted) {
                val keyBytes = stamp.key.toByteArray(StandardCharsets.UTF_8)
                buf.putInt(0, keyBytes.size)
                digest.update(buf.array(), 0, 4)
                digest.update(keyBytes)
                buf.putLong(0, stamp.length)
                digest.update(buf.array(), 0, 8)
                buf.putLong(0, stamp.modified)
                digest.update(buf.array(), 0, 8)
            }
            val out = StringBuilder(64)
            for (b in digest.digest()) {
                val v = b.toInt() and 0xff
                out.append(HEX[v ushr 4])
                out.append(HEX[v and 0x0f])
            }
            return out.toString()
        }

        private fun hashStamp(
            system: Platform?,
            key: String,
            rom: File,
            romSize: Long = -1L,
            romLastModified: Long = -1L,
        ): String {
            val size = if (romSize >= 0L) romSize else rom.length()
            val modified = if (romLastModified >= 0L) romLastModified else rom.lastModified()
            val stamp = "$key/$size/$modified"
            // Only these platforms need rehashing after correcting header handling.
            return when (system?.let { RomHash.canonicalSystem(it.folder) }) {
                "atarilynx", "pcengine" -> "$stamp/v2"
                else -> stamp
            }
        }

        internal fun resolveRomHash(
            system: Platform,
            key: String,
            rom: File,
            hashes: SharedPreferences,
            forceRehash: Boolean,
            romSize: Long = -1L,
            romLastModified: Long = -1L,
            batchEditor: (() -> SharedPreferences.Editor)? = null,
        ): String? {
            val stamp = hashStamp(system, key, rom, romSize, romLastModified)
            var hash = if (forceRehash) null else hashes.getString(stamp, null)
            if (hash == null) {
                hash =
                    try {
                        RomHash.compute(system, rom)
                    } catch (_: IOException) {
                        if (forceRehash) {
                            if (batchEditor != null) batchEditor().remove(stamp)
                            else hashes.edit().remove(stamp).apply()
                        }
                        return null
                    }
                if (batchEditor != null) {
                    batchEditor().putString(stamp, hash)
                } else {
                    hashes.edit().putString(stamp, hash).apply()
                }
            }
            return hash
        }

        internal fun fetchCompletionProgress(
            fetchPage: (offset: Long) -> JSONObject,
            shouldContinue: () -> Boolean = { true },
        ): Pair<LinkedHashMap<Int, Int>, Int> {
            val (details, totalAwarded) = fetchCompletionDetails(fetchPage, shouldContinue)
            val seen = linkedMapOf<Int, Int>()
            for ((id, progress) in details) {
                seen[id] = progress.awarded
            }
            return seen to totalAwarded
        }

        internal fun fetchCompletionDetails(
            fetchPage: (offset: Long) -> JSONObject,
            shouldContinue: () -> Boolean = { true },
        ): Pair<LinkedHashMap<Int, GameProgress>, Int> {
            val seen = linkedMapOf<Int, GameProgress>()
            var offset = 0L
            var pages = 0
            while (true) {
                if (!shouldContinue()) throw InterruptedException()
                val response = fetchPage(offset)
                val total = response.progressInt("Total")
                val games = response.getJSONArray("Results")
                if (games.length() == 0) {
                    if (offset < total.toLong()) {
                        throw IOException("Incomplete RetroAchievements progress")
                    }
                    break
                }
                collectCompletionDetails(games, seen)
                offset += games.length().toLong()
                if (offset >= total.toLong()) break
                pages++
                if (pages >= MAX_PAGES) {
                    throw IOException("Too many RetroAchievements progress pages")
                }
            }
            var totalAwarded = 0L
            for ((_, detail) in seen) {
                totalAwarded += detail.awarded.toLong()
                if (totalAwarded > Int.MAX_VALUE.toLong()) {
                    throw IOException("Achievement total overflow")
                }
            }
            return seen to totalAwarded.toInt()
        }

        private fun validateCompletionProbe(response: JSONObject) {
            response.progressInt("Total")
            response.getJSONArray("Results")
        }

        // JSONObject.getInt can wrap a Long or truncate a fraction before validation.
        private fun JSONObject.progressInt(field: String): Int =
            getString(field).toIntOrNull()?.takeIf { it >= 0 }
                ?: throw IOException("Invalid RetroAchievements $field")

        private fun JSONObject.optProgressInt(field: String): Int {
            if (!has(field) || isNull(field)) return 0
            return progressInt(field)
        }

        internal fun collectCompletionPage(games: JSONArray, seen: MutableMap<Int, Int>) {
            for (i in 0 until games.length()) {
                val row = games.getJSONObject(i)
                seen[row.progressInt("GameID")] = row.progressInt("NumAwarded")
            }
        }

        private val unlockDate = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

        internal fun collectCompletionDetails(
            games: JSONArray,
            seen: MutableMap<Int, GameProgress>,
        ) {
            for (i in 0 until games.length()) {
                val row = games.getJSONObject(i)
                val id = row.progressInt("GameID")
                val awarded = row.progressInt("NumAwarded")
                val hardcore = row.optProgressInt("NumAwardedHardcore")
                val award =
                    if (!row.isNull("HighestAwardKind")) {
                        normalizeAward(row.optString("HighestAwardKind", ""))
                    } else {
                        ""
                    }
                val count = maxOf(awarded, hardcore)
                val title = if (row.isNull("Title")) "" else row.optString("Title").trim()
                val date = row.optString("MostRecentAwardedDate").substringBefore('T')
                val unlock =
                    if (count > 0 && title.isNotEmpty() && unlockDate.matches(date)) "$date  ·  $title"
                    else null
                seen[id] = GameProgress(count, hardcore, award, unlock)
            }
        }

        internal fun normalizeAward(kind: String): String =
            when (kind.lowercase(Locale.ROOT).trim()) {
                "mastered",
                "completed",
                "beaten-hardcore",
                "beaten-softcore" -> kind.lowercase(Locale.ROOT).trim()
                else -> ""
            }

        internal fun awardLabel(award: String): String =
            when (normalizeAward(award)) {
                "mastered" -> "Mastered"
                "completed" -> "Completed"
                "beaten-hardcore" -> "Beaten (Hardcore)"
                "beaten-softcore" -> "Beaten"
                else -> ""
            }

        internal fun formatProgress(score: Score): String {
            val base = "${score.earned} / ${score.total} earned"
            val label = awardLabel(score.award)
            if (label.isNotEmpty()) return "$base  ·  $label"
            if (score.hardcore > 0) return "$base (${score.hardcore} HC)"
            return base
        }

        internal fun parseBadgeList(response: JSONObject): BadgeList {
            val badges = response.optJSONObject("Achievements")
            val entries = mutableListOf<Pair<Int, String>>()
            var countedHardcore = 0
            if (badges != null) {
                for (key in badges.keys()) {
                    val badge = badges.getJSONObject(key)
                    val earnedHardcore =
                        !badge.isNull("DateEarnedHardcore") &&
                            badge.optString("DateEarnedHardcore", "").isNotEmpty()
                    val earnedSoftcore =
                        !badge.isNull("DateEarned") &&
                            badge.optString("DateEarned", "").isNotEmpty()
                    if (earnedHardcore) countedHardcore++
                    val tier =
                        when {
                            earnedHardcore -> 0
                            earnedSoftcore -> 1
                            else -> 2
                        }
                    val points = badge.getInt("Points")
                    val unit = if (points == 1) " pt" else " pts"
                    val mode = if (earnedHardcore) " (Hardcore)" else ""
                    val prefix = if (tier < 2) "✓  " else "○  "
                    entries.add(
                        tier to
                            (prefix +
                                badge.getString("Title") +
                                "   ·   " +
                                points +
                                unit +
                                mode +
                                "\n" +
                                badge.getString("Description"))
                    )
                }
            }
            entries.sortWith(compareBy({ it.first }, { it.second }))
            val rows = entries.map { it.second }
            val hardcore =
                when {
                    response.has("NumAwardedToUserHardcore") &&
                        !response.isNull("NumAwardedToUserHardcore") ->
                        response.optInt("NumAwardedToUserHardcore", countedHardcore)
                    response.has("NumAwardedHardcore") &&
                        !response.isNull("NumAwardedHardcore") ->
                        response.optInt("NumAwardedHardcore", countedHardcore)
                    else -> countedHardcore
                }
            val awarded = maxOf(response.optInt("NumAwardedToUser", 0), hardcore)
            val total = response.optInt("NumAchievements", badges?.length() ?: 0)
            val award =
                if (!response.isNull("HighestAwardKind")) {
                    normalizeAward(response.optString("HighestAwardKind", ""))
                } else {
                    ""
                }
            val label = awardLabel(award)
            val header =
                when {
                    label.isNotEmpty() && hardcore > 0 ->
                        "★ $label  ·  $awarded / $total earned ($hardcore hardcore)"
                    label.isNotEmpty() -> "★ $label  ·  $awarded / $total earned"
                    hardcore > 0 && rows.isNotEmpty() ->
                        "$awarded / $total earned  ·  $hardcore hardcore"
                    else -> ""
                }
            val text =
                when {
                    header.isEmpty() -> rows.joinToString("\n\n")
                    rows.isEmpty() -> header
                    else -> header + "\n\n" + rows.joinToString("\n\n")
                }
            return BadgeList(text, awarded, total, hardcore, award)
        }

        private fun isCacheableFailure(failure: Throwable): Boolean =
            failure !is Denied &&
                failure !is Account.KeystoreException &&
                failure !is InterruptedException

        internal fun error(failure: Throwable): String {
            if (failure is Account.KeystoreException) {
                return "RetroAchievements sign-in expired. Please sign in again."
            }
            if (failure is Denied) {
                return "RetroAchievements declined the request. Check the username and Web API key."
            }
            if (failure is Limited) {
                return "RetroAchievements is busy. Try syncing later."
            }
            return "RetroAchievements unavailable. Showing cached progress."
        }

        internal fun connectError(failure: Throwable): String {
            if (failure is IllegalArgumentException) {
                return "Could not save account. Check both fields."
            }
            if (failure is Account.KeystoreException) {
                return "Could not save account securely on this device."
            }
            if (failure is Denied) {
                return "RetroAchievements declined the request. Check the username and Web API key."
            }
            if (failure is Limited) {
                return "RetroAchievements is busy. Try syncing later."
            }
            if (failure is Unavailable && (failure.code == 400 || failure.code == 404 || failure.code == 422)) {
                return "Could not verify account. Check the username and Web API key."
            }
            return "Could not reach RetroAchievements. Check your connection."
        }
    }
}
