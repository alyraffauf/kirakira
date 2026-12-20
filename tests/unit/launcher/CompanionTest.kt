package town.aly.kirakira

object CompanionTest {
    @JvmStatic
    fun main(args: Array<String>) {
        // Include empty, exact and partially filled pages, up to 3-digit page counts.
        for (count in 0..1000) {
            verifyPages(count)
        }
        lastPageNearIndexLimit()
        verifySwipes()
        rapidPageCommands()
        pressRequiresOriginalEntry()
        for (setting in 1..255) {
            verifyLight(setting)
        }
        verifyTouchGeometry()
        verifySecondaryBrightnessReader()
        verifyInfoOverlayAndAccessibility()
        verifyReadingAndDimming()
        verifyManualStateAndFormatting()
        println(
            "Companion app pages, swipes, touch targets, full-width geometry, linking, blanking," +
                " idle levels, game info, manual pagination and accessibility passed"
        )
    }

    private fun lastPageNearIndexLimit() {
        val pages = AppPages(Int.MAX_VALUE)
        pages.move(-1)
        check(pages.end() == Int.MAX_VALUE) { "Last page ended at ${pages.end()}" }
        check(pages.hit(404f, 528f) == Int.MAX_VALUE - 1)
        check(pages.hit(640f, 528f) == -1)

        // A virtual list exercises prefetch without allocating billions of entries.
        val apps = object : AbstractList<Entry>() {
            override val size = Int.MAX_VALUE
            override fun get(index: Int) = Entry.app("app.$index", "Main", "App $index")
        }
        val decoded = mutableListOf<Entry>()
        val tiles = TileCache<Int>(false) { decoded.add(it) }
        tiles.loadApps(apps, pages)
        check(decoded.first().title == "App 2147483640")
    }

    private fun pressRequiresOriginalEntry() {
        val clock = Entry.app("example.clock", "Clock", "Clock")
        val apps = mutableListOf(clock)
        val press = checkNotNull(PressedEntry.capture(apps, 0))
        check(press.indexIn(apps) == 0)
        check(press.indexIn(listOf(clock)) == -1) { "Grid press followed the item into the tray" }
        apps[0] = Entry.app("example.calendar", "Calendar", "Calendar")
        check(press.indexIn(apps) == -1) { "App replaced while pressed" }
        apps.clear()
        check(press.indexIn(apps) == -1)
    }

    private fun rapidPageCommands() {
        val pages = AppPages(40)
        pages.settle(1, 0L)
        pages.animate(32L, true)
        pages.settle(1, 32L)
        pages.animate(64L, true)
        check(pages.start() == 20) { "Accessibility must describe the requested page during a turn" }
        pages.settle(-1, 64L)
        pages.animate(1000L, true)
        check(pages.page() == 1 && pages.offset() == 0f) { "Next, next, previous must advance once" }

        pages.settle(1, 1000L)
        check(pages.grab()) { "Catching a turn before its first frame must consume the tap" }
        pages.finish(true, 0f, 1001L)
        pages.animate(2000L, true)
        check(pages.page() == 2) { "Cancelling the catch must restore the requested page" }
    }

    private fun verifyPages(count: Int) {
        val pages = AppPages(count)
        if (count == 0) {
            check(!pages.move(1) && pages.hit(168f, 263f) == -1)
            return
        }
        var visited = 0
        do {
            check(pages.start() == visited)
            for (row in 0 until 2) {
                for (col in 0 until 5) {
                    val hit = pages.hit((168 + col * 236).toFloat(), (263 + row * 265).toFloat())
                    if (visited < count) {
                        check(hit == visited)
                        check(pages.hit(AppPages.x(hit), AppPages.y(hit) + 123) == hit)
                        visited++
                    } else {
                        check(hit == -1) { "empty slot launched an app" }
                    }
                }
            }
            check(pages.end() == visited)
            check(
                pages.hit(640f, 64f) == -1 &&
                    pages.hit(640f, 748f) == -1 &&
                    pages.hit(640f, 884f) == -1
            )
            check(pages.move(1) == (count > 10))
        } while (pages.page() != 0)
        check(visited == count)
        pages.move(-1)
        check(pages.end() == count)
        pages.move(1)
        check(pages.start() == 0)
    }

