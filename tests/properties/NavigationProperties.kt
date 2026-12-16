package town.aly.kirakira

import java.io.File
import java.util.*
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

object NavigationProperties {
    private const val FOLDER = "folder:collection"

    private enum class Profile(val wide: Boolean, val docked: Boolean) {
        NARROW(false, false),
        WIDE(true, false),
        DOCKED(true, true);

        fun next(): Profile = entries[(ordinal + 1) % entries.size]
    }

    private enum class Action {
        LEFT,
        RIGHT,
        UP,
        DOWN,
        PREVIOUS,
        NEXT,
        FIRST_ON_PAGE,
        LAST_ON_PAGE,
        BEGIN,
        SAVE,
        CANCEL,
        SWAP_SCREEN,
        CYCLE_DENSITY,
        OPEN_OTHER,
        REOPEN_MISSING,
        REOPEN_FOCUS_LAST,
    }

    fun run(seed: Long, cases: Int) {
        // Include short rows and both sides of every page boundary across all 18 grid shapes.
        val count =
            arbitrary()
                .pick(0, 1, 3, 4, 5, 6, 7, 8, 9, 10, 12, 18, 21, 32, 36, 50, 72, 100)
                .zip(integers().between(-1, 1), { n, offset -> maxOf(0, n + offset) })
                .mix(integers().between(0, 115))
        val action =
            arbitrary()
                .enumValues(Action::class.java)
                .mix(
                    arbitrary()
                        .pick(
                            Action.BEGIN,
                            Action.LEFT,
                            Action.RIGHT,
                            Action.UP,
                            Action.DOWN,
                            Action.NEXT,
                            Action.PREVIOUS,
                        )
                )
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(count, count, lists().of(action).ofSizeBetween(1, 90))
            .checkAssert(NavigationProperties::replay)
    }

    private class Tab {
        val id: String

        var saved: List<Entry>

        var cursor: Int = 0

        var origin: Int = -1

        constructor(browser: Browser, id: String, count: Int) {
            this.id = id
            val initial = mutableListOf<Entry>()
            if ((id == Shelf.HOME)) {
                initial.add(Entry(FOLDER, "Collection"))
            } else {
                browser.shelf.names.put(id, "Collection")
            }
            for (i in 0 until count) {
                initial.add(Entry(Fixtures.ADVANCE, File(id + i + ".gba"), emptyMap()))
            }
            saved = initial
            for (e in saved) {
                browser.index.put(e.key, e)
                browser.shelf.add(id, e.key)
            }
        }

        // Reconstruct from the committed order, regardless of the path taken by the drag.
        fun preview(): List<Entry> {
            if (origin < 0) {
                return saved
            }
            val result = ArrayList<Entry>(saved)
            val low = minOf(origin, cursor)
            val high = maxOf(origin, cursor)
            Collections.rotate(result.subList(low, high + 1), Integer.compare(origin, cursor))
            return result
        }

        fun finish(save: Boolean) {
            if (origin < 0) {
                return
            }
            if (save) {
                saved = preview()
            } else {
                cursor = origin
            }
            origin = -1
        }

        fun checkSaved(browser: Browser) {
            val keys = browser.shelf.order(id)
            equal(id + " saved size", saved.size, keys.size)
            for (i in saved.indices) {
                if (!(saved[i].key == keys[i])) {
                    throw AssertionError(id + " changed at slot " + i + ", found " + keys[i])
                }
            }
        }
    }

    private data class Layout(val columns: Int, val rows: Int) {
        fun capacity(): Int {
            return rows * columns
        }

