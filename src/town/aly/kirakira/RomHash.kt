package town.aly.kirakira

import java.io.*
import java.nio.*
import java.security.*
import java.util.*
import java.util.zip.*

/** RetroAchievements content IDs. Decompress in memory without extracting any files. */
object RomHash {
    private const val LIMIT: Int = 64 * 1024 * 1024

    fun compute(system: Platform, file: File): String {
        try {
            val digest = MessageDigest.getInstance("MD5")
            if (file.name.lowercase(Locale.ROOT).endsWith(".zip")) {
                ZipFile(file).use { zip ->
                    val entries = zip.entries()
                    var rom: ZipEntry? = null
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name.replace('\\', '/').substringAfterLast('/')
                        if (
                            entry.isDirectory() ||
                                !system.playable(name) ||
                                name.lowercase(Locale.ROOT).endsWith(".zip")
                        )
                            continue
                        if (rom != null) throw IOException("Multiple games in archive")
                        rom = entry
                    }
                    if (rom == null) throw IOException("No game in archive")
                    zip.getInputStream(rom).use { stream -> read(system, stream, rom.size, digest) }
                }
            } else {
                FileInputStream(file).use { stream -> read(system, stream, file.length(), digest) }
            }
            val key = StringBuilder(32)
            for (b in digest.digest()) {
                key.append(Integer.toHexString((b.toInt() and 255) + 256).substring(1))
            }
            return key.toString()
        } catch (impossible: NoSuchAlgorithmException) {
            throw AssertionError(impossible)
        }
    }

    internal fun read(system: Platform, input: InputStream, size: Long, digest: MessageDigest) {
        if (system.folder == "nds") {
            readDs(input, size, digest)
            return
        }
        if (size <= 0 || size > LIMIT) throw IOException("Invalid cartridge length")
        val stream = DataInputStream(input)
        val block = ByteArray(65536)
        var remaining = size.toInt()
        var swap = 1
        while (remaining > 0) {
            val count = minOf(remaining, block.size)
            stream.readFully(block, 0, count)
            var start = 0
            if (remaining == size.toInt()) {
                if (system.folder == "snes" && size % 32768 == 512L) {
                    start = 512
                }
                if (
                    system.folder == "nes" &&
                        count >= 16 &&
                        block[0].toInt() == 'N'.code &&
                        block[1].toInt() == 'E'.code &&
                        block[2].toInt() == 'S'.code &&
                        block[3].toInt() == 26
                ) {
                    start = 16
                }
                if (system.folder == "n64") {
                    swap =
                        if (block[0].toInt() == 0x37) 2 else if (block[0].toInt() == 0x40) 4 else 1
                }
            }
            if (count % swap != 0) throw IOException("Partial N64 word")
            if (swap > 1) {
                for (i in 0 until count step swap) {
                    for (j in 0 until swap / 2) {
                        val tmp = block[i + j]
                        block[i + j] = block[i + swap - 1 - j]
                        block[i + swap - 1 - j] = tmp
                    }
                }
            }
            digest.update(block, start, count - start)
            remaining -= count
        }
        if (stream.read() != -1) throw IOException("Trailing cartridge data")
    }

    // Hash the header, both CPU programs, and icon block in that order, regardless of file order.
    private fun readDs(input: InputStream, size: Long, digest: MessageDigest) {
        val stream = DataInputStream(input)
        val raw: ByteArray = ByteArray(512)
        stream.readFully(raw)
        val header = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        var base = 0L
        if (header.getInt(0) == 0xea00002e.toInt() && header.getInt(0xb0) == 0x00964644) {
            stream.readFully(raw)
            base = 512L
        }
        digest.update(raw, 0, 0x160)
        val offsets: IntArray =
            intArrayOf(header.getInt(0x20), header.getInt(0x30), header.getInt(0x68))
        val arm9Size = header.getInt(0x2c)
        val arm7Size = header.getInt(0x3c)
        if (arm9Size < 0 || arm7Size < 0 || arm9Size + arm7Size.toLong() > 16 * 1024 * 1024)
            throw IOException("Invalid DS header")
        val parts: Array<ByteArray> = arrayOf(ByteArray(arm9Size), ByteArray(arm7Size), ByteArray(0xa00))
        var streamOffset = 512
        var eof = false
        for (index in offsets.indices.sortedWith(compareBy({ offsets[it] }, { parts[it].size }))) {
            val offset = offsets[index]
            if (index == 2 && offset == 0) continue
            if (offset < streamOffset || offset > 512 * 1024 * 1024) throw IOException("Invalid DS layout")
            if (eof) {
                if (index != 2) throw EOFException()
                continue
            }
            if (size >= 0L && base + offset.toLong() + parts[index].size > size) {
                if (index != 2) throw EOFException()
            }
            try {
                while (streamOffset < offset) {
                    val skipped = stream.skipBytes(offset - streamOffset)
                    if (skipped == 0) {
                        // A stream can decline to skip even when more bytes are readable.
                        stream.readByte()
                        streamOffset++
                    } else {
                        streamOffset += skipped
                    }
                }
                stream.readFully(parts[index])
            } catch (e: EOFException) {
                // A trimmed image may omit some or all of the optional icon. Zero-fill the rest.
                if (index != 2) throw e
                eof = true
            }
            streamOffset = offset + parts[index].size
        }
        for (part in parts) {
            digest.update(part)
        }
    }
}
