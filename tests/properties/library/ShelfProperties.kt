package town.aly.kirakira

import java.io.File
import java.util.*
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

/** A tray with removable media. Hidden pins still occupy slots, even across a restart. */
object ShelfProperties {
    private enum class Op {
        PIN,
        UNPIN,
        TOGGLE_MEDIA,
        SWAP,
        EMPTY,
        RESTART,
        RESTORE_BACKUP,
        DELETE_FOLDER,
    }

    private data class Step(val op: Op, val value: Int)

    fun run(seed: Long, cases: Int) {
        // Weight insertion enough to keep duplicates and the full-tray branch reachable.
        val op =
            arbitrary()
                .pick(
                    listOf(
                        Op.PIN,
                        Op.PIN,
                        Op.PIN,
                        Op.UNPIN,
                        Op.SWAP,
                        Op.TOGGLE_MEDIA,
                        Op.TOGGLE_MEDIA,
                        Op.RESTART,
                        Op.RESTORE_BACKUP,
                        Op.DELETE_FOLDER,
                        Op.EMPTY,
                    )
                )
        val command = op.zip(integers().between(0, 10), ::Step)
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(integers().between(0, 8), lists().of(command).ofSizeBetween(1, 64))
            .checkAssert({ count, trace ->
                val tray = Tray(count)
                for (step in trace) {
                    tray.apply(step)
                }
                tray.restart()
                tray.verify()
            })
    }

    private class Tray {
        val browser = Browser()

        val catalog = ArrayList<Entry>()

        // Reference model keeps the complete physical order, including missing games.
        val pins = ArrayList<Entry>()

        val folder: Entry

        val title = "夏・A \"test\" 🕹️"

        var deleted: Boolean = false

        constructor(count: Int) {
            for (i in 0 until 10) {
                catalog.add(Entry(Fixtures.ADVANCE, File("game " + i + ".gba"), emptyMap()))
            }
            val id = browser.shelf.create(title)
            folder = Entry(id, title)
            browser.shelf.add(id, catalog[0].key)
            browser.shelf.covers.put(id, catalog[0].key)
            browser.shelf.banners.put(id, catalog[0].key)
            catalog.add(folder)
            for (e in catalog) {
                browser.index.put(e.key, e)
            }
            browser.shelf.initializeTray(emptyList())
            for (i in 0 until count) {
                apply(Step(Op.PIN, i))
            }
        }

        fun apply(step: Step) {
            val target = catalog[step.value]
            val shelf = browser.shelf
            when (step.op) {
                ShelfProperties.Op.PIN -> {
                    if (browser.index.containsKey(target.key)) {
                        val accepted = pins.size < 8 && !pins.contains(target)
                        if (shelf.add(Shelf.TRAY, target.key) != accepted) {
                            throw AssertionError("pin result")
                        }
                        if (accepted) {
                            pins.add(target)
                        }
                    }
                }
                ShelfProperties.Op.UNPIN -> {
                    if (pins.remove(target) != shelf.order(Shelf.TRAY).remove(target.key)) {
                        throw AssertionError("unpin result")
                    }
                }
                ShelfProperties.Op.TOGGLE_MEDIA -> {
                    if (target !== folder && browser.index.remove(target.key) == null) {
                        browser.index.put(target.key, target)
                    }
                }
                ShelfProperties.Op.SWAP -> {
                    val visible = visible()
                    if (visible.size > 1) {
                        val from = step.value % visible.size
                        val to = (from + 1) % visible.size
                        Collections.swap(
                            pins,
                            pins.indexOf(visible[from]),
                            pins.indexOf(visible[to]),
                        )
                        Collections.swap(browser.tray, from, to)
                        shelf.reorder(Shelf.TRAY, browser.tray)
                    }
                }
                ShelfProperties.Op.DELETE_FOLDER -> {
                    shelf.delete(folder.key)
                    browser.index.remove(folder.key)
                    pins.remove(folder)
                    deleted = true
                }
                ShelfProperties.Op.EMPTY -> {
                    pins.clear()
                    shelf.order(Shelf.TRAY).clear()
                }
                ShelfProperties.Op.RESTART -> restart()
                ShelfProperties.Op.RESTORE_BACKUP -> {
                    val source = Preferences.create()
                    ShelfStore.save(source, shelf)
                    val target = Preferences.create()
                    LauncherBackup.decode(LauncherBackup.encode(source.all)).restore(target)
                    browser.shelf = ShelfStore.read(target)
                }
            }
            verify()
        }

        fun restart() {
            val prefs = Preferences.create()
            ShelfStore.save(prefs, browser.shelf)
            browser.shelf = ShelfStore.read(prefs)
            browser.shelf.initializeTray(
                listOf(Entry.app("com.android.chrome", "com.android.chrome.Main", "Chrome"))
            )
        }

        fun visible(): List<Entry> {
            return pins.stream().filter({ e -> browser.index.containsKey(e.key) }).toList()
        }

        fun verify() {
            browser.refreshTray()
            val shelf = browser.shelf
            if (!(browser.tray == visible())) {
                throw AssertionError("visible tray")
            }
            if (!(shelf.order(Shelf.TRAY) == pins.map { it.key })) {
                throw AssertionError("pin order, including absent media")
            }
            val id = folder.key
            if (deleted) {
                if (
                    shelf.names.containsKey(id) ||
                        shelf.rows.containsKey(id) ||
                        shelf.order(Shelf.HOME).contains(id) ||
                        shelf.covers.containsKey(id) ||
                        shelf.banners.containsKey(id)
                ) {
                    throw AssertionError("deleted folder survived")
                }
            } else {
                val first = catalog[0].key
                if (
                    !(title == shelf.names[id]) ||
                        !(shelf.order(id) == listOf(first)) ||
                        !(shelf.order(Shelf.HOME) == listOf(id)) ||
                        !(first == shelf.covers[id]) ||
                        !(first == shelf.banners[id])
                ) {
                    throw AssertionError("folder metadata")
                }
            }
        }
    }
}