    private fun verifySwipes() {
        for (count in intArrayOf(0, 1, 10)) {
            val single = AppPages(count)
            single.dragBy(-775f)
            single.release(-2000f, 0L)
            check(single.offset() == 0f && !single.animate(5L, true))
        }
        for (direction in intArrayOf(-1, 1)) {
            for (distance in 0 until 1280) {
                val pages = AppPages(22)
                pages.dragBy((-direction * distance).toFloat())
                check(pages.offset() == (-direction * distance).toFloat())
                check(!pages.animate(400L, true)) { "holding the drawer should stop all motion" }
                val step = (if (distance >= 640) direction else 0)
                pages.release(0f, 500L)
                check(pages.page() == Math.floorMod(step, 3))
                check(pages.offset() == (direction * -distance + step * 1280).toFloat()) {
                    "jump on release"
                }
                var before = pages.offset()
                for (time in 500..800 step 16) {
                    pages.animate(time.toLong(), true)
                    val after = pages.offset()
                    check(after * before >= 0 && Math.abs(after) <= Math.abs(before))
                    before = after
                }
                check(pages.offset() == 0f)
            }
        }
        val pages = AppPages(22)
        pages.dragBy(-400f)
        pages.dragBy(250f)
        check(pages.offset() == -150f)
        pages.release(-1800f, 100L)
        check(pages.page() == 1 && pages.offset() == 1130f) { "short flick" }
        check(pages.animate(116L, true))
        val old = pages.offset()
        check(old > 640 && pages.grab())
        check(pages.page() == 0 && pages.offset() == old - 1280) {
            "re-grab must preserve positions"
        }
        check(!pages.animate(600L, true))
        pages.dragBy(-700f)
        check(pages.offset() == old - 1980)
        pages.release(1300f, 610L)
        check(pages.page() == 0) { "fling back toward the starting page" }
        check(!pages.animate(611L, false) && pages.offset() == 0f)
        pages.dragBy(720f)
        pages.settle(0, 650L)
        check(pages.page() == 0) { "cancel" }
        check(!pages.animate(1000L, true) && pages.offset() == 0f)
        pages.settle(-1, 1100L)
        check(pages.page() == 2 && pages.offset() == -1280f) { "wrap with the left arrow" }
        check(!pages.animate(1500L, true) && pages.offset() == 0f)
    }

    private fun verifyLight(setting: Int) {
        val top = ScreenLevels.primaryLevel(setting)
        val levels = ScreenLevels(top, true, true)
        check(levels.shadeAlpha(false) in 1..254 && levels.windowLevel(true) == top)
        check(levels.shadeAlpha(true) == 255 && levels.windowLevel(false) == null)
        levels.wake()
        check(levels.shadeAlpha(true) == 255)
        check(levels.shadeAlpha(false) == 0 && levels.windowLevel(true) == top)
        levels.link(false, top)
        check(!levels.linked() && levels.slide(.75f) == -1)
        levels.follow(top)
        check(levels.windowLevel(true) == .75f)
        levels.link(true, top)
        check(levels.windowLevel(true) == top)
        val requested = levels.slide(top)
        if (setting >= 7) {
            check(requested == setting)
        }
        check(levels.windowLevel(true) == ScreenLevels.primaryLevel(requested))
        levels.dim()
        levels.follow(top)
        check(levels.shadeAlpha(false) in 1..254 && levels.windowLevel(true) == top)
        // A manual system adjustment hands brightness back to Android, even after a slide.
        levels.useSystemLevel(.8f)
        check(levels.windowLevel(true) == null && levels.level() == .8f)
        check(levels.slide(.9f) > 0 && levels.shadeAlpha(false) == 0 && levels.windowLevel(true) == levels.level())
        val lower = ScreenLevels(top, false, true)
        check(lower.shadeAlpha(false) in 1..254 && lower.windowLevel(true) == null)
        check(lower.usePrimaryFallback(.4f) && lower.level() == .4f)
        check(lower.slide(.7f) == -1 && lower.shadeAlpha(false) == 0)
        check(!lower.usePrimaryFallback(.2f) && lower.level() == .7f)
        check(lower.windowLevel(true) == .7f && lower.windowLevel(false) == null)
        lower.dim()
        check(lower.shadeAlpha(false) in 1..254 && lower.windowLevel(true) == .7f)
        lower.useSystemLevel(.85f)
        check(lower.windowLevel(true) == null && lower.level() == .85f)
        val fixed = ScreenLevels(top, false, false)
        check(fixed.shadeAlpha(false) == 0 && fixed.shadeAlpha(true) == 255)
        check(fixed.windowLevel(true) == null && fixed.level() == top)
        check(fixed.slide(-1f) == -1 && fixed.level() == .02f)
        check(fixed.slide(2f) == -1 && fixed.level() == 1f)
        check(ScreenLevels.primaryLevel(Int.MIN_VALUE) == .01f)
        check(ScreenLevels.primaryLevel(Int.MAX_VALUE) == 1f)
        check(fixed.slide(Float.NaN) == -1 && fixed.level() == 1f && fixed.windowLevel(true) == 1f)
        val linked = ScreenLevels(.5f, true, false)
        check(linked.slide(Float.NaN) == -1 && linked.level() == .5f)
    }

