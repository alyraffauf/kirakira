package town.aly.kirakira

import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.util.Base64
import org.json.JSONObject
import org.kxml2.io.KXmlParser

object ScraperTest {
    private val SAMPLE_PNG =
        Base64.getDecoder()
            .decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
            )
    private val SAMPLE_JPG =
        Base64.getDecoder()
            .decode(
                "/9j/4AAQSkZJRgABAgAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAABAAEDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDi6KKK+ZP3E//Z"
            )
    private val SAMPLE_WEBP =
        Base64.getDecoder().decode("UklGRh4AAABXRUJQVlA4TBEAAAAvAAAAAAfQ//73v/+BiOh/AAA=")

    private fun fullPrefs(): SharedPreferences {
        val lock = Any()
        val data = mutableMapOf<String, Any?>()
        fun newEditor(): SharedPreferences.Editor {
            val staged = mutableMapOf<String, Any?>()
            val removed = mutableSetOf<String>()
            var cleared = false
            return Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(SharedPreferences.Editor::class.java),
            ) { editorProxy, method, args ->
                when (method.name) {
                    "putString",
                    "putBoolean",
                    "putInt",
                    "putLong" -> {
                        val key = args[0] as String
                        removed.remove(key)
                        staged[key] = args[1]
                        editorProxy
                    }
                    "remove" -> {
                        val key = args[0] as String
                        staged.remove(key)
                        removed.add(key)
                        editorProxy
                    }
                    "clear" -> {
                        staged.clear()
                        removed.clear()
                        cleared = true
                        editorProxy
                    }
                    "apply",
                    "commit" -> {
                        synchronized(lock) {
                            if (cleared) data.clear()
                            for (key in removed) data.remove(key)
                            data.putAll(staged)
                        }
                        if (method.name == "commit") true else null
                    }
                    else -> throw UnsupportedOperationException(method.name)
                }
            } as SharedPreferences.Editor
        }
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "edit" -> newEditor()
                else ->
                    synchronized(lock) {
                        when (method.name) {
                            "contains" -> data.containsKey(args[0] as String)
                            "getAll" -> LinkedHashMap(data)
                            "getString",
                            "getBoolean",
                            "getInt",
                            "getLong" -> data.getOrDefault(args[0] as String, args[1])
                            else -> throw UnsupportedOperationException(method.name)
                        }
                    }
            }
        } as SharedPreferences
    }

    private fun testTitleNormalization() {
        check(Scraper.cleanTitle("Super Mario World (USA) [!]") == "Super Mario World")
        check(
            Scraper.cleanTitle("Final Fantasy VII (USA) (Disc 1) [b1]") == "Final Fantasy VII"
        )
        check(
            Scraper.cleanTitle("Legend of Zelda, The - Ocarina of Time (USA) (Rev 2)") ==
                "The Legend of Zelda - Ocarina of Time"
        )
        check(Scraper.cleanTitle("Legend of Zelda, The (USA)") == "The Legend of Zelda")
        check(Scraper.cleanTitle("Boy and His Blob, A (Europe)") == "A Boy and His Blob")
        check(Scraper.cleanTitle("Chrono_Trigger_(USA)") == "Chrono Trigger")
        check(Scraper.cleanTitle("   (Only In Parens)  ") == "Only In Parens")
        check(Scraper.cleanTitle("   ") == "")
    }

    private fun testSteamAppIdExtraction(work: File) {
        val dir = File(work, "steam_test").apply { mkdirs() }
        val catalog = Fixtures.catalog()
        val pc = Platform("steam", "Steam", "steam", "steam steamappid", emptyMap(), catalog)
        val gba = Fixtures.ADVANCE

        val byContent = File(dir, "Elden Ring.steam").apply {
            writeText("\uFEFF  1245620 \n", StandardCharsets.UTF_8)
        }
        check(Scraper.extractSteamAppId(Entry(pc, byContent, emptyMap())) == "1245620")

        val byUrl = File(dir, "Stardew Valley.steamappid").apply {
            writeText("steam://rungameid/413150\n", StandardCharsets.UTF_8)
        }
        check(Scraper.extractSteamAppId(Entry(pc, byUrl, emptyMap())) == "413150")

        val byStem = File(dir, "620.steam").apply { writeText("", StandardCharsets.UTF_8) }
        check(Scraper.extractSteamAppId(Entry(pc, byStem, emptyMap())) == "620")

        val zeroId = File(dir, "0.steam").apply { writeText("0", StandardCharsets.UTF_8) }
        check(Scraper.extractSteamAppId(Entry(pc, zeroId, emptyMap())) == null)

        val nonNumeric = File(dir, "Custom.steam").apply { writeText("not-an-id", StandardCharsets.UTF_8) }
        check(Scraper.extractSteamAppId(Entry(pc, nonNumeric, emptyMap())) == null)

        // Regular retro ROM containing digits must not be treated as a Steam App ID.
        val retro = File(dir, "12345.gba").apply { writeText("12345", StandardCharsets.UTF_8) }
        check(Scraper.extractSteamAppId(Entry(gba, retro, emptyMap())) == null)
    }

    private fun testSteamGridDbParsingAndSelection() {
        val steamResp =
            JSONObject("""{"success":true,"data":{"id":5273452,"name":"Elden Ring"}}""")
        check(Scraper.parseSteamGridGameBySteamId(steamResp) == 5273452)
        check(Scraper.parseSteamGridGameBySteamId(JSONObject("""{"success":false}""")) == null)

        val searchResp =
            JSONObject(
                """
                {
                  "success": true,
                  "data": [
                    {"id": 100, "name": "Super Mario World 2: Yoshi's Island", "verified": true},
                    {"id": 200, "name": "Super Mario World", "verified": true},
                    {"id": 300, "name": "Super Mario World: Return to Dinosaur Land", "verified": false}
                  ]
                }
                """
            )
        check(Scraper.parseSteamGridSearch(searchResp, "Super Mario World") == 200)

        // Cover selection: rejects nsfw/humor/epilepsy/non-HTTPS/animated, prefers portrait over wide banner.
        val gridsResp =
            JSONObject(
                """
                {
                  "success": true,
                  "data": [
                    {"id":1,"score":99,"width":600,"height":900,"nsfw":true,"mime":"image/png","url":"https://cdn2.steamgriddb.com/nsfw.png"},
                    {"id":2,"score":99,"width":600,"height":900,"humor":true,"mime":"image/png","url":"https://cdn2.steamgriddb.com/humor.png"},
                    {"id":3,"score":99,"width":600,"height":900,"mime":"image/gif","url":"https://cdn2.steamgriddb.com/anim.gif"},
                    {"id":4,"score":99,"width":600,"height":900,"mime":"image/png","url":"http://insecure.example/cover.png"},
                    {"id":8,"score":99,"width":600,"height":900,"mime":"image/png","url":"https://evil.example/untrusted.png"},
                    {"id":5,"score":50,"width":920,"height":430,"mime":"image/png","url":"https://cdn2.steamgriddb.com/wide.png"},
                    {"id":6,"score":10,"width":600,"height":900,"mime":"image/webp","url":"https://cdn2.steamgriddb.com/portrait.webp"},
                    {"id":7,"score":25,"width":600,"height":900,"mime":"image/png","url":"https://cdn2.steamgriddb.com/portrait-best.png"}
                  ]
                }
                """
            )
        val cover = Scraper.selectSteamGridCandidate(gridsResp, ScraperStore.Slot.COVER)
        check(cover != null && cover.url == "https://cdn2.steamgriddb.com/portrait-best.png" && cover.extension == "png")

        // Hero selection: prefers landscape high-res image.
        val heroesResp =
            JSONObject(
                """
                {
                  "success": true,
                  "data": [
                    {"id":1,"score":5,"width":800,"height":1200,"mime":"image/jpeg","url":"https://cdn2.steamgriddb.com/tall.jpg"},
                    {"id":2,"score":12,"width":1920,"height":620,"mime":"image/jpeg","url":"https://cdn2.steamgriddb.com/hero.jpg"}
                  ]
                }
                """
            )
        val hero = Scraper.selectSteamGridCandidate(heroesResp, ScraperStore.Slot.HERO)
        check(hero != null && hero.url == "https://cdn2.steamgriddb.com/hero.jpg" && hero.extension == "jpg")

        // Logo selection: prefers transparent PNG over JPEG.
        val logosResp =
            JSONObject(
                """
                {
                  "success": true,
                  "data": [
                    {"id":1,"score":20,"width":800,"height":300,"mime":"image/jpeg","url":"https://cdn2.steamgriddb.com/logo.jpg"},
                    {"id":2,"score":15,"width":800,"height":300,"mime":"image/png","url":"https://cdn2.steamgriddb.com/logo.png"}
                  ]
                }
                """
            )
        val logo = Scraper.selectSteamGridCandidate(logosResp, ScraperStore.Slot.LOGO)
        check(logo != null && logo.url == "https://cdn2.steamgriddb.com/logo.png" && logo.extension == "png")
    }

    private fun testScreenScraperSystemIdsAndParsing() {
        // Canonical IDs
        check(Scraper.screenScraperSystemId("nes") == 3)
        check(Scraper.screenScraperSystemId("snes") == 4)
        check(Scraper.screenScraperSystemId("gba") == 12)
        check(Scraper.screenScraperSystemId("nds") == 15)
        check(Scraper.screenScraperSystemId("n3ds") == 17)
        check(Scraper.screenScraperSystemId("psx") == 57)
        check(Scraper.screenScraperSystemId("ps2") == 58)
        check(Scraper.screenScraperSystemId("psp") == 61)
        check(Scraper.screenScraperSystemId("gc") == 13)
        check(Scraper.screenScraperSystemId("wii") == 16)
        check(Scraper.screenScraperSystemId("dreamcast") == 23)
        check(Scraper.screenScraperSystemId("genesis") == 1)
        check(Scraper.screenScraperSystemId("switch") == 225)
        check(Scraper.screenScraperSystemId("arcade") == 75)

        // Aliases reuse canonical mappings
        check(Scraper.screenScraperSystemId("sfc") == 4)
        check(Scraper.screenScraperSystemId("snesna") == 4)
        check(Scraper.screenScraperSystemId("famicom") == 3)
        check(Scraper.screenScraperSystemId("megadrive") == 1)
        check(Scraper.screenScraperSystemId("megadrivejp") == 1)
        check(Scraper.screenScraperSystemId("megacd") == 20)
        check(Scraper.screenScraperSystemId("saturnjp") == 22)
        check(Scraper.screenScraperSystemId("neogeocdjp") == 70)
        check(Scraper.screenScraperSystemId("tg16") == 31)
        check(Scraper.screenScraperSystemId("mame") == 75)
        check(Scraper.screenScraperSystemId("fbneo") == 75)
        check(Scraper.screenScraperSystemId("cps2") == 75)
        check(Scraper.screenScraperSystemId("unknown_custom_console") == 0)

        val ssJson =
            JSONObject(
                """
                {
                  "response": {
                    "jeu": {
                      "id": "42",
                      "synopsis": [
                        {"langue": "fr", "text": "Description en francais"},
                        {"langue": "en", "text": "Mario saves Dinosaur Land."}
                      ],
                      "genres": [
                        {"noms": [{"langue": "fr", "text": "Plateforme"}, {"langue": "en", "text": "Platform"}]},
                        {"noms": [{"langue": "en", "text": "Action"}]}
                      ],
                      "developpeur": {"text": "Nintendo EAD"},
                      "editeur": {"text": "Nintendo"},
                      "dates": [
                        {"region": "jp", "text": "1990-11-21"},
                        {"region": "us", "text": "1991-08-13"}
                      ],
                      "note": {"text": "19"},
                      "joueurs": {"text": "1-2"},
                      "medias": [
                        {"type": "box-3D", "region": "us", "format": "png", "url": "https://media.screenscraper.fr/box3d.png"},
                        {"type": "box-2D", "region": "jp", "format": "png", "url": "https://media.screenscraper.fr/box2d-jp.png"},
                        {"type": "box-2D", "region": "us", "format": "png", "url": "https://media.screenscraper.fr/box2d-us.png"},
                        {"type": "box-2D", "region": "us", "format": "png", "url": "http://insecure.example/box.png"},
                        {"type": "box-2D", "region": "us", "format": "png", "url": "https://evil.example/box.png"},
                        {"type": "ss", "region": "wor", "format": "png", "url": "https://media.screenscraper.fr/ss.png"},
                        {"type": "fanart", "region": "wor", "format": "jpg", "url": "https://media.screenscraper.fr/fanart.jpg"},
                        {"type": "wheel", "region": "us", "format": "png", "url": "https://media.screenscraper.fr/wheel.png"},
                        {"type": "wheel-hd", "region": "us", "format": "png", "url": "https://media.screenscraper.fr/wheel-hd.png"}
                      ]
                    }
                  }
                }
                """
            )
        val parsed = checkNotNull(Scraper.parseScreenScraperResponse(ssJson))
        check(parsed.metadata["desc"] == "Mario saves Dinosaur Land.")
        check(parsed.metadata["genre"] == "Platform, Action")
        check(parsed.metadata["developer"] == "Nintendo EAD")
        check(parsed.metadata["publisher"] == "Nintendo")
        check(parsed.metadata["releasedate"] == "19910813T000000")
        check(parsed.metadata["rating"] == "0.95")
        check(parsed.metadata["players"] == "1-2")
        check(parsed.cover?.url == "https://media.screenscraper.fr/box2d-us.png")
        check(parsed.hero?.url == "https://media.screenscraper.fr/fanart.jpg")
        check(parsed.logo?.url == "https://media.screenscraper.fr/wheel-hd.png")
        check(Scraper.normalizeReleaseDate("1995") == "19950101T000000")
        check(Scraper.normalizeReleaseDate("0000-00-00") == null)
    }

    private fun testPrivateStoragePrecedenceAndMetadataMerge(work: File) {
        val root = File(work, "precedence_test").apply { mkdirs() }
        val romsDir = File(root, "roms/gba").apply { mkdirs() }
        val appPrivateDir = File(root, "filesDir").apply { mkdirs() }

        File(romsDir, "Alpha.gba").writeBytes(byteArrayOf(1, 2, 3))
        File(romsDir, "Beta.gba").writeBytes(byteArrayOf(4, 5, 6))
        File(romsDir, "Gamma.gba").writeBytes(byteArrayOf(7, 8, 9))

        // ES-DE gamelist provides name + desc for Alpha, and nothing for Beta/Gamma.
        val gamelistDir = File(root, "ES-DE/gamelists/gba").apply { mkdirs() }
        File(gamelistDir, "gamelist.xml").writeText(
            """
            <gameList>
              <game>
                <path>./Alpha.gba</path>
                <name>Alpha Curated</name>
                <desc>ES-DE curated description</desc>
                <favorite>true</favorite>
              </game>
              <game>
                <path>./usa/Delta.gba</path>
                <name>Delta</name>
              </game>
            </gameList>
            """
        )

        // ES-DE media: Alpha has cover + fanart.
        val esdeCover = File(root, "ES-DE/downloaded_media/gba/covers/Alpha.png").apply {
            parentFile?.mkdirs()
            writeBytes(SAMPLE_PNG)
        }
        val esdeHero = File(root, "ES-DE/downloaded_media/gba/fanart/Alpha.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(SAMPLE_JPG)
        }

        // Cocoon media: Beta has hero only.
        val cocoonHero = File(root, "Cocoon/downloaded_media/gba/hero/Beta.png").apply {
            parentFile?.mkdirs()
            writeBytes(SAMPLE_PNG)
        }

        // KiraKira private scraped media for Alpha, Beta, Gamma.
        val store = ScraperStore(appPrivateDir)
        store.saveMedia("gba", ScraperStore.Slot.COVER, "Alpha", "jpg", SAMPLE_JPG)
        // Extension replacement: saving PNG removes previous JPG.
        val alphaScrapedCover = store.saveMedia("gba", ScraperStore.Slot.COVER, "Alpha", "png", SAMPLE_PNG)
        check(!File(store.slotDir("gba", ScraperStore.Slot.COVER), "Alpha.jpg").exists())
        check(alphaScrapedCover.isFile && store.isScrapedFile(alphaScrapedCover))
        val alphaScrapedLogo = store.saveMedia("gba", ScraperStore.Slot.LOGO, "Alpha", "png", SAMPLE_PNG)

        val betaScrapedCover = store.saveMedia("gba", ScraperStore.Slot.COVER, "Beta", "webp", SAMPLE_WEBP)
        store.saveMedia("gba", ScraperStore.Slot.HERO, "Beta", "jpg", SAMPLE_JPG)

        val gammaScrapedCover = store.saveMedia("gba", ScraperStore.Slot.COVER, "Gamma", "png", SAMPLE_PNG)
        val gammaScrapedHero = store.saveMedia("gba", ScraperStore.Slot.HERO, "Gamma", "jpg", SAMPLE_JPG)
        val gammaScrapedLogo = store.saveMedia("gba", ScraperStore.Slot.LOGO, "Gamma", "png", SAMPLE_PNG)

        // Save scraped metadata including fields that should NOT clobber ES-DE and disallowed keys.
        store.saveMetadata(
            "gba",
            "Alpha.gba",
            mapOf(
                "desc" to "Scraped description that must NOT clobber ES-DE",
                "genre" to "RPG",
                "developer" to "Studio A",
                "releasedate" to "20030510T000000",
                "rating" to "0.85",
                "players" to "1",
                "name" to "Hijacked Name",
                "hidden" to "true",
                "favorite" to "false",
            ),
        )
        store.saveMetadata(
            "gba",
            "Gamma.gba",
            mapOf(
                "desc" to "Gamma scraped description",
                "publisher" to "Pub G",
            ),
        )

        // Path traversal must be rejected.
        var rejectedTraversal = false
        try {
            store.saveMedia("gba", ScraperStore.Slot.COVER, "../escape", "png", SAMPLE_PNG)
        } catch (_: IllegalArgumentException) {
            rejectedTraversal = true
        }
        check(rejectedTraversal) { "Path traversal stem was not rejected" }

        // Nested ROM with flat ES-DE cover must NOT be overridden by nested scraped cover.
        val nestedDir = File(romsDir, "usa").apply { mkdirs() }
        File(nestedDir, "Delta.gba").writeBytes(byteArrayOf(10, 11, 12))
        val esdeFlatDelta = File(root, "ES-DE/downloaded_media/gba/covers/Delta.png").apply {
            parentFile?.mkdirs()
            writeBytes(SAMPLE_PNG)
        }
        store.saveMedia("gba", ScraperStore.Slot.COVER, "usa/Delta", "png", SAMPLE_PNG)

        val library =
            Library(
                File(root, "roms"),
                root,
                Preferences.create(),
                ::KXmlParser,
                Fixtures.catalog(),
                scrapedRoot = appPrivateDir,
            )
        val byKey = library.games.associateBy { it.key }
        val alpha = checkNotNull(byKey["gba/Alpha.gba"])
        val beta = checkNotNull(byKey["gba/Beta.gba"])
        val gamma = checkNotNull(byKey["gba/Gamma.gba"])
        val delta = checkNotNull(byKey["gba/usa/Delta.gba"])

        // Precedence: ES-DE > Cocoon > KiraKira scraped (strict tier precedence even across nested vs flat).
        check(delta.cover == esdeFlatDelta) { "Nested scraped cover must NOT override flat ES-DE cover" }
        check(alpha.cover == esdeCover) { "ES-DE cover must take precedence over scraped cover" }
        check(alpha.hero == esdeHero) { "ES-DE fanart must take precedence over scraped hero" }
        check(alpha.logo == alphaScrapedLogo) { "Scraped logo must fill missing ES-DE logo" }

        check(beta.cover == betaScrapedCover) { "Scraped cover must fill missing cover" }
        check(beta.hero == cocoonHero) { "Cocoon hero must take precedence over scraped hero" }

        check(gamma.cover == gammaScrapedCover)
        check(gamma.hero == gammaScrapedHero)
        check(gamma.logo == gammaScrapedLogo)

        // Metadata merge: ES-DE fields preserved, missing fields filled, disallowed keys ignored.
        check(alpha.title == "Alpha Curated")
        check(alpha.favorite)
        check(alpha.field("desc") == "ES-DE curated description") { "Scraped desc clobbered ES-DE desc" }
        check(alpha.field("genre") == "RPG")
        check(alpha.field("developer") == "Studio A")
        check(alpha.year() == "2003")
        check(alpha.field("rating") == "0.85")
        check(alpha.field("players") == "1")
        check(alpha.field("hidden").isEmpty())

        check(gamma.field("desc") == "Gamma scraped description")
        check(gamma.field("publisher") == "Pub G")

        // ES-DE directory was never written to by ScraperStore.
        check(!File(root, "ES-DE/downloaded_media/gba/covers/Gamma.png").exists())
        check(!File(root, "ES-DE/downloaded_media/gba/marquees/Alpha.png").exists())
    }

    private fun testEndToEndScrapeAndRateLimitErrors(work: File) {
        val dir = File(work, "e2e_test").apply { mkdirs() }
        val store = ScraperStore(File(dir, "filesDir"))
        val catalog = Fixtures.catalog()

        // 1. Steam shortcut lookup by Steam App ID directly (never hits autocomplete).
        val steamSystem = Platform("steam", "Steam", "steam", "steam", emptyMap(), catalog)
        val steamFile = File(dir, "Portal 2.steam").apply { writeText("620", StandardCharsets.UTF_8) }
        val steamEntry = Entry(steamSystem, steamFile, emptyMap())
        val requestedUrls = mutableListOf<String>()
        val steamTransport =
            object : Scraper.Transport {
                override fun getText(url: String, headers: Map<String, String>, provider: String): String {
                    requestedUrls.add(url)
                    check(headers["Authorization"] == "Bearer test-sgdb-key")
                    return when {
                        url.endsWith("/games/steam/620") ->
                            """{"success":true,"data":{"id":9001,"name":"Portal 2"}}"""
                        url.contains("/grids/game/9001") ->
                            """{"success":true,"data":[{"id":1,"score":10,"width":600,"height":900,"mime":"image/png","url":"https://cdn2.steamgriddb.com/p2-cover.png"}]}"""
                        url.contains("/heroes/game/9001") ->
                            """{"success":true,"data":[{"id":2,"score":10,"width":1920,"height":620,"mime":"image/jpeg","url":"https://cdn2.steamgriddb.com/p2-hero.jpg"}]}"""
                        url.contains("/logos/game/9001") ->
                            """{"success":true,"data":[{"id":3,"score":10,"width":800,"height":300,"mime":"image/webp","url":"https://cdn2.steamgriddb.com/p2-logo.webp"}]}"""
                        else -> throw AssertionError("Unexpected URL: $url")
                    }
                }

                override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray =
                    when {
                        url.endsWith(".png") -> SAMPLE_PNG
                        url.endsWith(".jpg") -> SAMPLE_JPG
                        url.endsWith(".webp") -> SAMPLE_WEBP
                        else -> throw AssertionError("Unexpected image URL: $url")
                    }
            }
        val steamResult =
            Scraper.scrapeEntry(
                decodeImage = HostImages::mime,
                entry = steamEntry,
                store = store,
                transport = steamTransport,
                steamGridKey = "test-sgdb-key",
                screenScraper = null,
                allowRescrapeScrapedSlots = true,
            )
        check(requestedUrls.any { it.endsWith("/games/steam/620") })
        check(requestedUrls.none { it.contains("/search/autocomplete/") })
        check(steamResult.coverUpdated && steamResult.cover?.isFile == true)
        check(steamResult.heroUpdated && steamResult.hero?.isFile == true)
        check(steamResult.logoUpdated && steamResult.logo?.isFile == true)

        // 2. Corrupted/HTML image bytes are rejected and never written to disk.
        val htmlBytes = "<html><body>Error</body></html>".toByteArray(StandardCharsets.UTF_8)
        check(ImageFiles.downloadExtension(SAMPLE_PNG, HostImages::mime) == "png")
        check(ImageFiles.downloadExtension(SAMPLE_JPG, HostImages::mime) == "jpg")
        check(ImageFiles.downloadExtension(SAMPLE_WEBP, HostImages::mime) == "webp")
        check(ImageFiles.downloadExtension(htmlBytes, HostImages::mime) == null)

        // 3. Curated ES-DE cover is preserved while missing hero/logo + ScreenScraper metadata are scraped.
        val romFile = File(dir, "Chrono Trigger (USA).sfc").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val curatedCover = File(dir, "ES-DE/downloaded_media/snes/covers/Chrono Trigger (USA).png").apply {
            parentFile?.mkdirs()
            writeBytes(SAMPLE_PNG)
        }
        val snesEntry = Entry(Fixtures.SNES, romFile, mapOf("desc" to "Keep ES-DE desc")).apply {
            cover = curatedCover
        }
        var developer = "Square"
        val comboTransport =
            object : Scraper.Transport {
                override fun getText(url: String, headers: Map<String, String>, provider: String): String {
                    return when {
                        url.contains("/search/autocomplete/") ->
                            """{"success":true,"data":[{"id":77,"name":"Chrono Trigger","verified":true}]}"""
                        url.contains("/heroes/game/77") ->
                            """{"success":true,"data":[{"id":1,"score":5,"width":1920,"height":620,"mime":"image/jpeg","url":"https://cdn2.steamgriddb.com/ct-hero.jpg"}]}"""
                        url.contains("/logos/game/77") ->
                            """{"success":true,"data":[]}"""
                        url.contains("jeuInfos.php") -> {
                            check(url.contains("systemeid=4")) { "Expected SNES systemeid=4 in $url" }
                            """
                            {
                              "response": {
                                "jeu": {
                                  "synopsis": [{"langue": "en", "text": "Scraped desc"}],
                                  "developpeur": {"text": "$developer"},
                                  "editeur": {"text": "Square"},
                                  "note": {"text": "20"},
                                  "medias": [
                                    {"type": "wheel-hd", "region": "us", "format": "png", "url": "https://media.screenscraper.fr/ct-logo.png"}
                                  ]
                                }
                              }
                            }
                            """
                        }
                        else -> throw AssertionError("Unexpected URL: $url")
                    }
                }

                override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray =
                    if (url.endsWith(".jpg")) SAMPLE_JPG else SAMPLE_PNG
            }
        val ssCreds = ScraperAccount.ScreenScraperCredentials("alice", "secret", "dev1", "devpass")
        val snesResult =
            Scraper.scrapeEntry(
                decodeImage = HostImages::mime,
                entry = snesEntry,
                store = store,
                transport = comboTransport,
                steamGridKey = "test-sgdb-key",
                screenScraper = ssCreds,
                allowRescrapeScrapedSlots = true,
            )
        check(!snesResult.coverUpdated && snesResult.cover == curatedCover) {
            "Curated ES-DE cover must not be overwritten"
        }
        check(snesResult.heroUpdated && snesResult.hero?.isFile == true)
        check(snesResult.logoUpdated && snesResult.logo?.isFile == true)
        check(snesResult.metadataUpdated)
        snesEntry.mergeMetadata(snesResult.metadata)
        check(snesEntry.field("desc") == "Keep ES-DE desc")
        check(snesEntry.field("developer") == "Square")
        check(snesEntry.field("rating") == "1.00")

        developer = "Square Enix"
        val refreshed =
            Scraper.scrapeEntry(
                decodeImage = HostImages::mime,
                entry = snesEntry,
                store = store,
                transport = comboTransport,
                steamGridKey = null,
                screenScraper = ssCreds,
                allowRescrapeScrapedSlots = true,
            )
        check(refreshed.metadataUpdated)
        snesEntry.mergeMetadata(refreshed.metadata)
        val reloaded = Entry(Fixtures.SNES, romFile, mapOf("desc" to "Keep ES-DE desc"))
        reloaded.mergeMetadata(store.readMetadata("snes").getValue(romFile.name))
        check(snesEntry.field("developer") == "Square Enix")
        check(snesEntry.field("desc") == "Keep ES-DE desc")
        check(snesEntry.metadata == reloaded.metadata)

        // 4. Rate-limit classification & backoff retries.
        check(Scraper.classifyHttpStatus(200) == Scraper.HttpStatus.OK)
        check(Scraper.classifyHttpStatus(401) == Scraper.HttpStatus.DENIED)
        check(Scraper.classifyHttpStatus(403) == Scraper.HttpStatus.DENIED)
        check(Scraper.classifyHttpStatus(404) == Scraper.HttpStatus.NOT_FOUND)
        check(Scraper.classifyHttpStatus(429) == Scraper.HttpStatus.LIMITED)
        check(Scraper.classifyHttpStatus(430) == Scraper.HttpStatus.LIMITED)
        check(Scraper.classifyHttpStatus(431) == Scraper.HttpStatus.LIMITED)
        check(Scraper.classifyHttpStatus(503) == Scraper.HttpStatus.UNAVAILABLE)

        var now = 1_000L
        val sleeps = mutableListOf<Long>()
        val limiter = Scraper.RateLimiter(minSpacingMs = 200L, clockMs = { now }, sleeper = { ms ->
            sleeps.add(ms)
            now += ms
        })
        var attempts = 0
        val retried =
            Scraper.executeWithBackoff(
                limiter = limiter,
                shouldContinue = { true },
                sleepMs = { ms ->
                    sleeps.add(ms)
                    now += ms
                },
            ) {
                attempts++
                if (attempts == 1) throw Scraper.Limited("SteamGridDB", retryAfterMs = 1_000L)
                if (attempts == 2) throw Scraper.Unavailable("SteamGridDB", 503)
                "ok"
            }
        check(retried == "ok" && attempts == 3)
        check(sleeps.sum() >= 2_500L)

        // Denied credentials return fatalProviderError = true.
        val deniedTransport =
            object : Scraper.Transport {
                override fun getText(url: String, headers: Map<String, String>, provider: String): String {
                    throw Scraper.Denied(provider)
                }

                override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray =
                    throw AssertionError("Should not download on denied API")
            }
        val deniedEntry = Entry(Fixtures.GBA, File(dir, "Denied.gba"), emptyMap())
        val deniedRes =
            Scraper.scrapeEntry(
                decodeImage = HostImages::mime,
                entry = deniedEntry,
                store = store,
                transport = deniedTransport,
                steamGridKey = "bad-key",
                screenScraper = null,
                allowRescrapeScrapedSlots = true,
            )
        check(!deniedRes.anyUpdated && deniedRes.fatalProviderError && deniedRes.error != null)

        // Denied SteamGridDB credentials STILL report fatalSteamGridDb even when ScreenScraper succeeds.
        val fallbackWithFatalTransport =
            object : Scraper.Transport {
                override fun getText(url: String, headers: Map<String, String>, provider: String): String {
                    if (provider == "SteamGridDB") throw Scraper.Denied("SteamGridDB")
                    return """{"response":{"jeu":{"developpeur":{"text":"Capcom"},"medias":[{"type":"box-2D","region":"us","format":"png","url":"https://media.screenscraper.fr/fallback.png"}]}}}"""
                }

                override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray = SAMPLE_PNG
            }
        val fallbackEntry = Entry(Fixtures.SNES, File(dir, "Mega Man X.sfc").apply { writeBytes(byteArrayOf(9)) }, emptyMap())
        val fallbackRes =
            Scraper.scrapeEntry(
                decodeImage = HostImages::mime,
                entry = fallbackEntry,
                store = store,
                transport = fallbackWithFatalTransport,
                steamGridKey = "revoked-key",
                screenScraper = ssCreds,
                allowRescrapeScrapedSlots = true,
            )
        check(fallbackRes.coverUpdated && fallbackRes.fatalSteamGridDb && fallbackRes.fatalProviderError) {
            "Fatal SteamGridDB error must not be suppressed when ScreenScraper succeeds"
        }
        check(fallbackRes.fatalErrorMessage?.contains("SteamGridDB") == true)

        // Media download rate limits (Limited) propagate to the provider limiter and stop further hammering.
        var mediaNow = 5_000L
        val mediaSleeps = mutableListOf<Long>()
        val mediaLimiter = Scraper.RateLimiter(minSpacingMs = 0L, clockMs = { mediaNow }, sleeper = { ms ->
            mediaSleeps.add(ms)
            mediaNow += ms
        })
        var mediaGetBytesCalls = 0
        val mediaLimitedTransport =
            object : Scraper.Transport {
                override fun getText(url: String, headers: Map<String, String>, provider: String): String =
                    when {
                        url.contains("/search/autocomplete/") ->
                            """{"success":true,"data":[{"id":88,"name":"Metroid","verified":true}]}"""
                        url.contains("/grids/game/88") ->
                            """{"success":true,"data":[{"id":1,"score":10,"width":600,"height":900,"mime":"image/png","url":"https://cdn2.steamgriddb.com/m-cover.png"}]}"""
                        url.contains("/heroes/game/88") ->
                            throw AssertionError("Should not continue hitting heroes after cover download was rate-limited")
                        else -> """{"success":true,"data":[]}"""
                    }

                override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray {
                    mediaGetBytesCalls++
                    throw Scraper.Limited(provider, retryAfterMs = 1_500L)
                }
            }
        val limitedEntry = Entry(Fixtures.GBA, File(dir, "Metroid.gba").apply { writeBytes(byteArrayOf(7)) }, emptyMap())
        val limitedRes =
            Scraper.scrapeEntry(
                decodeImage = HostImages::mime,
                entry = limitedEntry,
                store = store,
                transport = mediaLimitedTransport,
                steamGridKey = "ok-key",
                screenScraper = null,
                allowRescrapeScrapedSlots = true,
                sgdbLimiter = mediaLimiter,
                sleepMs = { ms ->
                    mediaSleeps.add(ms)
                    mediaNow += ms
                },
            )
        check(!limitedRes.anyUpdated && limitedRes.error?.contains("rate limit", ignoreCase = true) == true) {
            "Expected media rate limit error, got: $limitedRes"
        }
        check(mediaGetBytesCalls >= 2 && mediaSleeps.sum() >= 1_500L) {
            "Expected backoff retries honoring Retry-After on media download, calls=$mediaGetBytesCalls sleeps=$mediaSleeps"
        }

        // ScreenScraper metadata is preserved even when its artwork download hits a rate limit.
        var ssMediaNow = 10_000L
        val ssMediaLimiter = Scraper.RateLimiter(minSpacingMs = 0L, clockMs = { ssMediaNow }, sleeper = { ssMediaNow += it })
        var ssBytesCalls = 0
        val ssMediaLimitedTransport =
            object : Scraper.Transport {
                override fun getText(url: String, headers: Map<String, String>, provider: String): String =
                    """{"response":{"jeu":{"developpeur":{"text":"Konami"},"medias":[{"type":"box-2D","region":"us","format":"png","url":"https://media.screenscraper.fr/cv-box.png"},{"type":"fanart","region":"wor","format":"jpg","url":"https://media.screenscraper.fr/cv-hero.jpg"}]}}}"""

                override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray {
                    ssBytesCalls++
                    if (url.contains("cv-hero")) {
                        throw AssertionError("Should not attempt hero download after cover download was rate-limited")
                    }
                    throw Scraper.Limited(provider, retryAfterMs = 1_000L)
                }
            }
        val ssLimitedEntry = Entry(Fixtures.GBA, File(dir, "Castlevania.gba").apply { writeBytes(byteArrayOf(5)) }, emptyMap())
        val ssLimitedRes =
            Scraper.scrapeEntry(
                decodeImage = HostImages::mime,
                entry = ssLimitedEntry,
                store = store,
                transport = ssMediaLimitedTransport,
                steamGridKey = null,
                screenScraper = ssCreds,
                allowRescrapeScrapedSlots = true,
                ssLimiter = ssMediaLimiter,
                sleepMs = { ssMediaNow += it },
            )
        check(ssLimitedRes.metadataUpdated && ssLimitedRes.metadata["developer"] == "Konami") {
            "Already-fetched ScreenScraper metadata must be persisted when artwork download is rate-limited"
        }
        check(!ssLimitedRes.coverUpdated && !ssLimitedRes.heroUpdated && ssBytesCalls >= 2)

        // Provider host allowlist validation.
        check(Scraper.isTrustedProviderUrl("https://www.steamgriddb.com/api/v2/games/steam/620", "SteamGridDB"))
        check(Scraper.isTrustedProviderUrl("https://cdn2.steamgriddb.com/file/sgdb-cdn/grid/abc.png", "SteamGridDB"))
        check(!Scraper.isTrustedProviderUrl("https://evil.example/abc.png", "SteamGridDB"))
        check(!Scraper.isTrustedProviderUrl("https://steamgriddb.com.evil.example/abc.png", "SteamGridDB"))
        check(!Scraper.isTrustedProviderUrl("https://media.screenscraper.fr/abc.png", "SteamGridDB"))
        check(Scraper.isTrustedProviderUrl("https://api.screenscraper.fr/api2/jeuInfos.php", "ScreenScraper"))
        check(Scraper.isTrustedProviderUrl("https://media.screenscraper.fr/image.png", "ScreenScraper"))
        check(!Scraper.isTrustedProviderUrl("https://evil.example/image.png", "ScreenScraper"))
        check(!Scraper.isTrustedProviderUrl("https://screenscraper.fr.evil.example/image.png", "ScreenScraper"))

        // Strict HTTPS & provider host check rejects untrusted HTTPS hosts without connecting.
        var rejectedUntrusted = false
        try {
            Scraper.httpGet(
                url = "https://evil.example/cover.png",
                headers = emptyMap(),
                provider = "SteamGridDB",
                connectTimeoutMs = 1000,
                readTimeoutMs = 1000,
                maxBytes = 1024,
                allowRedirects = true,
                userAgent = "KiraKira-Test",
            )
        } catch (_: IOException) {
            rejectedUntrusted = true
        }
        check(rejectedUntrusted) { "Untrusted HTTPS host must be rejected" }

        // Strict HTTPS check rejects cleartext http:// URLs.
        var rejectedHttp = false
        try {
            Scraper.httpGet(
                url = "http://www.steamgriddb.com/api/v2/search/autocomplete/mario",
                headers = emptyMap(),
                provider = "SteamGridDB",
                connectTimeoutMs = 1000,
                readTimeoutMs = 1000,
                maxBytes = 1024,
                allowRedirects = false,
                userAgent = "KiraKira-Test",
            )
        } catch (_: IOException) {
            rejectedHttp = true
        }
        check(rejectedHttp) { "Cleartext http:// URL must be rejected" }

        // Cancellation interrupts promptly.
        var cancelled = false
        try {
            Scraper.executeWithBackoff(
                limiter = Scraper.RateLimiter(0L),
                shouldContinue = { false },
            ) { "unreachable" }
        } catch (_: InterruptedException) {
            cancelled = true
        }
        check(cancelled) { "Cancellation must throw InterruptedException" }
    }

    private fun testAccountEncryptionAndBackupExclusion() {
        val prefs = fullPrefs()
        val fakeIv = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        val account =
            ScraperAccount(
                prefs = prefs,
                encryptor = { plain ->
                    val encoded = plain.toByteArray(StandardCharsets.UTF_8).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
                    fakeIv to encoded
                },
                decryptor = { iv, encoded ->
                    if (!iv.contentEquals(fakeIv)) throw GeneralSecurityException("Bad IV")
                    String(encoded.map { (it.toInt() xor 0x5A).toByte() }.toByteArray(), StandardCharsets.UTF_8)
                },
            )

        check(!account.hasAnyProvider())
        check(account.steamGridDbKey() == null)
        check(account.screenScraper() == null)

        // SteamGridDB save + decrypt round-trip (plaintext must NOT appear in SharedPreferences).
        account.applySave(account.prepareSaveSteamGridDb("sgdb-secret-api-key-123"))
        check(account.hasSteamGridDb() && account.hasAnyProvider())
        check(account.steamGridDbKey() == "sgdb-secret-api-key-123")
        check(prefs.all.values.none { it.toString().contains("sgdb-secret-api-key-123") }) {
            "SteamGridDB API key stored in plaintext!"
        }

        // ScreenScraper save + decrypt round-trip with optional dev credentials.
        account.applySave(account.prepareSaveScreenScraper("player1", "ss-pass-99", "dev-id", "dev-secret-77"))
        check(account.hasScreenScraper())
        check(account.screenScraperUsername() == "player1")
        check(account.screenScraperDevId() == "dev-id")
        val ss = checkNotNull(account.screenScraper())
        check(ss.username == "player1" && ss.password == "ss-pass-99" && ss.devId == "dev-id" && ss.devPassword == "dev-secret-77")
        check(prefs.all.values.none { it.toString().contains("ss-pass-99") })
        check(prefs.all.values.none { it.toString().contains("dev-secret-77") })

        // Blank or partial dev credentials must fail validation (ScreenScraper v2 API requires devid/devpassword).
        for (pair in listOf("" to "", "devOnly" to "", "" to "passOnly")) {
            var rejectedDev = false
            try {
                account.prepareSaveScreenScraper("player1", "pass", pair.first, pair.second)
            } catch (_: IllegalArgumentException) {
                rejectedDev = true
            }
            check(rejectedDev) { "Expected dev credentials $pair to be rejected" }
        }

        // Corrupted ciphertext must throw KeystoreException rather than returning bogus data.
        prefs.edit().putString(ScraperAccount.KEY_SGDB_IV, "!!!not-base64!!!").apply()
        var threwKeystore = false
        try {
            account.steamGridDbKey()
        } catch (_: ScraperAccount.KeystoreException) {
            threwKeystore = true
        }
        check(threwKeystore)

        account.clearSteamGridDb()
        check(!account.hasSteamGridDb())
        account.clearScreenScraper()
        check(!account.hasScreenScraper() && !account.hasAnyProvider())

        // Verify Home.isExcludedBackupPref blocks all scraper & account credential keys.
        val excludedKeys =
            listOf(
                ScraperAccount.KEY_SGDB_IV,
                ScraperAccount.KEY_SGDB_KEY,
                ScraperAccount.KEY_SS_USER,
                ScraperAccount.KEY_SS_PASS_IV,
                ScraperAccount.KEY_SS_PASS,
                ScraperAccount.KEY_SS_DEVID,
                ScraperAccount.KEY_SS_DEVPASS_IV,
                ScraperAccount.KEY_SS_DEVPASS,
                "scraper_api_key",
                "steamgriddb_key",
                "screenscraper_password",
                "ra_token",
                "account",
                "shelf.v1",
            )
        for (key in excludedKeys) {
            check(Home.isExcludedBackupPref(key)) { "Credential/sensitive pref $key was NOT excluded from backup" }
        }
        val allowedKeys = listOf("dense", "swapAB", "sortOrder", "appearance", "lightTheme", "darkTheme", "companion")
        for (key in allowedKeys) {
            check(!Home.isExcludedBackupPref(key)) { "Normal launcher pref $key was unexpectedly excluded from backup" }
        }
    }

    private val Fixtures.GBA: Platform
        get() = Fixtures.ADVANCE

    private fun testHardeningRegressions(work: File) {
        val dir = File(work, "hardening").apply { mkdirs() }
        val appPrivate = File(dir, "private").apply { mkdirs() }
        val store = ScraperStore(appPrivate)

        // 1. Truncated PNG / JPEG / WebP payloads are rejected by downloadExtension and do not
        //    overwrite an existing cached cover on rescrape.
        val truncatedPng = SAMPLE_PNG.copyOf(16)
        val truncatedJpg = SAMPLE_JPG.copyOf(24)
        val truncatedWebp = SAMPLE_WEBP.copyOf(16)
        check(ImageFiles.downloadExtension(truncatedPng, HostImages::mime) == null) { "Truncated PNG was accepted" }
        check(ImageFiles.downloadExtension(truncatedJpg, HostImages::mime) == null) { "Truncated JPEG was accepted" }
        check(ImageFiles.downloadExtension(truncatedWebp, HostImages::mime) == null) { "Truncated WebP was accepted" }

        check(ImageFiles.downloadExtension(SAMPLE_PNG) { error("Decoder failed") } == null)

        val badCrc = SAMPLE_PNG.clone().apply { this[lastIndex] = 0 }
        check(ImageFiles.downloadExtension(badCrc) { "image/png" } == null)
        check(ImageFiles.downloadExtension(SAMPLE_JPG.dropLast(2).toByteArray()) { "image/jpeg" } == null)
        check(ImageFiles.downloadExtension(SAMPLE_PNG) { "image/gif" } == null)
        check(!ImageFiles.completePng(SAMPLE_PNG, 0))

        val existingCover = store.saveMedia("snes", ScraperStore.Slot.COVER, "KeepMe", "png", SAMPLE_PNG)
        val originalBytes = existingCover.readBytes()
        val rom = File(dir, "KeepMe.sfc").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val rescrapeEntry = Entry(Fixtures.SNES, rom, emptyMap()).apply { cover = existingCover }
        val truncatedTransport =
            object : Scraper.Transport {
                override fun getText(url: String, headers: Map<String, String>, provider: String): String =
                    when {
                        "/search/autocomplete/" in url -> """{"success":true,"data":[{"id":7,"name":"KeepMe"}]}"""
                        "/grids/game/7" in url -> """{"success":true,"data":[{"url":"https://cdn2.steamgriddb.com/grid/trunc.png","width":600,"height":900}]}"""
                        else -> """{"success":true,"data":[]}"""
                    }

                override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray = truncatedPng
            }
        val truncRes =
            Scraper.scrapeEntry(
                decodeImage = HostImages::mime,
                entry = rescrapeEntry,
                store = store,
                transport = truncatedTransport,
                steamGridKey = "key",
                screenScraper = null,
                allowRescrapeScrapedSlots = true,
            )
        check(!truncRes.coverUpdated) { "Truncated download should not report coverUpdated" }
        check(existingCover.isFile && existingCover.readBytes().contentEquals(originalBytes)) {
            "Truncated download overwrote existing cached cover"
        }
        check(truncRes.error != null) { "Truncated download should report an error instead of missing candidate" }

        // 2. Failed cache write reports a storage error rather than "No new artwork found".
        val blockedPrivate = File(dir, "blocked-private").apply { mkdirs() }
        // Place a regular file where scraped_media/snes/covers directory would be created.
        val blocker = File(blockedPrivate, "scraped_media/snes/covers").apply {
            parentFile?.mkdirs()
            writeText("not-a-directory")
        }
        check(blocker.isFile)
        val blockedStore = ScraperStore(blockedPrivate)
        val validTransport =
            object : Scraper.Transport {
                override fun getText(url: String, headers: Map<String, String>, provider: String): String =
                    when {
                        "/search/autocomplete/" in url -> """{"success":true,"data":[{"id":8,"name":"SaveFail"}]}"""
                        "/grids/game/8" in url -> """{"success":true,"data":[{"url":"https://cdn2.steamgriddb.com/grid/ok.png","width":600,"height":900}]}"""
                        else -> """{"success":true,"data":[]}"""
                    }

                override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray = SAMPLE_PNG
            }
        val saveFailEntry =
            Entry(Fixtures.SNES, File(dir, "SaveFail.sfc").apply { writeBytes(byteArrayOf(4)) }, emptyMap())
        val saveFailRes =
            Scraper.scrapeEntry(
                decodeImage = HostImages::mime,
                entry = saveFailEntry,
                store = blockedStore,
                transport = validTransport,
                steamGridKey = "key",
                screenScraper = null,
                allowRescrapeScrapedSlots = false,
            )
        check(!saveFailRes.coverUpdated && saveFailRes.error?.contains("save", ignoreCase = true) == true) {
            "Expected save error, got: $saveFailRes"
        }

        // 3. Preserves trailing/leading spaces in ROM stems without colliding with trimmed stems.
        val trimmedFile = store.saveMedia("gba", ScraperStore.Slot.COVER, "SpaceGame", "png", SAMPLE_PNG)
        val spacedFile = store.saveMedia("gba", ScraperStore.Slot.COVER, "SpaceGame ", "png", SAMPLE_PNG)
        check(trimmedFile != spacedFile && trimmedFile.isFile && spacedFile.isFile) {
            "Space-suffixed ROM stem collided with trimmed stem: $trimmedFile vs $spacedFile"
        }

        // 4. Deeply nested ROM (> 4 directories deep) reloads scraped cover and hero on Library scan.
        val deepRoot = File(dir, "deep-lib").apply { mkdirs() }
        val deepRoms = File(deepRoot, "roms/gba/a/b/c/d/e").apply { mkdirs() }
        File(deepRoms, "Deep.gba").writeBytes(byteArrayOf(7, 8, 9))
        File(deepRoot, "ES-DE/gamelists/gba").mkdirs()
        File(deepRoot, "ES-DE/gamelists/gba/gamelist.xml").writeText(
            """<gameList><game><path>./a/b/c/d/e/Deep.gba</path><name>Deep Game</name></game></gameList>"""
        )
        val deepStoreDir = File(deepRoot, "private").apply { mkdirs() }
        val deepStore = ScraperStore(deepStoreDir)
        val deepCover = deepStore.saveMedia("gba", ScraperStore.Slot.COVER, "a/b/c/d/e/Deep", "png", SAMPLE_PNG)
        val deepHero = deepStore.saveMedia("gba", ScraperStore.Slot.HERO, "a/b/c/d/e/Deep", "jpg", SAMPLE_JPG)
        val deepLib =
            Library(
                File(deepRoot, "roms"),
                deepRoot,
                Preferences.create(),
                ::KXmlParser,
                Fixtures.catalog(),
                scrapedRoot = deepStoreDir,
            )
        val deepEntry = deepLib.games.first { it.key == "gba/a/b/c/d/e/Deep.gba" }
        check(deepEntry.cover == deepCover) { "Deeply nested scraped cover was not loaded: ${deepEntry.cover}" }
        check(deepEntry.hero == deepHero) { "Deeply nested scraped hero was not loaded: ${deepEntry.hero}" }

        // 5. Unreadable existing metadata sidecar propagates IOException without wiping entries.
        val metaDir = File(dir, "meta-preserve").apply { mkdirs() }
        val metaStore = ScraperStore(metaDir)
        metaStore.saveMetadata("gba", "First.gba", mapOf("developer" to "Nintendo"))
        val sidecar = metaStore.metadataFile("gba", "First.gba")
        val beforeBytes = sidecar.readBytes()
        if (sidecar.setReadable(false, false)) {
            try {
                // Only assert if the OS actually blocks reads (non-root user).
                val readBlocked =
                    try {
                        Files.readAllBytes(sidecar.toPath())
                        false
                    } catch (_: java.io.IOException) {
                        true
                    }
                if (readBlocked) {
                    var threwIo = false
                    try {
                        metaStore.saveMetadata("gba", "First.gba", mapOf("developer" to "Capcom"))
                    } catch (_: java.io.IOException) {
                        threwIo = true
                    }
                    check(threwIo) { "Expected IOException when existing metadata sidecar is unreadable" }
                }
            } finally {
                sidecar.setReadable(true, false)
            }
            check(sidecar.readBytes().contentEquals(beforeBytes)) {
                "Unreadable sidecar was overwritten!"
            }
        }

        val legacy = File(metaStore.metaRoot, "gba.json")
        val snapshot = """{"First.gba":{"genre":"RPG","developer":"Unknown"},"Second.gba":{"genre":"Racing"}}"""
        legacy.writeText(snapshot)
        val restored = metaStore.readMetadata("gba")
        check(restored["First.gba"] == mapOf("genre" to "RPG", "developer" to "Nintendo"))
        check(restored["Second.gba"] == mapOf("genre" to "Racing"))

        val original = beforeBytes.decodeToString()
        for (damaged in listOf(original.dropLast(1), original + "junk", "[]", """{"First.gba":42}""")) {
            sidecar.writeText(damaged)
            val failure = runCatching {
                metaStore.saveMetadata("gba", "First.gba", mapOf("developer" to "Capcom"))
            }.exceptionOrNull()
            check(failure is IOException)
            check(sidecar.readText() == damaged)
        }
        metaStore.saveMetadata("gba", "Second.gba", mapOf("developer" to "Capcom"))
        check(legacy.readText() == snapshot)
        val second = metaStore.readMetadata("gba")["Second.gba"]
        check(second == mapOf("genre" to "Racing", "developer" to "Capcom"))

        // 6. Mid-game cancellation preserves artwork already committed before cancel arrives.
        var cancelNow = false
        val partialCancelTransport =
            object : Scraper.Transport {
                override fun getText(url: String, headers: Map<String, String>, provider: String): String =
                    when {
                        "/search/autocomplete/" in url -> """{"success":true,"data":[{"id":11,"name":"Partial"}]}"""
                        "/grids/game/11" in url -> """{"success":true,"data":[{"url":"https://cdn2.steamgriddb.com/grid/p.png","width":600,"height":900}]}"""
                        "/heroes/game/11" in url -> {
                            cancelNow = true
                            throw InterruptedException("Cancelled mid-game")
                        }
                        else -> """{"success":true,"data":[]}"""
                    }

                override fun getBytes(url: String, maxBytes: Int, provider: String): ByteArray = SAMPLE_PNG
            }
        val partialEntry =
            Entry(Fixtures.SNES, File(dir, "Partial.sfc").apply { writeBytes(byteArrayOf(5)) }, emptyMap())
        val partialRes =
            Scraper.scrapeEntry(
                decodeImage = HostImages::mime,
                entry = partialEntry,
                store = store,
                transport = partialCancelTransport,
                steamGridKey = "key",
                screenScraper = null,
                allowRescrapeScrapedSlots = false,
                shouldContinue = { !cancelNow },
            )
        check(partialRes.cancelled && partialRes.coverUpdated && partialRes.cover?.isFile == true) {
            "Expected cancelled result to preserve already-committed cover: $partialRes"
        }

        // 7. GameScrapeResult.merge combines updates across multiple scrapes during an in-flight scan.
        val merged =
            partialRes.merge(
                Scraper.GameScrapeResult(
                    metadata = mapOf("genre" to "RPG"),
                    metadataUpdated = true,
                )
            )
        check(merged.coverUpdated && merged.cover == partialRes.cover && merged.metadataUpdated && merged.metadata["genre"] == "RPG") {
            "GameScrapeResult.merge dropped prior cover update: $merged"
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val work = Files.createTempDirectory("kirakira-scraper-test").toFile()
        try {
            testTitleNormalization()
            testSteamAppIdExtraction(work)
            testSteamGridDbParsingAndSelection()
            testScreenScraperSystemIdsAndParsing()
            testPrivateStoragePrecedenceAndMetadataMerge(work)
            testEndToEndScrapeAndRateLimitErrors(work)
            testAccountEncryptionAndBackupExclusion()
            testHardeningRegressions(work)
            println("Scraper title normalization, SteamGridDB, ScreenScraper, cache precedence, rate limits and backup exclusion passed")
        } finally {
            work.deleteRecursively()
        }
    }
}
