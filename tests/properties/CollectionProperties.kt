package town.aly.kirakira

import java.io.File
import java.util.*
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

object CollectionProperties {
    private enum class Action {
        FAVORITE,
        PLAY,
        RESCAN,
        TRAY,
        GRID,
        VIEW_FAVORITES,
        VIEW_RECENT,
    }

    private data class Step(val action: Action, val id: Int)

    fun run(seed: Long, cases: Int) {
        val action =
            arbitrary()
                .enumValues(Action::class.java)
                .mix(arbitrary().pick(Action.FAVORITE, Action.PLAY))
        val step = action.zip(integers().between(0, 7), ::Step)
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(lists().of(step).ofSizeBetween(1, 55))
            .checkAssert(CollectionProperties::replay)
    }

    // The last two entries stand in for Android app rows. Their ComponentNames are
    // only available on-device. This model checks collection membership by key.
    private fun scan(prefs: android.content.SharedPreferences): Library {
        val l = Library()
        for (i in 0 until 8) {
            val title = "Title " + (7 - i)
            var item: Entry
            if (i < 6) {
                item =
                    Entry(
                        Fixtures.ADVANCE,
                        File(title + ".gba"),
                        mapOf("favorite" to (i == 2).toString()),
                    )
                l.games.add(item)
            } else {
                item = Entry("app." + i + "/Main", title, null, null)
                l.apps.add(item)
            }
            Library.readPreferences(item, prefs)
        }
        return l
    }

    private fun replay(steps: List<Step>) {
        val prefs = Preferences.create()
        val b = Browser()
        b.library = scan(prefs)
        val catalog = ArrayList<Entry>(b.library.games)
        catalog.addAll(b.library.apps)
        val keys = catalog.map { it.key }
        for (key in keys) {
            b.shelf.add(Shelf.TRAY, key)
        }
        b.rebuild()
        b.open("favorite")
        val hearts: MutableSet<Int> = TreeSet(Comparator.reverseOrder())
        hearts.add(2)
        val recents = ArrayList<Int>()
        var clock = 0L
        for (step in steps) {
            val i = step.id
            val e = b.index.getValue(keys[i])
            val grid = b.selected()
            val tray = b.quick
            var edit = false
            when (step.action) {
                Action.FAVORITE -> {
                    if (!hearts.add(i)) {
                        hearts.remove(i)
                    }
                    e.favorite = !e.favorite
                    prefs.edit().putBoolean("star/" + e.key, e.favorite).apply()
                    b.refreshCollection("favorite")
                    edit = true
                }
                Action.PLAY -> {
                    val played = i % 6
                    recents.remove(played)
                    recents.add(0, played)
                    val game = b.index.getValue(keys[played])
                    game.lastPlayed = ++clock
                    prefs.edit().putLong("play/" + game.key, clock).apply()
                    b.refreshCollection("recent")
                    edit = true
                }
                Action.RESCAN -> {
                    b.library = scan(prefs)
                    b.rebuild()
                    b.open(b.tab)
                    if (grid != null) {
                        b.focus(grid.key)
                    }
                }
                Action.TRAY -> b.quick = i
                Action.GRID -> {
                    b.quick = -1
                    if (!b.items.isEmpty()) {
                        b.go(i % b.items.size)
                    }
                }
                Action.VIEW_FAVORITES -> b.open("favorite")
                Action.VIEW_RECENT -> b.open("recent")
            }
            val expected = (if ((b.tab == "recent")) recents else hearts)
            check((expected.stream().map(keys::get).toList() == b.items.map { it.key }))
            check((b.tray.map { it.key } == keys))
            check(b.cursor >= 0 && b.cursor < maxOf(1, b.items.size))
            if (edit) {
                check(b.quick == tray)
                if (grid != null && b.items.contains(grid)) {
                    check(b.selected() === grid)
                }
            }
        }
    }
}
