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
        println(
            "Companion app pages, swipes, touch targets, full-width geometry, linking, blanking" +
                " and idle levels passed"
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
        val dimmed = levels.bottom(false)
        check(dimmed >= .01f && dimmed <= .12f && dimmed <= top)
        if (top > .02f) {
            check(dimmed < top)
        }
        check(levels.bottom(true) == .01f)
        levels.idle(false)
        check(levels.bottom(false) == top)
        check(levels.bottom(true) == .01f && levels.level() == top)
        levels.link(false, top)
        check(!levels.linked() && levels.slide(.75f) == -1)
        levels.follow(top)
        check(levels.bottom(false) == .75f)
        levels.link(true, top)
        check(levels.bottom(false) == top)
        val requested = levels.slide(top)
        if (setting >= 7) {
            check(requested == setting)
        }
        check(levels.bottom(false) == ScreenLevels.primaryLevel(requested))
        levels.idle(true)
        levels.follow(top)
        check(levels.bottom(false) == dimmed && levels.level() == top)
        val fixed = ScreenLevels(top, false, false)
        check(fixed.bottom(false) == top)
        check(fixed.slide(-1f) == -1 && fixed.level() == .02f)
        check(fixed.slide(2f) == -1 && fixed.level() == 1f)
        check(fixed.bottom(true) == .01f)
        check(ScreenLevels.primaryLevel(Int.MIN_VALUE) == .01f)
        check(ScreenLevels.primaryLevel(Int.MAX_VALUE) == 1f)
        check(fixed.slide(Float.NaN) == -1 && fixed.level() == 1f && !fixed.bottom(false).isNaN())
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
        check(CompanionView.headerTarget(685f, 64f, false, false) === CompanionView.Target.NONE)
        check(CompanionView.headerTarget(685f, 64f, false, true) === CompanionView.Target.SLIDER)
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
}
