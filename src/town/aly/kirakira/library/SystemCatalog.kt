package town.aly.kirakira

import android.content.Context
import android.content.pm.PackageManager
import android.util.Xml
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/** Read-only ES-DE Android configuration. Later layers replace individual systems and rules. */
class SystemCatalog(standalone: String, artwork: String, aliases: String) {
    val systems = linkedMapOf<String, Platform>()
    val packages = mutableMapOf<String, List<String>>()
    internal val portraits = mutableMapOf<String, Pair<String, String>>()
    internal val profiles = mutableMapOf<String, JSONObject>()
    val warnings = mutableListOf<String>()

    internal fun launchers(key: String): List<String> = packages[key].orEmpty()

    internal fun byDirectory() = systems.values.groupBy { it.topDirectory.lowercase() }

    internal fun defines(name: String) = systems.containsKey(name)

    internal fun hasSystem(matches: (String) -> Boolean) = systems.keys.any(matches)

    internal fun profile(folder: String): JSONObject? =
        profiles[folder] ?: PROFILE_ALIASES[folder]?.let(profiles::get)

    init {
        val icons = JSONArray(artwork)
        for (i in 0 until icons.length()) {
            val row = icons.getJSONObject(i)
            val id = row.getString("id")
            portraits[id] = id to row.getString("label")
        }
        val names = JSONObject(aliases)
        for (alias in names.keys()) portraits[names.getString(alias)]?.let { portraits[alias] = it }

        // Offline profiles preserve launches on handhelds without the frontend installed.
        // They do not determine which directories we scan.
        val defaults = JSONObject(standalone)
        val players = defaults.getJSONObject("emulators")
        for (key in players.keys()) {
            val array = players.getJSONArray(key)
            packages[key] = List(array.length()) { array.getString(it) }
        }
        fun standaloneCommand(obj: JSONObject): String =
            if (obj.has("core")) {
                "%EMULATOR_RETROARCH% %EXTRA_CONFIGFILE%=%EXTERNALDATA%/Android/data/%ANDROIDPACKAGE%/files/retroarch.cfg " +
                    "%EXTRA_LIBRETRO%=%INTERNALDATA%/%ANDROIDPACKAGE%/cores/" +
                    obj.getString("core") +
                    "_libretro_android.so %EXTRA_ROM%=%ROM%"
            } else obj.getString("command")

        val entries = defaults.getJSONArray("systems")
        for (i in 0 until entries.length()) {
            val entry = entries.getJSONObject(i)
            val id = entry.getString("id")
            profiles[id] = entry
            val templates = linkedMapOf<String, String>()
            if (entry.has("label") && (entry.has("core") || entry.has("command"))) {
                templates[entry.getString("label")] = standaloneCommand(entry)
            }
            val extra = entry.optJSONArray("commands")
            if (extra != null) {
                for (j in 0 until extra.length()) {
                    val cmd = extra.getJSONObject(j)
                    val label = cmd.optString("label").trim()
                    if (label.isNotEmpty() && !templates.containsKey(label)) {
                        templates[label] = standaloneCommand(cmd)
                    }
                }
            }
            systems[id] =
                Platform(
                    id,
                    entry.getString("name"),
                    id,
                    entry.getString("extensions"),
                    templates,
                    this,
                )
        }
    }

