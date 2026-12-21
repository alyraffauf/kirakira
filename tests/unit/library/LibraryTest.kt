package town.aly.kirakira

import android.content.res.Configuration
import android.view.KeyEvent.*
import java.io.*
import java.nio.*
import java.nio.file.*
import java.security.MessageDigest
import java.util.*
import java.util.regex.*
import java.util.zip.*
import town.aly.kirakira.Palette.Theme

object LibraryTest {
    private lateinit var temp: Path

    private fun check(value: Boolean, message: String) {
        if (!value) {
            throw AssertionError(message)
        }
    }

    private fun raw(name: String, bytes: ByteArray): File {
        return Files.write(temp.resolve(name), bytes).toFile()
    }

    private fun zip(entry: String, bytes: ByteArray): File {
        val file = temp.resolve("test.zip").toFile()
        ZipOutputStream(FileOutputStream(file)).use { out ->
            out.putNextEntry(ZipEntry("readme.txt"))
            out.write(ByteArray(20))
            out.closeEntry()
            out.putNextEntry(ZipEntry(entry))
            out.write(bytes)
            out.closeEntry()
        }
        return file
    }

    private fun digest(data: ByteArray): String {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(data))
    }

    private fun hashTests() {
        val bytes: ByteArray = ByteArray(131072)
        Random(54321).nextBytes(bytes)
        val expected = digest(bytes)
        check(
            (expected == RomHash.compute(Fixtures.ADVANCE, zip("dir/Example.gba", bytes))),
            "ZIP content hash",
        )
        val snes: ByteArray = ByteArray(bytes.size + 512)
        System.arraycopy(bytes, 0, snes, 512, bytes.size)
        check(
            (expected == RomHash.compute(Fixtures.SNES, raw("Headered.smc", snes))),
            "copier header",
        )
        val big: ByteArray = byteArrayOf(0x80.toByte(), 0x37, 0x12, 0x40, 1, 2, 3, 4)
        val little: ByteArray = byteArrayOf(0x40, 0x12, 0x37, 0x80.toByte(), 4, 3, 2, 1)
        val swapped: ByteArray = byteArrayOf(0x37, 0x80.toByte(), 0x40, 0x12, 2, 1, 4, 3)
        check(
            (digest(big) == RomHash.compute(Fixtures.N64, raw("Little.n64", little))),
            "N64 byte order",
        )
        check(
            (digest(big) == RomHash.compute(Fixtures.N64, zip("Pair.v64", swapped))),
            "N64 pair swap",
        )
        val ds = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        ds.putInt(0x20, 4096)
            .putInt(0x2c, 500)
            .putInt(0x30, 1024)
            .putInt(0x3c, 30)
            .putInt(0x68, 8192)
        val wanted = ByteArrayOutputStream()
        wanted.write(bytes, 0, 352)
        wanted.write(bytes, 4096, 500)
        wanted.write(bytes, 1024, 30)
        wanted.write(bytes, 8192, 2560)
        check(
            (digest(wanted.toByteArray()) ==
                RomHash.compute(Fixtures.DS, zip("Example.nds", bytes))),
            "DS segments",
        )
        ds.putInt(0x2c, Integer.MAX_VALUE)
        try {
            RomHash.compute(Fixtures.DS, raw("Bad.nds", bytes))
            throw AssertionError("Bad DS header accepted")
        } catch (expectedFailure: IOException) {}
    }

    private fun example(i: Int): Entry {
        val e = Entry(Fixtures.ADVANCE, File("test" + i + ".gba"), emptyMap())
        e.hero = File("image" + i + ".jpg")
        e.cover = File("box" + i + ".png")
        return e
    }

    private fun refreshDuringMove() {
        val browser = Browser()
        val first = example(1)
        val second = example(2)
        val folder = browser.shelf.create("Games")
        browser.shelf.add(folder, first.key)
        browser.shelf.add(folder, second.key)
        browser.shelf.add(Shelf.HOME, first.key)
        browser.rebuild(Library().apply { games.addAll(listOf(first, second)) })
        browser.open(Shelf.HOME)
        browser.beginMove()
        browser.go(1)
        first.favorite = true
        browser.refreshFoldersFor(first)
        browser.finishMove(true)
        check(
            browser.shelf.order(Shelf.HOME) == listOf(first.key, folder),
            "artwork refresh discarded the pending move",
        )
        check(browser.selected()?.hero == first.cover, "move kept stale folder artwork")
    }

    private fun shelfTests() {
        val gba = Entry("gba", "Game Boy Advance", Fixtures.ADVANCE)
        val a = example(1)
        val b = example(2)
        val s = Shelf()
        s.includeSystems(listOf(gba))
        check(s.add(Shelf.HOME, a.key), "first pin")
        check(!s.add(Shelf.HOME, a.key), "pin duplicated")
        s.includeSystems(listOf(gba))
        s.add(Shelf.HOME, b.key)
        val index: MutableMap<String, Entry> = HashMap(mapOf(gba.key to gba, b.key to b))
        check((s.resolve(Shelf.HOME, index) == listOf(gba, b)), "keep missing pins hidden")
        s.reorder(Shelf.HOME, listOf(b, gba))
        index.put(a.key, a)
        check(
            (s.resolve(Shelf.HOME, index) == listOf(b, a, gba)),
            "restore missing pin at its slot",
        )
        val mixed = s.create("Mixed")
        s.add(mixed, a.key)
        s.add(mixed, gba.key)
        check((s.resolve(mixed, index) == listOf(a)), "exclude recursive folders")
        s.covers.put(mixed, b.key)
        s.banners.put(mixed, a.key)
        s.delete(gba.key)
        check(s.order(Shelf.HOME).contains(gba.key), "protect system folders")
        s.delete(mixed)
        check(
            !s.custom(mixed) &&
                !s.rows.containsKey(mixed) &&
                s.covers.isEmpty() &&
                s.banners.isEmpty(),
            "delete only folder metadata",
        )
        check(
            (s.resolve(Shelf.HOME, index) == listOf(b, a, gba)),
            "deleting a folder removed a pin",
        )
        FolderArt.select(gba, listOf(a, b), a, b)
        check(
            (gba.cover == a.cover) &&
                (gba.hero == b.cover) &&
                (gba.ambient == b.hero) &&
                (gba.previews == listOf(a.cover)),
            "independent banner and tile prefer box covers with hero ambient wash",
        )
        FolderArt.select(gba, listOf(b), null, a)
        check(
            gba.cover == null &&
                (gba.hero == b.cover) &&
                (gba.ambient == b.hero) &&
                gba.previews.isEmpty(),
            "missing banner falls back without duplicating art",
        )
        // Last-played game wins the center cover and ambient wash over favorites and defaults.
        val played = example(3).apply { lastPlayed = 200L }
        val older = example(4).apply { lastPlayed = 100L }
        val starred = example(5).apply { favorite = true }
        FolderArt.select(gba, listOf(a, starred, older, played, b), null, null)
        check(
            gba.hero == played.cover &&
                gba.ambient == played.hero &&
                gba.previews.firstOrNull() == older.cover &&
                gba.previews.getOrNull(1) == starred.cover,
            "last-played center with recent and favorite flanks",
        )
        // Manual banner override still beats last-played.
        FolderArt.select(gba, listOf(a, starred, older, played, b), null, a)
        check(
            gba.hero == a.cover && gba.ambient == a.hero && gba.previews.firstOrNull() == played.cover,
            "manual banner overrides last-played",
        )
        val grid = Browser()
        grid.resize(false, false)
        for (i in 0 until 11) {
            val e = example(i)
            grid.items.add(e)
            grid.shelf.add(Shelf.HOME, e.key)
        }
        val before = grid.items.toList()
        grid.beginMove()
        grid.page(1)
        check(grid.cursor == 8 && grid.selected() === before[0], "move across pages")
        grid.finishMove(false)
        check((grid.items == before) && grid.cursor == 0, "cancel restores order and cursor")
        grid.beginMove()
        grid.move(-1)
        grid.finishMove(true)
        check((grid.shelf.order(Shelf.HOME)[10] == before[0].key), "save reordered pin")
        grid.resize(false, true)
        check(
            grid.capacity() == 18 && grid.pages() == 1 && grid.selected() === before[0],
            "density preserves selection",
        )
        grid.tab = Browser.APPS
        grid.resize(true, true)
        grid.beginMove()
        check(!grid.moving() && grid.capacity() == 36, "app directory is read only")
    }

    private fun trayTests() {
        val grid = Browser()
        val daisy = Entry.app("com.pokedaisy.app", "com.pokedaisy.app.LibraryActivity", "PokéDaisy")
        val chrome = Entry.app("com.android.chrome", "com.android.chrome.Main", "Chrome")
        val other = Entry.app("com.android.chrome.beta", "com.android.chrome.beta.Main", "Beta")
        val apps = listOf(daisy, other, chrome)
        grid.shelf.initializeTray(apps)
        val pins = grid.shelf.order(Shelf.TRAY)
        check((pins == listOf(chrome.key, daisy.key)), "installed starter apps in tray order")
        for (app in apps) {
            grid.index.put(app.key, app)
        }
        grid.refreshTray()
        grid.resize(false, false)
        for (i in 0 until 9) {
            grid.items.add(example(i))
        }
        check(!grid.bottomRow(), "first row still has a row below it")
        grid.go(4)
        check(grid.bottomRow(), "tray below current page even with another page")
        grid.go(8)
        check(grid.bottomRow(), "tray below partial page")
        grid.quick = 1
        check(
            grid.highlighted() === daisy && grid.selected() === grid.items[8],
            "independent tray selection",
        )
        pins.remove(daisy.key)
        grid.refreshTray()
        check(grid.highlighted() === chrome, "focus surviving shortcut")
        pins.clear()
        grid.shelf.initializeTray(apps)
        grid.refreshTray()
        check(
            grid.tray.isEmpty() && grid.quick == -1 && grid.cursor == 8,
            "deleted shortcuts stay deleted",
        )
        val folder = grid.shelf.create("Local")
        grid.shelf.add(Shelf.TRAY, folder)
        grid.shelf.delete(folder)
        check(pins.isEmpty(), "remove dangling tray folders")
        for (i in 0 until Shelf.TRAY_SIZE) {
            check(grid.shelf.add(Shelf.TRAY, example(i).key), "add game to tray")
        }
        check(!grid.shelf.add(Shelf.TRAY, chrome.key), "enforce tray limit")
    }

    private fun padTests() {
        check(Pad.direction(-1f, 0f, .98f, .2f, 0) == KEYCODE_DPAD_LEFT, "hat wins over stick")
        check(Pad.direction(0f, 1f, .4f, -.9f, 0) == KEYCODE_DPAD_DOWN, "hat down")
        check(Pad.direction(0f, -1f, 0f, 0f, 0) == KEYCODE_DPAD_UP, "hat up")
        check(Pad.direction(1f, 0f, 0f, 0f, 0) == KEYCODE_DPAD_RIGHT, "hat right")
        check(Pad.direction(0f, 0f, 0f, .55f, 0) == 0, "ignore small stick motion")
        check(Pad.direction(0f, 0f, 0f, .55f, KEYCODE_DPAD_DOWN) == KEYCODE_DPAD_DOWN, "hysteresis")
        check(Pad.direction(0f, 0f, 0f, 0f, KEYCODE_DPAD_RIGHT) == 0, "release stops repeat")
    }

    private fun motionTests() {
        check(
            Motion.progress(-3L, 198) == 0f && Motion.progress(501L, 198) == 1f,
            "clamp elapsed time",
        )
        for (bounce in floatArrayOf(.55f, 1.08f, 1.24f)) {
            check(
                Math.abs(Motion.spring(0f, bounce)) < .00001f && Motion.spring(1f, bounce) == 1f,
                "spring endpoints",
            )
            for (i in 0..100) {
                val t = i / 100f
                check(Motion.spring(t, bounce) < 1.07f, "overshoot must stay in tile margins")
                check(Motion.peak(t) >= 0 && Motion.peak(t) <= 1, "pulse bounds")
            }
        }
        fun delay(dx: Int, dy: Int) = Motion.wave(120f + dx, 224f + dy, 120f, 224f)
        check(delay(0, 0) == 0f && delay(0, 160) > 0f, "reveal starts at the opened folder")
        check(delay(300, 400) == delay(-500, 0), "equidistant tiles arrive together")
        var previous = 0f
        for (distance in 1..3840) {
            val next = delay(distance, 0)
            check(next in previous..80f, "folder delay $next ms at distance $distance")
            previous = next
        }
        var zoom = Motion.artworkZoom(0)
        check(zoom == .039f && Motion.artworkZoom(-1) == zoom, "initial artwork enlargement")
        for (ms in 1L until 374L) {
            val next = Motion.artworkZoom(ms)
            check(next > 0f && next < zoom, "artwork zoom $next at $ms ms")
            zoom = next
        }
        check(Motion.artworkZoom(374) == 0f && Motion.artworkZoom(1_000) == 0f, "zoom at rest")
    }

    private fun appearanceTests() {
        for (night in booleanArrayOf(false, true)) {
            val ui =
                (Configuration.UI_MODE_TYPE_NORMAL or
                    ((if (night) Configuration.UI_MODE_NIGHT_YES
                    else Configuration.UI_MODE_NIGHT_NO)))
            check(Palette.Mode.SYSTEM.night(ui) == night, "system appearance")
            check(
                Palette.Mode.DARK.night(ui) && !Palette.Mode.LIGHT.night(ui),
                "explicit appearance overrides",
            )
        }
        check(
            Theme.lightThemes().size == 5 && Theme.darkThemes().size == 5,
            "theme engine light and dark theme counts",
        )
        // The four stops include the individual seasons’ color and intensity overrides.
        fun checkLitRamp(theme: Theme, vararg colors: Long) {
            val ramp = Palette(theme).litRamp
            check(ramp.contentEquals(IntArray(colors.size) { colors[it].toInt() }), "lit ramp for $theme")
        }
        checkLitRamp(Theme.MADOROMI_HARU_DAY, 0xfffffafd, 0xfff1d7e9, 0xffebb6d4, 0xffe0cad8)
        checkLitRamp(Theme.MADOROMI_NATSU_DAY, 0xfff5fcff, 0xffc8e5ed, 0xff9ed2e0, 0xffb8d4e6)
        checkLitRamp(Theme.MADOROMI_AKI_DAY, 0xfffffaf6, 0xfff3d8cf, 0xffeebeb2, 0xfff2d6aa)
        checkLitRamp(Theme.MADOROMI_FUYU_DAY, 0xfff8f9ff, 0xffd8ddf0, 0xffbec6e8, 0xffcfc3e8)
        checkLitRamp(Theme.MADOROMI_HARU_NIGHT, 0xff7f5770, 0xff58374a, 0xff764660, 0xff9e5b7c)
        checkLitRamp(Theme.MADOROMI_NATSU_NIGHT, 0xff386d7c, 0xff1d4955, 0xff236070, 0xff388092)
        checkLitRamp(Theme.MADOROMI_AKI_NIGHT, 0xff7f6031, 0xff563c16, 0xff745117, 0xff976819)
        checkLitRamp(Theme.MADOROMI_FUYU_NIGHT, 0xff646686, 0xff42425d, 0xff58587a, 0xff6e6e98)
        for (theme in Theme.entries) {
            val p = Palette(theme)
            check(p.dark == theme.dark, "theme dark flag for " + theme.name)
            check(
                p.toolbar.size == 7 && p.backdropRamp.size == 4 && p.backdropWashes.size == 4,
                "theme token shapes for " + theme.name,
            )
        }
        for (fallback in listOf(Theme.KIRAKIRA_LIGHT, Theme.KIRAKIRA_DARK)) {
            val choices = if (fallback.dark) Theme.darkThemes() else Theme.lightThemes()
            check(Theme.byName(null, fallback) == fallback, "missing theme")
            check(Theme.byName("removed", fallback) == fallback, "unknown theme")
            for (theme in Theme.entries) {
                val allowed = theme.dark == fallback.dark
                check((theme in choices) == allowed, "$theme in wrong theme menu")
                val expected = if (allowed) theme else fallback
                check(Theme.byName(theme.name, fallback) == expected, "restore $theme for $fallback")
            }
        }
        // Menu and canvas glyphs are loaded by asset name. The Android linker cannot catch a missing one.
        val sourceDir = File("src/town/aly/kirakira")
        val sourceFiles =
            sourceDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        check(sourceFiles.isNotEmpty(), "No Kotlin source files found for glyph audit")
        val glyphPatterns =
            listOf(
                Pattern.compile(
                    "(?:Choice|PageItem|section|palette)\\s*\\(\\s*(?:if\\s*\\([^)]*\\)\\s*\"([a-z0-9-]+)\"\\s*else\\s*\"([a-z0-9-]+)\"|\"([a-z0-9-]+)\")"
                ),
                Pattern.compile(
                    "(?:\\.(?:glyph|drawable)|glyphs\\.(?:draw|drawable|icon)|Glyphs\\.glyph)\\s*\\(\\s*(?:[^,\"]+,\\s*)?(?:if\\s*\\([^)]*\\)\\s*\"([a-z0-9-]+)\"\\s*else\\s*\"([a-z0-9-]+)\"|\"([a-z0-9-]+)\")"
                ),
                Pattern.compile("Glyphs\\.bitmap\\s*\\(\\s*[^,]+,\\s*\"glyphs/([a-z0-9-]+)\""),
                Pattern.compile("\\b(?:icon|shortcut)\\s*\\(\\s*c\\s*,\\s*\"([a-z0-9-]+)\""),
            )
        val symbolsPattern =
            Pattern.compile("SYMBOLS\\s*(?::\\s*Array<String>)?\\s*=\\s*arrayOf\\s*\\(([^)]+)\\)")
        val gridNamePattern = Pattern.compile("\\bname\\s*=\\s*\"([a-z0-9-]+)\"")
        val quotedGlyph = Pattern.compile("\"([a-z0-9-]+)\"")
        val icons: MutableSet<String> = HashSet()
        for (source in sourceFiles) {
            val text = source.readText()
            for (pattern in glyphPatterns) {
                val matcher = pattern.matcher(text)
                while (matcher.find()) {
                    for (g in 1..matcher.groupCount()) {
                        matcher.group(g)?.let(icons::add)
                    }
                }
            }
            val symbols = symbolsPattern.matcher(text)
            while (symbols.find()) {
                val item = quotedGlyph.matcher(checkNotNull(symbols.group(1)))
                while (item.find()) {
                    icons.add(checkNotNull(item.group(1)))
                }
            }
            if (source.name == "Grid.kt") {
                val gridName = gridNamePattern.matcher(text)
                while (gridName.find()) {
                    icons.add(checkNotNull(gridName.group(1)))
                }
            }
        }
        for (required in
            listOf(
                "house-simple", "gear-six-fill", "wifi-high-bold", "plus-bold", "grid-four-fill",
                "squares-four-fill", "arrows-out-simple-bold", "download-simple-bold", "image-square-bold", "key-bold",
                "speaker-high-duotone", "vibrate-duotone", "music-notes-duotone", "music-note-bold",
            )) {
            check(icons.contains(required), "Glyph audit did not discover $required")
        }
        for (system in Fixtures.values()) {
            check(
                Files.size(Path.of("assets", "systems", system.folder + ".webp")) > 0,
                "missing system artwork for " + system.folder,
            )
        }
        for (name in icons) {
            check(
                Files.size(Path.of("assets", "glyphs", name + ".webp")) > 0,
                "missing menu icon " + name,
            )
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        temp = Path.of(args[0])
        check(
            Fixtures.DS.playable("Title.ZIP") && Fixtures.THREE_DS.playable("Name.zcci"),
            "allowed formats",
        )
        for (name in
            listOf("Chrono Trigger.sav", "Game.dsv", ".partial.zip", "backup.srm", "state.ml0")) {
            for (platform in Fixtures.values()) {
                check(!platform.playable(name), "Indexed " + name)
            }
        }
        check(!Fixtures.THREE_DS.playable("Archive.zip"), "3DS release archive")
        val browser = Browser()
        browser.tab = Browser.ALL
        browser.resize(wide = false, dense = false)
        for (i in 0 until 24) {
            browser.items.add(Entry(Fixtures.THREE_DS, File("test" + i + ".zcci"), emptyMap()))
        }
        browser.move(-1)
        check(
            browser.cursor == 23 && browser.pages() == 3 && browser.start() == 20,
            "wrap to last page",
        )
        browser.resize(wide = true, dense = false)
        check(browser.pages() == 2 && browser.start() == 21, "swap preserves selection")
        browser.move(1)
        check(browser.cursor == 0, "wrap to start")
        shelfTests()
        refreshDuringMove()
        trayTests()
        padTests()
        appearanceTests()
        motionTests()
        check(Motion.progress(0L, 0) == 1f && Motion.progress(-1L, 0) == 0f, "zero duration progress")
        check(Motion.progress(-50L, -100) == 0f, "negative duration progress")
        check(Motion.wave(Float.NaN, 0f, 0f, 0f) == 0f, "NaN wave")
        check(
            Palette.blend(0xff000005.toInt(), 0xff000005.toInt(), 0.003f) == 0xff000005.toInt(),
            "Palette.blend idempotency",
        )
        check(
            Palette.blend(0xff804020.toInt(), 0xff2060a0.toInt(), Float.POSITIVE_INFINITY) ==
                0xff2060a0.toInt(),
            "Palette.blend clamps +Inf",
        )
        check(
            Palette.blend(0xff804020.toInt(), 0xff2060a0.toInt(), Float.NaN) == 0xff804020.toInt(),
            "Palette.blend handles NaN",
        )
        // Rounding both dimensions up can overshoot the cap. A one-pixel side cannot shrink.
        for ((width, height) in listOf(3840 to 2160, 2160 to 3840, 1 to 8_388_608, 16_384 to 920)) {
            val (dw, dh) = ImageFiles.boundedDecodeSize(width, height, 1f)
            check(dw > 0 && dh > 0 && dw.toLong() * dh <= 4_194_304L, "$width x $height decoded at $dw x $dh")
        }
        hashTests()
        searchAndSortTests()
        libraryRootTests()
        manualExtensionTests()
        println(
            "Library, folders, tray, artwork, D-pad, appearance, motion, navigation and ROM" +
                " hash tests passed"
        )
    }

    private fun manualExtensionTests() {
        check(Library.hasPdfExtension("Chrono.pdf"), "lowercase pdf")
        check(Library.hasPdfExtension("Chrono.PDF"), "uppercase pdf")
        check(Library.hasPdfExtension("Game (USA).Pdf"), "mixed case pdf")
        check(!Library.hasPdfExtension(".pdf"), "dotfile without stem")
        check(!Library.hasPdfExtension("pdf"), "missing dot")
        check(!Library.hasPdfExtension("Manual.pdf.bak"), "trailing extension")
        check(!Library.hasPdfExtension("Manual.txt"), "non-pdf text")
        check(CompanionManual.isPdf(File("Manual.pdf")), "isPdf positive")
        check(!CompanionManual.isPdf(File("Manual.png")), "isPdf rejects png")
        check(!CompanionManual.isPdf(null), "isPdf null safe")
        check(CompanionManual.isImage(File("Manual.webp")), "isImage positive")
        check(!CompanionManual.isImage(File("Manual.pdf")), "isImage rejects pdf")
    }

    private fun searchAndSortTests() {
        val browser = Browser()
        val library = Library()
        val poke = Entry(Fixtures.ADVANCE, File("Emerald.gba"), mapOf("name" to "Pokémon Emerald"))
        val zelda =
            Entry(
                Fixtures.ADVANCE,
                File("Zelda.gba"),
                mapOf("name" to "The Legend of Zelda", "sortname" to "Legend of Zelda, The"),
            )
        val alpha = Entry(Fixtures.ADVANCE, File("Alpha.gba"), mapOf("name" to "Alpha"))
        val app = Entry.app("com.pokedaisy.app", "com.pokedaisy.app.Main", "PokéDaisy")
        poke.lastPlayed = 100L
        zelda.lastPlayed = 300L
        alpha.lastPlayed = 200L
        library.games.addAll(listOf(poke, zelda, alpha))
        library.apps.add(app)
        val folder = browser.shelf.create("Pokémon Favorites")
        browser.rebuild(library)

        // Diacritic folding + broader search scope (games, apps, and custom folders).
        browser.search("pokemon")
        check(
            browser.items.map { it.key } == listOf(poke.key, folder),
            "Accent-folded search failed: ${browser.items.map { it.key to it.title }}",
        )
        browser.search("pokedaisy")
        check(
            browser.items == listOf(app),
            "Search did not match Android app with accent folding: ${browser.items.map { it.title }}",
        )

        // sortname controls alphabetical order, and SortOrder.RECENT sorts by lastPlayed descending.
        browser.open(Browser.ALL)
        check(
            browser.items == listOf(alpha, zelda, poke),
            "sortname did not order Legend of Zelda before Pokémon: ${browser.items.map { it.title }}",
        )
        browser.sortOrder = Browser.SortOrder.RECENT
        browser.open(Browser.ALL)
        check(
            browser.items == listOf(zelda, alpha, poke),
            "SortOrder.RECENT did not order by lastPlayed descending: ${browser.items.map { it.title }}",
        )
    }

    private fun libraryRootTests() {
        val root = Files.createTempDirectory("kirakira-roots")
        try {
            val vol1 = Files.createDirectories(root.resolve("sd"))
            val vol2 = Files.createDirectories(root.resolve("internal"))
            val custom = Files.createDirectories(root.resolve("custom/myroms"))
            val emuRoms = Files.createDirectories(vol2.resolve("Emulation/roms"))
            check(
                Library.resolveLibrary(listOf(vol1.toFile(), vol2.toFile()), custom.toString()) ==
                    custom.toFile(),
                "Custom romRoot preference did not take priority",
            )
            check(
                Library.resolveLibrary(listOf(vol1.toFile(), vol2.toFile()), "/nonexistent/path") ==
                    emuRoms.toFile(),
                "Emulation/roms fallback failed",
            )
            val flatRoms = Files.createDirectories(vol1.resolve("ROMs"))
            check(
                Library.resolveLibrary(listOf(vol1.toFile(), vol2.toFile())) == flatRoms.toFile(),
                "ROMs fallback failed",
            )
            val nestedRoms = Files.createDirectories(flatRoms.resolve("roms"))
            check(
                Library.resolveLibrary(listOf(vol1.toFile(), vol2.toFile())) == nestedRoms.toFile(),
                "ROMs/roms priority failed",
            )
            // storage() decouples ES-DE/Cocoon discovery from a hardcoded "ROMs" parent name.
            Files.createDirectories(root.resolve("custom/ES-DE"))
            val discovered = Library.storage(custom.toFile(), vol2.toFile())
            check(
                discovered.first() == root.resolve("custom").toFile() && vol2.toFile() in discovered,
                "storage() failed to discover ES-DE in non-ROMs parent: $discovered",
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
