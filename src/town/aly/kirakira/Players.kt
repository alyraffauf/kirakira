package town.aly.kirakira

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
        if (!file.isFile) throw IOException("Check the SD card and rescan the library")
        val pm = context.packageManager
        val command =
            system.player(game) { resolve(pm, system, it) != null }
                ?: throw IOException("Check the emulator selection in ES-DE")
        if (command.launcher == "%ANDROIDAPP%=%FILEINJECT%") {
            return pm.getLaunchIntentForPackage(readShortcut(file).substringBefore('/'))
                ?: throw IOException("This app is not installed")
        }
        val target =
            resolve(pm, system, command)
                ?: throw IOException("Install " + command.label + " or change the emulator in ES-DE")
        val pkg = target.packageName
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
                "%ROM%" -> file.absolutePath
                "%ROMSAF%" -> document.toString()
                "%ROMPROVIDER%" -> {
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    RomProvider.uri(file).toString()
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
                parameter == "DATA" -> intent.setDataAndType(Uri.parse(argument), intent.type)
                parameter == "MIMETYPE" -> intent.setDataAndType(intent.data, argument)
                parameter.startsWith("EXTRA_") ->
                    intent.putExtra(extraKey(parameter, command.label), argument)
                parameter.startsWith("EXTRABOOL_") ->
                    intent.putExtra(extraKey(parameter, command.label), argument.toBoolean())
                parameter.startsWith("EXTRAINTEGER_") ->
                    intent.putExtra(
                        extraKey(parameter, command.label),
                        argument.toIntOrNull() ?: throw IOException("Invalid numeric game ID"),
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

    internal fun expandValue(
        text: String,
        pkg: String,
        externalData: String,
        basename: String,
        label: String,
    ): String {
        val expanded =
            text
                .replace("%ANDROIDPACKAGE%", pkg)
                .replace("%INTERNALDATA%", "/data/user/0")
                .replace("%EXTERNALDATA%", externalData)
        if (".." in expanded.split('/') || '%' in expanded.replace("%BASENAME%", "")) {
            throw IOException("Unsupported ES-DE argument for " + label)
        }
        return expanded.replace("%BASENAME%", basename)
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
