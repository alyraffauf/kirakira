package town.aly.kirakira

import java.io.File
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

internal fun writeAtomic(target: File, content: ByteArray) {
    val parent = target.parentFile ?: throw IOException("No parent directory for $target")
    if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
        throw IOException("Could not create directory $parent")
    }
    val tmp = File(parent, "${target.name}.${System.nanoTime()}.tmp")
    try {
        Files.write(tmp.toPath(), content)
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    } finally {
        if (tmp.exists()) {
            tmp.delete()
        }
    }
}