    private fun verifyTouchGeometry() {
        for ((w, h) in listOf(1280 to 960, 1920 to 1080, 2560 to 960, 1280 to 1200)) {
            val panel = PanelLayout(false, w, h)
            val span = CompanionView.panelRight(panel) - CompanionView.panelLeft(panel)
            check(Math.abs(span - panel.width) < .001f) { "Hinge span mismatch for ${w}x${h}" }
            val leftMarginX = 1f
            val rightMarginX = w - 1f
            val midY = h / 2f
            check(CompanionView.acceptsTouch(panel, leftMarginX, midY)) {
                "Left margin touch rejected on ${w}x${h}"
            }
            check(CompanionView.acceptsTouch(panel, rightMarginX, midY)) {
                "Right margin touch rejected on ${w}x${h}"
            }
            if (panel.inset > 0f) {
                check(panel.contentX(leftMarginX) < 0f)
                check(panel.contentX(rightMarginX) > 1280f)
            }
            check(!CompanionView.acceptsTouch(panel, -1f, midY))
            check(!CompanionView.acceptsTouch(panel, w + 1f, midY))
            check(!CompanionView.acceptsTouch(panel, w / 2f, -1f))
            check(!CompanionView.acceptsTouch(panel, w / 2f, h + 1f))
        }

        val wide = PanelLayout(false, 1920, 1080)
        check(wide.inset > 0f)
        val leftX = wide.contentX(10f)
        val rightX = wide.contentX(1910f)
        check(leftX < 0f && rightX > 1280f)
        check(CompanionView.headerTarget(leftX, 64f, false, false) === CompanionView.Target.HOME)
        check(CompanionView.headerTarget(rightX, 64f, false, false) === CompanionView.Target.MOON)
        check(CompanionView.headerTarget(rightX, 64f, true, false) === CompanionView.Target.CLOSE)
        check(CompanionView.headerTarget(685f, 64f, false, false) === CompanionView.Target.QUICK)
        check(CompanionView.headerTarget(685f, 64f, false, true) === CompanionView.Target.NONE)
        check(CompanionView.headerTarget(leftX, 300f, false, false) === CompanionView.Target.NONE)
        check(CompanionView.headerTarget(rightX, 300f, false, false) === CompanionView.Target.NONE)

        check(CompanionView.formatStatus("9:41 AM", 85) == "9:41 AM  ·  85%")
        check(CompanionView.formatStatus("21:05", 0) == "21:05  ·  0%")
        check(CompanionView.formatStatus("21:05", 100) == "21:05  ·  100%")
        check(CompanionView.formatStatus("9:41 AM", -1) == "9:41 AM")
        check(CompanionView.formatStatus("9:41 AM", 101) == "9:41 AM")
    }

    private fun verifySecondaryBrightnessReader() {
        check(
            CompanionLight.readSecondaryBrightness { key ->
                if (key == "dual_screen_brightness_level") 50 else null
            } == .5f
        )
        check(
            CompanionLight.readSecondaryBrightness { key ->
                if (key == "dual_screen_brightness_level") 0 else null
            } == .01f
        )
        check(
            CompanionLight.readSecondaryBrightness { key ->
                when (key) {
                    "dual_screen_brightness_level" -> -1
                    "sub_screen_brightness" -> 128
                    else -> null
                }
            } == ScreenLevels.primaryLevel(128)
        )
        check(
            CompanionLight.readSecondaryBrightness { key ->
                if (key == "secondary_screen_brightness") 255 else null
            } == 1f
        )
        check(CompanionLight.readSecondaryBrightness { null } == null)
        check(
            CompanionLight.readSecondaryBrightness { key ->
                if (key == "dual_screen_brightness_level") 101 else null
            } == null
        )
    }

