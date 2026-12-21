package town.aly.kirakira

import java.text.Normalizer
import java.util.*
import kotlin.math.abs

/** Home and each folder have independent positions. A move is a preview until confirmed. */
class Browser {
    enum class SortOrder(val label: String) {
        TITLE("Title"),
        RECENT("Recent"),
        PLAYTIME("Most played"),
    }

    // ES-DE identifiers cannot contain a colon. Keep raw system keys distinct from UI routes.
    companion object {
        const val APPS = ":apps"
        const val ALL = ":all"
        const val RECENT = ":recent"
        const val FAVORITES = ":favorites"
        const val SEARCH = ":search"

        private val COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")

        private val TITLE_COMPARATOR: Comparator<Entry> =
            compareBy<Entry, String>(String.CASE_INSENSITIVE_ORDER) { sortKey(it) }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        private val RECENT_COMPARATOR: Comparator<Entry> =
            compareByDescending<Entry> { it.lastPlayed }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { sortKey(it) }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        private val PLAYTIME_COMPARATOR: Comparator<Entry> =
            compareByDescending<Entry> { it.playtime }
                .thenByDescending { it.playCount }
                .thenByDescending { it.lastPlayed }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { sortKey(it) }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }

        internal fun foldSearch(text: String): String {
            var needsLower = false
            for (i in text.indices) {
                val c = text[i]
                if (c.code >= 0x80) {
                    return COMBINING_MARKS.replace(
                        Normalizer.normalize(text, Normalizer.Form.NFD),
                        "",
                    ).lowercase(Locale.ROOT)
                }
                if (c in 'A'..'Z') needsLower = true
            }
            if (!needsLower) return text
            val chars = CharArray(text.length)
            for (i in text.indices) {
                val c = text[i]
                chars[i] = if (c in 'A'..'Z') (c.code + 32).toChar() else c
            }
            return String(chars)
        }

