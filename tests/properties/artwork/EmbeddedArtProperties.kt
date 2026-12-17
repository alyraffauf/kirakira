package town.aly.kirakira

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import javax.imageio.ImageIO
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

/**
 * Model-based property tests for EmbeddedArt:
 * - Independent RGB555 + 4bpp tile reference model for NDS 32x32 -> 256x256 PNG extraction
 *   (with and without 512-byte copier headers).
 * - PBP (ICON0/PIC1) extraction & corrupt/truncated payload rejection without modifying ROMs.
 * - Stateful cache + negative-miss invalidation + byte-budget eviction + external-art precedence.
 */
object EmbeddedArtProperties {
    private fun rgb555ToArgb(color555: Int, transparent: Boolean): Int {
        if (transparent) return 0
        val r5 = color555 and 0x1F
        val g5 = (color555 ushr 5) and 0x1F
        val b5 = (color555 ushr 10) and 0x1F
        val r = (r5 shl 3) or (r5 ushr 2)
        val g = (g5 shl 3) or (g5 ushr 2)
        val b = (b5 shl 3) or (b5 ushr 2)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun buildNdsRom(
        seed: Int,
        copierHeader: Boolean,
        extraPad: Int,
    ): Pair<ByteArray, IntArray> {
        val rng = java.util.Random(seed.toLong())
        val palette = IntArray(16) { rng.nextInt(0x8000) }
        val indices = IntArray(32 * 32) { rng.nextInt(16) }
        val expected32 = IntArray(32 * 32) { idx ->
            val palIdx = indices[idx]
            rgb555ToArgb(palette[palIdx], transparent = palIdx == 0)
        }

        val prefix = if (copierHeader) 512 else 0
        val bannerOffset = 0x200 + (extraPad and 0x1FC)
        val totalSize = prefix + bannerOffset + 0x840
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        if (copierHeader) {
            buf.putInt(0x00, 0xea00002e.toInt())
            buf.putInt(0xb0, 0x00964644)
        }
        buf.putInt(prefix + 0x68, bannerOffset)

        val bannerBase = prefix + bannerOffset
        buf.putShort(bannerBase, 1) // banner version 1
        // Encode 4x4 tiles of 8x8 4bpp pixels at bannerBase + 0x20
        var off = bannerBase + 0x20
        for (ty in 0 until 4) {
            for (tx in 0 until 4) {
                for (py in 0 until 8) {
                    for (px in 0 until 8 step 2) {
                        val y = ty * 8 + py
                        val x = tx * 8 + px
                        val lo = indices[y * 32 + x] and 0x0F
                        val hi = indices[y * 32 + x + 1] and 0x0F
                        buf.put(off++, ((hi shl 4) or lo).toByte())
                    }
                }
            }
        }
        // Encode 16 RGB555 palette entries at bannerBase + 0x220
        for (i in 0 until 16) {
            buf.putShort(bannerBase + 0x220 + i * 2, palette[i].toShort())
        }
        return buf.array() to expected32
    }

    private fun samplePng(width: Int, height: Int, rgb: Int): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until height) {
            for (x in 0 until width) {
                img.setRGB(x, y, rgb)
            }
        }
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "png", out)
        return out.toByteArray()
    }

    private fun buildPbp(icon: ByteArray?, pic1: ByteArray?): ByteArray {
        val entries = arrayOfNulls<ByteArray>(8)
        entries[1] = icon
        entries[4] = pic1
        val offsets = IntArray(8)
        var cursor = 40
        for (i in 0 until 8) {
            offsets[i] = cursor
            cursor += entries[i]?.size ?: 0
        }
        val buf = ByteBuffer.allocate(cursor).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(byteArrayOf(0x00, 'P'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte()))
        buf.putInt(0x00010000)
        for (o in offsets) buf.putInt(o)
        for (e in entries) {
            if (e != null) buf.put(e)
        }
        return buf.array()
    }

    private enum class CacheOp {
        RESOLVE_COVER,
        RESOLVE_HERO,
        SET_EXTERNAL_COVER,
        CLEAR_EXTERNAL_COVER,
        REWRITE_VALID_ROM,
        CORRUPT_ROM,
    }

    private data class CacheStep(val op: CacheOp, val romIdx: Int, val variant: Int)

    fun run(seed: Long, cases: Int) {
        val work = Files.createTempDirectory("kirakira-embedded-prop").toFile()
        try {
            val ndsCases = minOf(cases, 120)
            // 1. NDS tile/palette decoder matches independent reference pixel-for-pixel across random icons.
            qt()
                .withFixedSeed(seed)
                .withExamples(ndsCases)
                .forAll(
                    integers().all(),
                    booleans().all(),
                    integers().between(0, 256),
                )
                .checkAssert { iconSeed, copier, pad ->
                    val cache = File(work, "nds-cache-${iconSeed and 0x7FFFFFFF}").apply { mkdirs() }
                    val extractor = EmbeddedArt(cache, encodeIcon = HostImages::encodeIcon)
                    val (bytes, expected32) = buildNdsRom(iconSeed, copier, pad)
                    val rom = File(work, "rom_${iconSeed and 0x7FFFFFFF}_${if (copier) 1 else 0}.nds")
                    rom.writeBytes(bytes)
                    val originalSize = rom.length()
                    try {
                        val png = checkNotNull(extractor.resolve(rom, EmbeddedArt.Kind.COVER)) {
                            "Failed to extract valid NDS icon (copier=$copier, pad=$pad)"
                        }
                        check(rom.length() == originalSize) { "Extractor modified ROM file" }
                        val decoded = checkNotNull(ImageIO.read(png)) { "Extracted PNG failed to decode" }
                        check(decoded.width == 256 && decoded.height == 256) {
                            "Expected 256x256, got ${decoded.width}x${decoded.height}"
                        }
                        // Check every 8x8 block's corners and center against the 32x32 reference model.
                        for (y in 0 until 32) {
                            for (x in 0 until 32) {
                                val exp = expected32[y * 32 + x]
                                val baseX = x * 8
                                val baseY = y * 8
                                val c0 = decoded.getRGB(baseX, baseY)
                                val c1 = decoded.getRGB(baseX + 7, baseY + 7)
                                val cm = decoded.getRGB(baseX + 3, baseY + 4)
                                check(c0 == exp && c1 == exp && cm == exp) {
                                    "Pixel mismatch at ($x,$y): expected=${Integer.toHexString(exp)} got=${Integer.toHexString(c0)}"
                                }
                            }
                        }
                    } finally {
                        rom.delete()
                        cache.deleteRecursively()
                    }
                }

            // 2. PBP extraction + corrupt payload rejection property.
            val pbpCases = minOf(cases, 200)
            val validPngA = samplePng(8, 8, 0xFF336699.toInt())
            val validPngB = samplePng(12, 6, 0xFFCC5522.toInt())
            val truncatedPng = validPngA.copyOf(33) // IHDR only, missing IDAT/IEND
            val garbageBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
            val payloadGen = integers().between(0, 3)

            qt()
                .withFixedSeed(seed xor 0x1357L)
                .withExamples(pbpCases)
                .forAll(payloadGen, payloadGen, integers().between(0, 1000))
                .checkAssert { iconKind, picKind, idx ->
                    fun payloadFor(k: Int): ByteArray? =
                        when (k) {
                            0 -> null
                            1 -> validPngA
                            2 -> truncatedPng
                            else -> garbageBytes
                        }
                    val icon = payloadFor(iconKind)
                    val pic = if (picKind == 1) validPngB else payloadFor(picKind)
                    val cache = File(work, "pbp-cache-$idx").apply { mkdirs() }
                    val rom = File(work, "game_$idx.pbp")
                    rom.writeBytes(buildPbp(icon, pic))
                    try {
                        val extractor = EmbeddedArt(cache, encodeIcon = HostImages::encodeIcon)
                        val cover = extractor.resolve(rom, EmbeddedArt.Kind.COVER)
                        val hero = extractor.resolve(rom, EmbeddedArt.Kind.HERO)
                        if (iconKind == 1) {
                            check(cover != null && cover.readBytes().contentEquals(validPngA)) {
                                "Valid PBP ICON0 mismatch"
                            }
                        } else {
                            check(cover == null) { "Invalid PBP ICON0 (kind=$iconKind) must return null" }
                        }
                        if (picKind == 1) {
                            check(hero != null && hero.readBytes().contentEquals(validPngB)) {
                                "Valid PBP PIC1 mismatch"
                            }
                        } else {
                            check(hero == null) { "Invalid PBP PIC1 (kind=$picKind) must return null" }
                        }
                    } finally {
                        rom.delete()
                        cache.deleteRecursively()
                    }
                }

            // 3. Stateful cache, external-art precedence, miss invalidation, and byte-budget eviction.
            val stepGen =
                arbitrary()
                    .enumValues(CacheOp::class.java)
                    .zip(integers().between(0, 3), integers().between(1, 50)) { op, r, v ->
                        CacheStep(op, r, v)
                    }
            val pspSystem =
                Platform("psp", "PSP", "psp", "pbp iso", emptyMap(), Fixtures.catalog())

            qt()
                .withFixedSeed(seed xor 0x2468L)
                .withExamples(minOf(cases, 100))
                .forAll(lists().of(stepGen).ofSizeBetween(5, 30))
                .checkAssert { trace ->
                    val dir = Files.createTempDirectory(work.toPath(), "cache-sm").toFile()
                    val cacheDir = File(dir, "cache")
                    val maxBudget = 1200L
                    val extractor = EmbeddedArt(cacheDir, maxCacheBytes = maxBudget, encodeIcon = HostImages::encodeIcon)
                    val extCover = File(dir, "ext.png").apply { writeBytes(validPngA) }
                    val roms = Array(4) { i -> File(dir, "g$i.pbp") }
                    val entries = Array(4) { i -> Entry(pspSystem, roms[i], emptyMap()) }
                    val validState = BooleanArray(4)
                    val hasExtCover = BooleanArray(4)
                    var clockMtime = 1_700_000_000_000L

                    for (i in 0 until 4) {
                        roms[i].writeBytes(buildPbp(validPngA, validPngB))
                        roms[i].setLastModified(clockMtime)
                        validState[i] = true
                    }
                    try {
                        for (step in trace) {
                            val idx = step.romIdx
                            val rom = roms[idx]
                            val entry = entries[idx]
                            when (step.op) {
                                CacheOp.RESOLVE_COVER -> {
                                    val got = extractor.coverFor(entry)
                                    when {
                                        hasExtCover[idx] ->
                                            check(got == extCover) { "External cover must always win" }
                                        validState[idx] ->
                                            check(got != null && got.isFile) { "Expected embedded cover" }
                                        else ->
                                            check(got == null) { "Corrupt ROM must not produce cover" }
                                    }
                                }
                                CacheOp.RESOLVE_HERO -> {
                                    val got = extractor.heroFor(entry)
                                    if (validState[idx]) {
                                        check(got != null && got.isFile) { "Expected embedded hero" }
                                    } else {
                                        check(got == null) { "Corrupt ROM must not produce hero" }
                                    }
                                }
                                CacheOp.SET_EXTERNAL_COVER -> {
                                    entry.cover = extCover
                                    hasExtCover[idx] = true
                                }
                                CacheOp.CLEAR_EXTERNAL_COVER -> {
                                    entry.cover = null
                                    hasExtCover[idx] = false
                                }
                                CacheOp.REWRITE_VALID_ROM -> {
                                    clockMtime += 2_000L
                                    val png = samplePng(8, 8, (0xFF000000L or (step.variant * 12345L)).toInt())
                                    rom.writeBytes(buildPbp(png, validPngB))
                                    rom.setLastModified(clockMtime)
                                    validState[idx] = true
                                }
                                CacheOp.CORRUPT_ROM -> {
                                    clockMtime += 2_000L
                                    rom.writeBytes(byteArrayOf(0x00, 0x01, 0x02))
                                    rom.setLastModified(clockMtime)
                                    validState[idx] = false
                                }
                            }
                            // Disk cache must remain bounded after writes.
                            if (cacheDir.isDirectory) {
                                val files = cacheDir.listFiles()?.filter { it.isFile }.orEmpty()
                                val totalBytes = files.sumOf { it.length() }
                                if (files.size > 1) {
                                    check(totalBytes <= maxBudget) {
                                        "Cache exceeded budget: $totalBytes > $maxBudget (${files.size} files)"
                                    }
                                }
                            }
                        }
                    } finally {
                        dir.deleteRecursively()
                    }
                }
        } finally {
            work.deleteRecursively()
        }
    }
}
