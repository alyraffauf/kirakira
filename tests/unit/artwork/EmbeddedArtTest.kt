package town.aly.kirakira

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import org.kxml2.io.KXmlParser

object EmbeddedArtTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val root = Files.createTempDirectory("kirakira-embedded-art").toFile()
        try {
            testNdsRawAndPixelDecoding(root)
            testNdsZippedAndZipBombs(root)
            testPico8Cartridge(root)
            testPbpExtractionAndBounds(root)
            testIso9660ExtractionAndBounds(root)
            testCacheInvalidationAndRomDirSafety(root)
            testExternalArtworkPrecedence(root)
            println("Embedded ROM artwork extraction, bounds, caching and precedence checks passed")
        } finally {
            root.deleteRecursively()
        }
    }

    private fun testNdsRawAndPixelDecoding(root: File) {
        val romDir = File(root, "nds-roms").apply { mkdirs() }
        val cacheDir = File(root, "nds-cache")
        val art = EmbeddedArt(cacheDir, encodeIcon = HostImages::encodeIcon)

        // Build a 32x32 4-bit indexed pattern covering all 4x4 tiles, palette index 0 transparency
        // (with non-zero RGB bytes in slot 0 to prove slot 0 is forced transparent), and distinct
        // RGB555 entries in slots 1..15.
        val paletteRgb555 = IntArray(16)
        paletteRgb555[0] = rgb555(31, 31, 31) // Must STILL decode as transparent (alpha 0)
        paletteRgb555[1] = rgb555(31, 0, 0)   // Pure red -> #FFFF0000
        paletteRgb555[2] = rgb555(0, 31, 0)   // Pure green -> #FF00FF00
        paletteRgb555[3] = rgb555(0, 0, 31)   // Pure blue -> #FF0000FF
        paletteRgb555[4] = rgb555(16, 8, 24) or 0x8000 // Bit 15 set -> ignored, still opaque

        val grid = IntArray(32 * 32)
        grid[0 * 32 + 0] = 0 // Top-left of tile (0, 0): transparent
        grid[0 * 32 + 1] = 1 // Low/high nibble pair check: right pixel red
        grid[1 * 32 + 0] = 2 // Tile (0, 0) row 1 col 0: green
        grid[0 * 32 + 8] = 3 // Tile (1, 0) origin: blue
        grid[8 * 32 + 0] = 4 // Tile (0, 1) origin: custom RGB555 with bit 15 set
        grid[31 * 32 + 31] = 1 // Bottom-right of tile (3, 3): red

        val rom = File(romDir, "TestGame.nds")
        rom.writeBytes(buildNdsRom(bannerOffset = 0x200, grid = grid, paletteRgb555 = paletteRgb555))

        val romFilesBefore = romDir.listFiles()?.map { it.name }?.sorted()
        val cover = checkNotNull(art.resolve(rom, EmbeddedArt.Kind.COVER)) {
            "Expected NDS embedded cover"
        }
        check(cover.parentFile == cacheDir) { "Extracted PNG must live in private cache dir" }
        check(romDir.listFiles()?.map { it.name }?.sorted() == romFilesBefore) {
            "ROM directory must never be written to"
        }
        check(art.resolve(rom, EmbeddedArt.Kind.HERO) == null) {
            "NDS ROMs must not report embedded hero art"
        }

        val img = checkNotNull(ImageIO.read(cover)) { "Output NDS PNG must decode cleanly" }
        check(img.width == EmbeddedArt.NDS_UPSCALED_SIZE && img.height == EmbeddedArt.NDS_UPSCALED_SIZE) {
            "Expected ${EmbeddedArt.NDS_UPSCALED_SIZE}x${EmbeddedArt.NDS_UPSCALED_SIZE}, got ${img.width}x${img.height}"
        }
        val scale = EmbeddedArt.NDS_UPSCALED_SIZE / EmbeddedArt.NDS_ICON_SIZE
        // Verify sharp nearest-neighbor 8x8 blocks (every pixel inside the block matches exactly).
        fun checkBlock(srcX: Int, srcY: Int, expectedArgb: Int) {
            for (dy in 0 until scale) {
                for (dx in 0 until scale) {
                    val actual = img.getRGB(srcX * scale + dx, srcY * scale + dy)
                    check(actual == expectedArgb) {
                        "Pixel ($srcX,$srcY) block+($dx,$dy): expected 0x${expectedArgb.toUInt().toString(16)}, got 0x${actual.toUInt().toString(16)}"
                    }
                }
            }
        }
        checkBlock(0, 0, 0x00000000)
        checkBlock(1, 0, 0xFFFF0000.toInt())
        checkBlock(0, 1, 0xFF00FF00.toInt())
        checkBlock(8, 0, 0xFF0000FF.toInt())
        val expectedCustom =
            (0xFF shl 24) or
                (((16 shl 3) or (16 ushr 2)) shl 16) or
                (((8 shl 3) or (8 ushr 2)) shl 8) or
                ((24 shl 3) or (24 ushr 2))
        checkBlock(0, 8, expectedCustom)
        checkBlock(31, 31, 0xFFFF0000.toInt())

        // Optional 512-byte copier header (SuperCard/DSi style) shifts the NDS header by 512 bytes.
        val copierRom = File(romDir, "Copier.nds")
        copierRom.writeBytes(
            buildNdsRom(bannerOffset = 0x200, grid = grid, paletteRgb555 = paletteRgb555, copierHeader = true)
        )
        val copierCover = checkNotNull(art.resolve(copierRom, EmbeddedArt.Kind.COVER)) {
            "Expected NDS with 512-byte copier header to extract"
        }
        val copierImg = checkNotNull(ImageIO.read(copierCover))
        check(copierImg.getRGB(1 * scale, 0) == 0xFFFF0000.toInt())

        // Malformed / edge-case NDS files must safely return null.
        val zeroOffset = File(romDir, "NoBanner.nds").apply {
            writeBytes(buildNdsRom(bannerOffset = 0, grid = grid, paletteRgb555 = paletteRgb555))
        }
        check(art.resolve(zeroOffset, EmbeddedArt.Kind.COVER) == null)

        val oobOffset = File(romDir, "OobBanner.nds").apply {
            val bytes = ByteArray(0x400)
            putLe32(bytes, 0x68, 0x9000)
            writeBytes(bytes)
        }
        check(art.resolve(oobOffset, EmbeddedArt.Kind.COVER) == null)

        val highBitOffset = File(romDir, "HighBit.nds").apply {
            val bytes = ByteArray(0x400)
            putLe32(bytes, 0x68, 0x80000000.toInt())
            writeBytes(bytes)
        }
        check(art.resolve(highBitOffset, EmbeddedArt.Kind.COVER) == null)

        val truncatedHeader = File(romDir, "Tiny.nds").apply { writeBytes(ByteArray(32)) }
        check(art.resolve(truncatedHeader, EmbeddedArt.Kind.COVER) == null)

        val truncatedBanner = File(romDir, "TruncBanner.nds").apply {
            val full = buildNdsRom(bannerOffset = 0x200, grid = grid, paletteRgb555 = paletteRgb555)
            writeBytes(full.copyOf(0x200 + 0x100))
        }
        check(art.resolve(truncatedBanner, EmbeddedArt.Kind.COVER) == null)

        val blankIcon = File(romDir, "BlankIcon.nds").apply {
            writeBytes(buildNdsRom(bannerOffset = 0x200, grid = IntArray(32 * 32), paletteRgb555 = paletteRgb555))
        }
        check(art.resolve(blankIcon, EmbeddedArt.Kind.COVER) == null) {
            "All-transparent NDS icon should fall back to null"
        }
    }

    private fun testNdsZippedAndZipBombs(root: File) {
        val romDir = File(root, "nds-zips").apply { mkdirs() }
        val cacheDir = File(root, "nds-zip-cache")
        val art = EmbeddedArt(cacheDir, encodeIcon = HostImages::encodeIcon)

        val paletteRgb555 = IntArray(16).apply { this[1] = rgb555(0, 31, 31) }
        val grid = IntArray(32 * 32).apply { this[0] = 1 }
        val validNds = buildNdsRom(bannerOffset = 0x200, grid = grid, paletteRgb555 = paletteRgb555)

        // Single .nds in zip (+ ignored __MACOSX metadata sidecar) succeeds.
        val goodZip = File(romDir, "Single.zip")
        writeZip(
            goodZip,
            listOf(
                "__MACOSX/._Game.nds" to ByteArray(64),
                "subdir/Game.nds" to validNds,
                "readme.txt" to "hello".toByteArray(),
            ),
        )
        val cover = checkNotNull(art.resolve(goodZip, EmbeddedArt.Kind.COVER)) {
            "Single .nds inside .zip should extract"
        }
        val img = checkNotNull(ImageIO.read(cover))
        check(img.getRGB(0, 0) == 0xFF00FFFF.toInt()) { "Zipped NDS cyan pixel mismatch" }

        // Banner starting inside the initial 512-byte buffered header read (e.g. offset 0x100).
        val earlyBannerNds = buildNdsRom(bannerOffset = 0x100, grid = grid, paletteRgb555 = paletteRgb555)
        val earlyZip = File(romDir, "EarlyBanner.zip")
        writeZip(earlyZip, listOf("Early.nds" to earlyBannerNds))
        val earlyCover = checkNotNull(art.resolve(earlyZip, EmbeddedArt.Kind.COVER)) {
            "Zipped NDS with banner inside first 512 bytes should extract"
        }
        check(ImageIO.read(earlyCover).getRGB(0, 0) == 0xFF00FFFF.toInt())

        // Multiple .nds entries in one zip must be rejected.
        val multiZip = File(romDir, "Multi.zip")
        writeZip(multiZip, listOf("A.nds" to validNds, "B.nds" to validNds))
        check(art.resolve(multiZip, EmbeddedArt.Kind.COVER) == null)

        // Zip with no .nds must be rejected.
        val noNdsZip = File(romDir, "NoNds.zip")
        writeZip(noNdsZip, listOf("Game.gba" to ByteArray(1024)))
        check(art.resolve(noNdsZip, EmbeddedArt.Kind.COVER) == null)

        // Corrupt zip must be rejected.
        val corruptZip = File(romDir, "Corrupt.zip").apply { writeText("not a zip file") }
        check(art.resolve(corruptZip, EmbeddedArt.Kind.COVER) == null)

        // Zip bomb guard: highly-compressed 4 MB of zeros with banner offset at 3 MB (>100x ratio)
        // must be rejected cleanly without decompressing megabytes.
        val bombZip = File(romDir, "Bomb.zip")
        val bombPayload = ByteArray(4 * 1024 * 1024)
        putLe32(bombPayload, 0x68, 3 * 1024 * 1024)
        writeZip(bombZip, listOf("Bomb.nds" to bombPayload), compressionLevel = Deflater.BEST_COMPRESSION)
        check(art.resolve(bombZip, EmbeddedArt.Kind.COVER) == null) {
            "Zip bomb expansion ratio must be rejected"
        }

        // System-aware UI-thread check: GBA zips are skipped, NDS zips are candidates.
        val gbaZipEntry = Entry(Fixtures.ADVANCE, File(romDir, "GbaGame.zip"), emptyMap())
        val ndsZipEntry = Entry(Fixtures.DS, goodZip, emptyMap())
        check(!art.mayHaveCover(gbaZipEntry)) { "GBA zips should not trigger NDS zip inspection" }
        check(art.mayHaveCover(ndsZipEntry)) { "NDS zips should be eligible for embedded cover" }
    }

    private fun testPico8Cartridge(root: File) {
        val romDir = File(root, "pico8").apply { mkdirs() }
        val cacheDir = File(root, "pico8-cache")
        val art = EmbeddedArt(cacheDir, encodeIcon = HostImages::encodeIcon)

        val validPng = makeSolidPng(16, 20, 0xFF3366CC.toInt())
        val cart = File(romDir, "Celeste.p8.png").apply { writeBytes(validPng) }
        val upperCart = File(romDir, "UPPER.P8.PNG").apply { writeBytes(validPng) }

        val resolved = checkNotNull(art.resolve(cart, EmbeddedArt.Kind.COVER)) {
            "Valid .p8.png should resolve directly"
        }
        check(resolved == cart) { ".p8.png should be used directly without copying to cache" }
        check(!cacheDir.exists()) { ".p8.png must not create cache files" }
        check(art.resolve(cart, EmbeddedArt.Kind.HERO) == null) {
            ".p8.png should only provide fallback cover, not hero"
        }
        check(art.resolve(upperCart, EmbeddedArt.Kind.COVER) == upperCart)

        // Non-PNG masquerading as .p8.png must be rejected.
        val fakeCart = File(romDir, "Fake.p8.png").apply { writeText("definitely not a png") }
        check(art.resolve(fakeCart, EmbeddedArt.Kind.COVER) == null)

        // Truncated PNG header must be rejected.
        val truncCart = File(romDir, "Trunc.p8.png").apply { writeBytes(validPng.copyOf(16)) }
        check(art.resolve(truncCart, EmbeddedArt.Kind.COVER) == null)

        // Oversized .p8.png (> 4 MB) must be rejected.
        val hugeCart = File(romDir, "Huge.p8.png").apply {
            val bytes = ByteArray((EmbeddedArt.MAX_EMBEDDED_PNG_BYTES + 1024).toInt())
            System.arraycopy(validPng, 0, bytes, 0, validPng.size)
            writeBytes(bytes)
        }
        check(art.resolve(hugeCart, EmbeddedArt.Kind.COVER) == null)

        // Verify Platform.playable supports compound .p8.png extensions without requiring plain .png.
        val catalog = Fixtures.catalog()
        java.io.ByteArrayInputStream(
                """
                <systemList>
                  <system>
                    <name>pico8</name>
                    <fullname>PICO-8</fullname>
                    <path>%ROMPATH%/pico8</path>
                    <extension>.p8 .p8.png</extension>
                    <command label="FAKE-08">%EMULATOR_RETROARCH% %ROM%</command>
                  </system>
                </systemList>
                """
                    .toByteArray()
            )
            .use { catalog.read(it, KXmlParser()) }
        val pico8 = catalog.systems.getValue("pico8")
        check(pico8.playable("Celeste.p8.png")) { "Platform.playable must accept .p8.png" }
        check(pico8.playable("UPPER.P8.PNG")) { "Platform.playable must accept .P8.PNG" }
        check(!pico8.playable("cover.png")) { "Platform.playable must not accept plain .png" }
    }

    private fun testPbpExtractionAndBounds(root: File) {
        val romDir = File(root, "pbp").apply { mkdirs() }
        val cacheDir = File(root, "pbp-cache")
        val art = EmbeddedArt(cacheDir, encodeIcon = HostImages::encodeIcon)

        val iconPng = makeSolidPng(14, 8, 0xFFEE4422.toInt())
        val pic1Png = makeSolidPng(48, 27, 0xFF2288EE.toInt())

        val validPbp = File(romDir, "Eboot.pbp").apply {
            writeBytes(buildPbp(icon0 = iconPng, pic1 = pic1Png))
        }
        val cover = checkNotNull(art.resolve(validPbp, EmbeddedArt.Kind.COVER)) { "Expected PBP ICON0.PNG" }
        val hero = checkNotNull(art.resolve(validPbp, EmbeddedArt.Kind.HERO)) { "Expected PBP PIC1.PNG" }
        check(cover.parentFile == cacheDir && hero.parentFile == cacheDir)
        check(cover.readBytes().contentEquals(iconPng)) { "PBP cover bytes must match ICON0.PNG" }
        check(hero.readBytes().contentEquals(pic1Png)) { "PBP hero bytes must match PIC1.PNG" }

        // Only ICON0 present (PIC1 empty) -> cover succeeds, hero is null.
        val iconOnlyPbp = File(romDir, "IconOnly.pbp").apply {
            writeBytes(buildPbp(icon0 = iconPng, pic1 = ByteArray(0)))
        }
        check(art.resolve(iconOnlyPbp, EmbeddedArt.Kind.COVER)?.readBytes()?.contentEquals(iconPng) == true)
        check(art.resolve(iconOnlyPbp, EmbeddedArt.Kind.HERO) == null)

        // Only PIC1 present (ICON0 empty) -> cover is null, hero succeeds.
        val heroOnlyPbp = File(romDir, "HeroOnly.pbp").apply {
            writeBytes(buildPbp(icon0 = ByteArray(0), pic1 = pic1Png))
        }
        check(art.resolve(heroOnlyPbp, EmbeddedArt.Kind.COVER) == null)
        check(art.resolve(heroOnlyPbp, EmbeddedArt.Kind.HERO)?.readBytes()?.contentEquals(pic1Png) == true)

        // Bad magic -> null.
        val badMagic = File(romDir, "BadMagic.pbp").apply {
            val bytes = buildPbp(icon0 = iconPng, pic1 = pic1Png)
            bytes[0] = 'X'.code.toByte()
            writeBytes(bytes)
        }
        check(art.resolve(badMagic, EmbeddedArt.Kind.COVER) == null)

        // Truncated header -> null.
        val truncPbp = File(romDir, "Trunc.pbp").apply { writeBytes(ByteArray(24)) }
        check(art.resolve(truncPbp, EmbeddedArt.Kind.COVER) == null)

        // Reversed / out-of-bounds offsets -> null.
        val badOffsets = File(romDir, "BadOffsets.pbp").apply {
            val bytes = ByteArray(128)
            bytes[0] = 0
            bytes[1] = 'P'.code.toByte()
            bytes[2] = 'B'.code.toByte()
            bytes[3] = 'P'.code.toByte()
            putLe32(bytes, 8 + 1 * 4, 80)
            putLe32(bytes, 8 + 2 * 4, 60) // end < start
            putLe32(bytes, 8 + 4 * 4, 60)
            putLe32(bytes, 8 + 5 * 4, 99999) // end > fileLen
            writeBytes(bytes)
        }
        check(art.resolve(badOffsets, EmbeddedArt.Kind.COVER) == null)
        check(art.resolve(badOffsets, EmbeddedArt.Kind.HERO) == null)

        // Non-PNG payload inside ICON0 slot -> rejected.
        val nonPngPbp = File(romDir, "NonPng.pbp").apply {
            writeBytes(buildPbp(icon0 = ByteArray(64) { 0x42 }, pic1 = pic1Png))
        }
        check(art.resolve(nonPngPbp, EmbeddedArt.Kind.COVER) == null)
        check(art.resolve(nonPngPbp, EmbeddedArt.Kind.HERO) != null)

        // Oversized entry (> 4 MB) -> rejected.
        val oversizedPbp = File(romDir, "Oversized.pbp").apply {
            val huge = ByteArray((EmbeddedArt.MAX_EMBEDDED_PNG_BYTES + 64).toInt())
            System.arraycopy(iconPng, 0, huge, 0, iconPng.size)
            writeBytes(buildPbp(icon0 = huge, pic1 = ByteArray(0)))
        }
        check(art.resolve(oversizedPbp, EmbeddedArt.Kind.COVER) == null)
    }

    private fun testIso9660ExtractionAndBounds(root: File) {
        val romDir = File(root, "iso").apply { mkdirs() }
        val cacheDir = File(root, "iso-cache")
        val art = EmbeddedArt(cacheDir, encodeIcon = HostImages::encodeIcon)

        val iconPng = makeSolidPng(16, 9, 0xFF11AA55.toInt())
        val pic1Png = makeSolidPng(32, 18, 0xFF9933CC.toInt())

        // Standard PSP UMD ISO with PVD at sector 16 and PSP_GAME/{ICON0.PNG;1, PIC1.PNG;1}.
        val pspIso = File(romDir, "Game.iso")
        writePspIso(pspIso, icon0 = iconPng, pic1 = pic1Png)

        val cover = checkNotNull(art.resolve(pspIso, EmbeddedArt.Kind.COVER)) { "Expected ISO ICON0.PNG" }
        val hero = checkNotNull(art.resolve(pspIso, EmbeddedArt.Kind.HERO)) { "Expected ISO PIC1.PNG" }
        check(cover.readBytes().contentEquals(iconPng)) { "ISO cover bytes must match ICON0.PNG" }
        check(hero.readBytes().contentEquals(pic1Png)) { "ISO hero bytes must match PIC1.PNG" }

        // Multi-descriptor ISO (Boot record at sector 16, PVD at sector 17) AND multi-sector
        // PSP_GAME directory where ICON0.PNG lives in the second directory sector after zero-padding.
        val multiSectorIso = File(romDir, "MultiSector.iso")
        writePspIso(
            multiSectorIso,
            icon0 = iconPng,
            pic1 = pic1Png,
            pvdSector = 17,
            padDirAcrossSectors = true,
        )
        check(art.resolve(multiSectorIso, EmbeddedArt.Kind.COVER)?.readBytes()?.contentEquals(iconPng) == true) {
            "Multi-descriptor / multi-sector ISO cover failed"
        }
        check(art.resolve(multiSectorIso, EmbeddedArt.Kind.HERO)?.readBytes()?.contentEquals(pic1Png) == true) {
            "Multi-descriptor / multi-sector ISO hero failed"
        }

        // Non-PSP ISO (valid CD001 PVD, no PSP_GAME directory) -> null.
        val nonPspIso = File(romDir, "NonPsp.iso")
        writePspIso(nonPspIso, icon0 = null, pic1 = null, includePspGameDir = false)
        check(art.resolve(nonPspIso, EmbeddedArt.Kind.COVER) == null)
        check(art.resolve(nonPspIso, EmbeddedArt.Kind.HERO) == null)

        // Truncated ISO smaller than sector 17 -> null.
        val tinyIso = File(romDir, "Tiny.iso").apply { writeBytes(ByteArray(4096)) }
        check(art.resolve(tinyIso, EmbeddedArt.Kind.COVER) == null)

        // Bad sector 16 magic -> null.
        val badMagicIso = File(romDir, "BadMagic.iso").apply { writeBytes(ByteArray(20 * 2048)) }
        check(art.resolve(badMagicIso, EmbeddedArt.Kind.COVER) == null)

        // Out-of-bounds / integer-overflow LBA (0xFFFFFFFF) in ICON0 directory record -> null.
        val overflowIso = File(romDir, "OverflowLba.iso")
        writePspIso(overflowIso, icon0 = iconPng, pic1 = pic1Png, corruptIconLba = 0xFFFFFFFFL)
        check(art.resolve(overflowIso, EmbeddedArt.Kind.COVER) == null) {
            "Out-of-bounds 0xFFFFFFFF LBA must be rejected"
        }
        check(art.resolve(overflowIso, EmbeddedArt.Kind.HERO)?.readBytes()?.contentEquals(pic1Png) == true)

        // Non-PNG payload inside ICON0.PNG -> rejected.
        val nonPngIso = File(romDir, "NonPng.iso")
        writePspIso(nonPngIso, icon0 = ByteArray(128) { 0x55 }, pic1 = pic1Png)
        check(art.resolve(nonPngIso, EmbeddedArt.Kind.COVER) == null)
        check(art.resolve(nonPngIso, EmbeddedArt.Kind.HERO) != null)
    }

    private fun testCacheInvalidationAndRomDirSafety(root: File) {
        val romDir = File(root, "cache-roms").apply { mkdirs() }
        val cacheDir = File(root, "cache-store")
        val art = EmbeddedArt(cacheDir, encodeIcon = HostImages::encodeIcon)

        val redPng = makeSolidPng(12, 12, 0xFFFF0000.toInt())
        val greenPng = makeSolidPng(12, 12, 0xFF00FF00.toInt())
        val bluePng = makeSolidPng(16, 16, 0xFF0000FF.toInt())

        val rom = File(romDir, "Dynamic.pbp")
        rom.writeBytes(buildPbp(icon0 = redPng, pic1 = ByteArray(0)))
        val t0 = 1_700_000_000_000L
        rom.setLastModified(t0)

        val first = checkNotNull(art.resolve(rom, EmbeddedArt.Kind.COVER))
        check(first.readBytes().contentEquals(redPng))
        // Repeated lookup hits existing cache file without creating a second file.
        val hit = checkNotNull(art.resolve(rom, EmbeddedArt.Kind.COVER))
        check(hit == first)

        // Change mtime with same size -> cache key changes, fresh artwork extracted.
        val sameSizeGreen = buildPbp(icon0 = greenPng, pic1 = ByteArray(0))
        rom.writeBytes(sameSizeGreen)
        rom.setLastModified(t0 + 10_000L)
        val afterMtime = checkNotNull(art.resolve(rom, EmbeddedArt.Kind.COVER))
        check(afterMtime != first) { "Changing ROM mtime must invalidate cache key" }
        check(afterMtime.readBytes().contentEquals(greenPng))

        // Change file size with same mtime -> cache key changes, fresh artwork extracted.
        val biggerBlue = buildPbp(icon0 = bluePng, pic1 = ByteArray(0)) + ByteArray(77)
        check(biggerBlue.size != sameSizeGreen.size)
        rom.writeBytes(biggerBlue)
        rom.setLastModified(t0 + 10_000L)
        val afterSize = checkNotNull(art.resolve(rom, EmbeddedArt.Kind.COVER))
        check(afterSize != afterMtime) { "Changing ROM size must invalidate cache key" }
        check(afterSize.readBytes().contentEquals(bluePng))

        // Negative miss cache invalidates when an invalid ROM is replaced by a valid one.
        val badThenGood = File(romDir, "Recover.pbp")
        badThenGood.writeBytes(ByteArray(64))
        badThenGood.setLastModified(t0)
        check(art.resolve(badThenGood, EmbeddedArt.Kind.COVER) == null)
        badThenGood.writeBytes(buildPbp(icon0 = redPng, pic1 = ByteArray(0)))
        badThenGood.setLastModified(t0 + 5_000L)
        check(art.resolve(badThenGood, EmbeddedArt.Kind.COVER)?.readBytes()?.contentEquals(redPng) == true) {
            "Negative cache must invalidate when ROM changes"
        }

        // Verify ROM directory contains ONLY the ROM files we created (zero cache files leaked).
        check(romDir.listFiles()?.map { it.name }?.sorted() == listOf("Dynamic.pbp", "Recover.pbp")) {
            "ROM directory was modified: ${romDir.listFiles()?.map { it.name }}"
        }

        // Disk cache budget evicts oldest PNGs when ROM updates accumulate.
        val boundedDir = File(root, "bounded-cache")
        val smallBudget = (redPng.size + greenPng.size + 10).toLong()
        val bounded = EmbeddedArt(boundedDir, maxCacheBytes = smallBudget, encodeIcon = HostImages::encodeIcon)
        val r1 = File(romDir, "Cap1.pbp").apply {
            writeBytes(buildPbp(icon0 = redPng, pic1 = ByteArray(0)))
            setLastModified(t0)
        }
        val r2 = File(romDir, "Cap2.pbp").apply {
            writeBytes(buildPbp(icon0 = greenPng, pic1 = ByteArray(0)))
            setLastModified(t0 + 1_000L)
        }
        val r3 = File(romDir, "Cap3.pbp").apply {
            writeBytes(buildPbp(icon0 = bluePng, pic1 = ByteArray(0)))
            setLastModified(t0 + 2_000L)
        }
        val c1 = checkNotNull(bounded.resolve(r1, EmbeddedArt.Kind.COVER))
        c1.setLastModified(t0)
        val c2 = checkNotNull(bounded.resolve(r2, EmbeddedArt.Kind.COVER))
        c2.setLastModified(t0 + 1_000L)
        val c3 = checkNotNull(bounded.resolve(r3, EmbeddedArt.Kind.COVER))
        check(c3.isFile) { "Most recently extracted file must survive eviction" }
        val totalCached = boundedDir.listFiles().orEmpty().filter { it.name.endsWith(".png") }.sumOf { it.length() }
        check(totalCached <= smallBudget) { "Cache exceeded budget: $totalCached > $smallBudget" }
        check(!c1.exists()) { "Oldest cached PNG should have been evicted" }

        // Truncated 33-byte PNG header without IDAT/IEND must be rejected before caching.
        val truncatedHeader = ByteArray(33)
        System.arraycopy(redPng, 0, truncatedHeader, 0, 33)
        check(!EmbeddedArt.isValidPngPayload(truncatedHeader)) {
            "33-byte header-only PNG without IDAT/IEND must be rejected"
        }
        val truncPbp = File(romDir, "TruncPng.pbp").apply {
            writeBytes(buildPbp(icon0 = truncatedHeader, pic1 = ByteArray(0)))
        }
        check(art.resolve(truncPbp, EmbeddedArt.Kind.COVER) == null) {
            "Truncated PNG inside PBP must not be cached"
        }

        // Oversized ZIP central directory rejected before opening ZipFile.
        val badZip = File(romDir, "HugeDir.zip")
        val eocd = ByteArray(22)
        eocd[0] = 0x50; eocd[1] = 0x4B; eocd[2] = 0x05; eocd[3] = 0x06
        // totalEntries = 2000 (> MAX_ZIP_ENTRIES 1024)
        eocd[8] = 0xD0.toByte(); eocd[9] = 0x07
        eocd[10] = 0xD0.toByte(); eocd[11] = 0x07
        badZip.writeBytes(eocd)
        check(!EmbeddedArt.hasSafeZipCentralDirectory(badZip)) {
            "ZIP with >1024 central directory entries must fail pre-check"
        }
        check(art.resolve(badZip, EmbeddedArt.Kind.COVER) == null)

        // Ambiguous double-EOCD archive and explicit ZIP64 locator must both fail pre-check.
        val ambiguousZip = File(romDir, "Ambiguous.zip")
        val smallEocd = ByteArray(22).apply {
            this[0] = 0x50; this[1] = 0x4B; this[2] = 0x05; this[3] = 0x06
            this[8] = 1; this[10] = 1; this[12] = 10
        }
        ambiguousZip.writeBytes(smallEocd + smallEocd)
        check(!EmbeddedArt.hasSafeZipCentralDirectory(ambiguousZip)) {
            "Ambiguous ZIP with multiple EOCD signatures must fail pre-check"
        }
        val zip64Locator = ByteArray(20).apply {
            this[0] = 0x50; this[1] = 0x4B; this[2] = 0x06; this[3] = 0x07
        }
        val zip64File = File(romDir, "Zip64.zip")
        zip64File.writeBytes(ByteArray(32) + zip64Locator + smallEocd)
        check(!EmbeddedArt.hasSafeZipCentralDirectory(zip64File)) {
            "ZIP with ZIP64 EOCD locator must fail pre-check"
        }
        // ZIP64 locator with maximum-length (65,535-byte) comment must still be caught.
        val maxComment = ByteArray(65_535)
        val maxCommentEocd = ByteArray(22).apply {
            this[0] = 0x50; this[1] = 0x4B; this[2] = 0x05; this[3] = 0x06
            this[8] = 1; this[10] = 1; this[12] = 10
            this[20] = 0xFF.toByte(); this[21] = 0xFF.toByte()
        }
        val zip64MaxComment = File(romDir, "Zip64MaxComment.zip")
        zip64MaxComment.writeBytes(ByteArray(32) + zip64Locator + maxCommentEocd + maxComment)
        check(!EmbeddedArt.hasSafeZipCentralDirectory(zip64MaxComment)) {
            "ZIP with ZIP64 locator and max-length comment must fail pre-check"
        }
        r1.delete(); r2.delete(); r3.delete(); truncPbp.delete(); badZip.delete()
        ambiguousZip.delete(); zip64File.delete(); zip64MaxComment.delete()
    }

    private fun testExternalArtworkPrecedence(root: File) {
        val libRoot = File(root, "precedence-lib").apply { mkdirs() }
        val pspDir = File(libRoot, "roms/psp").apply { mkdirs() }
        val ndsDir = File(libRoot, "roms/nds").apply { mkdirs() }
        val cacheDir = File(root, "precedence-cache")
        val art = EmbeddedArt(cacheDir, encodeIcon = HostImages::encodeIcon)

        val embeddedCover = makeSolidPng(14, 8, 0xFFCC2222.toInt())
        val embeddedHero = makeSolidPng(32, 18, 0xFF2244CC.toInt())
        val scrapedCover = makeSolidPng(20, 20, 0xFF11EE11.toInt())
        val scrapedHero = makeSolidPng(40, 20, 0xFFEEEE11.toInt())

        // PSP game 1: has BOTH external ES-DE cover and hero -> external wins for both, nothing extracted.
        val pspFull = File(pspDir, "ScrapedBoth.pbp").apply {
            writeBytes(buildPbp(icon0 = embeddedCover, pic1 = embeddedHero))
        }
        // PSP game 2: has ONLY external ES-DE cover, NO external hero -> external cover wins,
        // embedded PIC1.PNG fills hero fallback!
        val pspPartial = File(pspDir, "ScrapedCoverOnly.pbp").apply {
            writeBytes(buildPbp(icon0 = embeddedCover, pic1 = embeddedHero))
        }
        // NDS game: unscraped -> Library leaves cover null (fast scan!), lazy EmbeddedArt extracts it.
        val paletteRgb555 = IntArray(16).apply { this[1] = rgb555(31, 15, 0) }
        val grid = IntArray(32 * 32).apply { this[5] = 1 }
        val ndsUnscraped = File(ndsDir, "Unscraped.nds").apply {
            writeBytes(buildNdsRom(bannerOffset = 0x200, grid = grid, paletteRgb555 = paletteRgb555))
        }

        val esdeCovers = File(libRoot, "ES-DE/downloaded_media/psp/covers").apply { mkdirs() }
        val esdeFanart = File(libRoot, "ES-DE/downloaded_media/psp/fanart").apply { mkdirs() }
        val extCover1 = File(esdeCovers, "ScrapedBoth.png").apply { writeBytes(scrapedCover) }
        val extHero1 = File(esdeFanart, "ScrapedBoth.png").apply { writeBytes(scrapedHero) }
        val extCover2 = File(esdeCovers, "ScrapedCoverOnly.png").apply { writeBytes(scrapedCover) }

        val library =
            Library(
                File(libRoot, "roms"),
                libRoot,
                Preferences.create(),
                ::KXmlParser,
                Fixtures.catalog(),
            )
        val byKey = library.games.associateBy { it.key }
        val entryFull = byKey.getValue("psp/ScrapedBoth.pbp")
        val entryPartial = byKey.getValue("psp/ScrapedCoverOnly.pbp")
        val entryNds = byKey.getValue("nds/Unscraped.nds")

        // Library scan itself must remain lazy (does not eagerly populate unscraped entries).
        check(entryNds.cover == null) { "Library scan must not eagerly extract embedded artwork" }
        check(entryPartial.hero == null) { "Library scan must not eagerly extract embedded hero" }

        // External ES-DE artwork always wins.
        check(art.coverFor(entryFull) == extCover1) { "External cover must beat embedded ICON0.PNG" }
        check(art.heroFor(entryFull) == extHero1) { "External hero must beat embedded PIC1.PNG" }
        check(!cacheDir.exists()) { "Scraped game must not trigger unnecessary extraction" }

        // Partial external art: external cover wins, embedded hero fills the gap.
        check(art.coverFor(entryPartial) == extCover2)
        val partialHero = checkNotNull(art.heroFor(entryPartial)) {
            "Embedded PIC1.PNG should fill missing hero when cover is externally scraped"
        }
        check(partialHero.readBytes().contentEquals(embeddedHero))

        // Unscraped NDS game falls back lazily to extracted icon PNG.
        val ndsCover = checkNotNull(art.coverFor(entryNds)) {
            "Unscraped NDS ROM should fall back to extracted banner icon"
        }
        check(ndsCover.parentFile == cacheDir)
        check(pspFull.exists() && pspPartial.exists() && ndsUnscraped.exists())
    }

    // ---- Synthetic ROM & PNG builders ----

    private fun rgb555(r5: Int, g5: Int, b5: Int): Int =
        (r5 and 0x1F) or ((g5 and 0x1F) shl 5) or ((b5 and 0x1F) shl 10)

    private fun buildNdsRom(
        bannerOffset: Int,
        grid: IntArray,
        paletteRgb555: IntArray,
        copierHeader: Boolean = false,
    ): ByteArray {
        val base = if (copierHeader) 512 else 0
        val totalSize = base + maxOf(0x200, bannerOffset + 0x840)
        val rom = ByteArray(totalSize)
        if (copierHeader) {
            putLe32(rom, 0, 0xea00002e.toInt())
            putLe32(rom, 0xb0, 0x00964644)
        }
        putLe32(rom, base + 0x68, bannerOffset)
        if (bannerOffset > 0) {
            val b = base + bannerOffset
            // Banner version 0x0001
            rom[b] = 1
            rom[b + 1] = 0
            // 4x4 tiles of 8x8 pixels at +0x20 (4bpp, low nibble = left pixel).
            var pos = b + 0x20
            for (tileY in 0 until 4) {
                for (tileX in 0 until 4) {
                    for (py in 0 until 8) {
                        val y = tileY * 8 + py
                        for (pair in 0 until 4) {
                            val x = tileX * 8 + pair * 2
                            val left = grid[y * 32 + x] and 0x0F
                            val right = grid[y * 32 + x + 1] and 0x0F
                            rom[pos++] = (left or (right shl 4)).toByte()
                        }
                    }
                }
            }
            // 16-entry RGB555 palette at +0x220.
            for (i in 0 until 16) {
                val c = paletteRgb555[i]
                rom[b + 0x220 + i * 2] = (c and 0xFF).toByte()
                rom[b + 0x220 + i * 2 + 1] = ((c ushr 8) and 0xFF).toByte()
            }
        }
        return rom
    }

    private fun writeZip(
        target: File,
        entries: List<Pair<String, ByteArray>>,
        compressionLevel: Int = Deflater.DEFAULT_COMPRESSION,
    ) {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            zos.setLevel(compressionLevel)
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
    }

    private fun makeSolidPng(width: Int, height: Int, argb: Int): ByteArray =
        HostImages.png(IntArray(width * height) { argb }, width, height)

    private fun buildPbp(icon0: ByteArray, pic1: ByteArray): ByteArray {
        val paramSfo = ByteArray(16)
        val icon1 = ByteArray(0)
        val pic0 = ByteArray(0)
        val snd0 = ByteArray(0)
        val dataPsp = ByteArray(16)
        val dataPsar = ByteArray(16)
        val parts = listOf(paramSfo, icon0, icon1, pic0, pic1, snd0, dataPsp, dataPsar)
        val out = ByteArrayOutputStream()
        val header = ByteArray(40)
        header[0] = 0
        header[1] = 'P'.code.toByte()
        header[2] = 'B'.code.toByte()
        header[3] = 'P'.code.toByte()
        putLe32(header, 4, 0x00010000)
        var cursor = 40
        for (i in parts.indices) {
            putLe32(header, 8 + i * 4, cursor)
            cursor += parts[i].size
        }
        out.write(header)
        for (part in parts) out.write(part)
        return out.toByteArray()
    }

    private fun writePspIso(
        target: File,
        icon0: ByteArray?,
        pic1: ByteArray?,
        pvdSector: Int = 16,
        includePspGameDir: Boolean = true,
        padDirAcrossSectors: Boolean = false,
        corruptIconLba: Long? = null,
    ) {
        val sectorSize = 2048
        val rootDirSector = pvdSector + 2
        val pspDirSector = rootDirSector + 1
        val pspDirSectors = if (padDirAcrossSectors) 2 else 1
        val iconSector = pspDirSector + pspDirSectors
        val iconSectorCount = if (icon0 != null) (icon0.size + sectorSize - 1) / sectorSize else 0
        val pic1Sector = iconSector + maxOf(1, iconSectorCount)
        val pic1SectorCount = if (pic1 != null) (pic1.size + sectorSize - 1) / sectorSize else 0
        val totalSectors = pic1Sector + maxOf(1, pic1SectorCount) + 1

        RandomAccessFile(target, "rw").use { raf ->
            raf.setLength(totalSectors.toLong() * sectorSize)

            // Optional boot record at sector 16 when PVD is placed at sector 17.
            if (pvdSector > 16) {
                val boot = ByteArray(sectorSize)
                boot[0] = 0 // Boot Record
                "CD001".toByteArray(Charsets.US_ASCII).copyInto(boot, 1)
                boot[6] = 1
                raf.seek(16L * sectorSize)
                raf.write(boot)
            }

            // Primary Volume Descriptor at pvdSector.
            val pvd = ByteArray(sectorSize)
            pvd[0] = 1 // Primary Volume Descriptor
            "CD001".toByteArray(Charsets.US_ASCII).copyInto(pvd, 1)
            pvd[6] = 1
            // Logical block size = 2048 (both-endian at 128..131).
            pvd[128] = (sectorSize and 0xFF).toByte()
            pvd[129] = ((sectorSize ushr 8) and 0xFF).toByte()
            pvd[130] = ((sectorSize ushr 8) and 0xFF).toByte()
            pvd[131] = (sectorSize and 0xFF).toByte()
            // Root directory record at offset 156 (34 bytes).
            val rootRec = isoDirRecord("\u0000", rootDirSector.toLong(), sectorSize.toLong(), isDir = true)
            rootRec.copyInto(pvd, 156)
            raf.seek(pvdSector.toLong() * sectorSize)
            raf.write(pvd)

            // Volume Descriptor Set Terminator at pvdSector + 1.
            val term = ByteArray(sectorSize)
            term[0] = 255.toByte()
            "CD001".toByteArray(Charsets.US_ASCII).copyInto(term, 1)
            term[6] = 1
            raf.seek((pvdSector + 1L) * sectorSize)
            raf.write(term)

            // Root directory sector.
            val rootSectorBuf = ByteArray(sectorSize)
            var pos = 0
            pos = appendRecord(rootSectorBuf, pos, isoDirRecord("\u0000", rootDirSector.toLong(), sectorSize.toLong(), true))
            pos = appendRecord(rootSectorBuf, pos, isoDirRecord("\u0001", rootDirSector.toLong(), sectorSize.toLong(), true))
            if (includePspGameDir) {
                appendRecord(
                    rootSectorBuf,
                    pos,
                    isoDirRecord("PSP_GAME", pspDirSector.toLong(), (pspDirSectors * sectorSize).toLong(), true),
                )
            }
            raf.seek(rootDirSector.toLong() * sectorSize)
            raf.write(rootSectorBuf)

            if (includePspGameDir) {
                val pspBuf = ByteArray(pspDirSectors * sectorSize)
                var dpos = 0
                dpos = appendRecord(pspBuf, dpos, isoDirRecord("\u0000", pspDirSector.toLong(), pspBuf.size.toLong(), true))
                dpos = appendRecord(pspBuf, dpos, isoDirRecord("\u0001", rootDirSector.toLong(), sectorSize.toLong(), true))
                if (padDirAcrossSectors) {
                    // Leave rest of sector 0 zero-padded and place PNG records at start of sector 1.
                    dpos = sectorSize
                }
                if (icon0 != null) {
                    val lba = corruptIconLba ?: iconSector.toLong()
                    dpos = appendRecord(pspBuf, dpos, isoDirRecord("ICON0.PNG;1", lba, icon0.size.toLong(), false))
                    raf.seek(iconSector.toLong() * sectorSize)
                    raf.write(icon0)
                }
                if (pic1 != null) {
                    appendRecord(pspBuf, dpos, isoDirRecord("PIC1.PNG;1", pic1Sector.toLong(), pic1.size.toLong(), false))
                    raf.seek(pic1Sector.toLong() * sectorSize)
                    raf.write(pic1)
                }
                raf.seek(pspDirSector.toLong() * sectorSize)
                raf.write(pspBuf)
            }
        }
    }

    private fun appendRecord(buf: ByteArray, pos: Int, rec: ByteArray): Int {
        rec.copyInto(buf, pos)
        return pos + rec.size
    }

    private fun isoDirRecord(name: String, lba: Long, size: Long, isDir: Boolean): ByteArray {
        val nameBytes = name.toByteArray(Charsets.ISO_8859_1)
        var recLen = 33 + nameBytes.size
        if (recLen % 2 != 0) recLen++
        val rec = ByteArray(recLen)
        rec[0] = recLen.toByte()
        putLe32(rec, 2, lba.toInt())
        putLe32(rec, 10, size.toInt())
        rec[25] = if (isDir) 0x02 else 0x00
        rec[32] = nameBytes.size.toByte()
        nameBytes.copyInto(rec, 33)
        return rec
    }

    private fun putLe32(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
