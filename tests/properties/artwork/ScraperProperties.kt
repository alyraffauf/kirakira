package town.aly.kirakira

import java.io.File
import java.nio.file.Files
import java.util.Base64
import org.kxml2.io.KXmlParser
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

/**
 * Model-based property tests for the on-device scraper:
 * - Provider-specific HTTPS URL trust allowlist under adversarial host/port/userinfo/scheme inputs.
 * - Strict artwork tier precedence (ES-DE > Cocoon > KiraKira scraped) even across nested vs flat
 *   files, stale extension cleanup, non-clobbering metadata merge, and read-only ES-DE guarantee.
 * - Scrape engine state machine across provider success/miss/denied/limited/cancel outcomes,
 *   preserving ScreenScraper metadata on media rate limits and surfacing fatal provider warnings.
 */
object ScraperProperties {
    private val PNG_BYTES =
        Base64.getDecoder()
            .decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
            )
    private val JPG_BYTES =
        Base64.getDecoder()
            .decode(
                "/9j/4AAQSkZJRgABAgAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAABAAEDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDi6KKK+ZP3E//Z"
            )
    private val WEBP_BYTES =
        Base64.getDecoder().decode("UklGRh4AAABXRUJQVlA4TBEAAAAvAAAAAAfQ//73v/+BiOh/AAA=")

    private enum class ProviderOutcome {
        OK,
        NOT_FOUND,
        DENIED,
        API_LIMITED,
        MEDIA_LIMITED,
        CANCELLED,
    }

    fun run(seed: Long, cases: Int) {
        // 1. Provider-specific URL allowlist under adversarial host/scheme/port/userinfo inputs.
        val schemes = arbitrary().pick(listOf("https", "http", "HTTPS", "file", "ftp"))
        val hosts =
            arbitrary()
                .pick(
                    listOf(
                        "www.steamgriddb.com",
                        "cdn2.steamgriddb.com",
                        "steamgriddb.com",
                        "steamgriddb.com.evil.example",
                        "api.screenscraper.fr",
                        "media.screenscraper.fr",
                        "screenscraper.fr",
                        "screenscraper.fr.evil.example",
                        "user@cdn2.steamgriddb.com",
                        "cdn2.steamgriddb.com:8443",
                        "cdn2.steamgriddb.com:443",
                        "evil.example",
                    )
                )
        val providers = arbitrary().pick(listOf("SteamGridDB", "ScreenScraper", "Other"))

        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(schemes, hosts, providers)
            .checkAssert { scheme, host, provider ->
                val url = "$scheme://$host/img/cover.png"
                val bareHost = host.removeSuffix(":443")
                val cleanHost = !host.contains("@") && (!host.contains(":") || host.endsWith(":443"))
                val expected =
                    scheme.equals("https", ignoreCase = true) &&
                        cleanHost &&
                        when (provider) {
                            "SteamGridDB" ->
                                bareHost == "steamgriddb.com" || bareHost.endsWith(".steamgriddb.com")
                            "ScreenScraper" ->
                                bareHost == "screenscraper.fr" || bareHost.endsWith(".screenscraper.fr")
                            else -> false
                        }
                val actual = Scraper.isTrustedProviderUrl(url, provider)
                check(actual == expected) {
                    "isTrustedProviderUrl($url, $provider): expected=$expected actual=$actual"
                }
            }

        // 2. Strict tier precedence (ES-DE > Cocoon > Scraped) across nested vs flat paths + extension cleanup.
        val work = Files.createTempDirectory("kirakira-scraper-prop").toFile()
        try {
            val tierGen = integers().between(0, 2) // 0=none, 1=flat, 2=nested
            val extSeqGen =
                lists()
                    .of(arbitrary().pick(listOf("png", "jpg", "webp")))
                    .ofSizeBetween(1, 5)
            qt()
                .withFixedSeed(seed xor 0x1111L)
                .withExamples(minOf(cases, 150))
                .forAll(tierGen, tierGen, tierGen, extSeqGen)
                .checkAssert { esdeTier, cocoonTier, scrapedTier, exts ->
                    val root = Files.createTempDirectory(work.toPath(), "tier").toFile()
                    try {
                        val roms = File(root, "roms/gba/usa").apply { mkdirs() }
                        File(roms, "Hero.gba").writeBytes(byteArrayOf(1, 2, 3))
                        val listsDir = File(root, "ES-DE/gamelists/gba").apply { mkdirs() }
                        File(listsDir, "gamelist.xml").writeText(
                            "<gameList><game><path>./usa/Hero.gba</path><name>Hero</name><desc>ESDE Desc</desc></game></gameList>"
                        )

                        fun createArt(base: File, tier: Int): File? =
                            when (tier) {
                                1 -> File(base, "Hero.png").apply {
                                    parentFile?.mkdirs()
                                    writeBytes(PNG_BYTES)
                                }
                                2 -> File(base, "usa/Hero.png").apply {
                                    parentFile?.mkdirs()
                                    writeBytes(PNG_BYTES)
                                }
                                else -> null
                            }

                        val esdeFile = createArt(File(root, "ES-DE/downloaded_media/gba/covers"), esdeTier)
                        val cocoonFile = createArt(File(root, "Cocoon/downloaded_media/gba/icon"), cocoonTier)

                        val filesDir = File(root, "filesDir")
                        val store = ScraperStore(filesDir)
                        var scrapedFile: File? = null
                        if (scrapedTier > 0) {
                            val stem = if (scrapedTier == 2) "usa/Hero" else "Hero"
                            for (ext in exts) {
                                val data =
                                    when (ext) {
                                        "png" -> PNG_BYTES
                                        "jpg" -> JPG_BYTES
                                        else -> WEBP_BYTES
                                    }
                                scrapedFile = store.saveMedia("gba", ScraperStore.Slot.COVER, stem, ext, data)
                            }
                            // Only the final extension file may exist in the scraped slot directory.
                            val slotDir = store.slotDir("gba", ScraperStore.Slot.COVER)
                            val matching =
                                slotDir
                                    .walkTopDown()
                                    .filter { it.isFile && Entry.stem(it) == "Hero" }
                                    .toList()
                            check(matching.size == 1 && matching.single() == scrapedFile) {
                                "Stale scraped extensions remained: $matching"
                            }
                        }

                        // Metadata merge must never clobber ES-DE desc or inject disallowed keys.
                        store.saveMetadata(
                            "gba",
                            "usa/Hero.gba",
                            mapOf(
                                "desc" to "Scraped Desc",
                                "developer" to "Studio",
                                "name" to "Hijacked",
                                "hidden" to "true",
                            ),
                        )

                        val lib =
                            Library(
                                File(root, "roms"),
                                root,
                                Preferences.create(),
                                ::KXmlParser,
                                Fixtures.catalog(),
                                scrapedRoot = filesDir,
                            )
                        val entry = lib.games.single { it.key == "gba/usa/Hero.gba" }
                        val expectedCover = esdeFile ?: cocoonFile ?: scrapedFile
                        check(entry.cover == expectedCover) {
                            "Tier precedence violated (esde=$esdeTier cocoon=$cocoonTier scraped=$scrapedTier): expected=$expectedCover actual=${entry.cover}"
                        }
                        check(entry.title == "Hero")
                        check(entry.field("desc") == "ESDE Desc")
                        check(entry.field("developer") == "Studio")
                        check(entry.field("hidden").isEmpty())
                    } finally {
                        root.deleteRecursively()
                    }
                }

            // 3. Scrape engine state machine across SteamGridDB + ScreenScraper outcome combinations.
            val outcomeGen = arbitrary().enumValues(ProviderOutcome::class.java)
            qt()
                .withFixedSeed(seed xor 0x2222L)
                .withExamples(minOf(cases, 200))
                .forAll(outcomeGen, outcomeGen, booleans().all())
                .checkAssert { sgdbOut, ssOut, hasCuratedCover ->
                    val dir = Files.createTempDirectory(work.toPath(), "eng").toFile()
                    try {
                        val store = ScraperStore(File(dir, "filesDir"))
                        val rom = File(dir, "Chrono.sfc").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
                        val curated =
                            if (hasCuratedCover) {
                                File(dir, "ES-DE/cover.png").apply {
                                    parentFile?.mkdirs()
                                    writeBytes(PNG_BYTES)
                                }
                            } else {
                                null
                            }
                        val entry = Entry(Fixtures.SNES, rom, emptyMap()).apply { cover = curated }
                        var now = 1_000L
                        val sgdbLimiter = Scraper.RateLimiter(0L, clockMs = { now }, sleeper = { now += it })
                        val ssLimiter = Scraper.RateLimiter(0L, clockMs = { now }, sleeper = { now += it })
                        val ssCreds = ScraperAccount.ScreenScraperCredentials("u", "p", "dev", "devp")
                        var cancelled = false

                        val transport =
                            object : Scraper.Transport {
                                override fun getText(
                                    url: String,
                                    headers: Map<String, String>,
                                    provider: String,
                                ): String {
                                    val mode = if (provider == "SteamGridDB") sgdbOut else ssOut
                                    when (mode) {
                                        ProviderOutcome.CANCELLED -> {
                                            cancelled = true
                                            throw InterruptedException("Cancelled")
                                        }
                                        ProviderOutcome.DENIED -> throw Scraper.Denied(provider)
                                        ProviderOutcome.NOT_FOUND -> throw Scraper.NotFound()
                                        ProviderOutcome.API_LIMITED -> throw Scraper.Limited(provider, 200L)
                                        ProviderOutcome.OK,
                                        ProviderOutcome.MEDIA_LIMITED -> {}
                                    }
                                    return if (provider == "SteamGridDB") {
                                        when {
                                            url.contains("/search/autocomplete/") ->
                                                """{"success":true,"data":[{"id":1,"name":"Chrono","verified":true}]}"""
                                            url.contains("/grids/") ->
                                                """{"success":true,"data":[{"id":1,"score":10,"width":600,"height":900,"mime":"image/png","url":"https://cdn2.steamgriddb.com/c.png"}]}"""
                                            url.contains("/heroes/") ->
                                                """{"success":true,"data":[{"id":2,"score":10,"width":1920,"height":620,"mime":"image/jpeg","url":"https://cdn2.steamgriddb.com/h.jpg"}]}"""
                                            else -> """{"success":true,"data":[]}"""
                                        }
                                    } else {
                                        """{"response":{"jeu":{"developpeur":{"text":"Square"},"medias":[{"type":"box-2D","region":"us","format":"png","url":"https://media.screenscraper.fr/c.png"},{"type":"wheel-hd","region":"us","format":"png","url":"https://media.screenscraper.fr/l.png"}]}}}"""
                                    }
                                }

                                override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray {
                                    val mode = if (provider == "SteamGridDB") sgdbOut else ssOut
                                    if (mode == ProviderOutcome.MEDIA_LIMITED) {
                                        throw Scraper.Limited(provider, 200L)
                                    }
                                    return if (url.endsWith(".jpg")) JPG_BYTES else PNG_BYTES
                                }
                            }

                        val res =
                            Scraper.scrapeEntry(
                                decodeImage = HostImages::mime,
                                entry = entry,
                                store = store,
                                transport = transport,
                                steamGridKey = "key",
                                screenScraper = ssCreds,
                                allowRescrapeScrapedSlots = true,
                                sgdbLimiter = sgdbLimiter,
                                ssLimiter = ssLimiter,
                                shouldContinue = { !cancelled },
                                sleepMs = { now += it },
                            )

                        // Curated ES-DE cover is NEVER overwritten.
                        if (hasCuratedCover) {
                            check(!res.coverUpdated && res.cover == curated) {
                                "Curated cover was overwritten!"
                            }
                        }
                        if (res.cancelled) {
                            check(sgdbOut == ProviderOutcome.CANCELLED || ssOut == ProviderOutcome.CANCELLED) {
                                "Unexpected cancelled flag without CANCELLED provider outcome: $res"
                            }
                            // Any artwork committed by SteamGridDB before ScreenScraper cancelled must be preserved.
                            if (sgdbOut == ProviderOutcome.OK && ssOut == ProviderOutcome.CANCELLED) {
                                check(res.anyArtworkUpdated) {
                                    "Committed SteamGridDB artwork was lost when ScreenScraper cancelled: $res"
                                }
                            }
                            return@checkAssert
                        }
                        // Fatal auth errors are ALWAYS reported even when the other provider succeeded.
                        if (sgdbOut == ProviderOutcome.DENIED) {
                            check(res.fatalSteamGridDb && res.fatalProviderError && res.fatalErrorMessage != null) {
                                "SteamGridDB fatal auth error was suppressed: $res"
                            }
                        }
                        if (ssOut == ProviderOutcome.DENIED) {
                            check(res.fatalScreenScraper && res.fatalProviderError && res.fatalErrorMessage != null) {
                                "ScreenScraper fatal auth error was suppressed: $res"
                            }
                        }
                        // ScreenScraper metadata is ALWAYS persisted when jeuInfos succeeded (even if media was rate-limited).
                        if (ssOut == ProviderOutcome.OK || ssOut == ProviderOutcome.MEDIA_LIMITED) {
                            check(res.metadataUpdated && res.metadata["developer"] == "Square") {
                                "ScreenScraper metadata lost under $ssOut (sgdb=$sgdbOut): $res"
                            }
                        }
                    } finally {
                        dir.deleteRecursively()
                    }
                }
        } finally {
            work.deleteRecursively()
        }
    }
}