    fun read(
        input: InputStream,
        parser: XmlPullParser,
        preserveStandaloneStreaming: Boolean = false,
    ) {
        val found = linkedMapOf<String, Platform>()
        val rules = mutableMapOf<String, List<String>>()
        parser.setInput(input, "UTF-8")
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "system" -> readSystem(parser)?.let { found[it.folder] = it }
                "emulator" -> {
                    val name = parser.getAttributeValue(null, "name") ?: continue
                    val entries = mutableListOf<String>()
                    parser.children { tag ->
                        if (tag == "rule" && parser.getAttributeValue(null, "type") == "androidpackage") {
                            parser.children { child ->
                                if (child == "entry") {
                                    val value = parser.nextText().trim()
                                    if (value.isNotEmpty()) entries.add(value)
                                }
                            }
                        }
                    }
                    if (entries.isNotEmpty()) rules[name] = entries
                }
            }
        }
        if (preserveStandaloneStreaming) {
            for ((key, loaded) in found) {
                val existing = systems[key]
                systems[key] = if (existing != null) loaded.withStreamingFallback(existing) else loaded
            }
        } else {
            systems.putAll(found)
        }
        packages.putAll(rules)
    }

    private inline fun XmlPullParser.children(visit: (String) -> Unit) {
        val level = depth
        while (next() != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.END_TAG && depth == level) return
            if (eventType == XmlPullParser.START_TAG && depth == level + 1) visit(name)
        }
    }

    private fun readSystem(xml: XmlPullParser): Platform? {
        var id = ""
        var title = ""
        var path = ""
        var formats = ""
        val commands = linkedMapOf<String, String>()
        xml.children { tag ->
            when (tag) {
                "name" -> id = xml.nextText().trim()
                "fullname" -> title = xml.nextText().trim()
                "extension" -> formats = xml.nextText().trim()
                "path" -> path = xml.nextText().trim()
                "command" -> {
                    val label = xml.getAttributeValue(null, "label") ?: "Default"
                    val command = xml.nextText().trim()
                    if (command.isNotEmpty()) commands[label] = command
                }
            }
        }
        if (!validId(id)) return null
        val directory = path.removePrefix("%ROMPATH%/").trimEnd('/').ifEmpty { id }
        if (directory.split('/').any { !validId(it) }) return null
        return Platform(id, title.ifEmpty { id }, directory, formats, commands, this)
    }

    private fun readLayer(
        source: String,
        preserveStandaloneStreaming: Boolean = false,
        open: () -> InputStream?,
    ) {
        try {
            open()?.use { read(it, Xml.newPullParser(), preserveStandaloneStreaming) }
        } catch (_: IOException) {
            warnings.add("Could not read " + source)
        } catch (_: XmlPullParserException) {
            warnings.add("Check XML in " + source)
        }
    }

    companion object {
        internal const val ES_DE_PACKAGE = "org.es_de.frontend"

        // Only verified hardware-equivalent regional/branding aliases inherit offline profiles
        // (RetroAchievements console ID, dual-screen flag, default banner).
        internal val PROFILE_ALIASES =
            mapOf(
                "sfc" to "snes",
                "snesna" to "snes",
                "famicom" to "nes",
                "sgb" to "gb",
                "megadrive" to "genesis",
                "megadrivejp" to "genesis",
                "megacd" to "segacd",
                "megacdjp" to "segacd",
                "sega32xjp" to "sega32x",
                "sega32xna" to "sega32x",
                "saturnjp" to "saturn",
                "neogeocdjp" to "neogeocd",
            )

        private val idFormat = Regex("[a-zA-Z0-9_+.-]+")

        fun validId(value: String) = idFormat.matches(value) && !value.startsWith(".")

        fun load(context: Context, roots: List<File>): SystemCatalog {
            fun asset(name: String) =
                context.assets.open(name).bufferedReader().use { it.readText() }
            val catalog =
                SystemCatalog(
                    asset("standalone.json"),
                    asset("systems/catalog.json"),
                    asset("systems/aliases.json"),
                )
            val files = listOf("es_systems.xml", "es_find_rules.xml")
            try {
                val app =
                    context.packageManager.getApplicationInfo(
                        ES_DE_PACKAGE,
                        PackageManager.ApplicationInfoFlags.of(0),
                    )
                ZipFile(app.publicSourceDir).use { apk ->
                    for (file in files) {
                        catalog.readLayer("ES-DE " + file, preserveStandaloneStreaming = true) {
                            apk.getEntry("assets/systems/android/" + file)?.let(apk::getInputStream)
                        }
                    }
                }
            } catch (_: PackageManager.NameNotFoundException) {
                // Custom systems and existing game lists also work without the ES-DE app.
            } catch (_: IOException) {
                catalog.warnings.add("Could not read installed ES-DE defaults")
            }
            for (root in roots.asReversed()) {
                for (name in files) {
                    val file = File(root, "ES-DE/custom_systems/" + name)
                    if (file.isFile) catalog.readLayer(name) { file.inputStream() }
                }
            }
            return catalog
        }
    }
}
