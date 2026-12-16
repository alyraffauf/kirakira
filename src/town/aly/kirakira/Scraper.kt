package town.aly.kirakira

import android.graphics.BitmapFactory
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Lightweight, zero-dependency on-device artwork & metadata scraper.
 * Supports SteamGridDB (API v2) and ScreenScraper (API v2), writing solely into
 * KiraKira's app-private directories while keeping ES-DE and ROM folders read-only.
 */
class Scraper(private val home: Home) {
    val account = ScraperAccount(home)
    val store = ScraperStore(home.filesDir)

    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(
            {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                runnable.run()
            },
            "KiraKira-Scraper",
        )
    }
    private val userAgent: String by lazy { Achievements.buildUserAgent(home) }
    private val sgdbLimiter = RateLimiter(SGDB_MIN_SPACING_MS)
    private val ssLimiter = RateLimiter(SS_MIN_SPACING_MS)
    private val generation = AtomicInteger(0)

    private class OperationHandle(val ticket: Int) {
        val cancelled = AtomicBoolean(false)
        val connection = java.util.concurrent.atomic.AtomicReference<HttpsURLConnection?>(null)

        fun cancel() {
            cancelled.set(true)
            connection.getAndSet(null)?.let { conn ->
                try {
                    conn.disconnect()
                } catch (_: Exception) {}
            }
        }
    }

    private val liveOperations = HashSet<OperationHandle>()

    @Volatile private var activeBatch: OperationHandle? = null

    val batchRunning: Boolean
        get() = activeBatch != null

    @Volatile var connecting: Boolean = false
        private set

    @Volatile var statusText: String = ""
        private set

    @Volatile private var lastBatchSummary: String = ""

    private fun registerOperation(handle: OperationHandle) {
        synchronized(liveOperations) { liveOperations.add(handle) }
    }

    private fun unregisterOperation(handle: OperationHandle) {
        synchronized(liveOperations) { liveOperations.remove(handle) }
    }

    private fun cancelAllOperations() {
        val snapshot =
            synchronized(liveOperations) {
                val copy = liveOperations.toList()
                liveOperations.clear()
                copy
            }
        for (op in snapshot) {
            op.cancel()
        }
    }

    data class MediaCandidate(
        val url: String,
        val extension: String,
    )

    data class ScreenScraperResult(
        val cover: MediaCandidate?,
        val hero: MediaCandidate?,
        val logo: MediaCandidate?,
        val metadata: Map<String, String>,
    )

    data class GameScrapeResult(
        val cover: File? = null,
        val hero: File? = null,
        val logo: File? = null,
        val metadata: Map<String, String> = emptyMap(),
        val coverUpdated: Boolean = false,
        val heroUpdated: Boolean = false,
        val logoUpdated: Boolean = false,
        val metadataUpdated: Boolean = false,
        val error: String? = null,
        val fatalProviderError: Boolean = false,
        val fatalSteamGridDb: Boolean = false,
        val fatalScreenScraper: Boolean = false,
        val fatalErrorMessage: String? = null,
        val cancelled: Boolean = false,
    ) {
        val anyArtworkUpdated: Boolean get() = coverUpdated || heroUpdated || logoUpdated
        val anyUpdated: Boolean get() = anyArtworkUpdated || metadataUpdated

        fun merge(newer: GameScrapeResult): GameScrapeResult {
            val mergedMeta =
                if (metadataUpdated && newer.metadataUpdated) {
                    LinkedHashMap(metadata).apply { putAll(newer.metadata) }
                } else if (newer.metadataUpdated) {
                    newer.metadata
                } else {
                    metadata
                }
            return GameScrapeResult(
                cover = if (newer.coverUpdated) newer.cover else cover,
                hero = if (newer.heroUpdated) newer.hero else hero,
                logo = if (newer.logoUpdated) newer.logo else logo,
                metadata = mergedMeta,
                coverUpdated = coverUpdated || newer.coverUpdated,
                heroUpdated = heroUpdated || newer.heroUpdated,
                logoUpdated = logoUpdated || newer.logoUpdated,
                metadataUpdated = metadataUpdated || newer.metadataUpdated,
                error = newer.error ?: error,
                fatalProviderError = fatalProviderError || newer.fatalProviderError,
                fatalSteamGridDb = fatalSteamGridDb || newer.fatalSteamGridDb,
                fatalScreenScraper = fatalScreenScraper || newer.fatalScreenScraper,
                fatalErrorMessage = newer.fatalErrorMessage ?: fatalErrorMessage,
                cancelled = newer.cancelled,
            )
        }
    }

    private data class LoadedCredentials(
        val sgdbKey: String?,
        val ssCreds: ScraperAccount.ScreenScraperCredentials?,
        val warning: String?,
    )

    private fun loadCredentials(): LoadedCredentials {
        var sgdbKey: String? = null
        var ssCreds: ScraperAccount.ScreenScraperCredentials? = null
        val warnings = ArrayList<String>(2)
        try {
            sgdbKey = account.steamGridDbKey()
        } catch (_: ScraperAccount.KeystoreException) {
            warnings.add("SteamGridDB sign-in expired. Please reconnect.")
        }
        try {
            ssCreds = account.screenScraper()
        } catch (_: ScraperAccount.KeystoreException) {
            warnings.add("ScreenScraper sign-in expired. Please reconnect.")
        }
        val warning =
            when (warnings.size) {
                2 -> "Scraper credentials expired. Please reconnect."
                1 -> warnings[0]
                else -> null
            }
        return LoadedCredentials(sgdbKey = sgdbKey, ssCreds = ssCreds, warning = warning)
    }

    internal enum class HttpStatus {
        OK,
        NOT_FOUND,
        DENIED,
        LIMITED,
        UNAVAILABLE,
    }

    internal class Denied(val provider: String) : IOException("$provider credentials declined")

    internal class NotFound : IOException("Game not found")

    internal class Limited(val provider: String, val retryAfterMs: Long = DEFAULT_RETRY_AFTER_MS) :
        IOException("$provider rate limited")

    internal class Unavailable(val provider: String, val code: Int = 0) :
        IOException("$provider unavailable ($code)")

    internal interface Transport {
        fun getText(url: String, headers: Map<String, String> = emptyMap(), provider: String): String
        fun getBytes(url: String, maxBytes: Int = MAX_IMAGE_BYTES, provider: String = "CDN"): ByteArray
    }

    internal class RateLimiter(
        private val minSpacingMs: Long,
        private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
        private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    ) {
        private var nextAllowedMs = 0L
        private var backoffUntilMs = 0L

        @Synchronized
        fun acquire(shouldContinue: () -> Boolean = { true }) {
            val now = clockMs()
            if (backoffUntilMs > now) {
                val wait = backoffUntilMs - now
                if (wait > MAX_INLINE_WAIT_MS) {
                    throw Limited("Scraper", wait)
                }
                sleepCancellable(wait, shouldContinue)
            }
            val afterBackoff = clockMs()
            val gap = nextAllowedMs - afterBackoff
            if (gap > 0L) {
                sleepCancellable(gap, shouldContinue)
            }
            nextAllowedMs = clockMs() + minSpacingMs
        }

        @Synchronized
        fun recordRateLimit(retryAfterMs: Long) {
            val capped = retryAfterMs.coerceIn(MIN_RETRY_AFTER_MS, MAX_RETRY_AFTER_MS)
            val target = clockMs() + capped
            if (target > backoffUntilMs) {
                backoffUntilMs = target
            }
        }

        @Synchronized
        fun isBackedOffLong(): Boolean = backoffUntilMs - clockMs() > MAX_INLINE_WAIT_MS

        @Synchronized
        fun reset() {
            nextAllowedMs = 0L
            backoffUntilMs = 0L
        }

        private fun sleepCancellable(totalMs: Long, shouldContinue: () -> Boolean) {
            var remaining = totalMs
            while (remaining > 0L) {
                if (!shouldContinue()) throw InterruptedException("Cancelled")
                val slice = minOf(remaining, 200L)
                sleeper(slice)
                remaining -= slice
            }
        }
    }

    private fun transportFor(
        handle: OperationHandle,
        shouldContinue: () -> Boolean,
    ): Transport =
        object : Transport {
            override fun getText(
                url: String,
                headers: Map<String, String>,
                provider: String,
            ): String {
                val bytes =
                    httpGet(
                        url = url,
                        headers = headers,
                        provider = provider,
                        connectTimeoutMs = API_CONNECT_TIMEOUT_MS,
                        readTimeoutMs = API_READ_TIMEOUT_MS,
                        maxBytes = MAX_API_BYTES,
                        allowRedirects = false,
                        userAgent = userAgent,
                        activeConnection = handle.connection,
                        shouldContinue = shouldContinue,
                    )
                return String(bytes, StandardCharsets.UTF_8)
            }

            override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray =
                httpGet(
                    url = url,
                    headers = emptyMap(),
                    provider = provider,
                    connectTimeoutMs = IMAGE_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = IMAGE_READ_TIMEOUT_MS,
                    maxBytes = maxBytes,
                    allowRedirects = true,
                    userAgent = userAgent,
                    activeConnection = handle.connection,
                    shouldContinue = shouldContinue,
                )
        }

    fun hasAnyProvider(): Boolean = account.hasAnyProvider()

    fun hasScrapedMedia(entry: Entry): Boolean =
        store.isScrapedFile(entry.cover) ||
            store.isScrapedFile(entry.hero) ||
            store.isScrapedFile(entry.logo)

    fun summaryStatus(): String {
        if (batchRunning && statusText.isNotEmpty()) return statusText
        if (connecting && statusText.isNotEmpty()) return statusText
        if (lastBatchSummary.isNotEmpty()) return lastBatchSummary
        val sgdb = account.hasSteamGridDb()
        val ss = account.hasScreenScraper()
        return when {
            sgdb && ss -> "SteamGridDB & ScreenScraper connected"
            sgdb -> "SteamGridDB connected"
            ss -> "ScreenScraper (${account.screenScraperUsername()}) connected"
            else -> "Connect SteamGridDB or ScreenScraper to fetch missing art"
        }
    }

    fun connectSteamGridDb(apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            home.message("Enter a SteamGridDB API key.")
            return
        }
        val ticket = generation.incrementAndGet()
        val handle = OperationHandle(ticket)
        registerOperation(handle)
        connecting = true
        statusText = "Checking SteamGridDB…"
        home.pages.statusChanged(Page.SCRAPER)
        try {
            worker.execute {
                val shouldRun = {
                    !handle.cancelled.get() &&
                        ticket == generation.get() &&
                        !Thread.currentThread().isInterrupted
                }
                try {
                    verifySteamGridDb(trimmed, transportFor(handle, shouldRun))
                    val editor = account.prepareSaveSteamGridDb(trimmed)
                    home.main.post {
                        if (ticket != generation.get() || home.isDestroyed()) return@post
                        account.applySave(editor)
                        sgdbLimiter.reset()
                        connecting = false
                        statusText = ""
                        lastBatchSummary = ""
                        home.pages.statusChanged(Page.SCRAPER)
                        home.message("SteamGridDB connected.")
                    }
                } catch (failure: Exception) {
                    val msg = connectError("SteamGridDB", failure)
                    home.main.post {
                        if (ticket != generation.get() || home.isDestroyed()) return@post
                        connecting = false
                        statusText = ""
                        home.pages.statusChanged(Page.SCRAPER)
                        home.message(msg)
                    }
                } finally {
                    unregisterOperation(handle)
                }
            }
        } catch (_: RejectedExecutionException) {
            unregisterOperation(handle)
            connecting = false
            statusText = ""
        }
    }

    fun disconnectSteamGridDb() {
        generation.incrementAndGet()
        activeBatch = null
        cancelAllOperations()
        connecting = false
        statusText = ""
        lastBatchSummary = ""
        account.clearSteamGridDb()
        sgdbLimiter.reset()
        home.pages.statusChanged(Page.SCRAPER)
        home.message("SteamGridDB disconnected.")
    }

    fun connectScreenScraper(
        username: String,
        password: String,
        devId: String = "",
        devPassword: String = "",
    ) {
        val user = username.trim()
        val pass = password.trim()
        val dev = devId.trim()
        val devPass = devPassword.trim()
        if (user.isEmpty() || pass.isEmpty() || dev.isEmpty() || devPass.isEmpty()) {
            home.message("Enter ScreenScraper username, password, developer ID and developer password.")
            return
        }
        val ticket = generation.incrementAndGet()
        val handle = OperationHandle(ticket)
        registerOperation(handle)
        connecting = true
        statusText = "Checking ScreenScraper…"
        home.pages.statusChanged(Page.SCRAPER)
        val creds = ScraperAccount.ScreenScraperCredentials(user, pass, dev, devPass)
        try {
            worker.execute {
                val shouldRun = {
                    !handle.cancelled.get() &&
                        ticket == generation.get() &&
                        !Thread.currentThread().isInterrupted
                }
                try {
                    verifyScreenScraper(creds, transportFor(handle, shouldRun))
                    val editor = account.prepareSaveScreenScraper(user, pass, dev, devPass)
                    home.main.post {
                        if (ticket != generation.get() || home.isDestroyed()) return@post
                        account.applySave(editor)
                        ssLimiter.reset()
                        connecting = false
                        statusText = ""
                        lastBatchSummary = ""
                        home.pages.statusChanged(Page.SCRAPER)
                        home.message("ScreenScraper connected.")
                    }
                } catch (failure: Exception) {
                    val msg = connectError("ScreenScraper", failure)
                    home.main.post {
                        if (ticket != generation.get() || home.isDestroyed()) return@post
                        connecting = false
                        statusText = ""
                        home.pages.statusChanged(Page.SCRAPER)
                        home.message(msg)
                    }
                } finally {
                    unregisterOperation(handle)
                }
            }
        } catch (_: RejectedExecutionException) {
            unregisterOperation(handle)
            connecting = false
            statusText = ""
        }
    }

    fun disconnectScreenScraper() {
        generation.incrementAndGet()
        activeBatch = null
        cancelAllOperations()
        connecting = false
        statusText = ""
        lastBatchSummary = ""
        account.clearScreenScraper()
        ssLimiter.reset()
        home.pages.statusChanged(Page.SCRAPER)
        home.message("ScreenScraper disconnected.")
    }

    fun cancelBatch() {
        val batch = activeBatch ?: return
        batch.cancel()
        statusText = "Cancelling…"
        home.pages.statusChanged(Page.SCRAPER)
    }

    /**
     * On-demand single-game scrape (also supports explicit rescrape of KiraKira's scraped slots
     * while preserving curated ES-DE / Cocoon files).
     */
    fun scrapeSingle(entry: Entry, onUpdated: (Entry, GameScrapeResult) -> Unit) {
        if (entry.rom == null || entry.system == null) {
            home.message("Select a ROM game to scrape artwork.")
            return
        }
        if (!hasAnyProvider()) {
            home.message("Connect SteamGridDB or ScreenScraper in Settings → Library → Scraper.")
            return
        }
        val ticket = generation.get()
        val handle = OperationHandle(ticket)
        registerOperation(handle)
        home.message("Scraping ${entry.title}…")
        try {
            worker.execute {
                try {
                    val creds = loadCredentials()
                    if (creds.sgdbKey == null && creds.ssCreds == null) {
                        val msg = creds.warning ?: "Connect SteamGridDB or ScreenScraper first."
                        home.main.post {
                            if (ticket == generation.get() && !home.isDestroyed()) {
                                home.message(msg)
                            }
                        }
                        return@execute
                    }
                    val shouldRun = {
                        !handle.cancelled.get() &&
                            ticket == generation.get() &&
                            !Thread.currentThread().isInterrupted
                    }
                    val rawResult =
                        scrapeEntry(
                            entry = entry,
                            store = store,
                            transport = transportFor(handle, shouldRun),
                            steamGridKey = creds.sgdbKey,
                            screenScraper = creds.ssCreds,
                            allowRescrapeScrapedSlots = true,
                            sgdbLimiter = sgdbLimiter,
                            ssLimiter = ssLimiter,
                            shouldContinue = shouldRun,
                        )
                    val result =
                        if (creds.warning != null) {
                            rawResult.copy(
                                error =
                                    if (rawResult.anyUpdated) null
                                    else rawResult.error ?: creds.warning,
                                fatalErrorMessage = rawResult.fatalErrorMessage ?: creds.warning,
                            )
                        } else {
                            rawResult
                        }
                    home.main.post {
                        if (home.isDestroyed()) return@post
                        if (result.anyUpdated || (!result.cancelled && ticket == generation.get())) {
                            onUpdated(entry, result)
                        }
                    }
                } finally {
                    unregisterOperation(handle)
                }
            }
        } catch (_: RejectedExecutionException) {
            unregisterOperation(handle)
        }
    }

    /** Batch-scrapes games missing at least one artwork slot (cover, hero, or logo). */
    fun scrapeMissing(
        games: List<Entry>,
        onGameUpdated: (Entry, GameScrapeResult) -> Unit,
        onFinished: (String) -> Unit,
    ) {
        if (batchRunning) return
        if (!hasAnyProvider()) {
            home.message("Connect SteamGridDB or ScreenScraper first.")
            return
        }
        val targets =
            games.filter {
                it.rom != null &&
                    it.system != null &&
                    (it.cover == null || it.hero == null || it.logo == null)
            }
        if (targets.isEmpty()) {
            val msg = "All games already have artwork."
            lastBatchSummary = msg
            home.pages.statusChanged(Page.SCRAPER)
            home.message(msg)
            return
        }
        val ticket = generation.get()
        val batch = OperationHandle(ticket)
        activeBatch = batch
        registerOperation(batch)
        statusText = "Scraping 0 / ${targets.size}…"
        home.pages.statusChanged(Page.SCRAPER)
        try {
            worker.execute {
                try {
                    val creds = loadCredentials()
                    var sgdbKey = creds.sgdbKey
                    var ssCreds = creds.ssCreds
                    if (sgdbKey == null && ssCreds == null) {
                        val msg = creds.warning ?: "Scraper credentials expired. Please reconnect."
                        home.main.post {
                            if (activeBatch !== batch) return@post
                            activeBatch = null
                            statusText = ""
                            lastBatchSummary = msg
                            if (!home.isDestroyed()) {
                                home.pages.statusChanged(Page.SCRAPER)
                                onFinished(msg)
                            }
                        }
                        return@execute
                    }
                    var processed = 0
                    var updated = 0
                    var failed = 0
                    var stopReason: String? = null
                    var providerWarning: String? = creds.warning
                    val shouldRun = {
                        !batch.cancelled.get() &&
                            activeBatch === batch &&
                            ticket == generation.get() &&
                            !Thread.currentThread().isInterrupted
                    }
                    val batchTransport = transportFor(batch, shouldRun)
                    for (entry in targets) {
                        if (!shouldRun()) break
                        if (sgdbKey == null && ssCreds == null) break
                        val result =
                            scrapeEntry(
                                entry = entry,
                                store = store,
                                transport = batchTransport,
                                steamGridKey = sgdbKey,
                                screenScraper = ssCreds,
                                allowRescrapeScrapedSlots = false,
                                sgdbLimiter = sgdbLimiter,
                                ssLimiter = ssLimiter,
                                shouldContinue = shouldRun,
                            )
                        if (result.anyUpdated) {
                            updated++
                            home.main.post {
                                if (!home.isDestroyed()) onGameUpdated(entry, result)
                            }
                        } else if (!result.cancelled && result.error != null) {
                            failed++
                        }
                        if (result.cancelled) {
                            if (result.anyUpdated) processed++
                            break
                        }
                        processed++
                        if (result.fatalSteamGridDb) {
                            sgdbKey = null
                        }
                        if (result.fatalScreenScraper) {
                            ssCreds = null
                        }
                        if (result.fatalProviderError && providerWarning == null) {
                            providerWarning = result.fatalErrorMessage ?: result.error
                        }
                        if (sgdbKey == null && ssCreds == null && result.fatalProviderError) {
                            stopReason = result.fatalErrorMessage ?: result.error
                            break
                        }
                        val progressMsg =
                            "Scraping $processed / ${targets.size}  ·  $updated updated"
                        home.main.post {
                            if (activeBatch !== batch || home.isDestroyed()) return@post
                            statusText = progressMsg
                            home.pages.statusChanged(Page.SCRAPER)
                        }
                    }
                    val cancelled = batch.cancelled.get()
                    val summary =
                        when {
                            stopReason != null -> "$stopReason ($updated updated)"
                            cancelled -> "Cancelled  ·  $updated of $processed updated"
                            providerWarning != null ->
                                "Scraped $updated of ${targets.size}  ·  $providerWarning"
                            failed > 0 -> "Scraped $updated of ${targets.size}  ·  $failed skipped"
                            else -> "Scraped $updated of ${targets.size} games"
                        }
                    Log.i("KiraKira", "Scraper batch finished: $summary")
                    home.main.post {
                        if (activeBatch !== batch) return@post
                        activeBatch = null
                        statusText = ""
                        lastBatchSummary = summary
                        if (!home.isDestroyed()) {
                            home.pages.statusChanged(Page.SCRAPER)
                            onFinished(summary)
                        }
                    }
                } finally {
                    unregisterOperation(batch)
                }
            }
        } catch (_: RejectedExecutionException) {
            unregisterOperation(batch)
            if (activeBatch === batch) {
                activeBatch = null
                statusText = ""
            }
        }
    }

    fun close() {
        generation.incrementAndGet()
        activeBatch = null
        cancelAllOperations()
        worker.shutdownNow()
    }

    companion object {
        private const val SGDB_BASE = "https://www.steamgriddb.com/api/v2"
        private const val SS_BASE = "https://api.screenscraper.fr/api2"
        private const val API_CONNECT_TIMEOUT_MS = 10_000
        private const val API_READ_TIMEOUT_MS = 15_000
        private const val IMAGE_CONNECT_TIMEOUT_MS = 10_000
        private const val IMAGE_READ_TIMEOUT_MS = 20_000
        internal const val MAX_API_BYTES = 4 * 1024 * 1024
        internal const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
        private const val MAX_REDIRECTS = 3
        private const val SGDB_MIN_SPACING_MS = 350L
        private const val SS_MIN_SPACING_MS = 1_200L
        private const val DEFAULT_RETRY_AFTER_MS = 15_000L
        private const val MIN_RETRY_AFTER_MS = 1_000L
        private const val MAX_RETRY_AFTER_MS = 3_600_000L
        private const val MAX_INLINE_WAIT_MS = 10_000L
        private const val MAX_BACKOFF_ATTEMPTS = 3

        private val PAREN_TAGS = Regex("\\s*\\([^)]*\\)")
        private val BRACKET_TAGS = Regex("\\s*\\[[^]]*]")
        private val TRAILING_ARTICLE = Regex("^(.+?),\\s+(The|A|An)(\\s*[-:]\\s*.*)?$", RegexOption.IGNORE_CASE)
        private val WHITESPACE = Regex("\\s+")
        private val NON_ALNUM = Regex("[^a-z0-9]+")
        private val PURE_DIGITS = Regex("^\\d{1,10}$")
        private val STEAM_RUN_URL = Regex("steam://run(?:gameid)?/(\\d{1,10})", RegexOption.IGNORE_CASE)
        private val YEAR_DATE = Regex("^(\\d{4})(?:-(\\d{2})(?:-(\\d{2}))?)?$")

        private val REGION_PRIORITY = listOf("us", "wor", "eu", "ss", "jp")
        private val PC_SYSTEM_FOLDERS = setOf("steam", "windows", "windows3x", "windows9x", "ports")

        // Additional ES-DE system folder aliases beyond SystemCatalog.PROFILE_ALIASES.
        private val EXTRA_SYSTEM_ALIASES =
            mapOf(
                "tg16" to "pcengine",
                "supergrafx" to "pcengine",
                "tg-cd" to "pcenginecd",
                "naomi2" to "naomi",
                "naomigd" to "naomi",
                "atomiswave" to "naomi",
                "atarixe" to "atari800",
                "atarijaguarcd" to "atarijaguar",
                "videopac" to "odyssey2",
                "lcdgames" to "gameandwatch",
                "mame" to "arcade",
                "mame-advmame" to "arcade",
                "fbneo" to "arcade",
                "fba" to "arcade",
                "consolearcade" to "arcade",
                "cps" to "arcade",
                "cps1" to "arcade",
                "cps2" to "arcade",
                "cps3" to "arcade",
                "laserdisc" to "daphne",
                "amiga600" to "amiga",
                "amiga1200" to "amiga",
                "zxnext" to "zxspectrum",
                "msx1" to "msx",
                "msx2" to "msx",
                "msxturbor" to "msx",
                "apple2gs" to "apple2",
                "pc" to "dos",
                "windows3x" to "windows",
                "windows9x" to "windows",
                "electron" to "bbcmicro",
            )

        // Official ScreenScraper system IDs mapped from canonical ES-DE system folder IDs.
        private val SCREENSCRAPER_SYSTEM_IDS =
            mapOf(
                "genesis" to 1,
                "mastersystem" to 2,
                "nes" to 3,
                "snes" to 4,
                "gb" to 9,
                "gbc" to 10,
                "virtualboy" to 11,
                "gba" to 12,
                "gc" to 13,
                "n64" to 14,
                "nds" to 15,
                "wii" to 16,
                "n3ds" to 17,
                "wiiu" to 18,
                "sega32x" to 19,
                "segacd" to 20,
                "gamegear" to 21,
                "saturn" to 22,
                "dreamcast" to 23,
                "ngp" to 25,
                "atari2600" to 26,
                "atarijaguar" to 27,
                "atarilynx" to 28,
                "3do" to 29,
                "pcengine" to 31,
                "xbox" to 32,
                "xbox360" to 33,
                "bbcmicro" to 37,
                "atari5200" to 40,
                "atari7800" to 41,
                "atarist" to 42,
                "atari800" to 43,
                "wonderswan" to 45,
                "wonderswancolor" to 46,
                "colecovision" to 48,
                "daphne" to 49,
                "gameandwatch" to 52,
                "naomi" to 56,
                "psx" to 57,
                "ps2" to 58,
                "ps3" to 59,
                "ps4" to 60,
                "psp" to 61,
                "psvita" to 62,
                "amiga" to 64,
                "amstradcpc" to 65,
                "c64" to 66,
                "neogeocd" to 70,
                "pcfx" to 72,
                "arcade" to 75,
                "zxspectrum" to 76,
                "x68000" to 79,
                "ngpc" to 82,
                "apple2" to 86,
                "vectrex" to 102,
                "odyssey2" to 104,
                "fds" to 106,
                "msx" to 113,
                "pcenginecd" to 114,
                "intellivision" to 115,
                "scummvm" to 123,
                "cdimono1" to 133,
                "dos" to 135,
                "ports" to 135,
                "windows" to 138,
                "steam" to 138,
                "neogeo" to 142,
                "pc98" to 208,
                "pokemini" to 211,
                "tic80" to 222,
                "switch" to 225,
                "pico8" to 234,
                "fmtowns" to 253,
            )

        /** Maps an ES-DE system folder ID (or alias) to its canonical ScreenScraper system ID, or 0 if unknown. */
        internal fun screenScraperSystemId(systemFolder: String): Int {
            val lower = systemFolder.trim().lowercase(Locale.ROOT)
            if (lower.isEmpty()) return 0
            SCREENSCRAPER_SYSTEM_IDS[lower]?.let { return it }
            val profileCanonical = SystemCatalog.PROFILE_ALIASES[lower]
            if (profileCanonical != null) {
                SCREENSCRAPER_SYSTEM_IDS[profileCanonical]?.let { return it }
            }
            val aliasCanonical = EXTRA_SYSTEM_ALIASES[lower]
            if (aliasCanonical != null) {
                SCREENSCRAPER_SYSTEM_IDS[aliasCanonical]?.let { return it }
            }
            return 0
        }

        /**
         * Normalizes a ROM filename stem or game title for scraper search:
         * strips region/revision/dump tags `(...)` / `[...]`, restores trailing articles
         * (`Legend of Zelda, The` -> `The Legend of Zelda`), replaces underscores, and collapses whitespace.
         */
        internal fun cleanTitle(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            var cleaned = trimmed.replace('_', ' ')
            cleaned = BRACKET_TAGS.replace(cleaned, "")
            cleaned = PAREN_TAGS.replace(cleaned, "")
            cleaned = WHITESPACE.replace(cleaned, " ").trim()
            if (cleaned.isEmpty()) {
                cleaned =
                    WHITESPACE.replace(
                            trimmed.replace('_', ' ').replace(Regex("[()\\[\\]]"), " "),
                            " ",
                        )
                        .trim()
            }
            TRAILING_ARTICLE.matchEntire(cleaned)?.let { match ->
                val base = match.groupValues[1].trim()
                val article = match.groupValues[2].trim()
                val tail = match.groupValues[3]
                if (base.isNotEmpty()) {
                    cleaned = "$article $base$tail"
                }
            }
            return WHITESPACE.replace(cleaned, " ").trim()
        }

        /**
         * Extracts a numeric Steam App ID from a `.steam` or `.steamappid` shortcut file
         * (reading either its content, `steam://rungameid/<id>`, or numeric filename stem).
         */
        internal fun extractSteamAppId(entry: Entry): String? {
            val rom = entry.rom ?: return null
            val ext = rom.extension.lowercase(Locale.ROOT)
            val isSteamShortcut =
                ext == "steam" ||
                    ext == "steamappid" ||
                    entry.system?.folder?.equals("steam", ignoreCase = true) == true
            if (!isSteamShortcut) return null
            if (rom.isFile && rom.length() in 1L..4096L) {
                try {
                    val content = rom.readText(StandardCharsets.UTF_8).removePrefix("\uFEFF").trim()
                    extractSteamAppIdFromText(content)?.let { return it }
                } catch (_: IOException) {}
            }
            if (ext == "steam" || ext == "steamappid") {
                val stem = Entry.stem(rom).trim()
                if (isValidSteamAppId(stem)) return stem
            }
            return null
        }

        internal fun extractSteamAppIdFromText(content: String): String? {
            val trimmed = content.removePrefix("\uFEFF").trim()
            if (trimmed.isEmpty()) return null
            if (isValidSteamAppId(trimmed)) return trimmed
            STEAM_RUN_URL.find(trimmed)?.groupValues?.getOrNull(1)?.let { id ->
                if (isValidSteamAppId(id)) return id
            }
            for (line in trimmed.lineSequence()) {
                val candidate = line.trim()
                if (isValidSteamAppId(candidate)) return candidate
            }
            return null
        }

        private fun isValidSteamAppId(value: String): Boolean {
            if (!PURE_DIGITS.matches(value)) return false
            val parsed = value.toLongOrNull() ?: return false
            return parsed > 0L
        }

        internal fun classifyHttpStatus(code: Int, provider: String = ""): HttpStatus =
            when (code) {
                200 -> HttpStatus.OK
                401,
                403 -> HttpStatus.DENIED
                404 -> HttpStatus.NOT_FOUND
                429,
                430,
                431 -> HttpStatus.LIMITED
                else -> HttpStatus.UNAVAILABLE
            }

        internal fun detectImageExtension(bytes: ByteArray): String? {
            val ext =
                when {
                    validatePng(bytes) -> "png"
                    validateJpeg(bytes) -> "jpg"
                    validateWebp(bytes) -> "webp"
                    else -> return null
                }
            if (!verifyAndroidDecode(bytes)) return null
            return ext
        }

        private fun verifyAndroidDecode(bytes: ByteArray): Boolean {
            if (Build.VERSION.SDK_INT <= 0) return true
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
                var sample = 1
                var maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                while (maxDim / sample > 256) {
                    sample *= 2
                }
                val opts =
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                    }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return false
                val ok = bmp.width > 0 && bmp.height > 0
                bmp.recycle()
                ok
            } catch (_: OutOfMemoryError) {
                false
            } catch (_: RuntimeException) {
                true
            }
        }

        private fun readIntBE(b: ByteArray, off: Int): Int =
            ((b[off].toInt() and 0xFF) shl 24) or
                ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or
                (b[off + 3].toInt() and 0xFF)

        private fun readIntLE(b: ByteArray, off: Int): Int =
            (b[off].toInt() and 0xFF) or
                ((b[off + 1].toInt() and 0xFF) shl 8) or
                ((b[off + 2].toInt() and 0xFF) shl 16) or
                ((b[off + 3].toInt() and 0xFF) shl 24)

        private fun readUShortBE(b: ByteArray, off: Int): Int =
            ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

        private fun validatePng(bytes: ByteArray): Boolean {
            if (
                bytes.size < 33 ||
                    bytes[0] != 0x89.toByte() ||
                    bytes[1] != 0x50.toByte() ||
                    bytes[2] != 0x4E.toByte() ||
                    bytes[3] != 0x47.toByte() ||
                    bytes[4] != 0x0D.toByte() ||
                    bytes[5] != 0x0A.toByte() ||
                    bytes[6] != 0x1A.toByte() ||
                    bytes[7] != 0x0A.toByte()
            ) {
                return false
            }
            var pos = 8
            var hasIhdr = false
            var hasIdat = false
            val crc = CRC32()
            while (pos + 12 <= bytes.size) {
                val len = readIntBE(bytes, pos)
                if (len < 0 || pos + 12L + len > bytes.size.toLong()) return false
                val type = readIntBE(bytes, pos + 4)
                crc.reset()
                crc.update(bytes, pos + 4, 4 + len)
                val expectedCrc = readIntBE(bytes, pos + 8 + len)
                if (crc.value.toInt() != expectedCrc) return false
                if (pos == 8) {
                    if (type != 0x49484452 || len != 13) return false
                    val w = readIntBE(bytes, pos + 8)
                    val h = readIntBE(bytes, pos + 12)
                    if (w !in 1..16384 || h !in 1..16384) return false
                    hasIhdr = true
                } else if (type == 0x49444154) {
                    if (len > 0) hasIdat = true
                } else if (type == 0x49454E44) {
                    return len == 0 && hasIhdr && hasIdat
                }
                pos += 12 + len
            }
            return false
        }

        private fun validateJpeg(bytes: ByteArray): Boolean {
            if (
                bytes.size < 4 ||
                    bytes[0] != 0xFF.toByte() ||
                    bytes[1] != 0xD8.toByte()
            ) {
                return false
            }
            var pos = 2
            var hasSof = false
            while (pos < bytes.size) {
                if (bytes[pos] != 0xFF.toByte()) return false
                while (pos < bytes.size && bytes[pos] == 0xFF.toByte()) pos++
                if (pos >= bytes.size) return false
                val marker = bytes[pos++].toInt() and 0xFF
                if (marker == 0xD9) return false
                if (marker == 0x01 || marker in 0xD0..0xD7) continue
                if (pos + 2 > bytes.size) return false
                val segLen = readUShortBE(bytes, pos)
                if (segLen < 2 || pos + segLen > bytes.size) return false
                if (
                    marker in 0xC0..0xC3 ||
                        marker in 0xC5..0xC7 ||
                        marker in 0xC9..0xCB ||
                        marker in 0xCD..0xCF
                ) {
                    if (segLen < 8) return false
                    val h = readUShortBE(bytes, pos + 3)
                    val w = readUShortBE(bytes, pos + 5)
                    if (w !in 1..16384 || h !in 1..16384) return false
                    hasSof = true
                }
                pos += segLen
                if (marker == 0xDA) {
                    // Scan entropy-coded data until EOI (FF D9) or the next progressive marker.
                    var foundNextMarker = false
                    while (pos < bytes.size - 1) {
                        if (bytes[pos] == 0xFF.toByte()) {
                            var nextPos = pos + 1
                            while (nextPos < bytes.size && bytes[nextPos] == 0xFF.toByte()) {
                                nextPos++
                            }
                            if (nextPos >= bytes.size) return false
                            val next = bytes[nextPos].toInt() and 0xFF
                            if (next == 0x00 || next in 0xD0..0xD7) {
                                pos = nextPos + 1
                                continue
                            }
                            if (next == 0xD9) {
                                return hasSof
                            }
                            pos = nextPos - 1
                            foundNextMarker = true
                            break
                        }
                        pos++
                    }
                    if (!foundNextMarker) return false
                }
            }
            return false
        }

        private fun validateWebp(bytes: ByteArray): Boolean {
            if (
                bytes.size < 20 ||
                    bytes[0] != 'R'.code.toByte() ||
                    bytes[1] != 'I'.code.toByte() ||
                    bytes[2] != 'F'.code.toByte() ||
                    bytes[3] != 'F'.code.toByte() ||
                    bytes[8] != 'W'.code.toByte() ||
                    bytes[9] != 'E'.code.toByte() ||
                    bytes[10] != 'B'.code.toByte() ||
                    bytes[11] != 'P'.code.toByte()
            ) {
                return false
            }
            val riffSize = readIntLE(bytes, 4).toLong() and 0xFFFFFFFFL
            val end = 8L + riffSize
            if (riffSize < 12L || end > bytes.size.toLong()) return false
            var pos = 12L
            var hasImage = false
            while (pos < end) {
                if (pos + 8L > end) return false
                val tag = readIntBE(bytes, pos.toInt())
                val chunkSize = readIntLE(bytes, (pos + 4).toInt()).toLong() and 0xFFFFFFFFL
                val dataStart = pos + 8L
                if (dataStart + chunkSize > end) return false
                when (tag) {
                    0x56503820 -> { // "VP8 "
                        if (chunkSize < 10L) return false
                        val d = dataStart.toInt()
                        if ((bytes[d].toInt() and 1) != 0) return false
                        if (
                            bytes[d + 3] != 0x9D.toByte() ||
                                bytes[d + 4] != 0x01.toByte() ||
                                bytes[d + 5] != 0x2A.toByte()
                        ) {
                            return false
                        }
                        val w = ((bytes[d + 6].toInt() and 0xFF) or ((bytes[d + 7].toInt() and 0xFF) shl 8)) and 0x3FFF
                        val h = ((bytes[d + 8].toInt() and 0xFF) or ((bytes[d + 9].toInt() and 0xFF) shl 8)) and 0x3FFF
                        if (w !in 1..16384 || h !in 1..16384) return false
                        hasImage = true
                    }
                    0x5650384C -> { // "VP8L"
                        if (chunkSize < 5L) return false
                        val d = dataStart.toInt()
                        if (bytes[d] != 0x2F.toByte()) return false
                        val bits = readIntLE(bytes, d + 1)
                        val w = (bits and 0x3FFF) + 1
                        val h = ((bits ushr 14) and 0x3FFF) + 1
                        if (w !in 1..16384 || h !in 1..16384) return false
                        hasImage = true
                    }
                    0x56503858 -> { // "VP8X"
                        if (chunkSize != 10L) return false
                    }
                }
                val padded = chunkSize + (chunkSize and 1L)
                if (dataStart + padded > end) return false
                pos = dataStart + padded
            }
            return pos == end && hasImage
        }

        private fun isHttpsUrl(url: String): Boolean =
            try {
                val uri = URI.create(url.trim())
                uri.scheme.equals("https", ignoreCase = true) &&
                    !uri.host.isNullOrBlank() &&
                    uri.rawUserInfo == null &&
                    uri.userInfo == null &&
                    (uri.port == -1 || uri.port == 443)
            } catch (_: Exception) {
                false
            }

        internal fun isTrustedProviderUrl(url: String, provider: String): Boolean {
            if (!isHttpsUrl(url)) return false
            val host =
                try {
                    URI.create(url.trim()).host?.lowercase(Locale.ROOT)
                } catch (_: Exception) {
                    null
                } ?: return false
            return when {
                provider.equals("SteamGridDB", ignoreCase = true) ->
                    host == "steamgriddb.com" || host.endsWith(".steamgriddb.com")
                provider.equals("ScreenScraper", ignoreCase = true) ->
                    host == "screenscraper.fr" || host.endsWith(".screenscraper.fr")
                else -> false
            }
        }

        private fun encodePathSegment(segment: String): String =
            URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")

        private fun encodeQueryValue(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name())

        private fun foldTitle(text: String): String =
            NON_ALNUM.replace(text.lowercase(Locale.ROOT), " ").trim()

        /** Parses `/api/v2/games/steam/{steamAppId}` response and returns the SteamGridDB game ID. */
        internal fun parseSteamGridGameBySteamId(json: JSONObject): Int? {
            if (!json.optBoolean("success", false)) return null
            val data = json.optJSONObject("data") ?: return null
            val id = data.optInt("id", 0)
            return if (id > 0) id else null
        }

        /** Parses `/api/v2/search/autocomplete/{term}` and chooses the best matching game ID. */
        internal fun parseSteamGridSearch(json: JSONObject, query: String): Int? {
            if (!json.optBoolean("success", false)) return null
            val data = json.optJSONArray("data") ?: return null
            if (data.length() == 0) return null
            val target = foldTitle(query)
            var bestId: Int? = null
            var bestRank = Int.MIN_VALUE
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optInt("id", 0)
                if (id <= 0) continue
                val name = foldTitle(item.optString("name", ""))
                val verified = item.optBoolean("verified", false)
                var rank = -i * 2
                if (verified) rank += 20
                if (target.isNotEmpty() && name.isNotEmpty()) {
                    when {
                        name == target -> rank += 1000
                        name.startsWith(target) -> rank += 400 - minOf(200, name.length - target.length)
                        target.startsWith(name) -> rank += 300 - minOf(200, target.length - name.length)
                        name.contains(target) -> rank += 150
                    }
                }
                if (rank > bestRank) {
                    bestRank = rank
                    bestId = id
                }
            }
            return bestId
        }

        /**
         * Selects the best static PNG/JPEG/WebP artwork candidate from a SteamGridDB
         * grids/heroes/logos JSON response.
         */
        internal fun selectSteamGridCandidate(
            json: JSONObject,
            slot: ScraperStore.Slot,
        ): MediaCandidate? {
            if (!json.optBoolean("success", false)) return null
            val data = json.optJSONArray("data") ?: return null
            var best: MediaCandidate? = null
            var bestScore = Long.MIN_VALUE
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                if (item.optBoolean("nsfw", false) ||
                    item.optBoolean("humor", false) ||
                    item.optBoolean("epilepsy", false)
                ) {
                    continue
                }
                val url = item.optString("url", "").trim()
                if (!isTrustedProviderUrl(url, "SteamGridDB")) continue
                val mime = item.optString("mime", "").trim().lowercase(Locale.ROOT)
                val ext = resolveStaticExtension(mime, url) ?: continue
                val width = item.optInt("width", 0)
                val height = item.optInt("height", 0)
                val rawScore = item.optInt("score", 0)
                val upvotes = item.optInt("upvotes", 0)
                val downvotes = item.optInt("downvotes", 0)
                var rank = rawScore.toLong() * 10L + (upvotes - downvotes).toLong() * 2L - i
                when (slot) {
                    ScraperStore.Slot.COVER -> {
                        // Prefer portrait (2:3) and square (1:1) grids over wide banners (920x430).
                        if (width > 0 && height > 0) {
                            val ratio = height.toFloat() / width.toFloat()
                            rank +=
                                when {
                                    ratio >= 1.2f -> 2_000L
                                    ratio >= 0.85f -> 1_500L
                                    else -> -500L
                                }
                            if (width in 400..2048) rank += 100L
                        }
                        if (ext == "png" || ext == "webp") rank += 20L
                    }
                    ScraperStore.Slot.HERO -> {
                        if (width > 0 && height > 0) {
                            if (width > height) rank += 2_000L
                            if (width in 1280..3840) rank += 150L
                        }
                        if (ext == "png" || ext == "jpg") rank += 20L
                    }
                    ScraperStore.Slot.LOGO -> {
                        // Prefer transparent PNG/WebP for game logos overlaid on Hero scenes.
                        if (ext == "png") rank += 500L
                        else if (ext == "webp") rank += 300L
                        if (width in 300..2400) rank += 100L
                    }
                }
                if (rank > bestScore) {
                    bestScore = rank
                    best = MediaCandidate(url, ext)
                }
            }
            return best
        }

        private fun resolveStaticExtension(mime: String, url: String): String? {
            if (mime.isNotEmpty()) {
                return when (mime) {
                    "image/png" -> "png"
                    "image/jpeg",
                    "image/jpg" -> "jpg"
                    "image/webp" -> "webp"
                    else -> null
                }
            }
            val path =
                try {
                    URI.create(url).path.orEmpty()
                } catch (_: Exception) {
                    ""
                }
            val dot = path.lastIndexOf('.')
            if (dot < 0 || dot == path.lastIndex) return null
            return ScraperStore.normalizeExtension(path.substring(dot + 1))
        }

        /** Parses a ScreenScraper `jeuInfos.php?output=json` response into media candidates + metadata. */
        internal fun parseScreenScraperResponse(json: JSONObject): ScreenScraperResult? {
            val response = json.optJSONObject("response") ?: return null
            val jeu = response.optJSONObject("jeu") ?: return null

            val metadata = LinkedHashMap<String, String>()
            pickLocalizedText(jeu.optJSONArray("synopsis"), "langue", listOf("en"))
                ?.let { metadata["desc"] = it }
            extractScreenScraperGenres(jeu.optJSONArray("genres"))
                ?.let { metadata["genre"] = it }
            jeu.optJSONObject("developpeur")?.optString("text", "")?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { metadata["developer"] = it }
            jeu.optJSONObject("editeur")?.optString("text", "")?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { metadata["publisher"] = it }
            pickLocalizedText(jeu.optJSONArray("dates"), "region", REGION_PRIORITY)
                ?.let(::normalizeReleaseDate)
                ?.let { metadata["releasedate"] = it }
            jeu.optJSONObject("note")?.optString("text", "")?.trim()
                ?.let(::normalizeScreenScraperRating)
                ?.let { metadata["rating"] = it }
            jeu.optJSONObject("joueurs")?.optString("text", "")?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { metadata["players"] = it }

            val medias = jeu.optJSONArray("medias")
            val cover =
                selectScreenScraperMedia(
                    medias,
                    listOf("box-2D", "box-2D-front", "box-3D", "mixrbv2", "mixrbv1"),
                )
            val hero =
                selectScreenScraperMedia(
                    medias,
                    listOf("fanart", "ss", "sstitle", "screenmarquee"),
                )
            val logo =
                selectScreenScraperMedia(
                    medias,
                    listOf("wheel-hd", "wheel", "wheel-carbon", "wheel-steel"),
                )

            return ScreenScraperResult(cover, hero, logo, metadata)
        }

        private fun pickLocalizedText(
            array: JSONArray?,
            keyField: String,
            preferred: List<String>,
        ): String? {
            if (array == null || array.length() == 0) return null
            var bestText: String? = null
            var bestPriority = Int.MAX_VALUE
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val text = obj.optString("text", "").trim()
                if (text.isEmpty()) continue
                val key = obj.optString(keyField, "").trim().lowercase(Locale.ROOT)
                val idx = preferred.indexOf(key)
                val priority = if (idx >= 0) idx else preferred.size + i
                if (priority < bestPriority) {
                    bestPriority = priority
                    bestText = text
                }
            }
            return bestText
        }

        private fun extractScreenScraperGenres(genres: JSONArray?): String? {
            if (genres == null || genres.length() == 0) return null
            val names = LinkedHashSet<String>()
            for (i in 0 until genres.length()) {
                val genre = genres.optJSONObject(i) ?: continue
                val picked = pickLocalizedText(genre.optJSONArray("noms"), "langue", listOf("en"))
                if (!picked.isNullOrBlank()) names.add(picked)
            }
            return if (names.isEmpty()) null else names.joinToString(", ")
        }

        internal fun normalizeReleaseDate(raw: String): String? {
            val match = YEAR_DATE.matchEntire(raw.trim()) ?: return null
            val year = match.groupValues[1]
            if (year == "0000") return null
            val month = match.groupValues[2].ifEmpty { "01" }
            val day = match.groupValues[3].ifEmpty { "01" }
            return "${year}${month}${day}T000000"
        }

        internal fun normalizeScreenScraperRating(raw: String): String? {
            val value = raw.trim().toFloatOrNull() ?: return null
            if (!value.isFinite() || value <= 0f) return null
            val normalized =
                when {
                    value <= 1f -> value
                    value <= 20f -> value / 20f
                    value <= 100f -> value / 100f
                    else -> return null
                }
            return String.format(Locale.ROOT, "%.2f", normalized.coerceIn(0f, 1f))
        }

        private fun selectScreenScraperMedia(
            medias: JSONArray?,
            typeOrder: List<String>,
        ): MediaCandidate? {
            if (medias == null || medias.length() == 0) return null
            var best: MediaCandidate? = null
            var bestRank = Int.MAX_VALUE
            for (i in 0 until medias.length()) {
                val obj = medias.optJSONObject(i) ?: continue
                val type = obj.optString("type", "").trim()
                val typeIdx = typeOrder.indexOfFirst { it.equals(type, ignoreCase = true) }
                if (typeIdx < 0) continue
                val url = obj.optString("url", "").trim()
                if (!isTrustedProviderUrl(url, "ScreenScraper")) continue
                val format = obj.optString("format", "").trim()
                val ext =
                    ScraperStore.normalizeExtension(format)
                        ?: resolveStaticExtension("", url)
                        ?: continue
                val region = obj.optString("region", "").trim().lowercase(Locale.ROOT)
                val regionIdx = REGION_PRIORITY.indexOf(region).let { if (it >= 0) it else REGION_PRIORITY.size }
                val rank = typeIdx * 100 + regionIdx * 10 + i
                if (rank < bestRank) {
                    bestRank = rank
                    best = MediaCandidate(url, ext)
                }
            }
            return best
        }

        internal fun verifySteamGridDb(apiKey: String, transport: Transport) {
            val body =
                transport.getText(
                    url = "$SGDB_BASE/search/autocomplete/mario",
                    headers = mapOf("Authorization" to "Bearer $apiKey"),
                    provider = "SteamGridDB",
                )
            val json =
                try {
                    JSONObject(body)
                } catch (e: JSONException) {
                    throw IOException("Invalid SteamGridDB response", e)
                }
            if (!json.optBoolean("success", false)) {
                throw Denied("SteamGridDB")
            }
        }

        internal fun verifyScreenScraper(
            creds: ScraperAccount.ScreenScraperCredentials,
            transport: Transport,
        ) {
            if (creds.devId.isBlank() || creds.devPassword.isBlank()) {
                throw IllegalArgumentException("ScreenScraper developer credentials required")
            }
            val url = buildScreenScraperUrl("ssuserInfos.php", creds)
            val body = transport.getText(url = url, provider = "ScreenScraper")
            val json =
                try {
                    JSONObject(body)
                } catch (e: JSONException) {
                    throw Denied("ScreenScraper")
                }
            val user = json.optJSONObject("response")?.optJSONObject("ssuser")
            if (user == null || user.optString("id", "").isEmpty()) {
                throw Denied("ScreenScraper")
            }
        }

        internal fun buildScreenScraperUrl(
            endpoint: String,
            creds: ScraperAccount.ScreenScraperCredentials,
            extraParams: Map<String, String> = emptyMap(),
        ): String {
            val sb = StringBuilder("$SS_BASE/$endpoint?softname=KiraKira&output=json")
            if (creds.devId.isNotEmpty() && creds.devPassword.isNotEmpty()) {
                sb.append("&devid=").append(encodeQueryValue(creds.devId))
                sb.append("&devpassword=").append(encodeQueryValue(creds.devPassword))
            }
            sb.append("&ssid=").append(encodeQueryValue(creds.username))
            sb.append("&sspassword=").append(encodeQueryValue(creds.password))
            for ((k, v) in extraParams) {
                if (v.isNotEmpty()) {
                    sb.append('&').append(k).append('=').append(encodeQueryValue(v))
                }
            }
            return sb.toString()
        }

        private fun sleepCancellable(
            totalMs: Long,
            shouldContinue: () -> Boolean,
            sleepMs: (Long) -> Unit,
        ) {
            var remaining = totalMs
            while (remaining > 0L) {
                if (!shouldContinue()) throw InterruptedException("Cancelled")
                val slice = minOf(remaining, 200L)
                sleepMs(slice)
                remaining -= slice
            }
            if (!shouldContinue()) throw InterruptedException("Cancelled")
        }

        internal fun <T> executeWithBackoff(
            limiter: RateLimiter,
            shouldContinue: () -> Boolean,
            sleepMs: (Long) -> Unit = { Thread.sleep(it) },
            block: () -> T,
        ): T {
            var attempt = 0
            var delayMs = 1_500L
            while (true) {
                if (!shouldContinue()) throw InterruptedException("Cancelled")
                limiter.acquire(shouldContinue)
                try {
                    return block()
                } catch (limited: Limited) {
                    limiter.recordRateLimit(limited.retryAfterMs)
                    attempt++
                    if (attempt >= MAX_BACKOFF_ATTEMPTS || limited.retryAfterMs > MAX_INLINE_WAIT_MS) {
                        throw limited
                    }
                    sleepCancellable(minOf(limited.retryAfterMs, MAX_INLINE_WAIT_MS), shouldContinue, sleepMs)
                } catch (unavailable: Unavailable) {
                    attempt++
                    if (attempt >= MAX_BACKOFF_ATTEMPTS || unavailable.code in 400..499) {
                        throw unavailable
                    }
                    sleepCancellable(delayMs, shouldContinue, sleepMs)
                    delayMs = minOf(delayMs * 2L, MAX_INLINE_WAIT_MS)
                }
            }
        }

        /**
         * Core scraping logic for a single [Entry]. Purely testable via injected [Transport],
         * [ScraperStore], and [RateLimiter] instances.
         */
        internal fun scrapeEntry(
            entry: Entry,
            store: ScraperStore,
            transport: Transport,
            steamGridKey: String?,
            screenScraper: ScraperAccount.ScreenScraperCredentials?,
            allowRescrapeScrapedSlots: Boolean,
            sgdbLimiter: RateLimiter = RateLimiter(0L),
            ssLimiter: RateLimiter = RateLimiter(0L),
            shouldContinue: () -> Boolean = { true },
            sleepMs: (Long) -> Unit = { Thread.sleep(it) },
        ): GameScrapeResult {
            val system = entry.system ?: return GameScrapeResult(error = "Unknown system")
            val rom = entry.rom ?: return GameScrapeResult(error = "Not a ROM game")
            val relPath = ScraperStore.relativePathFor(entry)
            val relStem = ScraperStore.relativeStemFor(entry)

            fun needsSlot(existing: File?): Boolean =
                existing == null || (allowRescrapeScrapedSlots && store.isScrapedFile(existing))

            var needCover = needsSlot(entry.cover)
            var needHero = needsSlot(entry.hero)
            var needLogo = needsSlot(entry.logo)

            var coverFile = entry.cover
            var heroFile = entry.hero
            var logoFile = entry.logo
            var coverUpdated = false
            var heroUpdated = false
            var logoUpdated = false
            var scrapedMeta: Map<String, String> = emptyMap()
            var metadataUpdated = false
            var lastError: String? = null
            var fatalSteamGridDb = false
            var fatalScreenScraper = false
            var fatalErrorMessage: String? = null
            var cancelled = false

            fun downloadAndSave(
                slot: ScraperStore.Slot,
                candidate: MediaCandidate?,
                provider: String,
                limiter: RateLimiter,
            ): File? {
                if (candidate == null || !shouldContinue()) return null
                if (!isTrustedProviderUrl(candidate.url, provider)) return null
                val bytes =
                    try {
                        executeWithBackoff(limiter, shouldContinue, sleepMs) {
                            transport.getBytes(candidate.url, MAX_IMAGE_BYTES, provider)
                        }
                    } catch (interrupted: InterruptedException) {
                        throw interrupted
                    } catch (limited: Limited) {
                        throw limited
                    } catch (_: Exception) {
                        if (lastError == null) lastError = "Could not download artwork from $provider."
                        return null
                    }
                if (!shouldContinue()) throw InterruptedException("Cancelled")
                val detectedExt = detectImageExtension(bytes)
                if (detectedExt == null) {
                    if (lastError == null) lastError = "Downloaded artwork from $provider was incomplete."
                    return null
                }
                if (!shouldContinue()) throw InterruptedException("Cancelled")
                return try {
                    store.saveMedia(system.folder, slot, relStem, detectedExt, bytes)
                } catch (_: Exception) {
                    if (lastError == null) lastError = "Could not save downloaded artwork."
                    null
                }
            }

            val steamAppId = extractSteamAppId(entry)
            val isPcGame =
                steamAppId != null || system.folder.lowercase(Locale.ROOT) in PC_SYSTEM_FOLDERS

            // 1. SteamGridDB (covers, heroes, logos)
            if (!steamGridKey.isNullOrEmpty() && (needCover || needHero || needLogo) && shouldContinue()) {
                val headers = mapOf("Authorization" to "Bearer $steamGridKey")
                try {
                    val gameId =
                        lookupSteamGridGameId(
                            steamAppId = steamAppId,
                            cleanedTitle = cleanTitle(entry.title),
                            headers = headers,
                            transport = transport,
                            limiter = sgdbLimiter,
                            shouldContinue = shouldContinue,
                            sleepMs = sleepMs,
                        )
                    if (gameId != null) {
                        if (needCover && shouldContinue()) {
                            val cand =
                                fetchSteamGridArtwork(
                                    "$SGDB_BASE/grids/game/$gameId?types=static",
                                    ScraperStore.Slot.COVER,
                                    headers,
                                    transport,
                                    sgdbLimiter,
                                    shouldContinue,
                                    sleepMs,
                                )
                            downloadAndSave(ScraperStore.Slot.COVER, cand, "SteamGridDB", sgdbLimiter)?.let {
                                coverFile = it
                                coverUpdated = true
                                needCover = false
                            }
                        }
                        if (needHero && shouldContinue()) {
                            val cand =
                                fetchSteamGridArtwork(
                                    "$SGDB_BASE/heroes/game/$gameId?types=static",
                                    ScraperStore.Slot.HERO,
                                    headers,
                                    transport,
                                    sgdbLimiter,
                                    shouldContinue,
                                    sleepMs,
                                )
                            downloadAndSave(ScraperStore.Slot.HERO, cand, "SteamGridDB", sgdbLimiter)?.let {
                                heroFile = it
                                heroUpdated = true
                                needHero = false
                            }
                        }
                        if (needLogo && shouldContinue()) {
                            val cand =
                                fetchSteamGridArtwork(
                                    "$SGDB_BASE/logos/game/$gameId?types=static",
                                    ScraperStore.Slot.LOGO,
                                    headers,
                                    transport,
                                    sgdbLimiter,
                                    shouldContinue,
                                    sleepMs,
                                )
                            downloadAndSave(ScraperStore.Slot.LOGO, cand, "SteamGridDB", sgdbLimiter)?.let {
                                logoFile = it
                                logoUpdated = true
                                needLogo = false
                            }
                        }
                    }
                } catch (e: Denied) {
                    lastError = "SteamGridDB API key was declined."
                    fatalSteamGridDb = true
                    fatalErrorMessage = lastError
                } catch (e: Limited) {
                    lastError = "SteamGridDB rate limit reached. Try again later."
                    if (sgdbLimiter.isBackedOffLong()) {
                        fatalSteamGridDb = true
                        fatalErrorMessage = lastError
                    }
                } catch (_: NotFound) {
                    // Normal miss; fall through to ScreenScraper if available.
                } catch (_: InterruptedException) {
                    cancelled = true
                } catch (_: Exception) {
                    lastError = "Could not reach SteamGridDB."
                }
            }

            // 2. ScreenScraper (retro ROM artwork gaps + metadata)
            val missingMetadata =
                ScraperStore.SCRAPED_META_FIELDS.any { entry.field(it).isBlank() }
            val shouldQueryScreenScraper =
                needCover || needHero || needLogo || (missingMetadata && (!isPcGame || allowRescrapeScrapedSlots))
            if (!cancelled && screenScraper != null && shouldQueryScreenScraper && shouldContinue()) {
                try {
                    val ssSystemId = screenScraperSystemId(system.folder)
                    val params = LinkedHashMap<String, String>()
                    if (ssSystemId > 0) params["systemeid"] = ssSystemId.toString()
                    params["romtype"] = "rom"
                    params["romnom"] = rom.name
                    if (rom.isFile && rom.length() > 0L) {
                        params["romtaille"] = rom.length().toString()
                    }
                    val url = buildScreenScraperUrl("jeuInfos.php", screenScraper, params)
                    val raw =
                        executeWithBackoff(ssLimiter, shouldContinue, sleepMs) {
                            transport.getText(url = url, provider = "ScreenScraper")
                        }
                    val parsed =
                        try {
                            parseScreenScraperResponse(JSONObject(raw))
                        } catch (_: JSONException) {
                            null
                        }
                    if (parsed != null) {
                        if (parsed.metadata.isNotEmpty() && shouldContinue()) {
                            try {
                                val saved = store.saveMetadata(system.folder, relPath, parsed.metadata)
                                val merged = ScraperStore.mergeMetadata(entry.metadata, saved)
                                if (merged != entry.metadata) {
                                    scrapedMeta = saved
                                    metadataUpdated = true
                                }
                            } catch (_: Exception) {
                                if (lastError == null) lastError = "Could not save scraped metadata."
                            }
                        }
                        if (needCover && shouldContinue()) {
                            downloadAndSave(ScraperStore.Slot.COVER, parsed.cover, "ScreenScraper", ssLimiter)?.let {
                                coverFile = it
                                coverUpdated = true
                                needCover = false
                            }
                        }
                        if (needHero && shouldContinue()) {
                            downloadAndSave(ScraperStore.Slot.HERO, parsed.hero, "ScreenScraper", ssLimiter)?.let {
                                heroFile = it
                                heroUpdated = true
                                needHero = false
                            }
                        }
                        if (needLogo && shouldContinue()) {
                            downloadAndSave(ScraperStore.Slot.LOGO, parsed.logo, "ScreenScraper", ssLimiter)?.let {
                                logoFile = it
                                logoUpdated = true
                                needLogo = false
                            }
                        }
                    }
                } catch (e: Denied) {
                    lastError = "ScreenScraper declined the account credentials."
                    fatalScreenScraper = true
                    fatalErrorMessage = lastError
                } catch (e: Limited) {
                    lastError = "ScreenScraper rate limit or daily quota reached."
                    if (ssLimiter.isBackedOffLong()) {
                        fatalScreenScraper = true
                        fatalErrorMessage = lastError
                    }
                } catch (_: NotFound) {
                    // Game not in ScreenScraper DB; not an error.
                } catch (_: InterruptedException) {
                    cancelled = true
                } catch (_: Exception) {
                    if (lastError == null) lastError = "Could not reach ScreenScraper."
                }
            }

            return GameScrapeResult(
                cover = coverFile,
                hero = heroFile,
                logo = logoFile,
                metadata = scrapedMeta,
                coverUpdated = coverUpdated,
                heroUpdated = heroUpdated,
                logoUpdated = logoUpdated,
                metadataUpdated = metadataUpdated,
                error = if (coverUpdated || heroUpdated || logoUpdated || metadataUpdated) null else lastError,
                fatalProviderError = fatalSteamGridDb || fatalScreenScraper,
                fatalSteamGridDb = fatalSteamGridDb,
                fatalScreenScraper = fatalScreenScraper,
                fatalErrorMessage = fatalErrorMessage,
                cancelled = cancelled || !shouldContinue(),
            )
        }

        private fun lookupSteamGridGameId(
            steamAppId: String?,
            cleanedTitle: String,
            headers: Map<String, String>,
            transport: Transport,
            limiter: RateLimiter,
            shouldContinue: () -> Boolean,
            sleepMs: (Long) -> Unit,
        ): Int? {
            if (!steamAppId.isNullOrEmpty()) {
                try {
                    val raw =
                        executeWithBackoff(limiter, shouldContinue, sleepMs) {
                            transport.getText(
                                url = "$SGDB_BASE/games/steam/$steamAppId",
                                headers = headers,
                                provider = "SteamGridDB",
                            )
                        }
                    parseSteamGridGameBySteamId(JSONObject(raw))?.let { return it }
                } catch (_: NotFound) {
                    // Fall back to cleaned title search if Steam App ID wasn't indexed.
                } catch (_: JSONException) {}
            }
            if (cleanedTitle.isEmpty()) return null
            val raw =
                executeWithBackoff(limiter, shouldContinue, sleepMs) {
                    transport.getText(
                        url = "$SGDB_BASE/search/autocomplete/${encodePathSegment(cleanedTitle)}",
                        headers = headers,
                        provider = "SteamGridDB",
                    )
                }
            return try {
                parseSteamGridSearch(JSONObject(raw), cleanedTitle)
            } catch (_: JSONException) {
                null
            }
        }

        private fun fetchSteamGridArtwork(
            url: String,
            slot: ScraperStore.Slot,
            headers: Map<String, String>,
            transport: Transport,
            limiter: RateLimiter,
            shouldContinue: () -> Boolean,
            sleepMs: (Long) -> Unit,
        ): MediaCandidate? {
            val raw =
                try {
                    executeWithBackoff(limiter, shouldContinue, sleepMs) {
                        transport.getText(url = url, headers = headers, provider = "SteamGridDB")
                    }
                } catch (_: NotFound) {
                    return null
                }
            return try {
                selectSteamGridCandidate(JSONObject(raw), slot)
            } catch (_: JSONException) {
                null
            }
        }

        internal fun httpGet(
            url: String,
            headers: Map<String, String>,
            provider: String,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
            maxBytes: Int,
            allowRedirects: Boolean,
            userAgent: String,
            activeConnection: java.util.concurrent.atomic.AtomicReference<HttpsURLConnection?>? = null,
            shouldContinue: () -> Boolean = { true },
        ): ByteArray {
            var currentUrl = url
            var redirects = 0
            while (true) {
                if (!shouldContinue()) throw InterruptedException("Cancelled")
                if (!isTrustedProviderUrl(currentUrl, provider)) {
                    throw IOException("Untrusted HTTPS host for $provider")
                }
                val parsed = URI.create(currentUrl).toURL()
                val connection =
                    (parsed.openConnection() as? HttpsURLConnection)
                        ?: throw IOException("HTTPS connection required")
                activeConnection?.set(connection)
                try {
                    if (!shouldContinue()) throw InterruptedException("Cancelled")
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = connectTimeoutMs
                    connection.readTimeout = readTimeoutMs
                    connection.requestMethod = "GET"
                    connection.setRequestProperty("User-Agent", userAgent)
                    connection.setRequestProperty("Accept", "application/json, image/*")
                    for ((k, v) in headers) {
                        connection.setRequestProperty(k, v)
                    }
                    val code = connection.responseCode
                    if (allowRedirects && code in listOf(301, 302, 303, 307, 308)) {
                        val location = connection.getHeaderField("Location")?.trim().orEmpty()
                        if (location.isEmpty() || redirects >= MAX_REDIRECTS) {
                            throw Unavailable(provider, code)
                        }
                        val resolved = URI.create(currentUrl).resolve(location).toString()
                        if (!isTrustedProviderUrl(resolved, provider)) {
                            throw IOException("Refused untrusted redirect for $provider")
                        }
                        currentUrl = resolved
                        redirects++
                        continue
                    }
                    when (classifyHttpStatus(code, provider)) {
                        HttpStatus.OK -> {}
                        HttpStatus.NOT_FOUND -> throw NotFound()
                        HttpStatus.DENIED -> throw Denied(provider)
                        HttpStatus.LIMITED -> {
                            val retryMs =
                                Achievements.parseRetryAfterMs(
                                    connection.getHeaderField("Retry-After")
                                )
                            throw Limited(provider, retryMs)
                        }
                        HttpStatus.UNAVAILABLE -> throw Unavailable(provider, code)
                    }
                    val contentLength = connection.contentLengthLong
                    if (contentLength > maxBytes.toLong()) {
                        throw IOException("Response exceeds size limit")
                    }
                    connection.inputStream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(16384)
                        while (true) {
                            if (!shouldContinue()) throw InterruptedException("Cancelled")
                            val n = input.read(buffer)
                            if (n == -1) break
                            if (out.size() + n > maxBytes) {
                                throw IOException("Response exceeds size limit")
                            }
                            out.write(buffer, 0, n)
                        }
                        return out.toByteArray()
                    }
                } finally {
                    activeConnection?.compareAndSet(connection, null)
                    connection.disconnect()
                }
            }
        }

        internal fun connectError(provider: String, failure: Throwable): String =
            when (failure) {
                is IllegalArgumentException -> "Check the $provider credentials and try again."
                is ScraperAccount.KeystoreException ->
                    "Could not save $provider credentials securely on this device."
                is Denied -> "$provider declined the credentials. Check and try again."
                is Limited -> "$provider is busy right now. Try again shortly."
                else -> "Could not reach $provider. Check your connection."
            }
    }
}
