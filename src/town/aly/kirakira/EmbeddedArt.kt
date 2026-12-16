package town.aly.kirakira

import java.io.*
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.*
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Pure-Kotlin fallback artwork extractor for unscraped ROMs.
 *
 * Extracted PNGs are written strictly inside KiraKira's app-private cache directory and keyed by
 * ROM path, size, and mtime. External ES-DE/Cocoon artwork always takes precedence and ROM
 * directories are never modified.
 */
internal class EmbeddedArt(
    private val cacheDir: File,
    private val maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES,
) {
    enum class Kind(val tag: String) {
        COVER("cover"),
        HERO("hero"),
    }

    private val cacheLock = Any()

    // Bounded in-memory negative cache keyed by (path, size, mtime, kind) so ROMs without
    // embedded art are never re-parsed while scrolling, yet invalidate when the ROM changes.
    private val misses: MutableMap<String, Boolean> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>): Boolean =
                    size > MAX_MISS_CACHE
            }
        )

    /** External scraped cover always wins over embedded ROM artwork. */
    fun coverFor(item: Entry): File? = item.cover ?: resolveCover(item)

    /** External scraped hero always wins over embedded ROM artwork. */
    fun heroFor(item: Entry): File? = item.hero ?: resolveHero(item)

    fun resolveCover(item: Entry): File? {
        val rom = item.rom ?: return null
        if (!mayHaveCover(item)) return null
        return resolve(rom, Kind.COVER)
    }

    fun resolveHero(item: Entry): File? {
        val rom = item.rom ?: return null
        if (!mayHaveHero(item)) return null
        return resolve(rom, Kind.HERO)
    }

    /** Fast, zero-I/O check safe to call on the UI thread. */
    fun mayHaveCover(item: Entry): Boolean {
        if (item.folder()) return false
        val rom = item.rom ?: return false
        return supportsCoverName(rom.name, item.system?.folder)
    }

    /** Fast, zero-I/O check safe to call on the UI thread. */
    fun mayHaveHero(item: Entry): Boolean {
        if (item.folder()) return false
        val rom = item.rom ?: return false
        return supportsHeroName(rom.name, item.system?.folder)
    }

    /** Fast, zero-I/O check safe to call on the UI thread. */
    fun mayHaveAny(item: Entry): Boolean = mayHaveCover(item) || mayHaveHero(item)

    /**
     * Resolve or lazily extract embedded artwork directly from [rom].
     * Intended for background worker threads; never throws on malformed or unreadable ROMs.
     */
    fun resolve(rom: File, kind: Kind): File? {
        return try {
            if (!rom.isFile) return null
            val name = rom.name
            val size = rom.length()
            val mtime = rom.lastModified()
            if (size <= 0L) return null

            // PICO-8 .p8.png cartridges are already PNG files; use directly without copying.
            if (isPico8Cartridge(name)) {
                if (kind != Kind.COVER) return null
                val missKey = cacheKey(rom, size, mtime, kind)
                if (misses.containsKey(missKey)) return null
                return if (isValidPngFile(rom, size)) {
                    rom
                } else {
                    misses[missKey] = true
                    null
                }
            }

            if (kind == Kind.HERO && !isPbp(name) && !isIso(name)) return null
            if (kind == Kind.COVER && !isNds(name) && !isZip(name) && !isPbp(name) && !isIso(name)) {
                return null
            }

            val key = cacheKey(rom, size, mtime, kind)
            val cached = File(cacheDir, "${key}_${kind.tag}.png")
            if (cached.isFile && cached.length() > 0L) {
                cached.setLastModified(System.currentTimeMillis())
                return cached
            }
            if (misses.containsKey(key)) return null

            val pngBytes: ByteArray? =
                when {
                    isNds(name) -> extractNdsIconPng(rom)
                    isZip(name) -> extractZippedNdsIconPng(rom)
                    isPbp(name) -> extractPbpPng(rom, kind)
                    isIso(name) -> extractIsoPng(rom, kind)
                    else -> null
                }

            if (pngBytes == null) {
                misses[key] = true
                return null
            }
            writeAtomically(cached, pngBytes)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun writeAtomically(target: File, bytes: ByteArray): File? {
        if (!cacheDir.isDirectory && !cacheDir.mkdirs() && !cacheDir.isDirectory) return null
        val temp = File.createTempFile("art-", ".tmp", cacheDir)
        var moved = false
        var written: File? = null
        try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
            }
            if (temp.renameTo(target)) {
                moved = true
                written = target
            } else if (target.isFile && target.length() > 0L) {
                written = target
            } else {
                // Fallback replace when renameTo cannot overwrite an empty/stale file on some filesystems.
                target.delete()
                if (temp.renameTo(target)) {
                    moved = true
                    written = target
                }
            }
        } finally {
            if (!moved) temp.delete()
        }
        if (written != null) {
            written.setLastModified(System.currentTimeMillis())
            pruneCache(keep = written)
        }
        return written
    }

    private fun pruneCache(keep: File) {
        if (maxCacheBytes <= 0L) return
        synchronized(cacheLock) {
            val files = cacheDir.listFiles() ?: return
            val pngs = ArrayList<File>(files.size)
            var total = 0L
            for (file in files) {
                if (!file.isFile) continue
                if (file.name.endsWith(".png")) {
                    pngs.add(file)
                    total += file.length().coerceAtLeast(0L)
                }
            }
            if (total <= maxCacheBytes) return
            pngs.sortBy { it.lastModified() }
            for (file in pngs) {
                if (total <= maxCacheBytes) break
                if (file == keep) continue
                val len = file.length().coerceAtLeast(0L)
                if (file.delete()) {
                    total -= len
                }
            }
        }
    }

    companion object {
        private const val CACHE_VERSION = "v1"
        private const val MAX_MISS_CACHE = 512
        internal const val DEFAULT_MAX_CACHE_BYTES = 32L * 1024L * 1024L

        internal const val MAX_EMBEDDED_PNG_BYTES = 4L * 1024L * 1024L
        private const val PNG_MIN_BYTES = 57L // 8 sig + 25 IHDR + 12 IDAT + 12 IEND
        private const val MAX_PNG_DIMENSION = 4096
        private const val MAX_PNG_CHUNKS = 4096

        private const val NDS_HEADER_MIN = 0x6C
        private const val NDS_HEADER_READ = 0x200
        private const val NDS_BANNER_OFFSET_POS = 0x68
        private const val NDS_ICON_BITMAP_OFFSET = 0x20
        private const val NDS_ICON_PALETTE_OFFSET = 0x220
        private const val NDS_BANNER_MIN_BYTES = 0x240
        internal const val NDS_ICON_SIZE = 32
        internal const val NDS_UPSCALED_SIZE = 256
        private const val NDS_UPSCALE_FACTOR = NDS_UPSCALED_SIZE / NDS_ICON_SIZE
        private const val MAX_NDS_ROM_BYTES = 512L * 1024L * 1024L
        private const val MAX_ZIP_NDS_READ_BYTES = 128L * 1024L * 1024L
        private const val MAX_ZIP_ENTRIES = 1024
        private const val MAX_ZIP_CENTRAL_DIR_BYTES = 2L * 1024L * 1024L
        private const val ZIP_EOCD_MIN_SIZE = 22
        private const val ZIP_EOCD_MAX_SEARCH = 65_535 + ZIP_EOCD_MIN_SIZE
        private const val MAX_ZIP_EXPANSION_RATIO = 100L
        private const val ZIP_UNCONDITIONAL_ALLOW_BYTES = 1024L * 1024L

        private const val PBP_HEADER_SIZE = 40
        private const val PBP_SLOT_ICON0 = 1
        private const val PBP_SLOT_PIC1 = 4

        private const val ISO_SECTOR_SIZE = 2048L
        private const val ISO_PVD_START_SECTOR = 16L
        private const val ISO_MAX_VOLUME_DESCRIPTORS = 16
        private const val ISO_MAX_DIR_BYTES = 1024L * 1024L

        private val PNG_SIGNATURE =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        private data class IsoEntry(val lba: Long, val size: Long)

        private fun isPico8Cartridge(name: String): Boolean =
            name.endsWith(".p8.png", ignoreCase = true)

        private fun isNds(name: String): Boolean = name.endsWith(".nds", ignoreCase = true)

        private fun isZip(name: String): Boolean = name.endsWith(".zip", ignoreCase = true)

        private fun isPbp(name: String): Boolean = name.endsWith(".pbp", ignoreCase = true)

        private fun isIso(name: String): Boolean = name.endsWith(".iso", ignoreCase = true)

        private fun isPspSystem(folder: String?): Boolean {
            if (folder == null) return true
            val lower = folder.lowercase(Locale.ROOT)
            return lower == "psp" || lower.startsWith("psp")
        }

        private fun isNdsSystem(folder: String?): Boolean {
            if (folder == null) return true
            return RomHash.canonicalSystem(folder) == "nds"
        }

        internal fun supportsCoverName(name: String, systemFolder: String? = null): Boolean =
            when {
                isPico8Cartridge(name) -> true
                isNds(name) -> true
                isZip(name) -> isNdsSystem(systemFolder)
                isPbp(name) -> true
                isIso(name) -> isPspSystem(systemFolder)
                else -> false
            }

        internal fun supportsHeroName(name: String, systemFolder: String? = null): Boolean =
            when {
                isPbp(name) -> true
                isIso(name) -> isPspSystem(systemFolder)
                else -> false
            }

        internal fun cacheKey(rom: File, size: Long, mtime: Long, kind: Kind): String {
            val digest =
                try {
                    MessageDigest.getInstance("SHA-256")
                } catch (impossible: NoSuchAlgorithmException) {
                    throw AssertionError(impossible)
                }
            val raw = "$CACHE_VERSION\u0000${rom.absolutePath}\u0000$size\u0000$mtime\u0000${kind.tag}"
            val bytes = digest.digest(raw.toByteArray(Charsets.UTF_8))
            val out = StringBuilder(32)
            for (i in 0 until 16) {
                val v = bytes[i].toInt() and 0xFF
                out.append(Character.forDigit(v ushr 4, 16))
                out.append(Character.forDigit(v and 0x0F, 16))
            }
            return out.toString()
        }

        private fun isValidPngFile(file: File, size: Long): Boolean {
            if (size < PNG_MIN_BYTES || size > MAX_EMBEDDED_PNG_BYTES) return false
            val bytes = ByteArray(size.toInt())
            FileInputStream(file).use { input ->
                if (readFullyBounded(input, bytes, 0, bytes.size) != bytes.size) return false
            }
            return isValidPngPayload(bytes)
        }

        internal fun isValidPngPayload(bytes: ByteArray): Boolean {
            if (bytes.size < PNG_MIN_BYTES.toInt() || bytes.size.toLong() > MAX_EMBEDDED_PNG_BYTES) {
                return false
            }
            for (i in PNG_SIGNATURE.indices) {
                if (bytes[i] != PNG_SIGNATURE[i]) return false
            }
            var pos = 8
            var chunkIndex = 0
            var hasIdat = false
            while (pos + 12 <= bytes.size && chunkIndex < MAX_PNG_CHUNKS) {
                val len = be32(bytes, pos)
                if (len < 0) return false
                val dataStart = pos + 8
                val nextPos = dataStart.toLong() + len.toLong() + 4L
                if (nextPos > bytes.size.toLong()) return false
                val type0 = bytes[pos + 4]
                val type1 = bytes[pos + 5]
                val type2 = bytes[pos + 6]
                val type3 = bytes[pos + 7]
                if (chunkIndex == 0) {
                    if (
                        len != 13 ||
                            type0 != 'I'.code.toByte() ||
                            type1 != 'H'.code.toByte() ||
                            type2 != 'D'.code.toByte() ||
                            type3 != 'R'.code.toByte()
                    ) {
                        return false
                    }
                    val width = be32(bytes, dataStart)
                    val height = be32(bytes, dataStart + 4)
                    if (width !in 1..MAX_PNG_DIMENSION || height !in 1..MAX_PNG_DIMENSION) {
                        return false
                    }
                } else if (
                    type0 == 'I'.code.toByte() &&
                        type1 == 'D'.code.toByte() &&
                        type2 == 'A'.code.toByte() &&
                        type3 == 'T'.code.toByte()
                ) {
                    if (len > 0) hasIdat = true
                } else if (
                    type0 == 'I'.code.toByte() &&
                        type1 == 'E'.code.toByte() &&
                        type2 == 'N'.code.toByte() &&
                        type3 == 'D'.code.toByte()
                ) {
                    return len == 0 && hasIdat
                }
                pos = nextPos.toInt()
                chunkIndex++
            }
            return false
        }

        internal fun hasSafeZipCentralDirectory(zipFile: File): Boolean {
            RandomAccessFile(zipFile, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen < ZIP_EOCD_MIN_SIZE.toLong()) return false
                val readLen = minOf(fileLen, ZIP_EOCD_MAX_SEARCH.toLong()).toInt()
                val tail = ByteArray(readLen)
                raf.seek(fileLen - readLen)
                raf.readFully(tail)
                var eocdPos = -1
                var pos = readLen - ZIP_EOCD_MIN_SIZE
                while (pos >= 0) {
                    if (
                        tail[pos] == 0x50.toByte() &&
                            tail[pos + 1] == 0x4B.toByte() &&
                            tail[pos + 2] == 0x05.toByte() &&
                            tail[pos + 3] == 0x06.toByte()
                    ) {
                        // Reject ambiguous archives with multiple EOCD signatures in the tail.
                        if (eocdPos >= 0) return false
                        eocdPos = pos
                    }
                    pos--
                }
                if (eocdPos < 0) return false
                val commentLen = le16Unsigned(tail, eocdPos + 20)
                if (eocdPos + ZIP_EOCD_MIN_SIZE + commentLen != readLen) return false
                // Reject explicit ZIP64 End of Central Directory Locator (PK\x06\x07) immediately before EOCD,
                // reading directly from the file so even maximum-length 65,535-byte comments are covered.
                val locatorOffset = (fileLen - readLen.toLong()) + eocdPos.toLong() - 20L
                if (locatorOffset >= 0L) {
                    val locator = ByteArray(4)
                    raf.seek(locatorOffset)
                    raf.readFully(locator)
                    if (
                        locator[0] == 0x50.toByte() &&
                            locator[1] == 0x4B.toByte() &&
                            locator[2] == 0x06.toByte() &&
                            locator[3] == 0x07.toByte()
                    ) {
                        return false
                    }
                }
                val entriesOnDisk = le16Unsigned(tail, eocdPos + 8)
                val totalEntries = le16Unsigned(tail, eocdPos + 10)
                val cdSize = le32Unsigned(tail, eocdPos + 12)
                val cdOffset = le32Unsigned(tail, eocdPos + 16)
                if (
                    entriesOnDisk == 0xFFFF ||
                        totalEntries == 0xFFFF ||
                        cdSize == 0xFFFFFFFFL ||
                        cdOffset == 0xFFFFFFFFL
                ) {
                    return false
                }
                if (totalEntries == 0 || totalEntries > MAX_ZIP_ENTRIES) return false
                if (cdSize == 0L || cdSize > MAX_ZIP_CENTRAL_DIR_BYTES) return false
                if (cdOffset > fileLen || cdSize > fileLen - cdOffset) return false
                return true
            }
        }

        private fun extractNdsIconPng(rom: File): ByteArray? {
            RandomAccessFile(rom, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen < NDS_HEADER_MIN + NDS_BANNER_MIN_BYTES) return null
                val headerLen = minOf(fileLen, NDS_HEADER_READ.toLong()).toInt()
                val header = ByteArray(headerLen)
                raf.readFully(header)

                var base = 0L
                if (hasNdsCopierHeader(header)) {
                    if (fileLen < 512L + NDS_HEADER_MIN + NDS_BANNER_MIN_BYTES) return null
                    base = 512L
                    val shiftedLen = minOf(fileLen - base, NDS_HEADER_READ.toLong()).toInt()
                    val shifted = ByteArray(shiftedLen)
                    raf.seek(base)
                    raf.readFully(shifted)
                    System.arraycopy(shifted, 0, header, 0, shiftedLen)
                }

                val bannerOffset = le32Unsigned(header, NDS_BANNER_OFFSET_POS)
                if (bannerOffset < NDS_HEADER_MIN.toLong() || bannerOffset > MAX_NDS_ROM_BYTES) {
                    return null
                }
                val absOffset = base + bannerOffset
                if (absOffset < 0L || NDS_BANNER_MIN_BYTES.toLong() > fileLen - absOffset) {
                    return null
                }

                val banner = ByteArray(NDS_BANNER_MIN_BYTES)
                raf.seek(absOffset)
                raf.readFully(banner)
                val pixels = decodeNdsBannerIcon(banner) ?: return null
                return encodeScaledPng(pixels, NDS_ICON_SIZE, NDS_ICON_SIZE, NDS_UPSCALE_FACTOR)
            }
        }

        private fun extractZippedNdsIconPng(zipFile: File): ByteArray? {
            if (!hasSafeZipCentralDirectory(zipFile)) return null
            try {
                ZipFile(zipFile).use { zip ->
                    val entries = zip.entries()
                    var ndsEntry: ZipEntry? = null
                    var count = 0
                    while (entries.hasMoreElements()) {
                        if (++count > MAX_ZIP_ENTRIES) return null
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val normalized = entry.name.replace('\\', '/')
                        if (normalized.startsWith("__MACOSX/") || normalized.contains("/__MACOSX/")) {
                            continue
                        }
                        val leaf = normalized.substringAfterLast('/')
                        if (!isNds(leaf)) continue
                        if (ndsEntry != null) return null // Require a single .nds entry.
                        ndsEntry = entry
                    }
                    val entry = ndsEntry ?: return null
                    val declaredSize = entry.size
                    if (declaredSize > MAX_NDS_ROM_BYTES) return null
                    if (declaredSize in 0 until (NDS_HEADER_MIN + NDS_BANNER_MIN_BYTES)) return null

                    zip.getInputStream(entry).use { stream ->
                        val header = ByteArray(NDS_HEADER_READ)
                        val firstRead = readFullyBounded(stream, header, 0, header.size)
                        if (firstRead < NDS_HEADER_MIN) return null

                        var streamPos = firstRead.toLong()
                        var base = 0L
                        if (firstRead == NDS_HEADER_READ && hasNdsCopierHeader(header)) {
                            base = 512L
                            val secondRead = readFullyBounded(stream, header, 0, header.size)
                            if (secondRead < NDS_HEADER_MIN) return null
                            streamPos += secondRead.toLong()
                        }

                        val bannerOffset = le32Unsigned(header, NDS_BANNER_OFFSET_POS)
                        if (bannerOffset < NDS_HEADER_MIN.toLong() || bannerOffset > MAX_NDS_ROM_BYTES) {
                            return null
                        }
                        val targetEnd = base + bannerOffset + NDS_BANNER_MIN_BYTES.toLong()
                        if (targetEnd > MAX_ZIP_NDS_READ_BYTES) return null
                        if (declaredSize >= 0L && targetEnd > declaredSize) return null

                        val compressed = entry.compressedSize
                        if (compressed > 0L) {
                            val maxAllowed =
                                maxOf(ZIP_UNCONDITIONAL_ALLOW_BYTES, compressed * MAX_ZIP_EXPANSION_RATIO)
                            if (targetEnd > maxAllowed) return null
                        }

                        val bannerStart = base + bannerOffset
                        val banner = ByteArray(NDS_BANNER_MIN_BYTES)
                        var copied = 0

                        // If the banner starts within the bytes already buffered in `header`, copy overlap.
                        if (bannerStart < streamPos) {
                            val inBufStart = bannerOffset.toInt()
                            val available = minOf(banner.size, (streamPos - bannerStart).toInt())
                            System.arraycopy(header, inBufStart, banner, 0, available)
                            copied = available
                        } else if (bannerStart > streamPos) {
                            if (!discardExactly(stream, bannerStart - streamPos)) return null
                        }

                        val remaining = banner.size - copied
                        if (remaining > 0) {
                            if (readFullyBounded(stream, banner, copied, remaining) != remaining) {
                                return null
                            }
                        }
                        val pixels = decodeNdsBannerIcon(banner) ?: return null
                        return encodeScaledPng(pixels, NDS_ICON_SIZE, NDS_ICON_SIZE, NDS_UPSCALE_FACTOR)
                    }
                }
            } catch (_: ZipException) {
                return null
            }
        }

        private fun hasNdsCopierHeader(header: ByteArray): Boolean =
            header.size >= NDS_HEADER_READ &&
                le32(header, 0) == 0xea00002e.toInt() &&
                le32(header, 0xb0) == 0x00964644

        internal fun decodeNdsBannerIcon(banner: ByteArray): IntArray? {
            if (banner.size < NDS_BANNER_MIN_BYTES) return null
            val palette = IntArray(16)
            palette[0] = 0x00000000
            for (i in 1 until 16) {
                val rgb555 = le16Unsigned(banner, NDS_ICON_PALETTE_OFFSET + i * 2)
                val r5 = rgb555 and 0x1F
                val g5 = (rgb555 ushr 5) and 0x1F
                val b5 = (rgb555 ushr 10) and 0x1F
                val r = (r5 shl 3) or (r5 ushr 2)
                val g = (g5 shl 3) or (g5 ushr 2)
                val b = (b5 shl 3) or (b5 ushr 2)
                palette[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }

            val pixels = IntArray(NDS_ICON_SIZE * NDS_ICON_SIZE)
            var visible = false
            var pos = NDS_ICON_BITMAP_OFFSET
            for (tileY in 0 until 4) {
                for (tileX in 0 until 4) {
                    for (py in 0 until 8) {
                        val rowBase = (tileY * 8 + py) * NDS_ICON_SIZE + tileX * 8
                        for (pair in 0 until 4) {
                            val packed = banner[pos++].toInt() and 0xFF
                            val left = packed and 0x0F
                            val right = (packed ushr 4) and 0x0F
                            if (left != 0 || right != 0) visible = true
                            pixels[rowBase + pair * 2] = palette[left]
                            pixels[rowBase + pair * 2 + 1] = palette[right]
                        }
                    }
                }
            }
            return if (visible) pixels else null
        }

        private fun extractPbpPng(rom: File, kind: Kind): ByteArray? {
            val slot = if (kind == Kind.COVER) PBP_SLOT_ICON0 else PBP_SLOT_PIC1
            RandomAccessFile(rom, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen < PBP_HEADER_SIZE.toLong()) return null
                val hdr = ByteArray(PBP_HEADER_SIZE)
                raf.readFully(hdr)
                if (
                    hdr[0] != 0x00.toByte() ||
                        hdr[1] != 'P'.code.toByte() ||
                        hdr[2] != 'B'.code.toByte() ||
                        hdr[3] != 'P'.code.toByte()
                ) {
                    return null
                }
                val start = le32Unsigned(hdr, 8 + slot * 4)
                val end = le32Unsigned(hdr, 8 + (slot + 1) * 4)
                if (start < PBP_HEADER_SIZE.toLong() || end <= start || end > fileLen) return null
                val size = end - start
                if (size < PNG_MIN_BYTES || size > MAX_EMBEDDED_PNG_BYTES) return null

                val payload = ByteArray(size.toInt())
                raf.seek(start)
                raf.readFully(payload)
                return if (isValidPngPayload(payload)) payload else null
            }
        }

        private fun extractIsoPng(rom: File, kind: Kind): ByteArray? {
            val targetName = if (kind == Kind.COVER) "ICON0.PNG" else "PIC1.PNG"
            RandomAccessFile(rom, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen < (ISO_PVD_START_SECTOR + 1L) * ISO_SECTOR_SIZE) return null

                val pvd = ByteArray(ISO_SECTOR_SIZE.toInt())
                var foundPvd = false
                for (i in 0 until ISO_MAX_VOLUME_DESCRIPTORS) {
                    val sectorOffset = (ISO_PVD_START_SECTOR + i.toLong()) * ISO_SECTOR_SIZE
                    if (ISO_SECTOR_SIZE > fileLen - sectorOffset) break
                    raf.seek(sectorOffset)
                    raf.readFully(pvd)
                    if (
                        pvd[1] != 'C'.code.toByte() ||
                            pvd[2] != 'D'.code.toByte() ||
                            pvd[3] != '0'.code.toByte() ||
                            pvd[4] != '0'.code.toByte() ||
                            pvd[5] != '1'.code.toByte() ||
                            pvd[6] != 1.toByte()
                    ) {
                        return null
                    }
                    val type = pvd[0].toInt() and 0xFF
                    if (type == 1) {
                        foundPvd = true
                        break
                    }
                    if (type == 255) return null
                }
                if (!foundPvd) return null

                val blockSize = le16Unsigned(pvd, 128)
                if (blockSize != ISO_SECTOR_SIZE.toInt()) return null

                val rootRecLen = pvd[156].toInt() and 0xFF
                if (rootRecLen < 34) return null
                val rootFlags = pvd[156 + 25].toInt() and 0xFF
                if ((rootFlags and 0x02) == 0) return null
                val rootLba = le32Unsigned(pvd, 156 + 2)
                val rootSize = le32Unsigned(pvd, 156 + 10)

                val pspGameDir =
                    findIsoEntry(raf, fileLen, rootLba, rootSize, "PSP_GAME", expectDir = true)
                        ?: return null
                val artEntry =
                    findIsoEntry(raf, fileLen, pspGameDir.lba, pspGameDir.size, targetName, expectDir = false)
                        ?: return null

                if (artEntry.size < PNG_MIN_BYTES || artEntry.size > MAX_EMBEDDED_PNG_BYTES) return null
                if (artEntry.lba > fileLen / ISO_SECTOR_SIZE) return null
                val offset = artEntry.lba * ISO_SECTOR_SIZE
                if (artEntry.size > fileLen - offset) return null

                val payload = ByteArray(artEntry.size.toInt())
                raf.seek(offset)
                raf.readFully(payload)
                return if (isValidPngPayload(payload)) payload else null
            }
        }

        private fun findIsoEntry(
            raf: RandomAccessFile,
            fileLen: Long,
            dirLba: Long,
            dirSize: Long,
            targetName: String,
            expectDir: Boolean,
        ): IsoEntry? {
            if (dirSize <= 0L || dirSize > ISO_MAX_DIR_BYTES) return null
            if (dirLba > fileLen / ISO_SECTOR_SIZE) return null
            val dirStart = dirLba * ISO_SECTOR_SIZE
            if (dirSize > fileLen - dirStart) return null

            val sector = ByteArray(ISO_SECTOR_SIZE.toInt())
            var dirOffset = 0L
            while (dirOffset < dirSize) {
                val chunkLen = minOf(ISO_SECTOR_SIZE, dirSize - dirOffset).toInt()
                raf.seek(dirStart + dirOffset)
                raf.readFully(sector, 0, chunkLen)
                var pos = 0
                while (pos < chunkLen) {
                    val recLen = sector[pos].toInt() and 0xFF
                    if (recLen == 0) break // Remaining sector bytes are zero-padding.
                    if (recLen < 34 || pos + recLen > chunkLen) return null
                    val flags = sector[pos + 25].toInt() and 0xFF
                    val nameLen = sector[pos + 32].toInt() and 0xFF
                    if (33 + nameLen > recLen) return null
                    val isDir = (flags and 0x02) != 0
                    if (isDir == expectDir && nameLen > 0) {
                        val first = sector[pos + 33].toInt() and 0xFF
                        if (!(nameLen == 1 && (first == 0 || first == 1))) {
                            val rawName = String(sector, pos + 33, nameLen, Charsets.ISO_8859_1)
                            val cleanName = rawName.substringBefore(';').trimEnd('.')
                            if (cleanName.equals(targetName, ignoreCase = true)) {
                                return IsoEntry(
                                    lba = le32Unsigned(sector, pos + 2),
                                    size = le32Unsigned(sector, pos + 10),
                                )
                            }
                        }
                    }
                    pos += recLen
                }
                dirOffset += ISO_SECTOR_SIZE
            }
            return null
        }

        /** Encode an ARGB pixel array into a spec-compliant RGBA PNG with nearest-neighbor scaling. */
        internal fun encodeScaledPng(
            pixels: IntArray,
            width: Int,
            height: Int,
            scale: Int,
        ): ByteArray {
            val outW = width * scale
            val outH = height * scale
            val out = ByteArrayOutputStream(2048)
            out.write(PNG_SIGNATURE)

            val ihdr = ByteArray(13)
            putBe32(ihdr, 0, outW)
            putBe32(ihdr, 4, outH)
            ihdr[8] = 8 // bit depth
            ihdr[9] = 6 // color type: RGBA
            ihdr[10] = 0 // compression: deflate
            ihdr[11] = 0 // filter: adaptive
            ihdr[12] = 0 // interlace: none
            writePngChunk(out, "IHDR", ihdr)

            val compressed = ByteArrayOutputStream(1024)
            val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
            try {
                DeflaterOutputStream(compressed, deflater).use { zos ->
                    val rowBytes = ByteArray(1 + outW * 4)
                    rowBytes[0] = 0 // Filter type: None
                    for (sy in 0 until height) {
                        val srcRow = sy * width
                        var dst = 1
                        for (sx in 0 until width) {
                            val argb = pixels[srcRow + sx]
                            val r = ((argb ushr 16) and 0xFF).toByte()
                            val g = ((argb ushr 8) and 0xFF).toByte()
                            val b = (argb and 0xFF).toByte()
                            val a = ((argb ushr 24) and 0xFF).toByte()
                            for (repeat in 0 until scale) {
                                rowBytes[dst++] = r
                                rowBytes[dst++] = g
                                rowBytes[dst++] = b
                                rowBytes[dst++] = a
                            }
                        }
                        for (repeat in 0 until scale) {
                            zos.write(rowBytes)
                        }
                    }
                }
            } finally {
                deflater.end()
            }
            writePngChunk(out, "IDAT", compressed.toByteArray())
            writePngChunk(out, "IEND", ByteArray(0))
            return out.toByteArray()
        }

        private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
            val lenBuf = ByteArray(4)
            putBe32(lenBuf, 0, data.size)
            out.write(lenBuf)
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            out.write(typeBytes)
            out.write(data)
            val crc = CRC32()
            crc.update(typeBytes)
            crc.update(data)
            putBe32(lenBuf, 0, crc.value.toInt())
            out.write(lenBuf)
        }

        private fun readFullyBounded(input: InputStream, buf: ByteArray, off: Int, len: Int): Int {
            var total = 0
            while (total < len) {
                val n = input.read(buf, off + total, len - total)
                if (n < 0) break
                total += n
            }
            return total
        }

        private fun discardExactly(input: InputStream, count: Long): Boolean {
            val scratch = ByteArray(8192)
            var remaining = count
            while (remaining > 0L) {
                val toRead = minOf(remaining, scratch.size.toLong()).toInt()
                val n = input.read(scratch, 0, toRead)
                if (n < 0) return false
                remaining -= n.toLong()
            }
            return true
        }

        private fun le16Unsigned(buf: ByteArray, offset: Int): Int =
            (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

        private fun le32(buf: ByteArray, offset: Int): Int =
            (buf[offset].toInt() and 0xFF) or
                ((buf[offset + 1].toInt() and 0xFF) shl 8) or
                ((buf[offset + 2].toInt() and 0xFF) shl 16) or
                ((buf[offset + 3].toInt() and 0xFF) shl 24)

        private fun le32Unsigned(buf: ByteArray, offset: Int): Long =
            le32(buf, offset).toLong() and 0xFFFFFFFFL

        private fun be32(buf: ByteArray, offset: Int): Int =
            ((buf[offset].toInt() and 0xFF) shl 24) or
                ((buf[offset + 1].toInt() and 0xFF) shl 16) or
                ((buf[offset + 2].toInt() and 0xFF) shl 8) or
                (buf[offset + 3].toInt() and 0xFF)

        private fun putBe32(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value ushr 24).toByte()
            buf[offset + 1] = (value ushr 16).toByte()
            buf[offset + 2] = (value ushr 8).toByte()
            buf[offset + 3] = value.toByte()
        }
    }
}
