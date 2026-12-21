package town.aly.kirakira

import android.content.ComponentName
import android.content.SharedPreferences
import java.io.File

class Entry {
    data class App(val packageName: String, val className: String) {
        val component: ComponentName get() = ComponentName(packageName, className)
        val legacyKey: String get() = "$packageName/$className"
    }

    val key: String
    val title: String
    val system: Platform?
    val rom: File?
    internal val rootPlayer: String?
    val app: App?
    private val curatedMetadata: Map<String, String>
    var metadata: Map<String, String>
        private set
    var cover: File? = null
    var hero: File? = null
    private var originalsCaptured = false
    var originalCover: File? = null
        private set
    var originalHero: File? = null
        private set
    var originalAmbient: File? = null
        private set
    var ambient: File? = null
        private set
    var logo: File? = null
        private set
    var manual: File? = null
    var video: File? = null
        private set
    private var mutablePreviews: ArrayList<File>? = null
    val previews: List<File> get() = mutablePreviews ?: emptyList()
    private var mutablePreviewFallbacks: ArrayList<File?>? = null
    val previewFallbacks: List<File?> get() = mutablePreviewFallbacks ?: emptyList()
    val screenshots: MutableList<File> = ArrayList()
    internal var romSize: Long = -1L
    internal var romLastModified: Long = -1L
    var favorite = false
    var hideLogo = false
        private set
    var count = 0
    var lastPlayed = 0L
    var playtime = 0L
        private set
    var playCount = 0
        private set

    fun playableSystem(): Platform? = system?.takeIf { it.hasPlayers() }

    fun systemLabel() = system?.label ?: ""

    fun bannerHint() = system?.defaultBanner ?: ""

    fun isSteamGame() = system?.folder.equals("steam", ignoreCase = true)

    fun countLabel() = "$count " + if (count == 1) "title" else "titles"

    fun folder(): Boolean = app == null && rom == null

    fun hasScreenshots() = screenshots.isNotEmpty()

    fun screenshotSnapshot() = screenshots.toList()

    fun loadMedia(cover: File?, hero: File?, logo: File?, manual: File?, video: File?) {
        this.cover = cover
        this.hero = hero ?: screenshots.firstOrNull()
        this.logo = logo
        this.manual = manual
        this.video = video
        captureOriginalArtwork()
    }

    fun overrideArtwork(cover: File?, hero: File?) {
        if (!originalsCaptured) captureOriginalArtwork()
        this.cover = cover ?: originalCover
        this.hero = hero ?: originalHero
    }

    /** Update the fallback even while a custom image is selected. */
    fun mergeArtwork(
        cover: File?,
        hero: File?,
        logo: File?,
        canReplace: (File?) -> Boolean,
    ): Boolean {
        if (!originalsCaptured) captureOriginalArtwork()
        var changed = false
        if (cover != null && canReplace(originalCover)) {
            originalCover = cover
            changed = true
        }
        if (hero != null && canReplace(originalHero)) {
            originalHero = hero
            changed = true
        }
        if (logo != null && canReplace(this.logo)) this.logo = logo
        return changed
    }

    fun setFolderTile(entries: Int, tile: Entry?) {
        count = entries
        cover = tile?.cover ?: tile?.hero
        originalCover = tile?.originalCover ?: tile?.originalHero
    }

    fun setFolderBanner(picture: File?, fallback: File?, wash: File?, originalWash: File?) {
        hero = picture
        originalHero = fallback
        ambient = wash
        originalAmbient = originalWash
        mutablePreviews?.clear()
        mutablePreviewFallbacks?.clear()
    }

    fun hasPreview(file: File) = file == hero || file in previews

    fun addPreview(file: File, fallback: File?) {
        val list = mutablePreviews ?: ArrayList<File>(4).also { mutablePreviews = it }
        val fallbacks =
            mutablePreviewFallbacks ?: ArrayList<File?>(4).also { mutablePreviewFallbacks = it }
        list.add(file)
        fallbacks.add(fallback)
    }

    fun previewAt(index: Int) = previews[index]

    fun fallbackAt(index: Int) = previewFallbacks.getOrNull(index)

    fun coverFallback() = originalCover?.takeIf { it != cover }

    fun heroFallback() = originalHero?.takeIf { it != hero }