    private fun verifyInfoOverlayAndAccessibility() {
        // Normal header hit testing: INFO button sits between status area and SUN when slider is closed.
        check(CompanionView.headerTarget(842f, 64f, false, false) === CompanionView.Target.INFO)
        check(CompanionView.headerTarget(772f, 64f, false, false) === CompanionView.Target.INFO)
        check(CompanionView.headerTarget(911f, 64f, false, false) === CompanionView.Target.INFO)
        check(CompanionView.headerTarget(912f, 64f, false, false) === CompanionView.Target.SUN)
        check(CompanionView.headerTarget(990f, 64f, false, false) === CompanionView.Target.SUN)
        check(CompanionView.headerTarget(771f, 64f, false, false) === CompanionView.Target.QUICK)
        check(CompanionView.headerTarget(478f, 64f, false, false) === CompanionView.Target.QUICK)
        check(CompanionView.headerTarget(477f, 64f, false, false) === CompanionView.Target.APPS)
        // Quick Controls overlay hit testing: only Close is active.
        check(
            CompanionView.headerTarget(
                x = 1180f,
                y = 64f,
                badgesOpen = false,
                sliderOpen = false,
                quickOpen = true,
            ) === CompanionView.Target.CLOSE
        )
        check(
            CompanionView.headerTarget(
                x = 640f,
                y = 64f,
                badgesOpen = false,
                sliderOpen = false,
                quickOpen = true,
            ) === CompanionView.Target.NONE
        )
        // When brightness slider is open, 842f is part of the slider instead of INFO.
        check(CompanionView.headerTarget(842f, 64f, false, true) === CompanionView.Target.NONE)
        check(CompanionView.headerTarget(990f, 64f, false, true) === CompanionView.Target.SUN)

        // Info overlay hit testing without manual: only Close is active.
        check(
            CompanionView.headerTarget(
                x = 1180f,
                y = 64f,
                badgesOpen = false,
                sliderOpen = false,
                infoOpen = true,
                hasManual = false,
            ) === CompanionView.Target.CLOSE
        )
        check(
            CompanionView.headerTarget(
                x = 750f,
                y = 64f,
                badgesOpen = false,
                sliderOpen = false,
                infoOpen = true,
                hasManual = false,
            ) === CompanionView.Target.NONE
        )
        check(
            CompanionView.headerTarget(
                x = 1180f,
                y = 200f,
                badgesOpen = false,
                sliderOpen = false,
                infoOpen = true,
                hasManual = true,
            ) === CompanionView.Target.NONE
        )

        // Info overlay hit testing with manual: Info tab, Manual tab, and Close all hit accurately.
        check(
            CompanionView.headerTarget(
                x = 750f,
                y = 64f,
                badgesOpen = false,
                sliderOpen = false,
                infoOpen = true,
                hasManual = true,
            ) === CompanionView.Target.TAB_INFO
        )
        check(
            CompanionView.headerTarget(
                x = 960f,
                y = 64f,
                badgesOpen = false,
                sliderOpen = false,
                infoOpen = true,
                hasManual = true,
            ) === CompanionView.Target.TAB_MANUAL
        )
        check(
            CompanionView.headerTarget(
                x = 1350f,
                y = 64f,
                badgesOpen = false,
                sliderOpen = false,
                infoOpen = true,
                hasManual = true,
            ) === CompanionView.Target.CLOSE
        )

        fun assertValidNodes(nodes: List<CompanionView.HeaderControl>, panelHeight: Float) {
            check(nodes.isNotEmpty())
            val keys = HashSet<String>()
            for (n in nodes) {
                check(keys.add(n.key)) { "Duplicate accessibility key ${n.key}" }
                check(n.label.isNotBlank()) { "Blank label for ${n.key}" }
                check(n.l >= 0f && n.t >= 0f && n.r <= 1280f && n.b <= panelHeight) {
                    "Node ${n.key} out of bounds: (${n.l},${n.t},${n.r},${n.b})"
                }
                check(n.r > n.l && n.b > n.t) { "Empty bounds for ${n.key}" }
            }
            for (i in nodes.indices) {
                for (j in i + 1 until nodes.size) {
                    val a = nodes[i]
                    val b = nodes[j]
                    val overlaps = a.l < b.r && a.r > b.l && a.t < b.b && a.b > b.t
                    check(!overlaps) { "Accessibility controls ${a.key} and ${b.key} overlap" }
                }
            }
        }

        val normal =
            CompanionView.headerControls(
                sleeping = false,
                badgesOpen = false,
                infoOpen = false,
                infoTab = CompanionManual.Tab.INFO,
                hasManual = true,
                sliderOpen = false,
                linkedBrightness = true,
                itemTitle = "Chrono Trigger",
                infoButtonLabel = "Game info and manual",
                panelHeight = 960f,
            )
        assertValidNodes(normal, 960f)
        check(normal.map { it.key } == listOf("home", "apps", "quick", "info", "sun", "moon"))
        check(normal.first { it.key == "info" }.label == "Game info and manual")

        val quickNodes =
            CompanionView.headerControls(
                sleeping = false,
                badgesOpen = false,
                infoOpen = false,
                infoTab = CompanionManual.Tab.INFO,
                hasManual = true,
                sliderOpen = false,
                linkedBrightness = true,
                itemTitle = "Chrono Trigger",
                infoButtonLabel = "Game info and manual",
                panelHeight = 960f,
                quickOpen = true,
            )
        assertValidNodes(quickNodes, 960f)
        check(quickNodes.map { it.key } == listOf("quickTitle", "closeQuick"))
        check(quickNodes.first { it.key == "quickTitle" }.heading)
        check(quickNodes.first { it.key == "closeQuick" }.label == "Close quick controls")

        val slider =
            CompanionView.headerControls(
                sleeping = false,
                badgesOpen = false,
                infoOpen = false,
                infoTab = CompanionManual.Tab.INFO,
                hasManual = true,
                sliderOpen = true,
                linkedBrightness = false,
                itemTitle = "Chrono Trigger",
                infoButtonLabel = "Game info and manual",
                panelHeight = 960f,
            )
        assertValidNodes(slider, 960f)
        check(slider.map { it.key } == listOf("home", "link", "sun", "moon"))

        val infoOnly =
            CompanionView.headerControls(
                sleeping = false,
                badgesOpen = false,
                infoOpen = true,
                infoTab = CompanionManual.Tab.INFO,
                hasManual = false,
                sliderOpen = false,
                linkedBrightness = true,
                itemTitle = "Chrono Trigger",
                infoButtonLabel = "Game info",
                panelHeight = 960f,
            )
        assertValidNodes(infoOnly, 960f)
        check(infoOnly.map { it.key } == listOf("infoTitle", "closeInfo"))
        check(infoOnly.first { it.key == "infoTitle" }.heading)
        check(infoOnly.first { it.key == "closeInfo" }.label == "Close game info")

        val infoWithManual =
            CompanionView.headerControls(
                sleeping = false,
                badgesOpen = false,
                infoOpen = true,
                infoTab = CompanionManual.Tab.MANUAL,
                hasManual = true,
                sliderOpen = false,
                linkedBrightness = true,
                itemTitle = "Chrono Trigger",
                infoButtonLabel = "Game info and manual",
                panelHeight = 960f,
            )
        assertValidNodes(infoWithManual, 960f)
        check(infoWithManual.map { it.key } == listOf("infoTitle", "tabInfo", "tabManual", "closeInfo"))
        check(!infoWithManual.first { it.key == "tabInfo" }.selected)
        check(infoWithManual.first { it.key == "tabManual" }.selected)
        check(infoWithManual.first { it.key == "closeInfo" }.label == "Close manual")

        val infoTabSelected =
            CompanionView.headerControls(
                sleeping = false,
                badgesOpen = false,
                infoOpen = true,
                infoTab = CompanionManual.Tab.INFO,
                hasManual = true,
                sliderOpen = false,
                linkedBrightness = true,
                itemTitle = "Chrono Trigger",
                infoButtonLabel = "Game info and manual",
                panelHeight = 960f,
            )
        assertValidNodes(infoTabSelected, 960f)
        check(infoTabSelected.first { it.key == "tabInfo" }.selected)
        check(!infoTabSelected.first { it.key == "tabManual" }.selected)
        check(infoTabSelected.first { it.key == "closeInfo" }.label == "Close game info")

        val sleepingNodes =
            CompanionView.headerControls(
                sleeping = true,
                badgesOpen = false,
                infoOpen = true,
                infoTab = CompanionManual.Tab.MANUAL,
                hasManual = true,
                sliderOpen = false,
                linkedBrightness = true,
                itemTitle = "Chrono Trigger",
                infoButtonLabel = "Game info and manual",
                panelHeight = 960f,
            )
        assertValidNodes(sleepingNodes, 960f)
        check(sleepingNodes.size == 1 && sleepingNodes[0].key == "wake")
    }

