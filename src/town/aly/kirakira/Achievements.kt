package town.aly.kirakira

import android.content.*
import android.net.Uri
import android.util.Log
import java.io.*
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.*
import java.util.concurrent.*
import javax.net.ssl.HttpsURLConnection
import org.json.*

class Achievements(private val home: Home) {
    val account = Account(home)
    private val ids = home.getSharedPreferences("sets", Context.MODE_PRIVATE)
    private val hashes = home.getSharedPreferences("hashes", Context.MODE_PRIVATE)
    private val earned = home.getSharedPreferences("earned", Context.MODE_PRIVATE)
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile private var generation = 0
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

    data class Score(val earned: Int, val total: Int)

    internal data class RomStamp(val key: String, val length: Long, val modified: Long)

    fun score(e: Entry?): Score? {
        if (e?.rom == null || account.username().isEmpty()) return null
        val id = ids.getInt(e.key, 0)
        if (id == 0) return null
        return Score(earned.getInt("game/$id", 0), ids.getInt("total/$id", 0))
    }

    fun progress(e: Entry?): String {
        val score = score(e)
        return if (score == null) "" else "${score.earned} / ${score.total} earned"
    }

    // Account changes and progress writes share the main thread with disconnect().
    private fun publish(ticket: Int, action: () -> Unit) {
        home.main.post { if (ticket == generation) action() }
    }

    fun connect(user: String, key: String) {
        val ticket = ++generation
        busy = true
        worker.execute {
            try {
                val change = account.prepareSave(user, key)
                publish(ticket) {
                    generation++
                    change.apply()
                    earned.edit().clear().apply()
                    busy = false
                    pendingRefresh = false
                    pendingManual = false
                    status = accountStatus()
                    home.updateProgress()
                    refresh(true)
                }
            } catch (_: Exception) {
                publish(ticket) {
                    busy = false
                    pendingRefresh = false
                    pendingManual = false
                    status = accountStatus()
                    home.message("Could not save account. Check both fields.")
                }
            }
        }
    }

    fun disconnect() {
        generation++
        busy = false
        pendingRefresh = false
        pendingManual = false
        account.clear()
        earned.edit().clear().apply()
        status = accountStatus()
        home.updateProgress()
    }

    fun refresh(manual: Boolean) {
        if (account.username().isEmpty() || !home.browser.loaded()) return
        if (busy) {
            pendingRefresh = true
            if (manual) pendingManual = true
            return
        }
        val library = home.browser.library
        val fingerprint = library.fingerprint.ifEmpty { libraryFingerprint(library.games) }
        if (
            !manual &&
                isFresh(System.currentTimeMillis(), earned.getLong("time", 0L)) &&
                ids.getString("fingerprint", null) == fingerprint
        )
            return
        busy = true
        val ticket = generation
        status = "Syncing RetroAchievements…"
        worker.execute {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            var message: String
            var succeeded = false
            try {
                val total = syncProgress(ticket)
                var matched = 0
                for (system in library.systems) {
                    if (ticket != generation) return@execute
                    val platform = system.system ?: continue
                    if (platform.consoleId == 0) continue
                    matched += match(platform, library.games, forceRehash = manual)
                    publish(ticket, home::updateProgress)
                }
                if (ticket != generation) return@execute
                succeeded = true
                message = "RetroAchievements  ·  " + matched + " matched  ·  " + total + " played"
            } catch (failure: Exception) {
                message = error(failure)
            }
            val result = message
            val markFresh = succeeded
            publish(ticket) {
                if (markFresh) {
                    earned.edit().putLong("time", System.currentTimeMillis()).apply()
                    ids.edit().putString("fingerprint", fingerprint).apply()
                }
                busy = false
                status = result
                Log.i("KiraKira", result)
                home.updateProgress()
                if (manual) {
                    home.message(result)
                }
                if (pendingRefresh) {
                    val runManual = pendingManual
                    pendingRefresh = false
                    pendingManual = false
                    refresh(runManual)
                }
            }
        }
    }

