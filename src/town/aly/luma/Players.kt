package town.aly.luma

import android.content.*
import android.net.Uri
import android.os.storage.*
import android.provider.DocumentsContract
import java.io.*

object Players {
    @JvmStatic
    @Throws(IOException::class)
    fun intent(context: Context, game: Entry): Intent {
        if (game.app != null)
            return Intent.makeMainActivity(game.app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val file = game.rom ?: throw IOException("Select a game or app")
        val system = requireNotNull(game.system)
        if (!file.isFile()) throw IOException("Check the SD card and rescan the library")
        val intent = Intent(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        when (system) {
            Platform.THREE_DS -> {
                intent.setClassName(
                    "io.github.rfandango.azahar",
                    "org.citra.citra_emu.activities.EmulationActivity",
                )
                intent.setData(documentUri(context, file))
            }
            Platform.N64 -> {
                intent.setClassName("com.joeysretro.joey64", "com.joeysretro.joey64.MainActivity")
                intent.setData(documentUri(context, file))
            }
            Platform.DS -> {
                intent.setClassName("com.seedlessds.app", "com.seedlessds.app.LaunchGame")
                intent.putExtra("rom_path", file.absolutePath)
            }
            else -> {
                val pkg = "com.retroarch.aarch64"
                intent.setClassName(pkg, "com.retroarch.browser.retroactivity.RetroActivityFuture")
                intent.putExtra(
                    "CONFIGFILE",
                    "/storage/emulated/0/Android/data/" + pkg + "/files/retroarch.cfg",
                )
                intent.putExtra(
                    "LIBRETRO",
                    "/data/user/0/" + pkg + "/cores/" + system.player + "_libretro_android.so",
                )
                intent.putExtra("ROM", file.absolutePath)
            }
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    // Azahar and Joey64 already have persisted grants to their respective system folders.
    private fun documentUri(context: Context, rom: File): Uri {
        val volume = context.getSystemService(StorageManager::class.java).getStorageVolume(rom)
        val root = volume?.directory ?: throw IOException("Storage unavailable")
        val parent = rom.parentFile ?: throw IOException("Missing system folder")
        val prefix = ((if (volume.isPrimary()) "primary" else volume.uuid)) + ":"
        val folder = prefix + root.toPath().relativize(parent.toPath())
        val tree =
            DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", folder)
        return DocumentsContract.buildDocumentUriUsingTree(tree, folder + "/" + rom.name)
    }
}
