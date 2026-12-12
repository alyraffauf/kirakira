package town.aly.luma

import android.content.*
import android.net.Uri
import android.util.Log
import java.io.*
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.*
import java.util.concurrent.*
import java.util.function.Consumer
import javax.net.ssl.HttpsURLConnection
import org.json.*

class Achievements {
    private val home: Home
    @JvmField val account: Account
    private val ids: SharedPreferences
    private val hashes: SharedPreferences
    private val earned: SharedPreferences
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile private var generation = 0
    private var busy = false
    private var nextRequest = 0L
    @JvmField var status = "Connect RetroAchievements"

    constructor(home: Home) {
        this.home = home
        account = Account(home)
        ids = home.getSharedPreferences("sets", Context.MODE_PRIVATE)
        hashes = home.getSharedPreferences("hashes", Context.MODE_PRIVATE)
        earned = home.getSharedPreferences("earned", Context.MODE_PRIVATE)
        if (!account.username().isEmpty()) {
            status = "RetroAchievements  ·  " + account.username()
        }
    }

    fun total(): Int = if (account.username().isEmpty()) 0 else earned.getInt("total", 0)

    @JvmRecord data class Score(val earned: Int, val total: Int)

    fun score(e: Entry?): Achievements.Score? {
        if (e == null || e.rom == null || account.username().isEmpty()) return null
        val id = ids.getInt(e.key, 0)
        if (id == 0) return null
        return Score(earned.getInt("game/" + id, 0), ids.getInt("total/" + id, 0))
    }

    fun progress(e: Entry?): String {
        val score = score(e)
        return if (score == null) "" else "${score.earned} / ${score.total} earned"
    }

    fun connect(user: String, key: String) {
        val ticket = ++generation
        busy = false
        worker.execute({
            try {
                account.save(user, key)
                home.main.post({
                    if (ticket != generation) return@post
                    earned.edit().clear().apply()
                    refresh(true)
                })
            } catch (_: Exception) {
                home.main.post({ home.message("Could not save account. Check both fields.") })
            }
        })
    }

    fun disconnect() {
        generation++
        busy = false
        account.clear()
        earned.edit().clear().apply()
        status = "Connect RetroAchievements"
        home.updateProgress()
    }

    fun refresh(manual: Boolean) {
        if (account.username().isEmpty() || !home.browser.loaded() || busy) return
        val library = home.browser.library
        if (
            !manual &&
                System.currentTimeMillis() - earned.getLong("time", 0L) < 300000 &&
                ids.getInt("count", -1) == library.games.size
        )
            return
        busy = true
        val ticket = generation
        status = "Syncing RetroAchievements…"
        worker.execute({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            var message: String
            try {
                val total = syncProgress(ticket)
                var matched = 0
                for (system in library.systems) {
                    if (ticket != generation) return@execute
                    val platform = system.system ?: continue
                    if (platform.consoleId == 0) continue
                    matched += match(platform, library.games)
                    home.main.post(home::updateProgress)
                }
                ids.edit().putInt("count", library.games.size).apply()
                message = "RetroAchievements  ·  " + matched + " matched  ·  " + total + " played"
            } catch (failure: Exception) {
                message = error(failure)
            }
            val result = message
            home.main.post({
                if (ticket != generation) return@post
                busy = false
                status = result
                Log.i("Luma", result)
                home.updateProgress()
                if (manual) {
                    home.message(result)
                }
            })
        })
    }

    private fun syncProgress(ticket: Int): Int {
        val updates = earned.edit().clear()
        var offset = 0
        var count = 0
        while (ticket == generation) {
            val response = JSONObject(request("GetUserCompletionProgress", "c=500&o=" + offset))
            val games = response.getJSONArray("Results")
            for (i in 0 until games.length()) {
                val row = games.getJSONObject(i)
                updates.putInt("game/" + row.getInt("GameID"), row.getInt("NumAwarded"))
                count += row.getInt("NumAwarded")
            }
            offset += games.length()
            if (games.length() == 0 || offset >= response.getInt("Total")) break
        }
        if (ticket == generation) {
            updates.putInt("total", count).putLong("time", System.currentTimeMillis()).apply()
        }
        return offset
    }

