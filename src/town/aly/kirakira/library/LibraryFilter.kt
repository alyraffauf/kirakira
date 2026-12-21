package town.aly.kirakira

import java.util.Locale

internal data class SearchFilter(
    val query: String = "",
    val system: String? = null,
    val genre: String? = null,
    val favoritesOnly: Boolean = false,
    val unplayedOnly: Boolean = false,
    val multiplayerOnly: Boolean = false,
    val achievementsOnly: Boolean = false,
) {
    val trimmedQuery: String
        get() = query.trim { Character.isWhitespace(it) }

    val hasGameOnlyFilter: Boolean
        get() =
            system != null ||
                genre != null ||
                unplayedOnly ||
                multiplayerOnly ||
                achievementsOnly

    val activeChipCount: Int
        get() =
            (if (system != null) 1 else 0) +
                (if (genre != null) 1 else 0) +
                (if (favoritesOnly) 1 else 0) +
                (if (unplayedOnly) 1 else 0) +
                (if (multiplayerOnly) 1 else 0) +
                (if (achievementsOnly) 1 else 0)

    val isActive: Boolean
        get() = trimmedQuery.isNotEmpty() || activeChipCount > 0

    fun summaryTitle(systemTitle: (String) -> String = { it }): String {
        val parts = ArrayList<String>(4)
        val q = trimmedQuery
        if (q.isNotEmpty()) parts.add("“$q”")
        system?.let { parts.add(systemTitle(it)) }
        genre?.let { parts.add(it) }
        if (favoritesOnly) parts.add("Favorites")
        if (unplayedOnly) parts.add("Unplayed")
        if (multiplayerOnly) parts.add("Multiplayer")
        if (achievementsOnly) parts.add("Achievements")
        return if (parts.isEmpty()) "Search" else parts.joinToString("  ·  ")
    }
}

/** Fast, accent-insensitive search & filter-chip engine for the library. */
internal object LibraryFilter {

    data class IndexedEntry(
        val entry: Entry,
        val foldedTitle: String,
        val foldedGenres: Set<String>,
        val multiplayer: Boolean,
        val isCustomFolder: Boolean,
    )

    class SearchIndex private constructor(val entries: List<IndexedEntry>) {
        fun filter(
            filter: SearchFilter,
            hasAchievements: (Entry) -> Boolean = { false },
        ): List<Entry> {
            val term = Browser.foldSearch(filter.trimmedQuery)
            val targetGenre = filter.genre?.let(Browser::foldSearch)
            val gameOnly = filter.hasGameOnlyFilter
            val out = ArrayList<Entry>()
            for (item in entries) {
                val e = item.entry
                if (gameOnly && e.rom == null) continue
                if (term.isNotEmpty() && !item.foldedTitle.contains(term)) continue
                if (filter.favoritesOnly && !e.favorite) continue
                if (filter.system != null && e.system?.folder != filter.system) continue
                if (targetGenre != null && targetGenre !in item.foldedGenres) continue
                if (filter.unplayedOnly && !isUnplayed(e)) continue
                if (filter.multiplayerOnly && !item.multiplayer) continue
                if (filter.achievementsOnly && !hasAchievements(e)) continue
                out.add(e)
            }
            return out
        }