    fun restorePreferences(prefs: SharedPreferences, favorite: Boolean) {
        this.favorite = favorite
        refreshPlayStats(prefs)
        if (rom != null) {
            hideLogo = prefs.getBoolean("hideLogo/$key", false)
            lastPlayed = prefs.getLong("play/$key", 0L)
        }
    }

    fun refreshPlayStats(prefs: SharedPreferences) {
        playtime = PlaySession.playtime(this, prefs)
        playCount = PlaySession.playCount(this, prefs)
    }

    internal val favoriteKey get() = if (rom != null) "star/rom:$key" else "star/$key"

    fun setFavorite(prefs: SharedPreferences, enabled: Boolean) {
        favorite = enabled
        prefs.edit().putBoolean(favoriteKey, enabled).apply()
    }

    fun toggleLogo(prefs: SharedPreferences) {
        hideLogo = !hideLogo
        prefs.edit().putBoolean("hideLogo/$key", hideLogo).apply()
    }

    fun recordLaunch(prefs: SharedPreferences, now: Long) {
        lastPlayed = now
        prefs.edit().putLong("play/$key", now).apply()
    }

    fun captureOriginalArtwork() {
        originalCover = cover
        originalHero = hero
        originalsCaptured = true
    }

    internal fun resolvedRomSize(): Long {
        if (romSize >= 0L) return romSize
        val file = rom ?: return -1L
        return file.length().also { romSize = it }
    }

    internal fun resolvedRomLastModified(): Long {
        if (romLastModified >= 0L) return romLastModified
        val file = rom ?: return -1L
        return file.lastModified().also { romLastModified = it }
    }

    constructor(
        system: Platform,
        rom: File,
        metadata: Map<String, String>,
        relativePath: String = rom.name,
        rootPlayer: String? = null,
        romSize: Long = -1L,
        romLastModified: Long = -1L,
    ) {
        this.rom = rom
        this.rootPlayer = rootPlayer
        this.system = system
        this.romSize = romSize
        this.romLastModified = romLastModified
        curatedMetadata = metadata
        this.metadata = metadata
        key = system.folder + "/" + relativePath
        title = (metadata["name"] ?: stem(rom)).replace(" :", ":").trim()
        app = null
    }

    constructor(key: String, title: String, system: Platform? = null) : this(key, title, system, null)

    private constructor(key: String, title: String, system: Platform?, app: App?) {
        this.key = key
        this.title = title
        this.system = system
        this.app = app
        curatedMetadata = emptyMap()
        metadata = curatedMetadata
        rom = null
        rootPlayer = null
    }

    fun field(name: String): String = metadata[name].orEmpty()

    internal fun withScrapedMetadata(extra: Map<String, String>): Map<String, String> {
        val updates =
            filterScrapedFields(extra).filterKeys { curatedMetadata[it].isNullOrBlank() }
        return if (updates.isEmpty()) metadata else metadata + updates
    }

    internal fun mergeMetadata(extra: Map<String, String>): Boolean {
        if (extra.isEmpty()) return false
        val merged = withScrapedMetadata(extra)
        if (merged === metadata || merged == metadata) return false
        metadata = merged
        return true
    }

    fun year(): String {
        val date = field("releasedate")
        return if (date.length >= 4 && !date.startsWith("0000")) date.substring(0, 4) else ""
    }

    companion object {
        internal val SCRAPED_META_FIELDS =
            setOf(
                "desc",
                "genre",
                "developer",
                "publisher",
                "releasedate",
                "rating",
                "players",
            )

        internal fun filterScrapedFields(fields: Map<String, String>): Map<String, String> {
            if (fields.isEmpty()) return emptyMap()
            val out = LinkedHashMap<String, String>(fields.size)
            for ((k, v) in fields) {
                if (k in SCRAPED_META_FIELDS) {
                    val trimmed = v.trim()
                    if (trimmed.isNotEmpty()) out[k] = trimmed
                }
            }
            return out
        }

        const val APP_PREFIX = "app:"

        fun app(packageName: String, className: String, title: String): Entry =
            Entry("$APP_PREFIX$packageName/$className", title, null, App(packageName, className))

        fun stem(file: File): String {
            val name = file.name
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) else name
        }
    }
}
