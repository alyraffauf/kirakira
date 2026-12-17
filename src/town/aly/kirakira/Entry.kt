package town.aly.kirakira

import android.content.ComponentName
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
    internal var originalsCaptured = false
    var originalCover: File? = null
    var originalHero: File? = null
    var originalAmbient: File? = null
    var ambient: File? = null
    var logo: File? = null
    var manual: File? = null
    var video: File? = null
    val previews: MutableList<File> = ArrayList(4)
    val previewFallbacks: MutableList<File?> = ArrayList(4)
    val screenshots: MutableList<File> = ArrayList()
    var favorite = false
    var hideLogo = false
    var count = 0
    var lastPlayed = 0L
    var playtime = 0L
    var playCount = 0

    fun playableSystem(): Platform? = system?.takeIf { it.hasPlayers() }

    fun systemLabel() = system?.label ?: ""

    fun bannerHint() = system?.defaultBanner ?: ""

    fun isSteamGame() = system?.folder.equals("steam", ignoreCase = true)

    fun countLabel() = "$count " + if (count == 1) "title" else "titles"

    fun folder(): Boolean = app == null && rom == null

    fun captureOriginalArtwork() {
        originalCover = cover
        originalHero = hero
        originalsCaptured = true
    }

    constructor(
        system: Platform,
        rom: File,
        metadata: Map<String, String>,
        relativePath: String = rom.name,
        rootPlayer: String? = null,
    ) {
        this.rom = rom
        this.rootPlayer = rootPlayer
        this.system = system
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
