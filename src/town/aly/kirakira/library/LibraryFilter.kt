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
    private val GENRE_SPLIT = Regex("[,/;]+")
    private val NUMBER_PATTERN = Regex("\\d+")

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
            ): SearchIndex {
                val all = ArrayList<IndexedEntry>(library.games.size + library.apps.size + 8)
                for (game in library.games) {
                    all.add(
                        IndexedEntry(
                            entry = game,
                            foldedTitle = Browser.foldSearch(game.title),
                            foldedGenres = genreTokens(game.field("genre")).mapTo(HashSet()) { Browser.foldSearch(it) },
                            multiplayer = isMultiplayer(game.field("players")),
                            isCustomFolder = false,
                        )
                    )
                }
                for (app in library.apps) {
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
                for (id in shelf.names.keys) {
                    if (!shelf.custom(id)) continue
                    val folder = index[id] ?: continue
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
        val raw = playersField.trim()
        if (raw.isEmpty()) return false
        var maxPlayers = 0
        for (match in NUMBER_PATTERN.findAll(raw)) {
            val value = match.value.toIntOrNull() ?: continue
            if (value > maxPlayers) maxPlayers = value
        }
        return maxPlayers >= 2
    }

    fun genreTokens(genreField: String): List<String> {
        val raw = genreField.trim()
        if (raw.isEmpty()) return emptyList()
        return GENRE_SPLIT.split(raw)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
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

    fun filter(
        library: Library,
        shelf: Shelf,
        index: Map<String, Entry>,
        filter: SearchFilter,
        hasAchievements: (Entry) -> Boolean = { false },
    ): List<Entry> = SearchIndex.build(library, shelf, index).filter(filter, hasAchievements)
}