        fun horizontal(tab: Tab, direction: Int): Int {
            val size = tab.saved.size
            val cursor = tab.cursor
            if (size == 0) {
                return 0
            }
            val candidate = cursor + direction
            if (candidate >= 0 && candidate < size && candidate / columns == cursor / columns) {
                return candidate
            }
            // Walk page edges and choose the occupied row closest to the starting height.
            val pageCount = (size + capacity() - 1) / capacity()
            val page = Math.floorMod(cursor / capacity() + direction, pageCount)
            val targetRow = cursor / columns % rows
            var best = -1
            var gap = Integer.MAX_VALUE
            var i = page * capacity()
            while (i < size && i / capacity() == page) {
                val distance = Math.abs(i / columns % rows - targetRow)
                if (distance < gap || (distance == gap && direction < 0)) {
                    best = i
                    gap = distance
                }
                i++
            }
            return best
        }

        fun vertical(tab: Tab, direction: Int): Int {
            val size = tab.saved.size
            val cursor = tab.cursor
            if (size == 0) {
                return 0
            }
            if (tab.id != Shelf.HOME) {
                return maxOf(0, minOf(size - 1, cursor + direction * columns))
            }
            // Pick the closest tile center in the neighboring row. Ties go right.
            val row = cursor / columns + direction
            var best = cursor
            var distance = Integer.MAX_VALUE
            for (i in 0 until size) {
                if (i / columns != row) {
                    continue
                }
                val gap = Math.abs(center(i, size) - center(cursor, size))
                if (gap <= distance) {
                    distance = gap
                    best = i
                }
            }
            return best
        }

        fun center(i: Int, size: Int): Int {
            val inRow = minOf(columns, size - (i - i % columns))
            return 2 * (i % columns) - (inRow - 1)
        }

        companion object {
            fun of(home: Boolean, profile: Profile, density: TileLayout.Density): Layout =
                when (profile) {
                    Profile.NARROW ->
                        when (density) {
                            TileLayout.Density.LARGE -> if (home) Layout(3, 2) else Layout(4, 2)
                            TileLayout.Density.MEDIUM -> if (home) Layout(4, 2) else Layout(5, 2)
                            TileLayout.Density.COMPACT -> Layout(6, 3)
                        }
                    Profile.WIDE ->
                        when (density) {
                            TileLayout.Density.LARGE -> if (home) Layout(4, 2) else Layout(5, 2)
                            TileLayout.Density.MEDIUM -> if (home) Layout(5, 2) else Layout(7, 3)
                            TileLayout.Density.COMPACT -> Layout(9, 4)
                        }
                    Profile.DOCKED ->
                        when (density) {
                            TileLayout.Density.LARGE -> if (home) Layout(6, 2) else Layout(6, 3)
                            TileLayout.Density.MEDIUM -> if (home) Layout(7, 3) else Layout(8, 4)
                            TileLayout.Density.COMPACT -> Layout(10, 5)
                        }
                }
        }
    }

