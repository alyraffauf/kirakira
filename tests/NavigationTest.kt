package town.aly.kirakira

import android.view.KeyEvent
import java.io.File

object NavigationTest {
    @JvmStatic
    fun main(args: Array<String>) {
        for (density in TileLayout.Density.entries) {
            systems(wide = false, density = density, docked = false)
            systems(wide = true, density = density, docked = false)
            systems(wide = true, density = density, docked = true)
        }
        systemNamesAreIndependentOfCollections()
        largePageSteps()
        val search = Browser()
        val library = Library()
        library.games.add(Entry(Fixtures.ADVANCE, File("Only.gba"), emptyMap()))
        search.rebuild(library)
        search.search(" missing ")
        check(search.items.isEmpty() && (search.query == "missing"))
        search.search("  ")
        check((search.tab == Browser.ALL) && (search.items == search.library.games))
        check(Pad.direction(0f, 0f, Float.NaN, 0f, 0) == 0) { "NaN stick must return neutral" }
        check(Pad.direction(Float.NaN, 0f, 0f, 0f, 0) == 0) { "NaN hat must return neutral" }
        analogTriggers()
        eachTriggerPressTurnsOnePage()
        buttonPromptsMatchDispatch()
        crossPageEdgeDrag()
        accessibilitySemanticsAndStatusLabels()
        val midAnim = Pager(5, 0, 1280f)
        midAnim.settle(1, 0L)
        midAnim.animate(50L, true)
        check(midAnim.move(2))
        check(!midAnim.animate(66L, true) && midAnim.offset() == 0f && midAnim.selectedPage == 3) {
            "Pager.move must clear active animation state"
        }
        // Repeated rapid page commands must not accumulate multi-lap settle times.
        val rapid = Pager(2, 0, 1280f)
        var t = 0L
        repeat(32) {
            rapid.settle(1, t)
            t += 16L
            rapid.animate(t, true)
        }
        check(!rapid.animate(t + 600L, true) && rapid.offset() == 0f) {
            "Repeated pager commands accumulated multi-lap settle time"
        }
        check(AppPages(Int.MAX_VALUE).pages > 0) { "AppPages overflowed at Int.MAX_VALUE" }
        val overflowBrowser = Browser()
        overflowBrowser.resize(false, false)
        repeat(overflowBrowser.capacity() * 3) { i ->
            overflowBrowser.items.add(Entry(Fixtures.ADVANCE, File("p$i.gba"), emptyMap()))
        }
        overflowBrowser.go(overflowBrowser.capacity())
        overflowBrowser.page(Int.MAX_VALUE)
        check(overflowBrowser.cursor / overflowBrowser.capacity() == 2) {
            "Browser.page overflowed at Int.MAX_VALUE"
        }
        // Exercise every displacement in both orientations and check the first held
        // frame after grabbing an in-flight animation.
        for (width in intArrayOf(1280, 1920)) {
            for (distance in -width + 1 until width) {
                val pager = Pager(5, 2, width.toFloat())
                pager.dragBy(distance.toFloat())
                check(pager.offset() == distance.toFloat())
                pager.release(0f, 100L)
                val expected =
                    (if (Math.abs(distance) < width / 2) 2 else (if (distance < 0) 3 else 1))
                check(pager.page() == expected)
                check(pager.offset() == (distance + (expected - 2) * width).toFloat())
                pager.animate(128L, true)
                val old = pager.offset() - pager.page() * width
                pager.grab()
                pager.dragBy(31f)
                check(!pager.animate(500L, true))
                check(Math.abs(pager.offset() - pager.page() * width - old - 31) < .001f)
            }
            for (direction in intArrayOf(-1, 1)) {
                for (pages in intArrayOf(2, 3, 8)) {
                    cancelReturn(Pager(pages, 0, width.toFloat()), direction, 0f)
                    cancelReturn(Pager(pages, 0, width.toFloat()), direction, 1200f)
                }
            }
        }
        val slide = Slide(811f)
        slide.drag(-330f, 0f, 811f)
        slide.drag(115f, 0f, 811f)
        check(slide.position == 596f)
        slide.settle(0f, 100L)
        check(slide.animate(120L, true))
        val held = slide.position
        check(slide.grab())
        check(!slide.animate(400L, true) && slide.position == held)
        slide.drag(-910f, 0f, 811f)
        check(slide.position == 0f)
        slide.settle(811f, 410L)
        check(!slide.animate(411L, false) && slide.position == 811f)
        println("System order, same-row navigation, page drags and drawer movement passed")
    }