        internal fun sortKey(entry: Entry): String = entry.field("sortname").ifEmpty { entry.title }
    }

    private val positions = hashMapOf<String, Int>()
    val index = linkedMapOf<String, Entry>()
    val items = mutableListOf<Entry>()
    val tray = mutableListOf<Entry>()
    var quick = -1
    private val gamesBySystem = IdentityHashMap<Platform, MutableList<Entry>>()
    internal var itemsVersion: Int = 0
        private set

    fun find(key: String): Entry? = index[key]

    fun positionFor(key: String) = positions.getOrDefault(key, 0)

    fun empty() = items.isEmpty()

    internal enum class EmptyLibrary(val label: String, val hint: String? = null) {
        SCANNING("Scanning library…"),
        ACCESS("Allow file access", "KiraKira needs file access to find your games."),
        CHOOSE("Choose ROM folder", "Select the folder that contains your system folders."),
        RESCAN("Rescan library", "No games found. Add games to your ROM folder and scan again."),
    }

    internal fun emptyLibrary(fileAccess: Boolean, reading: Boolean): EmptyLibrary? =
        when {
            !loaded() || !empty() || inTray() || (!overview() && tab != ALL) -> null
            reading -> EmptyLibrary.SCANNING
            !fileAccess -> EmptyLibrary.ACCESS
            !library.hasRomFolder -> EmptyLibrary.CHOOSE
            else -> EmptyLibrary.RESCAN
        }

    fun itemAt(index: Int) = items[index]

    fun hasShortcuts() = tray.isNotEmpty()

    fun shortcutAt(index: Int) = tray[index]

    fun focusTray(index: Int) {
        quick = index.takeIf { it in tray.indices } ?: -1
    }

    fun shiftTray(delta: Int) {
        if (!inTray()) return
        val next = Math.floorMod(quick + delta, tray.size)
        Collections.swap(tray, quick, next)
        quick = next
        shelf.reorder(Shelf.TRAY, tray)
    }

    fun restore(prefs: android.content.SharedPreferences, search: String = query) {
        query = search
        searchFilter = SearchFilter(query = search.trim { Character.isWhitespace(it) })
        sortOrder = SortOrder.entries.firstOrNull {
            it.name == prefs.getString("sortOrder", SortOrder.TITLE.name)
        } ?: SortOrder.TITLE
        shelf = ShelfStore.read(prefs)
    }

    fun sortBy(order: SortOrder) {
        sortOrder = order
        if (!loaded()) return
        val key = selected()?.key.orEmpty()
        open(tab)
        focus(key)
    }

    fun customOrSearch() = shelf.custom(tab) || tab == SEARCH

    fun pinnedKeys(): List<String> = shelf.order(Shelf.TRAY).toList()

    fun pin(key: String) = shelf.add(Shelf.TRAY, key)

    fun unpin(key: String) = shelf.order(Shelf.TRAY).remove(key)

    fun replacePin(old: String, key: String) {
        val pins = shelf.order(Shelf.TRAY)
        val slot = pins.indexOf(old)
        if (slot >= 0 && key !in pins) pins[slot] = key
    }

    fun chooseFolderArt(key: String?, banner: Boolean = false) = shelf.setArtwork(tab, key, banner)

    fun contains(folder: String, item: Entry) = item.key in shelf.order(folder)

    fun addToFolder(folder: String, item: Entry) = shelf.add(folder, item.key)

    fun deleteFolder(folder: Entry) = shelf.delete(folder.key)

    fun hasSavedTray() = shelf.rows.containsKey(Shelf.TRAY)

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
        private set

    fun loaded() = ::library.isInitialized

    internal fun scanSummary() = if (loaded()) library.scanSummary() else null

    internal fun menuPreview(icon: String): PreviewInfo? {
        val ready = loaded()
        return when (icon) {
            "heart-fill" ->
                PreviewInfo(
                    "Favorites",
                    if (ready) library.menuPreviewRows(icon, sortOrder.label)
                    else listOf("Games" to "0", "Apps" to "0"),
                    "Open your starred games and apps",
                )
            "clock-counter-clockwise-bold" ->
                PreviewInfo(
                    "Recent",
                    if (ready) library.menuPreviewRows(icon, sortOrder.label)
                    else listOf("Played titles" to "0", "Last played" to "None yet"),
                    "Jump back into recently played games",
                )
            "game-controller-fill" ->
                PreviewInfo(
                    "All games",
                    if (ready) library.menuPreviewRows(icon, sortOrder.label)
                    else listOf("Total games" to "0", "Systems" to "0", "Game order" to sortOrder.label),
                    "Browse every game across all systems",
                )
            "magnifying-glass-bold" ->
                PreviewInfo(
                    "Search and filter",
                    listOf(
                        "Query" to searchFilter.query.ifEmpty { "All titles" },
                        "Filters" to if (searchFilter.isActive) "Active" else "None",
                    ),
                    "Filter by title, system, genre, multiplayer, or achievements",
                )
            "squares-four-fill" ->
                PreviewInfo(
                    "Apps",
                    if (ready) library.menuPreviewRows(icon, sortOrder.label)
                    else listOf("Installed apps" to "0"),
                    "Browse and pin Android apps and emulators",
                )
            "timer-duotone" ->
                PreviewInfo(
                    "Activity log",
                    if (ready) library.menuPreviewRows(icon, sortOrder.label)
                    else listOf("Tracked games" to "0", "Sessions" to "0", "Total time" to "0m"),
                    "Review your play history and most-played games",
                )
            "folder-simple-plus" -> {
                var customCount = 0
                if (ready) {
                    for (folder in folders()) {
                        if (shelf.custom(folder.key)) customCount++
                    }
                }
                PreviewInfo(
                    "New folder",
                    listOf("Custom folders" to customCount.toString()),
                    "Create a personal collection on Home",
                )
            }
            else -> null
        }
    }

    var shelf: Shelf = Shelf()
    var tab: String = Shelf.HOME
    var query = ""
        private set
    internal var searchFilter: SearchFilter = SearchFilter()
        private set
    private var achievementMatcher: (Entry) -> Boolean = { false }
    var cursor = 0
    var sortOrder: SortOrder = SortOrder.TITLE
    internal var layout =
        TileLayout.forPanel(wide = false, density = TileLayout.Density.MEDIUM, overview = false)
        private set
    val columns
        get() = layout.columns
    val rows
        get() = layout.rows
    private var origin = -1

    internal fun resize(wide: Boolean, density: TileLayout.Density, docked: Boolean = false) {
        layout = TileLayout.forPanel(wide, density, overview(), docked)
    }

    internal fun resize(panel: PanelLayout, density: TileLayout.Density) {
        layout = TileLayout.forPanel(panel, density, overview())
    }

    fun resize(wide: Boolean, dense: Boolean) {
        resize(
            wide,
            if (dense) TileLayout.Density.COMPACT else TileLayout.Density.MEDIUM,
            docked = false,
        )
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
            APPS -> "Apps"
            ALL -> "All games"
            RECENT -> "Recently played"
            FAVORITES -> "Favorites"
            SEARCH ->
                if (searchFilter.activeChipCount > 0) {
                    searchFilter.summaryTitle { folder -> index[folder]?.title ?: folder }
                } else {
                    "“" + query + "”"
                }
            else -> (if (isFolder()) index.getValue(tab).title else "Games")
        }
    }

    /** Returns whether legacy pin migration needs to be saved. */
    fun rebuild(library: Library = this.library): Boolean {
        this.library = library
        itemsVersion++
        index.clear()
        gamesBySystem.clear()
        for (game in library.games) {
            index.put(game.key, game)
            game.system?.let { platform ->
                gamesBySystem.getOrPut(platform) { ArrayList() }.add(game)
            }
        }
        val migrated = shelf.migrateAppKeys(library.apps, index.keys)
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
                )
            index.put(folder.key, folder)
        }
        for (id in shelf.names.keys) {
            if (shelf.custom(id)) {
                index.put(id, Entry(id, shelf.names.getValue(id)))
            }
        }
        shelf.initializeTray(library.apps)
        refreshTray()
        for (folder in folders()) {
            updateFolder(folder, contents(folder.key))
        }
        return migrated
    }

    /** Replace all launcher activities of each changed package, including removed components. */
    internal fun replaceApps(packages: Set<String>, replacements: List<Entry>): Boolean {
        val shortcut = tray.getOrNull(quick)?.key
        val affected = hashSetOf<String>()
        val apps = ArrayList<Entry>()
        for (entry in library.apps) {
            if (entry.app?.packageName in packages) {
                affected.add(entry.key)
                index.remove(entry.key)
            } else {
                apps.add(entry)
            }
        }
        if (affected.isEmpty() && replacements.isEmpty()) return false
        val migrated = shelf.migrateAppKeys(replacements, index.keys)
        for (app in replacements) {
            affected.add(app.key)
            index[app.key] = app
            apps.add(app)
        }
        apps.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        library.apps = apps
        itemsVersion++
        var refreshTab = tab == APPS || tab == FAVORITES || tab == SEARCH || overview()
        for ((key, pins) in shelf.rows) {
            if (key == Shelf.HOME || key == Shelf.TRAY || pins.none { it in affected }) continue
            val old = index[key] ?: continue
            if (!old.folder()) continue
            val fresh = Entry(key, old.title, old.system)
            updateFolder(fresh, contents(key))
            index[key] = fresh
            if (key == tab) refreshTab = true
        }
        refreshTray()
        if (refreshTab) refreshCollection(tab)
        if (shortcut != null) quick = tray.indexOfFirst { it.key == shortcut }
        return migrated
    }

    private fun updateFolder(folder: Entry, contents: List<Entry>) {
        FolderArt.select(
            folder,
            contents,
            index[shelf.covers[folder.key]],
            index[shelf.banners[folder.key]],
        )
    }

    /**
     * Rebuild folder Entries containing [item] whose resolved art changed so artwork caches
     * reflect updated recents/favorites without evicting unchanged folder snapshots.
     */
    fun refreshFoldersFor(item: Entry, force: Boolean = false): List<Entry> {
        if (!loaded()) return emptyList()
        val refreshed = ArrayList<Entry>()
        for (existing in folders()) {
            val sys = existing.system
            if (sys != null && item.system !== sys && item.key !in shelf.order(existing.key)) {
                continue
            }
            val entries = contents(existing.key)
            if (entries.none { it === item || it.key == item.key }) continue
            val fresh = Entry(existing.key, existing.title, existing.system)
            updateFolder(fresh, entries)
            if (
                !force &&
                    fresh.count == existing.count &&
                    fresh.cover == existing.cover &&
                    fresh.hero == existing.hero &&
                    fresh.ambient == existing.ambient &&
                    fresh.previews == existing.previews &&
                    fresh.previewFallbacks == existing.previewFallbacks
            ) {
                continue
            }
            index.put(fresh.key, fresh)
            refreshed.add(existing)
            refreshed.add(fresh)
        }
        if (refreshed.isEmpty()) return emptyList()
        refreshTray()
        if (overview() || tab == SEARCH) {
            // Refresh snapshots in place. A move preview can differ from the saved order.
            items.replaceAll { index[it.key] ?: it }
            cursor = cursor.coerceIn(0, maxOf(0, items.size - 1))
            itemsVersion++
        }
        return refreshed
    }

    fun folders(): MutableList<Entry> {
        val result = shelf.resolve(Shelf.HOME, index)
        result.removeIf { e -> !e.folder() }
        return result
    }

    private fun itemComparator(): Comparator<Entry> =
        when (sortOrder) {
            SortOrder.TITLE -> TITLE_COMPARATOR
            SortOrder.RECENT -> RECENT_COMPARATOR
            SortOrder.PLAYTIME -> PLAYTIME_COMPARATOR
        }

    fun contents(folder: String): List<Entry> {
        val pins = shelf.resolve(folder, index)
        val platform = index[folder]?.system ?: return pins
        val raw = gamesBySystem[platform].orEmpty()
        val games =
            if (sortOrder != SortOrder.TITLE) raw.sortedWith(itemComparator())
            else raw
        if (pins.isEmpty()) return games
        val pinned = pins.toHashSet()
        games.filterTo(pins) { it !in pinned }
        return pins
    }

    fun open(target: String) {
        quick = -1
        if (moving()) {
            finishMove(false)
        }
        positions.put(tab, cursor)
        tab = target
        items.clear()
        itemsVersion++
        when (target) {
            Shelf.HOME -> items.addAll(shelf.resolve(Shelf.HOME, index))
            APPS -> items.addAll(library.apps)
            ALL -> items.addAll(library.games)
            FAVORITES -> {
                library.games.filterTo(items) { it.favorite }
                library.apps.filterTo(items) { it.favorite }
            }
            RECENT -> {
                library.games.filterTo(items) { it.lastPlayed > 0 }
                items.sortByDescending { it.lastPlayed }
            }
            SEARCH -> {
                items.addAll(
                    LibraryFilter.filter(library, shelf, index, searchFilter, achievementMatcher)
                )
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
        if (tab == ALL || tab == FAVORITES || tab == SEARCH) {
            items.sortWith(itemComparator())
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
        val cleaned = text.trim { Character.isWhitespace(it) }
        applySearch(SearchFilter(query = cleaned))
    }

    internal fun applySearch(
        filter: SearchFilter,
        hasAchievements: (Entry) -> Boolean = achievementMatcher,
    ) {
        val cleaned = filter.copy(query = filter.trimmedQuery)
        searchFilter = cleaned
        query = cleaned.query
        achievementMatcher = hasAchievements
        open(if (!cleaned.isActive) ALL else SEARCH)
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
                val folder = Entry(tab, shelf.names.getValue(tab))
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
            itemsVersion++
        }
        cursor = destination
    }

    fun page(delta: Int) {
        if (pages() <= 1) return
        val page = Math.floorMod((cursor / capacity()).toLong() + delta.toLong(), pages().toLong()).toInt()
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

    private fun destination(delta: Int): Target {
        if (abs(delta) == 1) return horizontal(delta)
        if (!overview() || abs(delta) != columns)
            return Target(tab, (cursor + delta).coerceIn(items.indices))

        val line = cursor / columns + delta / columns
        if (line * columns !in items.indices) return Target(tab, cursor)
        return Target(tab, layout.nearest(cursor, line, items.size))
    }

    fun predicted(stride: Int): Entry? {
        if (items.isEmpty() || moving()) return selected()
        val target = destination(stride)
        val entries = if (target.tab == tab) items else contents(target.tab)
        return entries[target.index]
    }

    fun move(delta: Int) {
        if (items.isEmpty()) return
        val target = destination(delta)
        if (tab != target.tab) open(target.tab)
        go(target.index)
    }
}
