package town.aly.kirakira

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/** Owns SAF document pickers, custom wallpaper/artwork/music imports, and backup files. */
internal class HomeDocuments(
    private val activity: Activity,
    private val prefsProvider: () -> SharedPreferences,
    private val loader: Executor,
    private val main: Handler,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        val isVisible: Boolean
        val interactionToken: Long
        fun message(text: String)
        fun reloadWallpapersAndPages()
        fun customArtworkChanged(key: String)
        fun screenshotFolderChanged(rescan: Boolean)
        fun romFoldersChanged(rescan: Boolean)
        fun showLibrarySetup(detected: List<LibraryRoots.DetectedRoot>)
        fun customBgmChanged(imported: Boolean)
        fun exportSnapshot(): Map<String, *>
        fun backupRestored(backup: LauncherBackup)
    }

    private val prefs: SharedPreferences
        get() = prefsProvider()

    private var pendingArtKey: String? = null

    fun restoreState(state: Bundle) {
        pendingArtKey = state.getString(STATE_PENDING_ART_KEY)
    }

    fun saveState(outState: Bundle) {
        pendingArtKey?.let { outState.putString(STATE_PENDING_ART_KEY, it) }
    }

    @Suppress("DEPRECATION")
    fun exportBackup() {
        val intent =
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "kirakira-backup.json")
            }
        try {
            activity.startActivityForResult(intent, REQUEST_EXPORT_BACKUP)
        } catch (_: ActivityNotFoundException) {
            callbacks.message("No file picker is available on this device.")
        } catch (_: SecurityException) {
            callbacks.message("Android blocked file export.")
        }
    }

    @Suppress("DEPRECATION")
    fun importBackup() {
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
            }
        try {
            activity.startActivityForResult(intent, REQUEST_IMPORT_BACKUP)
        } catch (_: ActivityNotFoundException) {
            callbacks.message("No file picker is available on this device.")
        } catch (_: SecurityException) {
            callbacks.message("Android blocked file import.")
        }
    }

    fun hasCustomWallpaper(slot: CustomArt.WallpaperSlot): Boolean =
        CustomArt.hasWallpaper(slot, prefs, CustomArt.dir(activity))

    fun hasAnyCustomWallpaper(): Boolean =
        CustomArt.hasAnyWallpaper(prefs, CustomArt.dir(activity))

    fun hasCustomArtwork(item: Entry): Boolean =
        CustomArt.hasCustomArt(item.key, prefs, CustomArt.dir(activity))

    @Suppress("DEPRECATION")
    private fun launchImagePicker(requestCode: Int) {
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
        try {
            activity.startActivityForResult(intent, requestCode)
        } catch (_: ActivityNotFoundException) {
            if (requestCode == REQUEST_CUSTOM_COVER || requestCode == REQUEST_CUSTOM_HERO) {
                pendingArtKey = null
            }
            callbacks.message("No image picker is available on this device.")
        } catch (_: SecurityException) {
            if (requestCode == REQUEST_CUSTOM_COVER || requestCode == REQUEST_CUSTOM_HERO) {
                pendingArtKey = null
            }
            callbacks.message("Android blocked image selection.")
        }
    }

    fun pickWallpaper(slot: CustomArt.WallpaperSlot) {
        val code =
            when (slot) {
                CustomArt.WallpaperSlot.LOWER -> REQUEST_WALLPAPER_LOWER
                CustomArt.WallpaperSlot.UPPER -> REQUEST_WALLPAPER_UPPER
            }
        launchImagePicker(code)
    }

    fun clearWallpaper(slot: CustomArt.WallpaperSlot) {
        val dir = CustomArt.dir(activity)
        val currentPrefs = prefs
        loader.execute {
            CustomArt.clearWallpaper(slot, currentPrefs, dir)
            main.post {
                if (activity.isDestroyed) return@post
                callbacks.reloadWallpapersAndPages()
                callbacks.message("Wallpaper cleared.")
            }
        }
    }

    fun resetWallpapers() {
        val dir = CustomArt.dir(activity)
        val currentPrefs = prefs
        loader.execute {
            CustomArt.clearAllWallpapers(currentPrefs, dir)
            main.post {
                if (activity.isDestroyed) return@post
                callbacks.reloadWallpapersAndPages()
                callbacks.message("Wallpapers reset.")
            }
        }
    }

    fun pickCustomArtwork(item: Entry, kind: CustomArt.Kind) {
        pendingArtKey = item.key
        val code =
            when (kind) {
                CustomArt.Kind.COVER -> REQUEST_CUSTOM_COVER
                CustomArt.Kind.HERO -> REQUEST_CUSTOM_HERO
            }
        launchImagePicker(code)
    }

    fun restoreCustomArtwork(item: Entry) {
        val key = item.key
        val dir = CustomArt.dir(activity)
        val currentPrefs = prefs
        loader.execute {
            CustomArt.restoreEntryArt(key, currentPrefs, dir)
            CustomArt.pruneOrphans(currentPrefs, dir)
            main.post {
                if (activity.isDestroyed) return@post
                callbacks.customArtworkChanged(key)
                callbacks.message("Original artwork restored.")
            }
        }
    }

    fun screenshotFolder(): String =
        prefs.getString(Screenshots.PREF_DIR, "").orEmpty().trim()

    fun defaultScreenshotFolder(): File =
        File(Environment.getExternalStorageDirectory(), "Pictures/Screenshots")

    @Suppress("DEPRECATION")
    fun pickScreenshotFolder() {
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        try {
            activity.startActivityForResult(intent, REQUEST_SCREENSHOT_FOLDER)
        } catch (_: ActivityNotFoundException) {
            callbacks.message("No folder picker is available on this device.")
        } catch (_: SecurityException) {
            callbacks.message("Android blocked folder selection.")
        }
    }

    fun setScreenshotFolder(path: String?) {
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(Screenshots.PREF_DIR).apply()
            callbacks.screenshotFolderChanged(Environment.isExternalStorageManager())
            callbacks.message("Screenshots folder cleared.")
            return
        }
        val dir = File(trimmed)
        if (!dir.isDirectory) {
            callbacks.message("Folder not found: $trimmed")
            return
        }
        prefs.edit().putString(Screenshots.PREF_DIR, dir.absolutePath).apply()
        callbacks.screenshotFolderChanged(Environment.isExternalStorageManager())
        callbacks.message(
            "Screenshots folder set to ${Screenshots.shortFolderLabel(dir.absolutePath)}."
        )
    }

    @Suppress("DEPRECATION")
    fun pickPrimaryRomFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        try {
            activity.startActivityForResult(intent, REQUEST_PRIMARY_ROM_FOLDER)
        } catch (_: ActivityNotFoundException) {
            callbacks.message("No folder picker is available on this device.")
        } catch (_: SecurityException) {
            callbacks.message("Android blocked folder selection.")
        }
    }

    @Suppress("DEPRECATION")
    fun pickExtraRomFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        try {
            activity.startActivityForResult(intent, REQUEST_EXTRA_ROM_FOLDER)
        } catch (_: ActivityNotFoundException) {
            callbacks.message("No folder picker is available on this device.")
        } catch (_: SecurityException) {
            callbacks.message("Android blocked folder selection.")
        }
    }

    fun openLibrarySetup() {
        val originToken = callbacks.interactionToken
        try {
            loader.execute {
                val detected = LibraryRoots.detectCandidates(LibraryRoots.storageVolumes(activity))
                main.post {
                    if (
                        activity.isDestroyed ||
                            !callbacks.isVisible ||
                            callbacks.interactionToken != originToken
                    ) {
                        return@post
                    }
                    callbacks.showLibrarySetup(detected)
                }
            }
        } catch (_: RejectedExecutionException) {}
    }

    fun setPrimaryRomFolder(path: String?) {
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            LibraryRoots.setPrimary(prefs, null)
            RomProvider.clearCache()
            callbacks.romFoldersChanged(Environment.isExternalStorageManager())
            callbacks.message("Primary ROM folder reset to Auto.")
            return
        }
        val dir = File(trimmed)
        if (!dir.isDirectory) {
            callbacks.message("Folder not found: $trimmed")
            return
        }
        LibraryRoots.setPrimary(prefs, dir.absolutePath)
        RomProvider.clearCache()
        LibraryRoots.markSetupSeen(prefs)
        callbacks.romFoldersChanged(Environment.isExternalStorageManager())
        callbacks.message("Primary ROM folder: ${Screenshots.shortFolderLabel(dir.absolutePath)}")
    }

    fun addExtraRomFolder(path: String) {
        val dir = File(path.trim())
        if (!dir.isDirectory) {
            callbacks.message("Folder not found: $path")
            return
        }
        if (LibraryRoots.addExtra(prefs, dir.absolutePath)) {
            RomProvider.clearCache()
            LibraryRoots.markSetupSeen(prefs)
            callbacks.romFoldersChanged(Environment.isExternalStorageManager())
            callbacks.message("Added ROM folder: ${Screenshots.shortFolderLabel(dir.absolutePath)}")
        } else {
            callbacks.message("That ROM folder is already added.")
        }
    }

    fun removeExtraRomFolder(path: String) {
        if (LibraryRoots.removeExtra(prefs, path)) {
            RomProvider.clearCache()
            callbacks.romFoldersChanged(Environment.isExternalStorageManager())
            callbacks.message("Removed ROM folder.")
        }
    }

    @Suppress("DEPRECATION")
    fun pickCustomBgm() {
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "audio/*"
            }
        try {
            activity.startActivityForResult(intent, REQUEST_CUSTOM_BGM)
        } catch (_: ActivityNotFoundException) {
            callbacks.message("No audio picker is available on this device.")
        } catch (_: SecurityException) {
            callbacks.message("Android blocked audio selection.")
        }
    }

    fun clearCustomBgm() {
        val dir = AmbientBgm.dir(activity)
        val currentPrefs = prefs
        loader.execute {
            AmbientBgm.clearCustomAudio(currentPrefs, dir)
            main.post {
                if (activity.isDestroyed) return@post
                callbacks.customBgmChanged(imported = false)
                callbacks.message("Using theme music.")
            }
        }
    }

    fun handleResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = if (resultCode == Activity.RESULT_OK) data?.data else null
        if (uri == null) {
            if (requestCode == REQUEST_CUSTOM_COVER || requestCode == REQUEST_CUSTOM_HERO) {
                pendingArtKey = null
            }
            return
        }
        when (requestCode) {
            REQUEST_EXPORT_BACKUP -> writeBackup(uri)
            REQUEST_IMPORT_BACKUP -> readBackup(uri)
            REQUEST_WALLPAPER_LOWER -> importWallpaper(uri, CustomArt.WallpaperSlot.LOWER)
            REQUEST_WALLPAPER_UPPER -> importWallpaper(uri, CustomArt.WallpaperSlot.UPPER)
            REQUEST_CUSTOM_COVER -> {
                val key = pendingArtKey
                pendingArtKey = null
                if (key != null) importEntryArt(uri, key, CustomArt.Kind.COVER)
            }
            REQUEST_CUSTOM_HERO -> {
                val key = pendingArtKey
                pendingArtKey = null
                if (key != null) importEntryArt(uri, key, CustomArt.Kind.HERO)
            }
            REQUEST_SCREENSHOT_FOLDER -> applyScreenshotTreeUri(uri)
            REQUEST_PRIMARY_ROM_FOLDER -> applyRomTreeUri(uri, extra = false)
            REQUEST_EXTRA_ROM_FOLDER -> applyRomTreeUri(uri, extra = true)
            REQUEST_CUSTOM_BGM -> importCustomBgm(uri)
        }
    }

    private fun importWallpaper(uri: Uri, slot: CustomArt.WallpaperSlot) {
        val dir = CustomArt.dir(activity)
        val currentPrefs = prefs
        loader.execute {
            val saved =
                try {
                    CustomArt.saveWallpaper(activity.contentResolver, uri, slot, currentPrefs, dir)
                    true
                } catch (_: Exception) {
                    false
                }
            main.post {
                if (activity.isDestroyed) return@post
                if (!saved) {
                    callbacks.message("Could not load that image.")
                    return@post
                }
                callbacks.reloadWallpapersAndPages()
                callbacks.message("Wallpaper updated.")
            }
        }
    }

    private fun importEntryArt(uri: Uri, key: String, kind: CustomArt.Kind) {
        val dir = CustomArt.dir(activity)
        val currentPrefs = prefs
        loader.execute {
            val saved =
                try {
                    CustomArt.saveEntryArt(
                        activity.contentResolver,
                        uri,
                        key,
                        kind,
                        currentPrefs,
                        dir,
                    )
                    true
                } catch (_: Exception) {
                    false
                }
            main.post {
                if (activity.isDestroyed) return@post
                if (!saved) {
                    callbacks.message("Could not load that image.")
                    return@post
                }
                callbacks.customArtworkChanged(key)
                callbacks.message(
                    if (kind == CustomArt.Kind.COVER) "Custom cover updated."
                    else "Background updated."
                )
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? =
        try {
            activity.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        } catch (_: RuntimeException) {
            null
        }

    private fun storageVolumeMap(): Map<String, File> =
        activity
            .getSystemService(StorageManager::class.java)
            ?.storageVolumes
            .orEmpty()
            .mapNotNull { volume ->
                val uuid = volume.uuid
                val dir = volume.directory
                if (uuid != null && dir != null) uuid to dir else null
            }
            .toMap()

    private fun resolvePickedDocumentFile(uri: Uri): File? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId =
            try {
                DocumentsContract.getDocumentId(uri)
            } catch (_: IllegalArgumentException) {
                null
            }
        return Screenshots.resolveFileDocumentId(
            docId,
            storageVolumeMap(),
            Environment.getExternalStorageDirectory(),
        )
    }

    private fun resolvePickedFolder(uri: Uri): File? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId =
            try {
                DocumentsContract.getTreeDocumentId(uri)
            } catch (_: IllegalArgumentException) {
                null
            }
        return Screenshots.resolveFileDocumentId(
            docId,
            storageVolumeMap(),
            Environment.getExternalStorageDirectory(),
        )
    }

    private fun applyScreenshotTreeUri(uri: Uri) {
        val resolved = resolvePickedFolder(uri)
        if (resolved != null) {
            setScreenshotFolder(resolved.absolutePath)
        } else {
            callbacks.message("Could not resolve that folder. Enter its path manually.")
        }
    }

    private fun applyRomTreeUri(uri: Uri, extra: Boolean) {
        val resolved = resolvePickedFolder(uri)
        if (resolved != null) {
            if (extra) addExtraRomFolder(resolved.absolutePath)
            else setPrimaryRomFolder(resolved.absolutePath)
        } else {
            callbacks.message("Could not resolve that folder.")
        }
    }

    private fun importCustomBgm(uri: Uri) {
        val dir = AmbientBgm.dir(activity)
        val currentPrefs = prefs
        loader.execute {
            val error =
                try {
                    val displayName = queryDisplayName(uri) ?: uri.lastPathSegment
                    val external = resolvePickedDocumentFile(uri)?.absolutePath
                    val stream =
                        activity.contentResolver.openInputStream(uri)
                            ?: throw IOException("Could not open selected audio file.")
                    stream.use { input ->
                        AmbientBgm.saveCustomAudio(
                            input = input,
                            displayName = displayName,
                            externalPath = external,
                            prefs = currentPrefs,
                            baseDir = dir,
                            validator = ::canPrepareAudioFile,
                        )
                    }
                    null
                } catch (e: IOException) {
                    e.message ?: "Could not load that audio file."
                } catch (_: RuntimeException) {
                    "Could not load that audio file."
                }
            main.post {
                if (activity.isDestroyed) return@post
                if (error != null) {
                    callbacks.message(error)
                    return@post
                }
                AmbientBgm.setEnabled(currentPrefs, true)
                callbacks.customBgmChanged(imported = true)
            }
        }
    }

    private fun canPrepareAudioFile(file: File): Boolean {
        val player = android.media.MediaPlayer()
        return try {
            player.setDataSource(file.absolutePath)
            player.prepare()
            true
        } catch (_: Exception) {
            false
        } finally {
            try {
                player.reset()
            } catch (_: RuntimeException) {}
            try {
                player.release()
            } catch (_: RuntimeException) {}
        }
    }

    private fun writeBackup(uri: Uri) {
        val snapshot = callbacks.exportSnapshot()
        loader.execute {
            try {
                val bytes = LauncherBackup.export(snapshot)
                val out =
                    activity.contentResolver.openOutputStream(uri)
                        ?: throw IOException("Could not open destination file")
                out.use { it.write(bytes) }
                main.post {
                    if (!activity.isDestroyed) callbacks.message("Backup exported.")
                }
            } catch (_: Exception) {
                main.post {
                    if (!activity.isDestroyed) callbacks.message("Could not export backup.")
                }
            }
        }
    }

    private fun readBackup(uri: Uri) {
        loader.execute {
            try {
                val input =
                    activity.contentResolver.openInputStream(uri)
                        ?: throw IOException("Could not open backup file")
                val backup = input.use(LauncherBackup::read)
                main.post {
                    if (activity.isDestroyed) return@post
                    callbacks.backupRestored(backup)
                }
            } catch (_: Exception) {
                main.post {
                    if (!activity.isDestroyed) callbacks.message("Could not read backup file.")
                }
            }
        }
    }

    companion object {
        private const val STATE_PENDING_ART_KEY = "home.pendingArtKey"
        private const val REQUEST_EXPORT_BACKUP = 1001
        private const val REQUEST_IMPORT_BACKUP = 1002
        private const val REQUEST_SCREENSHOT_FOLDER = 1003
        private const val REQUEST_WALLPAPER_LOWER = 1004
        private const val REQUEST_WALLPAPER_UPPER = 1005
        private const val REQUEST_CUSTOM_COVER = 1006
        private const val REQUEST_CUSTOM_HERO = 1007
        private const val REQUEST_PRIMARY_ROM_FOLDER = 1008
        private const val REQUEST_EXTRA_ROM_FOLDER = 1009
        private const val REQUEST_CUSTOM_BGM = 1010
    }
}