        companion object {
            fun build(
                library: Library,
                shelf: Shelf,
                index: Map<String, Entry>,
                apps: List<Entry> = library.apps,
                customFolders: List<Entry>? = null,
            ): SearchIndex {
                val all = ArrayList<IndexedEntry>(library.games.size + apps.size + 8)
                for (game in library.games) {
                    val tokens = genreTokens(game.field("genre"))
                    val foldedGenres =
                        when (tokens.size) {
                            0 -> emptySet()
                            1 -> java.util.Collections.singleton(Browser.foldSearch(tokens[0]))
                            else -> tokens.mapTo(HashSet(tokens.size * 2)) { Browser.foldSearch(it) }
                        }
                    all.add(
                        IndexedEntry(
                            entry = game,
                            foldedTitle = Browser.foldSearch(game.title),
                            foldedGenres = foldedGenres,
                            multiplayer = isMultiplayer(game.field("players")),
                            isCustomFolder = false,
                        )
                    )
                }
                for (app in apps) {
                    all.add(
                        IndexedEntry(
                            entry = app,
                            foldedTitle = Browser.foldSearch(app.title),
                            foldedGenres = emptySet(),
                            multiplayer = false,
                            isCustomFolder = false,
                        )
                    )
                }
                val folders =
                    customFolders
                        ?: buildList {
                            for (id in shelf.names.keys) {
                                if (!shelf.custom(id)) continue
                                index[id]?.let(::add)
                            }
                        }
                for (folder in folders) {
                    all.add(
                        IndexedEntry(
                            entry = folder,
                            foldedTitle = Browser.foldSearch(folder.title),
                            foldedGenres = emptySet(),
                            multiplayer = false,
                            isCustomFolder = true,
                        )
                    )
                }
                return SearchIndex(all)
            }
        }
    }

    fun isUnplayed(entry: Entry): Boolean =
        entry.rom != null && entry.lastPlayed == 0L && entry.playCount == 0 && entry.playtime == 0L

    fun isMultiplayer(playersField: String): Boolean {
        if (playersField.isEmpty()) return false
        var current = 0L
        for (i in playersField.indices) {
            val ch = playersField[i]
            if (ch in '0'..'9') {
                current = current * 10L + (ch - '0')
                if (current >= 2L) return true
            } else {
                current = 0L
            }
        }
        return false
    }

    fun genreTokens(genreField: String): List<String> {
        if (genreField.isEmpty()) return emptyList()
        var out: ArrayList<String>? = null
        var seen: HashSet<String>? = null
        var singleToken: String? = null
        var singleKey: String? = null
        var start = 0
        val len = genreField.length
        while (start <= len) {
            var end = start
            while (end < len) {
                val ch = genreField[end]
                if (ch == ',' || ch == '/' || ch == ';') break
                end++
            }
            var trimStart = start
            var trimEnd = end
            while (trimStart < trimEnd && genreField[trimStart].isWhitespace()) trimStart++
            while (trimEnd > trimStart && genreField[trimEnd - 1].isWhitespace()) trimEnd--
            if (trimEnd > trimStart) {
                val token = genreField.substring(trimStart, trimEnd)
                val key = token.lowercase(Locale.ROOT)
                val existingList = out
                val existingSeen = seen
                val firstToken = singleToken
                val firstKey = singleKey
                if (firstToken == null && existingList == null) {
                    singleToken = token
                    singleKey = key
                } else if (existingList == null) {
                    if (key != firstKey && firstToken != null && firstKey != null) {
                        out =
                            ArrayList<String>(4).apply {
                                add(firstToken)
                                add(token)
                            }
                        seen =
                            HashSet<String>(8).apply {
                                add(firstKey)
                                add(key)
                            }
                    }
                } else if (existingSeen != null && existingSeen.add(key)) {
                    existingList.add(token)
                }
            }
            start = end + 1
        }
        return out ?: if (singleToken != null) java.util.Collections.singletonList(singleToken) else emptyList()
    }

