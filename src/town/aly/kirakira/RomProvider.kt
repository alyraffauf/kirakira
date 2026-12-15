package town.aly.kirakira

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.InvalidPathException

/** A receiver gets a temporary read grant for the selected game, never for the whole library. */
class RomProvider : ContentProvider() {
    override fun onCreate() = true

    private fun resolve(uri: Uri): File {
        val ctx = requireNotNull(context)
        return resolvePath(uri.path.orEmpty()) { Library.findLibrary(ctx) }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        return ParcelFileDescriptor.open(resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "application/octet-stream"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): MatrixCursor {
        val file = resolve(uri)
        val values =
            mapOf(OpenableColumns.DISPLAY_NAME to file.name, OpenableColumns.SIZE to file.length())
        val columns = projection?.filter(values::containsKey) ?: values.keys.toList()
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map(values::getValue))
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Nothing =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Nothing = throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Nothing =
        throw UnsupportedOperationException()

    companion object {
        @Volatile private var cachedRoot: File? = null

        internal fun clearCache() {
            cachedRoot = null
        }

        internal fun resolvePath(path: String, finder: () -> File?): File {
            val cached = cachedRoot
            if (cached != null && cached.isDirectory) {
                try {
                    return gameFile(cached, path)
                } catch (_: FileNotFoundException) {
                    // Re-resolve in case romRoot changed or removable storage remounted.
                }
            }
            val fresh = finder() ?: throw FileNotFoundException("Game library unavailable")
            cachedRoot = fresh
            return gameFile(fresh, path)
        }

        internal fun uri(file: File): Uri =
            Uri.Builder()
                .scheme("content")
                .authority("town.aly.kirakira.rom")
                .path(file.absolutePath)
                .build()
    }
}

internal fun gameFile(root: File, path: String): File {
    val file =
        try {
            File(path).canonicalFile
        } catch (_: IOException) {
            throw FileNotFoundException("Game unavailable")
        }
    val inside =
        try {
            file.toPath().startsWith(root.canonicalFile.toPath())
        } catch (_: IOException) {
            false
        } catch (_: InvalidPathException) {
            false
        }
    if (!inside || !file.isFile) throw FileNotFoundException("Game unavailable")
    return file
}