    private fun replay(pins: Int, games: Int, actions: List<Action>) {
        val browser = Browser()
        val home = Tab(browser, Shelf.HOME, pins)
        val folder = Tab(browser, FOLDER, games)
        var tab = home
        browser.open(tab.id)
        var profile = Profile.NARROW
        var density = TileLayout.Density.MEDIUM
        var layout = Layout.of(true, profile, density)
        browser.resize(profile.wide, density, profile.docked)
        check(browser, tab, layout)
        for (step in actions.indices) {
            val action = actions[step]
            val size = tab.saved.size
            val capacity = layout.capacity()
            val offset = tab.cursor % capacity
            val first = tab.cursor - offset
            val last = minOf(first + capacity, size) - 1
            when (action) {
                Action.LEFT,
                Action.RIGHT -> {
                    val delta = (if (action == Action.LEFT) -1 else 1)
                    browser.move(delta)
                    tab.cursor = layout.horizontal(tab, delta)
                }
                Action.UP,
                Action.DOWN -> {
                    val direction = (if (action == Action.UP) -1 else 1)
                    val stride = direction * layout.columns
                    val predicted = browser.predicted(stride)
                    browser.move(stride)
                    tab.cursor = layout.vertical(tab, direction)
                    equal("vertical preview", predicted, browser.selected())
                }
                Action.PREVIOUS,
                Action.NEXT -> {
                    val next = action == Action.NEXT
                    browser.page((if (next) 1 else -1))
                    if (size > 0) {
                        var target = first + ((if (next) capacity else -capacity))
                        if (target < 0) {
                            target = size - 1 - (size - 1) % capacity
                        }
                        if (target >= size) {
                            target = 0
                        }
                        tab.cursor = minOf(target + offset, size - 1)
                    }
                }
                Action.FIRST_ON_PAGE,
                Action.LAST_ON_PAGE -> {
                    val target = (if (action == Action.FIRST_ON_PAGE) first else last)
                    browser.go(target)
                    if (size > 0) {
                        tab.cursor = target
                    }
                }
                Action.BEGIN -> {
                    browser.beginMove()
                    if (size > 0 && tab.origin < 0) {
                        tab.origin = tab.cursor
                    }
                }
                Action.SAVE,
                Action.CANCEL -> {
                    browser.finishMove(action == Action.SAVE)
                    tab.finish(action == Action.SAVE)
                }
                Action.SWAP_SCREEN -> profile = profile.next()
                Action.CYCLE_DENSITY -> density = density.next()
                Action.OPEN_OTHER,
                Action.REOPEN_MISSING,
                Action.REOPEN_FOCUS_LAST -> {
                    tab.finish(false)
                    if (action == Action.OPEN_OTHER) {
                        tab = (if (tab === home) folder else home)
                    }
                    browser.open(tab.id)
                    // Home refocuses by key after a rescan. The old tile may have vanished.
                    if (action == Action.REOPEN_FOCUS_LAST) {
                        if (size > 0) {
                            tab.cursor = size - 1
                        }
                        browser.focus((if (size == 0) "missing" else tab.saved[tab.cursor].key))
                    } else if (action == Action.REOPEN_MISSING) {
                        browser.focus("missing")
                    }
                }
            }
            layout = Layout.of(tab === home, profile, density)
            browser.resize(profile.wide, density, profile.docked)
            try {
                check(browser, tab, layout)
                home.checkSaved(browser)
                folder.checkSaved(browser)
            } catch (e: AssertionError) {
                throw AssertionError(
                    "step " + step + " " + action + " in " + tab.id + ": " + e.message,
                    e,
                )
            }
        }
    }

    private fun check(browser: Browser, tab: Tab, layout: Layout) {
        val expected = tab.preview()
        var pages = 1
        var start = 0
        for (i in layout.capacity() until expected.size step layout.capacity()) {
            pages++
            if (i <= tab.cursor) {
                start = i
            }
        }
        val end = minOf(expected.size, start + layout.capacity())
        equal("columns", layout.columns, browser.columns)
        equal("rows", layout.rows, browser.rows)
        equal("capacity", layout.capacity(), browser.capacity())
        equal("pages", pages, browser.pages())
        equal("start", start, browser.start())
        equal(
            "bottom row",
            end == 0 || tab.cursor / layout.columns == (end - 1) / layout.columns,
            browser.bottomRow(),
        )
        equal("tab", tab.id, browser.tab)
        equal("moving", tab.origin >= 0, browser.moving())
        equal("cursor", tab.cursor, browser.cursor)
        // A committed move can replace the folder's artwork snapshot. Its key stays stable.
        equal("visible size", expected.size, browser.items.size)
        for (i in expected.indices) {
            val item = browser.items[i]
            equal("tile key", expected[i].key, item.key)
            equal("current snapshot", browser.index[item.key], item)
        }
        val selected = (if (expected.isEmpty()) null else browser.items[tab.cursor])
        equal("selected", selected, browser.selected())
        equal("highlighted", selected, browser.highlighted())
    }

    private fun equal(label: String, expected: Any?, actual: Any?) {
        if (!Objects.equals(expected, actual)) {
            throw AssertionError(label + ": expected " + expected + ", found " + actual)
        }
    }
}
