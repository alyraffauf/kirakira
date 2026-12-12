package town.aly.kirakira

import java.io.File

object NavigationTest {
    @JvmStatic
    fun main(args: Array<String>) {
        for (wide in booleanArrayOf(false, true)) {
            for (dense in booleanArrayOf(false, true)) {
                systems(wide, dense)
            }
        }
        val search = Browser()
        search.library = Library()
        search.library.games.add(Entry(Fixtures.ADVANCE, File("Only.gba"), emptyMap()))
        search.search(" missing ")
        check(search.items.isEmpty() && (search.query == "missing"))
        search.search("  ")
        check((search.tab == "all") && (search.items == search.library.games))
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
        }
        // Catch a moving page, cross a seam, then cancel with a second finger.
        for (direction in intArrayOf(-1, 1)) {
            for (pages in intArrayOf(2, 3, 8)) {
                for (speed in intArrayOf(0, 1200)) {
                    val pager = Pager(pages, 0, 1280f)
                    pager.dragBy((-direction * 480).toFloat())
                    pager.release((direction * -speed).toFloat(), 100L)
                    val committed = pager.page()
                    check(pager.animate(116L, true) && pager.grab())
                    pager.dragBy((-direction * 1050).toFloat())
                    check(pager.finish(true, 0f, 170L) == committed)
                    check(!pager.animate(900L, true))
                    check(pager.page() == committed && pager.offset() == 0f)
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

    private fun systems(wide: Boolean, dense: Boolean) {
        val b = Browser()
        b.library = Library()
        b.tab = "gba"
        b.resize(wide, dense)
        val page = b.capacity()
        val columns = b.columns
        for (platform in listOf(Fixtures.DS, Fixtures.ADVANCE, Fixtures.N64, Fixtures.COLOR)) {
            b.library.systems.add(Entry(platform.folder, platform.title, platform, null))
            val size = (if (platform == Fixtures.N64) 3 else page * 2)
            for (i in 0 until size) {
                b.library.games.add(Entry(platform, File("test" + i), emptyMap()))
            }
        }
        // Home layout deliberately differs from platform order and includes non-systems.
        b.shelf.add(Shelf.HOME, "gba")
        b.shelf.add(Shelf.HOME, b.library.games[0].key)
        b.shelf.create("Collection")
        b.shelf.add(Shelf.HOME, "missing")
        b.shelf.add(Shelf.HOME, "gbc")
        b.shelf.add(Shelf.HOME, "n64")
        b.rebuild()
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

    private fun step(b: Browser, delta: Int, tab: String, position: Int) {
        val predicted = b.predicted(delta)
        b.move(delta)
        check((b.tab == tab) && b.cursor == position) { b.tab + " " + b.cursor }
        check(b.selected() === predicted)
    }
}
