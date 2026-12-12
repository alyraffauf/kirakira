package town.aly.kirakira

import java.util.*
import kotlin.math.abs

/** Home and each folder have independent positions. A move is a preview until confirmed. */
class Browser {
    val positions = hashMapOf<String, Int>()
    val index = linkedMapOf<String, Entry>()
    val items = mutableListOf<Entry>()
    val tray = mutableListOf<Entry>()
    var quick = -1
    private val gamesBySystem = IdentityHashMap<Platform, MutableList<Entry>>()
    private var gamesIndexed = false

    fun inTray(): Boolean = quick >= 0 && quick < tray.size

    fun highlighted(): Entry? = if (inTray()) tray[quick] else selected()

    fun refreshTray() {
        tray.clear()
        tray.addAll(shelf.resolve(Shelf.TRAY, index))
        quick = minOf(quick, tray.size - 1)
    }

    fun bottomRow(): Boolean =
        (cursor / columns + 1) * columns >= minOf(items.size, start() + capacity())

    lateinit var library: Library

    fun loaded() = ::library.isInitialized

    var shelf: Shelf = Shelf()
    var tab: String = Shelf.HOME
    var query = ""
    var cursor = 0
    var columns = 5
    var rows = 2
    private var origin = -1

    fun resize(wide: Boolean, dense: Boolean) {
        if (dense) {
            columns = if (wide) 9 else 6
            rows = if (wide) 4 else 3
        } else {
            columns = if (overview()) (if (wide) 5 else 4) else if (wide) 7 else 5
            rows = if (wide && !overview()) 3 else 2
        }
    }

    fun capacity(): Int = columns * rows

    fun start(): Int = cursor / capacity() * capacity()

    fun pages(): Int = maxOf(1, (items.size + capacity() - 1) / capacity())

    fun selected(): Entry? = if (items.isEmpty()) null else items[cursor]

    fun overview(): Boolean = tab == Shelf.HOME

    fun moving(): Boolean = origin >= 0

    fun sortable(): Boolean = overview() || shelf.custom(tab)

    fun isFolder(): Boolean = index[tab]?.folder() == true

    fun title(): String {
        return when (tab) {
            Shelf.HOME -> "Library"
            "apps" -> "Apps"
            "all" -> "All games"
            "recent" -> "Recently played"
            "favorite" -> "Favorites"
            "search" -> "“" + query + "”"
            else -> (if (isFolder()) index.getValue(tab).title else "Games")
        }
    }

    fun rebuild() {
        index.clear()
        gamesBySystem.clear()
        gamesIndexed = true
        for (game in library.games) {
            index.put(game.key, game)
            game.system?.let { platform ->
                gamesBySystem.getOrPut(platform) { ArrayList() }.add(game)
            }
        }
        for (app in library.apps) {
            index.put(app.key, app)
        }
        shelf.includeSystems(library.systems)
        for (system in library.systems) {
            val folder =
                Entry(
                    system.key,
                    shelf.names.getOrDefault(system.key, system.title),
                    system.system,
                    null,
                )
            index.put(folder.key, folder)
        }
        for (id in shelf.names.keys) {
            if (shelf.custom(id)) {
                index.put(id, Entry(id, shelf.names.getValue(id), null, null))
            }
        }
        shelf.initializeTray(library.apps)
        refreshTray()
        for (folder in folders()) {
            updateFolder(folder, contents(folder.key))
        }
    }

    private fun updateFolder(folder: Entry, contents: List<Entry>) {
        folder.count = contents.size
        FolderArt.select(
            folder,
            contents,
            index[shelf.covers[folder.key]],
            index[shelf.banners[folder.key]],
        )
    }

    fun folders(): MutableList<Entry> {
        val result = shelf.resolve(Shelf.HOME, index)
        result.removeIf { e -> !e.folder() }
        return result
    }

    fun contents(folder: String): MutableList<Entry> {
        val result = shelf.resolve(folder, index)
        val entry = index[folder]
        val platform = entry?.system
        if (platform != null) {
            val seen = if (result.isEmpty()) null else HashSet(result)
            val candidates =
                if (gamesIndexed) gamesBySystem[platform].orEmpty() else library.games
            for (e in candidates) {
                if (e.system === platform && (seen == null || seen.add(e))) {
                    result.add(e)
                }
            }
        }
        return result
    }