    private fun verifyReadingAndDimming() {
        check(!Companion.isReading(badgesOpen = false, infoOpen = false, drawerOpen = false, promptOpen = false))
        check(Companion.isReading(badgesOpen = true, infoOpen = false, drawerOpen = false, promptOpen = false))
        check(Companion.isReading(badgesOpen = false, infoOpen = true, drawerOpen = false, promptOpen = false))
        check(Companion.isReading(badgesOpen = false, infoOpen = false, drawerOpen = true, promptOpen = false))
        check(Companion.isReading(badgesOpen = false, infoOpen = false, drawerOpen = false, promptOpen = true))
        check(Companion.isReading(badgesOpen = false, infoOpen = false, drawerOpen = false, promptOpen = false, quickOpen = true))

        // While reading game info/manual, ScreenLevels stays at full active level instead of dimming.
        val levels = ScreenLevels(0.6f, true, true)
        val readingInfo = Companion.isReading(false, infoOpen = true, drawerOpen = false, promptOpen = false)
        if (readingInfo) levels.wake() else levels.dim()
        check(levels.shadeAlpha(false) == 0 && levels.windowLevel(true) == 0.6f) { "Info/Manual overlay dimmed while reading" }
        // Closing info/manual allows idle dimming again.
        val closedInfo = Companion.isReading(false, infoOpen = false, drawerOpen = false, promptOpen = false)
        if (closedInfo) levels.wake() else levels.dim()
        check(levels.shadeAlpha(false) in 1..254 && levels.windowLevel(true) == 0.6f) {
            "Companion failed to dim after closing Info/Manual"
        }
    }

