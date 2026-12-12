package town.aly.luma

import android.content.ComponentName
import java.io.File
import java.util.*

class Entry {
    @JvmField val key: String
    @JvmField val title: String
    @JvmField val system: Platform?
    @JvmField val rom: File?
    @JvmField val app: ComponentName?
    @JvmField val metadata: Map<String, String>
    @JvmField var cover: File? = null
    @JvmField var hero: File? = null
    @JvmField var logo: File? = null
    @JvmField val previews: MutableList<File> = ArrayList(4)
    @JvmField var favorite = false
    @JvmField var hideLogo = false
    @JvmField var count = 0

    fun folder(): Boolean = app == null && rom == null

    @JvmField var lastPlayed = 0L

    @JvmOverloads
    constructor(
        system: Platform,
        rom: File,
        metadata: Map<String, String>,
        relativePath: String = rom.name,
    ) {
        this.rom = rom
        this.system = system
        this.metadata = metadata
        key = system.folder + "/" + relativePath
        title = (metadata["name"] ?: stem(rom)).replace(" :", ":").trim()
        app = null
    }

    constructor(key: String, title: String, system: Platform?, app: ComponentName?) {
        this.key = key
        this.title = title
        this.system = system
        this.app = app
        metadata = emptyMap()
        rom = null
    }

    fun field(name: String): String = metadata[name].orEmpty()

    fun year(): String {
        val date = field("releasedate")
        return if (date.length >= 4 && !date.startsWith("0000")) date.substring(0, 4) else ""
    }

    companion object {
        @JvmStatic
        fun stem(file: File): String {
            val name = file.name
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) else name
        }
    }
}
