package town.aly.kirakira

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException

/** Translate supported ES-DE Android tokens into an explicit Intent. Never run shell commands. */
object Players {
    private fun resolve(pm: PackageManager, system: Platform, command: Platform.Command): ComponentName? {
        val key = command.launcher.removePrefix("%EMULATOR_").removeSuffix("%")
        return system.catalog.packages[key]
            .orEmpty()
            .asSequence()
            .mapNotNull(ComponentName::unflattenFromString)
            .firstOrNull { available(pm, it) }
    }

    fun playerName(context: Context, game: Entry): String {
        val system = game.system ?: return "Check the emulator in ES-DE"
        val pm = context.packageManager
        return system.playerName(game) { resolve(pm, system, it) != null }
    }

    fun intent(context: Context, game: Entry): Intent {
        game.app?.let {
            return Intent.makeMainActivity(it.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val file = game.rom ?: throw IOException("Select a game or app")
        val system = requireNotNull(game.system)
        val valid = file.isFile || (file.isDirectory && system.playable(file.name))
        if (!valid) throw IOException("Check the SD card and rescan the library")
        val pm = context.packageManager
        val command =
            system.player(game) { resolve(pm, system, it) != null }
                ?: throw IOException("Check the emulator selection in ES-DE")
        if (command.launcher == "%ANDROIDAPP%=%FILEINJECT%") {
            val shortcut = readShortcut(file)
            if ('/' in shortcut) {
                val component =
                    ComponentName.unflattenFromString(shortcut)
                        ?: throw IOException("Invalid app shortcut")
                if (!available(pm, component)) {
                    throw IOException("This app is not installed")
                }
                return Intent.makeMainActivity(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return pm.getLaunchIntentForPackage(shortcut)
                ?: throw IOException("This app is not installed")
        }
        val target =
            resolve(pm, system, command)
                ?: throw IOException("Install " + command.label + " or change the emulator in ES-DE")
        val pkg = target.packageName
        val internalData =
            context.applicationInfo?.dataDir?.let { File(it).parent } ?: "/data/user/0"
        val intent =
            Intent(Intent.ACTION_VIEW)
                .setComponent(target)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val document by lazy {
            documentUri(
                context,
                file,
                generateSequence(file) { it.parentFile }.drop(game.key.count { it == '/' }).first(),
            )
        }
        fun value(text: String): String =
            when (text) {
                "%ROM%",
                "%ROMRAW%" -> file.absolutePath
                "%ROMSAF%" -> document.toString()
                "%ROMPROVIDER%" -> {
                    val uri = RomProvider.uri(file)
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (intent.clipData == null) {
                        intent.clipData = ClipData.newRawUri("rom", uri)
                    } else {
                        intent.clipData?.addItem(ClipData.Item(uri))
                    }
                    uri.toString()
                }
                "%INJECT%=%ROM%" -> readShortcut(file)
                else ->
                    expandValue(
                        text,
                        pkg,
                        if ("%EXTERNALDATA%" in text)
                            Environment.getExternalStorageDirectory().absolutePath
                        else "",
                        Entry.stem(file),
                        command.label,
                        internalData,
                        file.absolutePath,
                        file.parentFile?.absolutePath.orEmpty(),
                        file.name,
                    )
            }

        for (word in command.arguments) {
            // Keep running emulators and their current tasks intact.
            if (word == "%ACTIVITY_CLEAR_TOP%" || word == "%ACTIVITY_CLEAR_TASK%") continue
            val (parameter, rawArgument) = parseCommandWord(word, command.label)
            val argument = value(rawArgument)
            when {
                parameter == "ACTION" -> intent.action = argument
                parameter == "CATEGORY" -> intent.addCategory(argument)
                parameter == "DATA" ->
                    intent.setDataAndType(dataUri(rawArgument, argument), intent.type)
                parameter == "MIMETYPE" -> intent.setDataAndType(intent.data, argument)
                parameter.startsWith("EXTRA_") ->
                    intent.putExtra(extraKey(parameter, command.label), argument)
                parameter.startsWith("EXTRABOOL_") ->
                    intent.putExtra(
                        extraKey(parameter, command.label),
                        parseBool(argument, command.label),
                    )
                parameter.startsWith("EXTRAINTEGER_") ->
                    intent.putExtra(
                        extraKey(parameter, command.label),
                        argument.toIntOrNull() ?: throw IOException("Invalid numeric game ID"),
                    )
                parameter.startsWith("EXTRAFLOAT_") ->
                    intent.putExtra(
                        extraKey(parameter, command.label),
                        parseFloat(argument, command.label),
                    )
                parameter.startsWith("EXTRALONG_") ->
                    intent.putExtra(
                        extraKey(parameter, command.label),
                        parseLong(argument, command.label),
                    )
                parameter.startsWith("EXTRASTRINGARRAY_") ->
                    intent.putExtra(
                        extraKey(parameter, command.label),
                        parseStringArray(rawArgument, argument),
                    )
                else -> throw IOException("Unsupported ES-DE command for " + command.label)
            }
        }
        return intent
    }

    internal fun parseCommandWord(word: String, label: String): Pair<String, String> {
        val eq = word.indexOf('=')
        if (eq <= 2 || word[0] != '%' || word[eq - 1] != '%') {
            throw IOException("Unsupported ES-DE command for " + label)
        }
        return word.substring(1, eq - 1) to word.substring(eq + 1)
    }

    internal fun extraKey(parameter: String, label: String): String {
        val key = parameter.substringAfter('_')
        if (key.isEmpty()) throw IOException("Unsupported ES-DE command for " + label)
        return key
    }

    private val FILE_TOKENS =
        Regex("%(?:BASENAME|ROMRAW|ROM|GAMEDIRRAW|GAMEDIR|ROMNAME|FILENAME)%")

    internal fun parseBool(value: String, label: String): Boolean =
        when (value.trim().lowercase()) {
            "true",
            "1" -> true
            "false",
            "0" -> false
            else -> throw IOException("Invalid boolean argument for " + label)
        }

    internal fun parseFloat(value: String, label: String): Float {
        val parsed = value.trim().toFloatOrNull()
        if (parsed == null || !parsed.isFinite()) {
            throw IOException("Invalid float argument for " + label)
        }
        return parsed
    }

    internal fun parseLong(value: String, label: String): Long =
        value.trim().toLongOrNull() ?: throw IOException("Invalid numeric argument for " + label)

    internal fun parseStringArray(rawArgument: String, value: String): Array<String> =
        when {
            rawArgument == "%ROM%" ||
                rawArgument == "%ROMRAW%" ||
                rawArgument == "%ROMSAF%" ||
                rawArgument == "%ROMPROVIDER%" -> arrayOf(value)
            value.isEmpty() -> emptyArray()
            else -> value.split(',').toTypedArray()
        }

    internal fun fileDataPath(rawArgument: String, argument: String): String? =
        when {
            argument.startsWith("/") -> argument
            argument.startsWith("file:///") &&
                ("%ROM%" in rawArgument || "%ROMRAW%" in rawArgument) ->
                argument.removePrefix("file://")
            else -> null
        }

    private fun dataUri(rawArgument: String, argument: String): Uri {
        val path = fileDataPath(rawArgument, argument)
        return if (path != null) Uri.fromFile(File(path)) else Uri.parse(argument)
    }

    internal fun expandValue(
        text: String,
        pkg: String,
        externalData: String,
        basename: String,
        label: String,
        internalData: String = "/data/user/0",
        romPath: String = "",
        gameDir: String = "",
        fileName: String = "",
    ): String {
        val expanded =
            text
                .replace("%ANDROIDPACKAGE%", pkg)
                .replace("%INTERNALDATA%", internalData)
                .replace("%EXTERNALDATA%", externalData)
        val stripped = FILE_TOKENS.replace(expanded, "")
        if (".." in stripped.split('/') || '%' in stripped) {
            throw IOException("Unsupported ES-DE argument for " + label)
        }
        return FILE_TOKENS.replace(expanded) { match ->
            when (match.value) {
                "%BASENAME%" -> basename
                "%ROM%",
                "%ROMRAW%" -> romPath
                "%GAMEDIR%",
                "%GAMEDIRRAW%" -> gameDir
                "%ROMNAME%",
                "%FILENAME%" -> fileName
                else -> match.value
            }
        }
    }

    private fun available(pm: PackageManager, target: ComponentName): Boolean =
        try {
            val activity = pm.getActivityInfo(target, PackageManager.ComponentInfoFlags.of(0))
            activity.exported && activity.enabled
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    internal fun readShortcut(file: File): String {
        if (file.length() !in 1..4096) throw IOException("Invalid game shortcut")
        val content = file.readText().removePrefix("\uFEFF").trim()
        if (content.isEmpty()) throw IOException("Invalid game shortcut")
        return content
    }

    internal fun volumePrefix(isPrimary: Boolean, uuid: String?): String {
        val id = if (isPrimary) "primary" else uuid ?: throw IOException("Storage unavailable")
        return "$id:"
    }

    // Use each emulator's persisted system folder grant, including for nested playlists.
    private fun documentUri(context: Context, rom: File, folder: File): Uri {
        val volume = context.getSystemService(StorageManager::class.java).getStorageVolume(rom)
        val root = volume?.directory ?: throw IOException("Storage unavailable")
        val prefix = volumePrefix(volume.isPrimary, volume.uuid)
        val tree =
            DocumentsContract.buildTreeDocumentUri(
                "com.android.externalstorage.documents",
                prefix + folder.relativeTo(root).path,
            )
        return DocumentsContract.buildDocumentUriUsingTree(tree, prefix + rom.relativeTo(root).path)
    }
}