    private fun verifyManualStateAndFormatting() {
        val prefs = Preferences.create()
        val rom = java.io.File("Chrono.sfc")
        val game =
            Entry(
                Fixtures.SNES,
                rom,
                mapOf(
                    "name" to "Chrono Trigger",
                    "releasedate" to "19950311T000000",
                    "genre" to "Role-Playing",
                    "players" to "1",
                    "rating" to "0.95",
                    "developer" to "Square",
                    "publisher" to "Square",
                    "desc" to "A timeless RPG across eras.",
                ),
            )
        val app = Entry.app("com.example.notes", "Main", "Notes")

        // Default tab and accessibility button labels.
        check(!CompanionManual.hasManual(game))
        check(CompanionManual.defaultTab(game) == CompanionManual.Tab.INFO)
        check(CompanionManual.buttonLabel(game) == "Game info")
        check(CompanionManual.buttonLabel(app) == "App info")

        game.manual = java.io.File("Chrono.pdf")
        check(CompanionManual.hasManual(game))
        check(CompanionManual.defaultTab(game) == CompanionManual.Tab.MANUAL)
        check(CompanionManual.buttonLabel(game) == "Game info and manual")

        // Page clamping, stepping, label formatting, and SharedPreferences persistence.
        check(CompanionManual.pageKey(game) == "manualPage/${game.key}")
        check(CompanionManual.clampPage(-5, 24) == 0)
        check(CompanionManual.clampPage(0, 24) == 0)
        check(CompanionManual.clampPage(23, 24) == 23)
        check(CompanionManual.clampPage(99, 24) == 23)
        check(CompanionManual.clampPage(3, 0) == 0)
        check(CompanionManual.clampPage(3, -1) == 0)
        check(CompanionManual.stepPage(0, -1, 24) == 0)
        check(CompanionManual.stepPage(0, 1, 24) == 1)
        check(CompanionManual.stepPage(23, 1, 24) == 23)
        check(CompanionManual.pageLabel(2, 24) == "Page 3 / 24")
        check(CompanionManual.pageLabel(99, 24) == "Page 24 / 24")
        check(CompanionManual.pageLabel(0, 0) == "")

        check(CompanionManual.loadPage(game, prefs, 24) == 0)
        CompanionManual.savePage(game, prefs, 7, 24)
        check(prefs.getInt("manualPage/${game.key}", -1) == 7)
        check(CompanionManual.loadPage(game, prefs, 24) == 7)
        // Clamps saved page if a replaced manual has fewer pages.
        check(CompanionManual.loadPage(game, prefs, 5) == 4)
        // Saving out-of-range values clamps before persisting.
        CompanionManual.savePage(game, prefs, 999, 10)
        check(prefs.getInt("manualPage/${game.key}", -1) == 9)
        CompanionManual.savePage(game, prefs, -4, 10)
        check(prefs.getInt("manualPage/${game.key}", -1) == 0)

        // Render dimensions stay within 4MP cap for extreme PDF aspect ratios.
        for ((pw, ph) in listOf(612 to 792, 1200 to 600, 1 to 100_000, 10_000 to 10_000)) {
            val (rw, rh) = CompanionManual.renderSize(pw, ph, 1280, 1.5f)
            check(rw > 0 && rh > 0 && rw.toLong() * rh <= CompanionManual.MAX_RENDER_PIXELS) {
                "Manual render size exceeded cap: ${rw}x$rh for ${pw}x$ph"
            }
        }
        check(CompanionManual.renderSize(0, 792, 1280) == (0 to 0))
        check(CompanionManual.renderSize(612, -10, 1280) == (0 to 0))

        // Pan clamping, zoom toggle, and horizontal swipe thresholds.
        check(CompanionManual.clampPan(-20f, 1500f, 960f) == 0f)
        check(CompanionManual.clampPan(900f, 1500f, 960f) == 540f)
        check(CompanionManual.clampPan(100f, 600f, 960f) == 0f)
        check(CompanionManual.clampPan(Float.NaN, 1500f, 960f) == 0f)
        check(CompanionManual.nextZoom(1f) == CompanionManual.TOGGLE_ZOOM)
        check(CompanionManual.nextZoom(2f) == CompanionManual.MIN_ZOOM)
        check(CompanionManual.swipeDirection(-260f, 10f, -300f, 1280f, 1f, 24f) == 1)
        check(CompanionManual.swipeDirection(260f, -15f, 300f, 1280f, 1f, 24f) == -1)
        check(CompanionManual.swipeDirection(-60f, 5f, -1400f, 1280f, 1f, 24f) == 1)
        check(CompanionManual.swipeDirection(-260f, 10f, -1400f, 1280f, 2f, 24f) == 0)
        check(CompanionManual.swipeDirection(-40f, 200f, -1400f, 1280f, 1f, 24f) == 0)

        // Game info formatting (same developer/publisher deduplicated, playtime included).
        val info = CompanionManual.buildGameInfo(game, "Snes9x", 3_900_000L)
        check(info.title == "Chrono Trigger")
        check(info.subtitle == "${Fixtures.SNES.title}  ·  Snes9x") { "Got ${info.subtitle}" }
        check(info.metaLine == "1995  ·  Role-Playing  ·  1 player  ·  ★ 95%  ·  Played 1h 5m")
        check(info.description == "A timeless RPG across eras.")
        check(info.developer == "Square")
        check(info.publisher == "")

        val multi =
            Entry(
                Fixtures.ADVANCE,
                java.io.File("Link.gba"),
                mapOf(
                    "players" to "4",
                    "developer" to "Flagship",
                    "publisher" to "Nintendo",
                ),
            )
        val multiInfo = CompanionManual.buildGameInfo(multi, "mGBA", 0L)
        check(multiInfo.metaLine == "4 players")
        check(multiInfo.developer == "Flagship")
        check(multiInfo.publisher == "Nintendo")
    }
}