    private fun syncProgress(ticket: Int): Int {
        val (seen, totalAwarded) =
            fetchCompletionProgress(
                fetchPage = { offset ->
                    JSONObject(request("GetUserCompletionProgress", "c=500&o=" + offset))
                },
                shouldContinue = { ticket == generation },
            )
        if (ticket != generation) return 0
        val updates = earned.edit().clear()
        for ((gameId, awarded) in seen) {
            updates.putInt("game/$gameId", awarded)
        }
        updates.putInt("total", totalAwarded)
        publish(ticket) { updates.apply() }
        return seen.size
    }

    private fun match(system: Platform, games: List<Entry>, forceRehash: Boolean): Int {
        val local = hashMapOf<String, MutableList<Entry>>()
        for (item in games) {
            if (item.system !== system || item.rom == null) continue
            if (Thread.interrupted()) throw InterruptedException()
            val hash = resolveRomHash(system, item.key, item.rom, hashes, forceRehash) ?: continue
            local.getOrPut(hash) { ArrayList() }.add(item)
        }
        val save = ids.edit()
        for (e in games) {
            if (e.system === system) {
                save.remove(e.key)
            }
        }
        if (local.isEmpty()) {
            save.apply()
            return 0
        }
        val catalog = catalog(system.consoleId)
        var matched = 0
        for (i in 0 until catalog.length()) {
            val game = catalog.getJSONObject(i)
            val id = game.optInt("ID", 0)
            if (id == 0) continue
            val list = game.optJSONArray("Hashes")
            if (list == null) continue
            for (j in 0 until list.length()) {
                val items = local.remove(list.getString(j).lowercase(Locale.ROOT))
                if (items == null) continue
                for (item in items) {
                    save.putInt(item.key, id)
                }
                save.putInt("total/" + id, game.optInt("NumAchievements", 0))
                matched += items.size
            }
        }
        save.apply()
        Log.i("KiraKira", system.label + " matched " + matched + " sets")
        return matched
    }

    private fun catalog(console: Int): JSONArray {
        val cache = File(home.filesDir, "catalog-" + console + ".json")
        val age = System.currentTimeMillis() - cache.lastModified()
        if (cache.isFile() && age in 0 until WEEK) {
            try {
                val cached =
                    JSONArray(String(Files.readAllBytes(cache.toPath()), StandardCharsets.UTF_8))
                if (cached.length() > 0) return cached
            } catch (_: JSONException) {}
        }
        val response = request("GetGameList", "i=" + console + "&f=1&h=1")
        val catalog = JSONArray(response)
        if (catalog.length() == 0) throw IOException("Empty catalog")
        Files.write(cache.toPath(), response.toByteArray())
        return catalog
    }

    fun list(game: Entry, callback: (String) -> Unit) {
        if (account.username().isEmpty()) {
            callback("Connect RetroAchievements.")
            return
        }
        val id = ids.getInt(game.key, 0)
        if (id == 0) {
            callback("No matched set for this ROM.")
            return
        }
        val ticket = generation
        worker.execute {
            try {
                val response = JSONObject(request("GetGameInfoAndUserProgress", "g=" + id))
                val parsed = parseBadgeList(response)
                publish(ticket) {
                    val before = earned.getInt("game/$id", 0)
                    earned.edit()
                        .putInt("game/$id", parsed.awarded)
                        .putInt("total", maxOf(0, earned.getInt("total", 0) + parsed.awarded - before))
                        .apply()
                    ids.edit().putInt("total/$id", parsed.total).apply()
                    callback(parsed.text)
                    home.updateProgress()
                }
            } catch (failure: Exception) {
                publish(ticket) { callback(error(failure)) }
            }
        }
    }

    private class Denied : IOException() {}

    private class Limited : IOException() {}