    fun open(target: String) {
        quick = -1
        if (moving()) {
            finishMove(false)
        }
        positions.put(tab, cursor)
        tab = target
        items.clear()
        when (target) {
            Shelf.HOME -> items.addAll(shelf.resolve(Shelf.HOME, index))
            "apps" -> items.addAll(library.apps)
            "all" -> items.addAll(library.games)
            "favorite" -> {
                library.games.filterTo(items) { it.favorite }
                library.apps.filterTo(items) { it.favorite }
            }
            "recent" -> {
                library.games.filterTo(items) { it.lastPlayed > 0 }
                items.sortByDescending { it.lastPlayed }
            }
            "search" -> {
                val term = query.lowercase(Locale.ROOT)
                for (e in library.games) {
                    if (e.title.lowercase(Locale.ROOT).contains(term)) {
                        items.add(e)
                    }
                }
            }
            else -> {
                if (isFolder()) {
                    items.addAll(contents(target))
                } else {
                    open(Shelf.HOME)
                    return
                }
            }
        }
        if (tab == "all" || tab == "favorite" || tab == "search") {
            items.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        }
        cursor = maxOf(0, minOf(items.size - 1, positions.getOrDefault(tab, 0)))
    }

    // A tray shortcut can change the collection underneath it. Keep both focus positions.
    fun refreshCollection(name: String) {
        if (tab != name) return
        val shortcut = quick
        val old = selected()
        open(name)
        if (old != null) {
            focus(old.key)
        }
        quick = shortcut
    }

    fun search(text: String) {
        query = text.trim { Character.isWhitespace(it) }
        open(if (query.isEmpty()) "all" else "search")
        cursor = 0
    }

    fun focus(key: String) {
        for (i in 0 until items.size) {
            if (items[i].key == key) {
                cursor = i
                break
            }
        }
    }

    fun beginMove() {
        if (sortable() && selected() != null && !moving()) {
            origin = cursor
        }
    }

    fun finishMove(save: Boolean) {
        if (!moving()) return
        if (save) {
            shelf.reorder(tab, items)
            if (shelf.custom(tab)) {
                // Artwork caches use Entry identity. Leave the previous snapshot intact.
                val folder = Entry(tab, shelf.names.getValue(tab), null, null)
                updateFolder(folder, items)
                index.put(tab, folder)
                refreshTray()
            }
        } else {
            go(origin)
        }
        origin = -1
    }

    fun go(destination: Int) {
        if (destination < 0 || destination >= items.size || destination == cursor) return
        if (moving()) {
            items.add(destination, items.removeAt(cursor))
        }
        cursor = destination
    }

    fun page(delta: Int) {
        if (pages() <= 1) return
        val page = Math.floorMod(cursor / capacity() + delta, pages())
        go(minOf(items.size - 1, page * capacity() + cursor % capacity()))
    }

    // Only built-in systems participate in the Home-order carousel. Crossing a page
    // while arranging a personal folder must never move a pin out of that folder.
    private fun adjacentSystem(step: Int): String {
        val current = index[tab]
        if (moving() || current == null || current.system == null) return tab
        val home = shelf.order(Shelf.HOME)
        val start = home.indexOf(tab)
        if (start < 0) return tab
        for (i in 1 until home.size) {
            val e = index[home[Math.floorMod(start + i * step, home.size)]]
            if (e != null && e.folder() && e.system != null && e.count > 0) return e.key
        }
        return tab
    }

    private data class Target(val tab: String, val index: Int)

    private fun horizontal(step: Int): Target {
        val next = cursor + step
        if (next >= 0 && next < items.size && next / columns == cursor / columns)
            return Target(tab, next)
        var page = cursor / capacity() + step
        val row = cursor % capacity() / columns
        var folder = tab
        var count = items.size
        if (page < 0 || page >= pages()) {
            folder = adjacentSystem(step)
            if (tab != folder) {
                count = index.getValue(folder).count
            }
            page = if (step > 0) 0 else (count - 1) / capacity()
        }
        val first = page * capacity()
        val last = minOf(count, first + capacity()) - 1
        val line = minOf(row, (last - first) / columns)
        val left = first + line * columns
        return Target(folder, if (step > 0) left else minOf(left + columns - 1, last))
    }

    fun predicted(stride: Int): Entry? {
        if (items.isEmpty()) return null
        if (abs(stride) != 1) return items[Math.floorMod(cursor + stride, items.size)]
        val target = horizontal(stride)
        val entries = if (target.tab == tab) items else contents(target.tab)
        return entries[target.index]
    }

    fun move(delta: Int) {
        if (items.isEmpty()) return
        if (abs(delta) == 1) {
            val target = horizontal(delta)
            if (tab != target.tab) {
                open(target.tab)
            }
            go(target.index)
        } else if (overview() && abs(delta) == columns) {
            val startRow = cursor / columns * columns
            val dest = startRow + delta
            if (dest < 0 || dest >= items.size) return
            val fromSize = minOf(items.size - startRow, columns)
            val toSize = minOf(items.size - dest, columns)
            val target = cursor - startRow + Math.round((toSize - fromSize) / 2f)
            go(dest + minOf(toSize - 1, maxOf(0, target)))
        } else {
            go(minOf(items.size - 1, maxOf(0, cursor + delta)))
        }
    }
}