    private fun largePageSteps() {
        // Int.MAX_VALUE is one page modulo three. Even while turning, the old page stays put.
        val pager = Pager(3, 1, 1280f)
        check(pager.relative(Int.MAX_VALUE) == 2)
        pager.settle(Int.MAX_VALUE, 0L)
        check(pager.selectedPage == 2)
        check(pager.offset() - pager.page() * pager.width == -1280f)
        check(pager.move(Int.MAX_VALUE) && pager.selectedPage == 0)
    }

    // Catch the return from a cancelled swipe and cancel again before it settles.
    private fun cancelReturn(pager: Pager, direction: Int, speed: Float) {
        fun position() = pager.offset() - pager.page() * pager.width
        val lap = (pager.pages * pager.width).toDouble()
        var now = 100L
        pager.dragBy(direction * pager.width * .375f)
        pager.release(direction * speed, now)
        val committed = pager.page()
        repeat(4) {
            check(pager.animate(now + 16, true) && pager.grab())
            pager.dragBy(direction * pager.width * .82f)
            val held = position()
            now += 70
            check(pager.finish(true, 0f, now) == committed)
            check(Math.abs(pager.offset()) <= pager.width) { "gap on cancellation" }
            val jump = Math.IEEEremainder((position() - held).toDouble(), lap)
            check(Math.abs(jump) < .01) { "jump of $jump on cancellation" }
        }
        while (pager.animate(now, true)) {
            check(Math.abs(pager.offset()) <= pager.width) { "gap during return" }
            now += 16
            check(now < 2000L) { "cancelled swipe never settled" }
        }
        check(pager.page() == committed && pager.offset() == 0f)
    }

    private fun systemNamesAreIndependentOfCollections() {
        val catalog = Fixtures.catalog()
        val library = Library()
        val ids = listOf("systems", "tray", "all", "apps", "favorite", "recent", "search", "settings")
        for (id in ids) {
            val system = Platform(id, "$id games", id, ".rom", emptyMap(), catalog)
            library.systems.add(Entry(id, system.title, system))
            library.games.add(Entry(system, File("Only.rom"), emptyMap()))
        }
        val app = Entry.app("test.app", "test.app.Main", "Clock")
        library.apps.add(app)
        val browser = Browser()
        browser.shelf.add(Shelf.TRAY, app.key)
        browser.rebuild(library)
        browser.open(Shelf.HOME)
        check(browser.items.map { it.key } == ids)
        for (game in library.games) {
            val system = checkNotNull(game.system)
            browser.open(system.folder)
            check(browser.items == listOf(game) && browser.title() == system.title)
        }
        browser.open(Browser.APPS)
        check(browser.items == listOf(app) && !browser.isFolder())
        browser.open(Browser.ALL)
        check(browser.items.size == ids.size && !browser.isFolder())
    }

    private fun systems(wide: Boolean, density: TileLayout.Density, docked: Boolean) {
        val b = Browser()
        val library = Library()
        b.tab = "gba"
        b.resize(wide, density, docked)
        val page = b.capacity()
        val columns = b.columns
        for (platform in listOf(Fixtures.DS, Fixtures.ADVANCE, Fixtures.N64, Fixtures.COLOR)) {
            library.systems.add(Entry(platform.folder, platform.title, platform))
            val size = (if (platform == Fixtures.N64) 3 else page * 2)
            for (i in 0 until size) {
                library.games.add(Entry(platform, File("test" + i), emptyMap()))
            }
        }
        // Home layout deliberately differs from platform order and includes non-systems.
        b.shelf.add(Shelf.HOME, "gba")
        b.shelf.add(Shelf.HOME, library.games[0].key)
        b.shelf.create("Collection")
        b.shelf.add(Shelf.HOME, "missing")
        b.shelf.add(Shelf.HOME, "gbc")
        b.shelf.add(Shelf.HOME, "n64")
        b.rebuild(library)
        for (row in 0 until b.rows) {
            b.open("gba")
            val left = columns * row
            val right = left + columns - 1
            b.go(right)
            step(b, 1, "gba", page + left)
            step(b, -1, "gba", right)
            b.go(page + right)
            step(b, 1, "gbc", left)
            step(b, -1, "gba", page + right)
            step(b, 1, "gbc", left)
            b.go(page + right)
            step(b, 1, "n64", 0)
            b.go(2)
            step(b, 1, "nds", 0)
            b.go(page + right)
            step(b, 1, "gba", left)
            step(b, -1, "nds", page + right)
        }
    }