    private fun request(api: String, args: String): String {
        val delay = nextRequest - android.os.SystemClock.elapsedRealtime()
        if (delay > 0) {
            Thread.sleep(delay)
        }
        nextRequest = android.os.SystemClock.elapsedRealtime() + 1250
        var query = args + "&y=" + Uri.encode(account.apiKey())
        if (api != "GetGameList") {
            query += "&u=" + Uri.encode(account.username())
        }
        val url =
            java.net.URI.create("https://retroachievements.org/API/API_" + api + ".php?" + query)
                .toURL()
        val connection = url.openConnection() as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10000
        connection.readTimeout = 20000
        connection.setRequestProperty("User-Agent", "KiraKira/0.6 (Android handheld frontend)")
        try {
            val code = connection.responseCode
            if (code == 401 || code == 403 || code == 400 || code == 404) throw Denied()
            if (code == 429) throw Limited()
            if (code != 200) throw IOException()
            connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer: ByteArray = ByteArray(16384)
                while (true) {
                    val n = input.read(buffer)
                    if (n == -1) break
                    if (out.size() + n > 32 * 1024 * 1024) throw IOException()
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
        private const val WEEK: Long = 7L * 86400000
        private const val FRESH_MS: Long = 300_000L
        private const val MAX_PAGES = 200
        private val HEX = "0123456789abcdef".toCharArray()

        internal data class BadgeList(val text: String, val awarded: Int, val total: Int)

        internal fun isFresh(now: Long, last: Long): Boolean =
            now >= last && (now - last) in 0 until FRESH_MS

        internal fun libraryFingerprint(games: List<Entry>): String =
            fingerprint(
                games.map { game ->
                    val rom = game.rom
                    RomStamp(game.key, rom?.length() ?: -1L, rom?.lastModified() ?: -1L)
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

        internal fun resolveRomHash(
            system: Platform,
            key: String,
            rom: File,
            hashes: SharedPreferences,
            forceRehash: Boolean,
        ): String? {
            val stamp = key + "/" + rom.length() + "/" + rom.lastModified()
            var hash = if (forceRehash) null else hashes.getString(stamp, null)
            if (hash == null) {
                hash =
                    try {
                        RomHash.compute(system, rom)
                    } catch (_: IOException) {
                        if (forceRehash) hashes.edit().remove(stamp).apply()
                        return null
                    }
                hashes.edit().putString(stamp, hash).apply()
            }
            return hash
        }

        internal fun fetchCompletionProgress(
            fetchPage: (offset: Long) -> JSONObject,
            shouldContinue: () -> Boolean = { true },
        ): Pair<LinkedHashMap<Int, Int>, Int> {
            val seen = linkedMapOf<Int, Int>()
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
                collectCompletionPage(games, seen)
                offset += games.length().toLong()
                if (offset >= total.toLong()) break
                pages++
                if (pages >= MAX_PAGES) {
                    throw IOException("Too many RetroAchievements progress pages")
                }
            }
            var totalAwarded = 0L
            for ((_, awarded) in seen) {
                totalAwarded += awarded.toLong()
                if (totalAwarded > Int.MAX_VALUE.toLong()) {
                    throw IOException("Achievement total overflow")
                }
            }
            return seen to totalAwarded.toInt()
        }

        // JSONObject.getInt can wrap a Long or truncate a fraction before validation.
        private fun JSONObject.progressInt(field: String): Int =
            getString(field).toIntOrNull()?.takeIf { it >= 0 }
                ?: throw IOException("Invalid RetroAchievements $field")

        internal fun collectCompletionPage(games: JSONArray, seen: MutableMap<Int, Int>) {
            for (i in 0 until games.length()) {
                val row = games.getJSONObject(i)
                seen[row.progressInt("GameID")] = row.progressInt("NumAwarded")
            }
        }

        internal fun parseBadgeList(response: JSONObject): BadgeList {
            val badges = response.optJSONObject("Achievements")
            val rows = mutableListOf<String>()
            if (badges != null) {
                for (key in badges.keys()) {
                    val badge = badges.getJSONObject(key)
                    val unlocked =
                        !badge.isNull("DateEarned") || !badge.isNull("DateEarnedHardcore")
                    val points = badge.getInt("Points")
                    rows.add(
                        (if (unlocked) "✓  " else "○  ") +
                            badge.getString("Title") +
                            "   ·   " +
                            points +
                            (if (points == 1) " pt\n" else " pts\n") +
                            badge.getString("Description")
                    )
                }
            }
            rows.sortWith(compareBy({ !it.startsWith("✓") }, { it }))
            val awarded = response.optInt("NumAwardedToUser", 0)
            val total = response.optInt("NumAchievements", badges?.length() ?: 0)
            return BadgeList(rows.joinToString("\n\n"), awarded, total)
        }

        private fun error(failure: Exception): String {
            if (failure is Denied)
                return "RetroAchievements declined the request. Check the username and Web API key."
            if (failure is Limited) return "RetroAchievements is busy. Try syncing later."
            return "RetroAchievements unavailable. Showing cached progress."
        }
    }
}
