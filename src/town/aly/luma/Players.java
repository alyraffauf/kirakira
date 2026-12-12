package town.aly.luma;

import android.content.*;
import android.net.Uri;
import android.os.storage.*;
import android.provider.DocumentsContract;

import java.io.*;

final class Players {
    static Intent intent(Context context, Entry game) throws IOException {
        if (game.app != null)
            return Intent.makeMainActivity(game.app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        File file = game.rom;
        if (!file.isFile()) throw new IOException("Check the SD card and rescan the library");
        Intent intent = new Intent(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        switch (game.system) {
            case THREE_DS:
                intent.setClassName(
                        "io.github.rfandango.azahar",
                        "org.citra.citra_emu.activities.EmulationActivity");
                intent.setData(documentUri(context, file));
                break;
            case N64:
                intent.setClassName("com.joeysretro.joey64", "com.joeysretro.joey64.MainActivity");
                intent.setData(documentUri(context, file));
                break;
            case DS:
                intent.setClassName("com.seedlessds.app", "com.seedlessds.app.LaunchGame");
                intent.putExtra("rom_path", file.getAbsolutePath());
                break;
            default:
                String pkg = "com.retroarch.aarch64";
                intent.setClassName(pkg, "com.retroarch.browser.retroactivity.RetroActivityFuture");
                intent.putExtra(
                        "CONFIGFILE",
                        "/storage/emulated/0/Android/data/" + pkg + "/files/retroarch.cfg");
                intent.putExtra(
                        "LIBRETRO",
                        "/data/user/0/"
                                + pkg
                                + "/cores/"
                                + game.system.player
                                + "_libretro_android.so");
                intent.putExtra("ROM", file.getAbsolutePath());
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
    }

    // Azahar and Joey64 already have persisted grants to their respective system folders.
    private static Uri documentUri(Context context, File rom) throws IOException {
        StorageVolume volume = context.getSystemService(StorageManager.class).getStorageVolume(rom);
        if (volume == null || volume.getDirectory() == null)
            throw new IOException("Storage unavailable");
        String prefix = (volume.isPrimary() ? "primary" : volume.getUuid()) + ":";
        String folder =
                prefix + volume.getDirectory().toPath().relativize(rom.getParentFile().toPath());
        Uri tree =
                DocumentsContract.buildTreeDocumentUri(
                        "com.android.externalstorage.documents", folder);
        return DocumentsContract.buildDocumentUriUsingTree(tree, folder + "/" + rom.getName());
    }
}