    private fun analogTriggers() {
        check(Pad.triggerDirection(Float.NaN, 0f, 0) == 0) { "NaN left trigger must return neutral" }
        check(Pad.triggerDirection(0f, Float.POSITIVE_INFINITY, 0) == 0) {
            "Infinite right trigger must return neutral"
        }
        check(Pad.triggerDirection(0.54f, 0f, 0) == 0)
        check(Pad.triggerDirection(0.55f, 0f, 0) == -1)
        check(Pad.triggerDirection(0.40f, 0f, -1) == -1) { "L2 must hold in hysteresis band" }
        check(Pad.triggerDirection(0.25f, 0f, -1) == -1)
        check(Pad.triggerDirection(0.24f, 0f, -1) == 0) { "L2 must release below threshold" }
        check(Pad.triggerDirection(0f, 0.55f, 0) == 1)
        check(Pad.triggerDirection(0f, 0.30f, 1) == 1) { "R2 must hold in hysteresis band" }
        check(Pad.triggerDirection(0f, 0.24f, 1) == 0)
        check(Pad.triggerDirection(0.8f, 0.8f, 0) == 0) { "Exact trigger tie must stay neutral" }
        check(Pad.triggerDirection(0.9f, 0.6f, 0) == -1)
        check(Pad.triggerDirection(0.6f, 0.9f, 0) == 1)
    }

    private fun eachTriggerPressTurnsOnePage() {
        val axis = TriggerPress.Source.AXIS
        val key = TriggerPress.Source.KEY
        for ((first, second) in listOf(axis to key, key to axis)) {
            val press = TriggerPress()
            check(press.accept(first, 1, 1000))
            check(!press.accept(second, 1, 1005))
            // A quick second press can arrive in the opposite order, including a batched axis.
            check(press.accept(second, 1, 1040))
            check(!press.accept(first, 1, 1035))
            check(press.accept(first, 1, 1100))
            check(press.accept(first, 1, 1130))
            check(press.accept(second, 1, 1280))
            check(press.accept(first, 2, 1285))
            press.reset()
            check(press.accept(second, 2, 1290))
        }
    }

    private fun buttonPromptsMatchDispatch() {
        for (swapped in listOf(false, true)) {
            val buttons = ControllerButtons.forSwap(swapped)
            val confirm = if (swapped) KeyEvent.KEYCODE_BUTTON_B else KeyEvent.KEYCODE_BUTTON_A
            val cancel = if (swapped) KeyEvent.KEYCODE_BUTTON_A else KeyEvent.KEYCODE_BUTTON_B
            check(buttons.confirm.name == if (swapped) "B" else "A")
            check(buttons.cancel.name == if (swapped) "A" else "B")
            check(buttons.isConfirm(confirm) && !buttons.isCancel(confirm))
            check(buttons.isCancel(cancel) && !buttons.isConfirm(cancel))
            check(buttons.isConfirm(KeyEvent.KEYCODE_ENTER))
            check(buttons.isCancel(KeyEvent.KEYCODE_BACK))
        }
    }

