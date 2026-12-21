package town.aly.kirakira

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal fun File.readCacheText(maxBytes: Int): String {
    if (!isFile || length() > maxBytes) throw IOException("Invalid cache file: $name")
    val bytes = inputStream().use { it.readNBytes(maxBytes + 1) }
    if (bytes.size > maxBytes) throw IOException("Cache file exceeds $maxBytes bytes")
    return bytes.decodeToString(throwOnInvalidSequence = true)
}

internal fun writeAtomic(target: File, content: ByteArray) =
    writeAtomic(target) { it.write(content) }

// Stage each write beside its destination so a failed encoder leaves the old file intact.
internal fun writeAtomic(target: File, encode: (FileOutputStream) -> Unit) {
    val parent = target.parentFile ?: throw IOException("No parent directory for $target")
    if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
        throw IOException("Could not create directory $parent")
    }
    // Keep the account prefix for badge cleanup, leaving room for a unique suffix on long ROM names.
    val tmp = File.createTempFile("${target.name.take(32)}.tmp-", ".tmp", parent)
    var moved = false
    try {
        FileOutputStream(tmp).use(encode)
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            moved = true
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            moved = true
        }
    } finally {
        if (!moved && tmp.exists()) {
            tmp.delete()
        }
    }
}