    private fun match(system: Platform, games: List<Entry>): Int {
        val local: MutableMap<String, MutableList<Entry>> = HashMap()
        for (item in games) {
            if (item.system !== system || item.rom == null) continue
            if (Thread.interrupted()) throw InterruptedException()
            val stamp = item.key + "/" + item.rom.length() + "/" + item.rom.lastModified()
            var hash: String? = hashes.getString(stamp, null)
            if (hash == null) {
                try {
                    hash = RomHash.compute(system, item.rom)
                } catch (_: IOException) {
                    continue
                }
                hashes.edit().putString(stamp, hash).apply()
            }
            local.getOrPut(hash) { ArrayList() }.add(item)
        }
        val catalog = catalog(system.consoleId)
        var matched = 0
        val save = ids.edit()
        for (e in games) {
            if (e.system === system) {
                save.remove(e.key)
            }
        }
        for (i in 0 until catalog.length()) {
            val game = catalog.getJSONObject(i)
            val list = game.optJSONArray("Hashes")
            if (list == null) continue
            for (j in 0 until list.length()) {
                val items = local.remove(list.getString(j).lowercase(Locale.ROOT))
                if (items == null) continue
                val id = game.getInt("ID")
                for (item in items) {
                    save.putInt(item.key, id)
                }
                save.putInt("total/" + id, game.getInt("NumAchievements"))
                matched += items.size
            }
        }
        save.apply()
        Log.i("Luma", system.label + " matched " + matched + " sets")
        return matched
    }

    private fun catalog(console: Int): JSONArray {
        val cache = File(home.getFilesDir(), "catalog-" + console + ".json")
        if (cache.isFile() && System.currentTimeMillis() - cache.lastModified() < WEEK) {
            try {
                return JSONArray(String(Files.readAllBytes(cache.toPath()), StandardCharsets.UTF_8))
            } catch (invalid: JSONException) {}
        }
        val response = request("GetGameList", "i=" + console + "&f=1&h=1")
        val catalog = JSONArray(response)
        if (catalog.length() == 0) throw IOException("Empty catalog")
        Files.write(cache.toPath(), response.toByteArray())
        return catalog
    }

    fun list(game: Entry, callback: Consumer<String>) {
        val id = ids.getInt(game.key, 0)
        if (id == 0) {
            callback.accept("No matched set for this ROM.")
            return
        }
        val ticket = generation
        worker.execute({
            var text: String
            try {
                val response = JSONObject(request("GetGameInfoAndUserProgress", "g=" + id))
                val badges = response.getJSONObject("Achievements")
                val rows: MutableList<String> = ArrayList()
                for (key in badges.keys()) {
                    val badge = badges.getJSONObject(key)
                    val unlocked =
                        !badge.isNull("DateEarned") || !badge.isNull("DateEarnedHardcore")
                    val points = badge.getInt("Points")
                    rows.add(
                        ((if (unlocked) "✓  " else "○  ")) +
                            badge.getString("Title") +
                            "   ·   " +
                            points +
                            ((if (points == 1) " pt\n" else " pts\n")) +
                            badge.getString("Description")
                    )
                }
                rows.sortWith(compareBy({ !it.startsWith("✓") }, { it }))
                text = rows.joinToString("\n\n")
                if (ticket == generation) {
                    val awarded = response.getInt("NumAwardedToUser")
                    val before = earned.getInt("game/" + id, 0)
                    earned
                        .edit()
                        .putInt("game/" + id, awarded)
                        .putInt("total", maxOf(0, earned.getInt("total", 0) + awarded - before))
                        .apply()
                    ids.edit()
                        .putInt("total/" + id, response.optInt("NumAchievements", badges.length()))
                        .apply()
                }
            } catch (failure: Exception) {
                text = error(failure)
            }
            val result = text
            home.main.post({
                if (ticket == generation) {
                    callback.accept(result)
                    home.updateProgress()
                }
            })
        })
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
        if (!(api == "GetGameList")) {
            query += "&u=" + Uri.encode(account.username())
        }
        val url =
            java.net.URI.create("https://retroachievements.org/API/API_" + api + ".php?" + query)
                .toURL()
        val connection = (url.openConnection() as HttpsURLConnection)
        connection.setInstanceFollowRedirects(false)
        connection.setConnectTimeout(10000)
        connection.setReadTimeout(20000)
        connection.setRequestProperty("User-Agent", "Luma/0.5 (Android handheld frontend)")
        try {
            val code = connection.getResponseCode()
            if (code == 401 || code == 403 || code == 400 || code == 404) throw Denied()
            if (code == 429) throw Limited()
            if (code != 200) throw IOException()
            connection.getInputStream().use { input ->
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

        private fun error(failure: Exception): String {
            if (failure is Denied)
                return "RetroAchievements declined the request. Check the username and Web API key."
            if (failure is Limited) return "RetroAchievements is busy. Try syncing later."
            return "RetroAchievements unavailable. Showing cached progress."
        }
    }
}
