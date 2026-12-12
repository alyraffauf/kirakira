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
    private val WHITESPACE = Regex("\\s+")

    fun intent(context: Context, game: Entry): Intent {
        game.app?.let {
            return Intent.makeMainActivity(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val file = game.rom ?: throw IOException("Select a game or app")
        val system = requireNotNull(game.system)
        if (!file.isFile) throw IOException("Check the SD card and rescan the library")
        val pm = context.packageManager
        fun resolve(template: String): ComponentName? {
            val key = template.substringBefore(' ').removePrefix("%EMULATOR_").removeSuffix("%")
            return system.catalog.packages[key]
                .orEmpty()
                .asSequence()
                .mapNotNull(ComponentName::unflattenFromString)
                .firstOrNull { available(pm, it) }
        }
        val command =
            system.player(game) { resolve(it) != null }
                ?: throw IOException("Check the emulator selection in ES-DE")
        val words = command.value.trim().split(WHITESPACE)
        if (words.first() == "%ANDROIDAPP%=%FILEINJECT%") {
            return pm.getLaunchIntentForPackage(readShortcut(file).substringBefore('/'))
                ?: throw IOException("This app is not installed")
        }
        val target =
            resolve(command.value)
                ?: throw IOException("Install " + command.key + " or change the emulator in ES-DE")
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
                else -> {
                    val result =
                        text
                            .replace("%ANDROIDPACKAGE%", pkg)
                            .replace("%INTERNALDATA%", "/data/user/0")
                            .replace(
                                "%EXTERNALDATA%",
                                Environment.getExternalStorageDirectory().absolutePath,
                            )
                            .replace("%BASENAME%", Entry.stem(file))
                    if ('%' in result || ".." in result.split('/'))
                        throw IOException("Unsupported ES-DE argument for " + command.key)
                    result
                }
            }

        for (word in words.drop(1)) {
            // Keep running emulators and their current tasks intact.
            if (word == "%ACTIVITY_CLEAR_TOP%" || word == "%ACTIVITY_CLEAR_TASK%") continue
            val parameter = word.substringBefore('=').trim('%')
            val argument = value(word.substringAfter('='))
            when {
                parameter == "ACTION" -> intent.action = argument
                parameter == "CATEGORY" -> intent.addCategory(argument)
                parameter == "DATA" -> intent.data = Uri.parse(argument)
                parameter == "MIMETYPE" -> intent.setDataAndType(intent.data, argument)
                parameter.startsWith("EXTRA_") ->
                    intent.putExtra(parameter.substringAfter('_'), argument)
                parameter.startsWith("EXTRABOOL_") ->
                    intent.putExtra(parameter.substringAfter('_'), argument.toBoolean())
                parameter.startsWith("EXTRAINTEGER_") ->
                    intent.putExtra(
                        parameter.substringAfter('_'),
                        argument.toIntOrNull() ?: throw IOException("Invalid numeric game ID"),
                    )
                else -> throw IOException("Unsupported ES-DE command for " + command.key)
            }
        }
        return intent
    }

    private fun available(pm: PackageManager, target: ComponentName): Boolean =
        try {
            val activity = pm.getActivityInfo(target, PackageManager.ComponentInfoFlags.of(0))
            activity.exported && activity.enabled
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    private fun readShortcut(file: File): String {
        if (file.length() !in 1..4096) throw IOException("Invalid game shortcut")
        return file.readText().trim()
    }

    // Use each emulator's persisted system folder grant, including for nested playlists.
    private fun documentUri(context: Context, rom: File, folder: File): Uri {
        val volume = context.getSystemService(StorageManager::class.java).getStorageVolume(rom)
        val root = volume?.directory ?: throw IOException("Storage unavailable")
        val prefix = (if (volume.isPrimary) "primary" else volume.uuid) + ":"
        val tree =
            DocumentsContract.buildTreeDocumentUri(
                "com.android.externalstorage.documents",
                prefix + folder.relativeTo(root).path,
            )
        return DocumentsContract.buildDocumentUriUsingTree(tree, prefix + rom.relativeTo(root).path)
    }
}