    private fun crossPageEdgeDrag() {
        for (width in floatArrayOf(1280f, 1920f)) {
            val zone = Grid.edgeZone(width)
            check(zone > 0f && zone < width * 0.2f)
            check(Grid.edgeTurnDirection(10f, width, 0, 1) == 0)
            check(Grid.edgeTurnDirection(width - 10f, width, 0, 1) == 0)
            check(Grid.edgeTurnDirection(10f, width, 0, 3) == 0)
            check(Grid.edgeTurnDirection(width - 10f, width, 0, 3) == 1)
            check(Grid.edgeTurnDirection(10f, width, 1, 3) == -1)
            check(Grid.edgeTurnDirection(width - 10f, width, 1, 3) == 1)
            check(Grid.edgeTurnDirection(width * 0.5f, width, 1, 3) == 0)
            check(Grid.edgeTurnDirection(10f, width, 2, 3) == -1)
            check(Grid.edgeTurnDirection(width - 10f, width, 2, 3) == 0)
        }
        val browser = Browser()
        val library = Library()
        browser.resize(wide = false, dense = false)
        val count = browser.capacity() * 2 + 2
        repeat(count) { i ->
            val app = Entry.app("pkg.drag$i", "Main", "App $i")
            library.apps.add(app)
            browser.shelf.add(Shelf.HOME, app.key)
        }
        browser.rebuild(library)
        browser.open(Shelf.HOME)
        val moved = checkNotNull(browser.selected())
        browser.beginMove()
        browser.page(1)
        check(browser.cursor / browser.capacity() == 1 && browser.selected() === moved)
        browser.finishMove(true)
        check(browser.shelf.order(Shelf.HOME)[browser.capacity()] == moved.key)
    }

    private fun accessibilitySemanticsAndStatusLabels() {
        check(
            CanvasAccess.classNameForRole(CanvasAccess.Role.AUTO, hasAdjust = false, hasClick = true) ==
                android.widget.Button::class.java.name
        )
        check(
            CanvasAccess.classNameForRole(CanvasAccess.Role.AUTO, hasAdjust = false, hasClick = false) ==
                android.widget.TextView::class.java.name
        )
        check(
            CanvasAccess.classNameForRole(CanvasAccess.Role.AUTO, hasAdjust = true, hasClick = false) ==
                android.widget.SeekBar::class.java.name
        )
        check(
            CanvasAccess.classNameForRole(CanvasAccess.Role.SWITCH, hasAdjust = false, hasClick = true) ==
                android.widget.Switch::class.java.name
        )
        check(
            CanvasAccess.classNameForRole(CanvasAccess.Role.RADIO, hasAdjust = false, hasClick = true) ==
                android.widget.RadioButton::class.java.name
        )
        check(
            CanvasAccess.classNameForRole(CanvasAccess.Role.TEXT, hasAdjust = false, hasClick = true) ==
                android.widget.TextView::class.java.name
        )
        check(
            CanvasAccess.classNameForRole(CanvasAccess.Role.SEEKBAR, hasAdjust = false, hasClick = false) ==
                android.widget.SeekBar::class.java.name
        )

        val gate = CanvasAccess.SelectionGate()
        check(gate.shouldAnnounce(1, "Mario"))
        check(!gate.shouldAnnounce(1, "Mario")) { "Duplicate selection announcement must be suppressed" }
        check(gate.shouldAnnounce(1, "Mario, favorite")) { "Changed label on same node must announce" }
        check(gate.shouldAnnounce(2, "Zelda"))
        gate.clear()
        check(gate.shouldAnnounce(2, "Zelda")) { "Selection must announce again after clear" }

        val wifi = NetworkStatus.connected(NetworkStatus.Transport.WIFI, true, false, 5180, -67)
        val homeOnline = StatusBar.homeLabel(wifi, progress = "", totalAchievements = 42)
        check(homeOnline == "Home, Wi-Fi, 5 GHz, fair signal, online, 42 achievements on account")
        val homeProgress =
            StatusBar.homeLabel(NetworkStatus.Offline, progress = "3 / 10 earned", totalAchievements = 42)
        check(homeProgress.contains("offline") && homeProgress.contains("3 of 10 earned"))
        val settings = StatusBar.settingsLabel("Mon, Jan 1", "12:34", 88)
        check(settings.contains("Mon, Jan 1") && settings.contains("12:34") && settings.contains("88 percent"))
        check(!settings.contains("online") && !settings.contains("offline") && !settings.contains("achievement"))
    }

    private fun step(b: Browser, delta: Int, tab: String, position: Int) {
        val predicted = b.predicted(delta)
        b.move(delta)
        check((b.tab == tab) && b.cursor == position) { b.tab + " " + b.cursor }
        check(b.selected() === predicted)
    }
}