    fun extractGenres(games: List<Entry>, limit: Int = 32): List<String> {
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        for (game in games) {
            for (token in genreTokens(game.field("genre"))) {
                val folded = Browser.foldSearch(token)
                val existing = counts[folded]
                if (existing == null) {
                    counts[folded] = token to 1
                } else {
                    counts[folded] = existing.first to (existing.second + 1)
                }
            }
        }
        return counts.values
            .sortedWith(
                compareByDescending<Pair<String, Int>> { it.second }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.first }
            )
            .take(limit)
            .map { it.first }
    }

    fun extractSystems(systems: List<Entry>): List<Pair<String, String>> =
        systems
            .mapNotNull { entry ->
                val folder = entry.system?.folder ?: return@mapNotNull null
                folder to entry.title
            }
            .distinctBy { it.first }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.second })

    fun matches(
        entry: Entry,
        filter: SearchFilter,
        foldedQuery: String = Browser.foldSearch(filter.trimmedQuery),
        hasAchievements: (Entry) -> Boolean = { false },
    ): Boolean {
        if (filter.hasGameOnlyFilter && entry.rom == null) return false
        if (foldedQuery.isNotEmpty() && !Browser.foldSearch(entry.title).contains(foldedQuery)) {
            return false
        }
        if (filter.favoritesOnly && !entry.favorite) return false
        if (filter.system != null && entry.system?.folder != filter.system) return false
        if (filter.genre != null) {
            val wanted = Browser.foldSearch(filter.genre)
            val matchesGenre = genreTokens(entry.field("genre")).any { Browser.foldSearch(it) == wanted }
            if (!matchesGenre) return false
        }
        if (filter.unplayedOnly && !isUnplayed(entry)) return false
        if (filter.multiplayerOnly && !isMultiplayer(entry.field("players"))) return false
        if (filter.achievementsOnly && !hasAchievements(entry)) return false
        return true
    }

    private val cacheLock = Any()
    private var cachedGenresLibrary: java.lang.ref.WeakReference<Library>? = null
    private var cachedGenresGameCount: Int = -1
    private var cachedGenresList: List<String>? = null
    private var cachedIndexLibrary: java.lang.ref.WeakReference<Library>? = null
    private var cachedIndexApps: List<Entry>? = null
    private var cachedIndexCustomFolders: List<Entry>? = null
    private var cachedSearchIndex: SearchIndex? = null

    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedGenresList = null
            cachedSearchIndex = null
        }
    }

    private fun sameCustomFolderEntries(a: List<Entry>?, b: List<Entry>): Boolean {
        if (a == null || a.size != b.size) return false
        for (i in b.indices) {
            if (a[i] !== b[i]) return false
        }
        return true
    }

    fun cachedGenres(library: Library, limit: Int = 32): List<String> {
        synchronized(cacheLock) {
            val cached = cachedGenresList
            if (
                cached != null &&
                    limit == 32 &&
                    cachedGenresLibrary?.get() === library &&
                    cachedGenresGameCount == library.games.size
            ) {
                return cached
            }
        }
        val computed = extractGenres(library.games, limit)
        if (limit == 32) {
            synchronized(cacheLock) {
                cachedGenresLibrary = java.lang.ref.WeakReference(library)
                cachedGenresGameCount = library.games.size
                cachedGenresList = computed
            }
        }
        return computed
    }

    fun cachedSearchIndex(
        library: Library,
        shelf: Shelf,
        index: Map<String, Entry>,
    ): SearchIndex {
        val apps = library.apps
        val customFolders = ArrayList<Entry>()
        for (id in shelf.names.keys) {
            if (!shelf.custom(id)) continue
            val folder = index[id] ?: continue
            customFolders.add(folder)
        }
        synchronized(cacheLock) {
            val cached = cachedSearchIndex
            if (
                cached != null &&
                    cachedIndexLibrary?.get() === library &&
                    cachedIndexApps === apps &&
                    sameCustomFolderEntries(cachedIndexCustomFolders, customFolders)
            ) {
                return cached
            }
        }
        val built = SearchIndex.build(library, shelf, index, apps, customFolders)
        synchronized(cacheLock) {
            cachedIndexLibrary = java.lang.ref.WeakReference(library)
            cachedIndexApps = apps
            cachedIndexCustomFolders = customFolders
            cachedSearchIndex = built
        }
        return built
    }

    fun filter(
        library: Library,
        shelf: Shelf,
        index: Map<String, Entry>,
        filter: SearchFilter,
        hasAchievements: (Entry) -> Boolean = { false },
    ): List<Entry> = cachedSearchIndex(library, shelf, index).filter(filter, hasAchievements)
}
