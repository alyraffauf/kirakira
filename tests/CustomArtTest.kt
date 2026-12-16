package town.aly.kirakira

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import org.kxml2.io.KXmlParser

object CustomArtTest {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw AssertionError(message)
    }

    private fun writeBytes(file: File, bytes: ByteArray = byteArrayOf(1, 2, 3, 4)): File {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return file
    }

    private fun testKeyHashing() {
        val hexPattern = Regex("^[0-9a-f]{32}$")
        val keys =
            listOf(
                "gba/Mother 3.gba",
                "gba/sub/Mother 3.gba",
                "psx/Final Fantasy VII (Disc 1).cue",
                "app:com.pokedaisy.app/com.pokedaisy.app.Main",
                "snes/Pokémon: Crystal & Co. (JP) [..]\\weird.sfc",
            )
        val hashes = HashSet<String>()
        for (key in keys) {
            val h1 = CustomArt.keyHash(key)
            val h2 = CustomArt.keyHash(key)
            check(h1 == h2, "Key hash must be deterministic for $key")
            check(hexPattern.matches(h1), "Key hash must be 32 lowercase hex chars, got $h1")
            check(hashes.add(h1), "Collision detected for $key")
            check(
                CustomArt.Kind.COVER.relativePath(key) == "covers/$h1.png",
                "Unexpected cover relative path for $key",
            )
            check(
                CustomArt.Kind.HERO.relativePath(key) == "heroes/$h1.jpg",
                "Unexpected hero relative path for $key",
            )
        }
    }

    private fun testPathSafety() {
        val base = Files.createTempDirectory("kirakira-custom-safety").toFile()
        try {
            val unsafe =
                listOf(
                    null,
                    "",
                    "   ",
                    "/etc/passwd",
                    "../outside.png",
                    "covers/../../outside.png",
                    "covers\\evil.png",
                    ".",
                    "..",
                    "covers/./a.png",
                    "covers//a.png",
                    "covers/bad\u0000.png",
                )
            for (path in unsafe) {
                check(
                    CustomArt.safeResolve(base, path) == null,
                    "Unsafe path should be rejected: $path",
                )
            }
            val ok = CustomArt.safeResolve(base, "covers/abc123.png")
            check(ok != null && ok.name == "abc123.png", "Valid relative path rejected")
        } finally {
            base.deleteRecursively()
        }
    }

    private fun testWallpaperPersistenceAndCleanup() {
        val base = Files.createTempDirectory("kirakira-custom-wallpapers").toFile()
        try {
            val prefs = Preferences.create()
            check(!CustomArt.hasAnyWallpaper(prefs, base), "Fresh prefs should have no wallpapers")

            val lowerFile = writeBytes(File(base, CustomArt.WallpaperSlot.LOWER.relativePath))
            CustomArt.recordWallpaper(
                CustomArt.WallpaperSlot.LOWER,
                CustomArt.WallpaperSlot.LOWER.relativePath,
                prefs,
                base,
            )
            check(
                CustomArt.hasWallpaper(CustomArt.WallpaperSlot.LOWER, prefs, base),
                "Lower wallpaper should be active",
            )
            check(
                !CustomArt.hasWallpaper(CustomArt.WallpaperSlot.UPPER, prefs, base),
                "Upper wallpaper should still be unset",
            )
            check(CustomArt.hasAnyWallpaper(prefs, base), "hasAnyWallpaper should be true")
            check(
                CustomArt.resolveWallpaper(CustomArt.WallpaperSlot.LOWER, prefs, base) == lowerFile,
                "Resolved lower wallpaper file mismatch",
            )

            // Replacing with a new path deletes the previous file.
            val lowerAlt = writeBytes(File(base, "wallpapers/lower-v2.jpg"))
            CustomArt.recordWallpaper(
                CustomArt.WallpaperSlot.LOWER,
                "wallpapers/lower-v2.jpg",
                prefs,
                base,
            )
            check(!lowerFile.exists(), "Replaced wallpaper file should be deleted")
            check(
                CustomArt.resolveWallpaper(CustomArt.WallpaperSlot.LOWER, prefs, base) == lowerAlt,
                "New lower wallpaper should resolve",
            )

            // Upper wallpaper is independent.
            val upperFile = writeBytes(File(base, CustomArt.WallpaperSlot.UPPER.relativePath))
            CustomArt.recordWallpaper(
                CustomArt.WallpaperSlot.UPPER,
                CustomArt.WallpaperSlot.UPPER.relativePath,
                prefs,
                base,
            )
            check(
                CustomArt.resolveWallpaper(CustomArt.WallpaperSlot.UPPER, prefs, base) == upperFile,
                "Upper wallpaper should resolve",
            )

            // Missing or zero-byte private file falls back gracefully to null.
            upperFile.writeBytes(ByteArray(0))
            check(
                CustomArt.resolveWallpaper(CustomArt.WallpaperSlot.UPPER, prefs, base) == null &&
                    !CustomArt.hasWallpaper(CustomArt.WallpaperSlot.UPPER, prefs, base),
                "Empty wallpaper file must fall back to null",
            )
            writeBytes(upperFile)
            check(
                CustomArt.hasWallpaper(CustomArt.WallpaperSlot.UPPER, prefs, base),
                "Restored non-empty upper wallpaper should resolve",
            )

            // Clearing a single slot removes only that slot.
            check(
                CustomArt.clearWallpaper(CustomArt.WallpaperSlot.LOWER, prefs, base),
                "clearWallpaper should report change",
            )
            check(!lowerAlt.exists(), "Cleared lower wallpaper file must be deleted")
            check(
                !CustomArt.hasWallpaper(CustomArt.WallpaperSlot.LOWER, prefs, base),
                "Cleared lower wallpaper must not resolve",
            )
            check(
                CustomArt.hasWallpaper(CustomArt.WallpaperSlot.UPPER, prefs, base),
                "Clearing lower wallpaper must not affect upper wallpaper",
            )

            // Resetting all wallpapers clears remaining slots and stray files in wallpapers/.
            val stray = writeBytes(File(base, "wallpapers/stray.tmp"))
            check(CustomArt.clearAllWallpapers(prefs, base), "clearAllWallpapers should report change")
            check(!upperFile.exists() && !stray.exists(), "All wallpaper files should be removed")
            check(!CustomArt.hasAnyWallpaper(prefs, base), "No wallpapers should remain active")
        } finally {
            base.deleteRecursively()
        }
    }

    private fun testPrecedenceFallbackAndRestoreInLibrary() {
        val root = Files.createTempDirectory("kirakira-custom-lib")
        val customDir = Files.createTempDirectory("kirakira-custom-art").toFile()
        try {
            val gba = Files.createDirectories(root.resolve("roms/gba"))
            Files.createFile(gba.resolve("Hero.gba"))
            Files.createFile(gba.resolve("Plain.gba"))
            val media = root.resolve("ES-DE/downloaded_media/gba")
            val esdeCover =
                writeBytes(
                    Files.createDirectories(media.resolve("covers")).resolve("Hero.png").toFile(),
                    "esde-cover".toByteArray(),
                )
            val esdeHero =
                writeBytes(
                    Files.createDirectories(media.resolve("fanart")).resolve("Hero.jpg").toFile(),
                    "esde-hero".toByteArray(),
                )

            val prefs = Preferences.create()
            // 1. Baseline scan with no custom artwork uses ES-DE media.
            val baseLib =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    prefs,
                    ::KXmlParser,
                    Fixtures.catalog(),
                    customArtDir = customDir,
                )
            val baseHeroGame = baseLib.games.first { it.key == "gba/Hero.gba" }
            val basePlainGame = baseLib.games.first { it.key == "gba/Plain.gba" }
            check(baseHeroGame.cover == esdeCover, "Baseline cover should be ES-DE cover")
            check(baseHeroGame.hero == esdeHero, "Baseline hero should be ES-DE hero")
            check(basePlainGame.cover == null && basePlainGame.hero == null, "Plain game has no media")

            // 2. Custom cover + hero override ES-DE media during Library resolution.
            val heroCoverRel = CustomArt.Kind.COVER.relativePath(baseHeroGame.key)
            val heroBannerRel = CustomArt.Kind.HERO.relativePath(baseHeroGame.key)
            val plainCoverRel = CustomArt.Kind.COVER.relativePath(basePlainGame.key)
            val customCoverFile = writeBytes(File(customDir, heroCoverRel), "custom-cover".toByteArray())
            val customHeroFile = writeBytes(File(customDir, heroBannerRel), "custom-hero".toByteArray())
            val plainCoverFile = writeBytes(File(customDir, plainCoverRel), "plain-cover".toByteArray())
            CustomArt.recordEntryArt(baseHeroGame.key, CustomArt.Kind.COVER, heroCoverRel, prefs, customDir)
            CustomArt.recordEntryArt(baseHeroGame.key, CustomArt.Kind.HERO, heroBannerRel, prefs, customDir)
            CustomArt.recordEntryArt(basePlainGame.key, CustomArt.Kind.COVER, plainCoverRel, prefs, customDir)

            val overrideLib =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    prefs,
                    ::KXmlParser,
                    Fixtures.catalog(),
                    customArtDir = customDir,
                )
            val heroGame = overrideLib.games.first { it.key == "gba/Hero.gba" }
            val plainGame = overrideLib.games.first { it.key == "gba/Plain.gba" }
            check(heroGame.cover == customCoverFile, "Custom cover must override ES-DE cover")
            check(heroGame.hero == customHeroFile, "Custom hero must override ES-DE hero")
            check(heroGame.originalCover == esdeCover, "Original ES-DE cover must be preserved")
            check(heroGame.originalHero == esdeHero, "Original ES-DE hero must be preserved")
            check(plainGame.cover == plainCoverFile, "Custom cover must apply to media-less game")
            check(plainGame.originalCover == null, "Media-less game originalCover must stay null")

            // 3. Deleting private cover file falls back cleanly to ES-DE original cover.
            check(customCoverFile.delete(), "Failed to delete private custom cover")
            val fallbackLib =
                Library(
                    root.resolve("roms").toFile(),
                    root.toFile(),
                    prefs,
                    ::KXmlParser,
                    Fixtures.catalog(),
                    customArtDir = customDir,
                )
            val fallbackHero = fallbackLib.games.first { it.key == "gba/Hero.gba" }
            check(fallbackHero.cover == esdeCover, "Missing custom cover must fall back to ES-DE cover")
            check(fallbackHero.hero == customHeroFile, "Intact custom hero must still override ES-DE hero")
            check(
                CustomArt.hasCustomArt(fallbackHero.key, prefs, customDir),
                "hasCustomArt should remain true while custom hero exists",
            )

            // 4. Restore original artwork deletes remaining custom files and removes prefs without touching ES-DE.
            check(
                CustomArt.restoreEntryArt(fallbackHero.key, prefs, customDir),
                "restoreEntryArt should report change",
            )
            CustomArt.apply(fallbackHero, prefs, customDir)
            check(!customHeroFile.exists(), "Custom hero file should be deleted on restore")
            check(!CustomArt.hasCustomArt(fallbackHero.key, prefs, customDir), "Custom art prefs should be cleared")
            check(fallbackHero.cover == esdeCover, "Restored cover must revert to ES-DE cover")
            check(fallbackHero.hero == esdeHero, "Restored hero must revert to ES-DE hero")
            check(
                esdeCover.isFile && esdeCover.readText() == "esde-cover" &&
                    esdeHero.isFile && esdeHero.readText() == "esde-hero",
                "ES-DE artwork files must never be modified or deleted",
            )

            // 5. Restoring a game with no original ES-DE media reverts back to null.
            CustomArt.restoreEntryArt(plainGame.key, prefs, customDir)
            CustomArt.apply(plainGame, prefs, customDir)
            check(!plainCoverFile.exists(), "Plain game custom cover should be deleted")
            check(plainGame.cover == null, "Plain game cover should revert to null")
        } finally {
            root.toFile().deleteRecursively()
            customDir.deleteRecursively()
        }
    }

    private fun testOrphanPruning() {
        val base = Files.createTempDirectory("kirakira-custom-orphans").toFile()
        try {
            val prefs = Preferences.create()
            val activeLower = writeBytes(File(base, CustomArt.WallpaperSlot.LOWER.relativePath))
            val activeCover = writeBytes(File(base, CustomArt.Kind.COVER.relativePath("gba/A.gba")))
            val activeHero = writeBytes(File(base, CustomArt.Kind.HERO.relativePath("gba/A.gba")))
            CustomArt.recordWallpaper(
                CustomArt.WallpaperSlot.LOWER,
                CustomArt.WallpaperSlot.LOWER.relativePath,
                prefs,
                base,
            )
            CustomArt.recordEntryArt(
                "gba/A.gba",
                CustomArt.Kind.COVER,
                CustomArt.Kind.COVER.relativePath("gba/A.gba"),
                prefs,
                base,
            )
            CustomArt.recordEntryArt(
                "gba/A.gba",
                CustomArt.Kind.HERO,
                CustomArt.Kind.HERO.relativePath("gba/A.gba"),
                prefs,
                base,
            )

            val orphan1 = writeBytes(File(base, "wallpapers/stale.jpg"))
            val orphan2 = writeBytes(File(base, "covers/deadbeef.png"))
            val orphan3 = writeBytes(File(base, "heroes/aborted.jpg.tmp"))

            val pruned = CustomArt.pruneOrphans(prefs, base)
            check(pruned == 3, "Expected 3 orphans pruned, got $pruned")
            check(!orphan1.exists() && !orphan2.exists() && !orphan3.exists(), "Orphans must be deleted")
            check(
                activeLower.exists() && activeCover.exists() && activeHero.exists(),
                "Active custom art files must survive orphan pruning",
            )
        } finally {
            base.deleteRecursively()
        }
    }

    private fun testScalingAndCenterCropMath() {
        // fitWithinBounds: never upscales, respects caps, preserves aspect ratio.
        val cases =
            listOf(
                Triple(3840 to 2160, 1920 to 1080, 1920 to 1080),
                Triple(1920 to 1080, 1920 to 1080, 1920 to 1080),
                Triple(800 to 600, 1920 to 1080, 800 to 600),
                Triple(2560 to 1920, 1280 to 960, 1280 to 960),
                Triple(2560 to 1920, 1920 to 1080, 1440 to 1080),
                Triple(2000 to 3000, 640 to 640, 427 to 640),
                Triple(10000 to 1, 1920 to 1080, 1920 to 1),
                Triple(1 to 10000, 640 to 640, 1 to 640),
            )
        for ((src, cap, expected) in cases) {
            val got = CustomArt.fitWithinBounds(src.first, src.second, cap.first, cap.second)
            check(
                got.width == expected.first && got.height == expected.second,
                "fitWithinBounds($src, $cap): expected $expected, got $got",
            )
            check(
                got.width in 1..minOf(src.first, cap.first) &&
                    got.height in 1..minOf(src.second, cap.second),
                "fitWithinBounds out of range: $got",
            )
        }

        // centerCropRect: covers full destination, preserves aspect ratio, centered, tight on >= 1 axis.
        val sources = listOf(1920 to 1080, 1280 to 960, 1000 to 1000, 720 to 1280, 2560 to 1080, 640 to 480)
        val targets = listOf(1920 to 1080, 1280 to 960, 960 to 540, 800 to 800, 720 to 1280)
        for ((sw, sh) in sources) {
            for ((dw, dh) in targets) {
                val rect = CustomArt.centerCropRect(sw, sh, dw, dh)
                check(
                    rect.left <= 1e-3f &&
                        rect.top <= 1e-3f &&
                        rect.right >= dw - 1e-3f &&
                        rect.bottom >= dh - 1e-3f,
                    "centerCropRect(${sw}x$sh -> ${dw}x$dh) did not cover target: $rect",
                )
                val cx = (rect.left + rect.right) * 0.5f
                val cy = (rect.top + rect.bottom) * 0.5f
                check(
                    abs(cx - dw * 0.5f) < 1e-2f && abs(cy - dh * 0.5f) < 1e-2f,
                    "centerCropRect(${sw}x$sh -> ${dw}x$dh) not centered: ($cx, $cy)",
                )
                val srcAspect = sw.toFloat() / sh.toFloat()
                val dstAspect = rect.width / rect.height
                check(
                    abs(srcAspect - dstAspect) < 1e-3f,
                    "centerCropRect(${sw}x$sh -> ${dw}x$dh) distorted aspect: $srcAspect vs $dstAspect",
                )
                val fitsW = abs(rect.left) < 1e-2f && abs(rect.right - dw) < 1e-2f
                val fitsH = abs(rect.top) < 1e-2f && abs(rect.bottom - dh) < 1e-2f
                check(
                    fitsW || fitsH,
                    "centerCropRect(${sw}x$sh -> ${dw}x$dh) over-zoomed on both axes: $rect",
                )
            }
        }
    }

    private fun testLiveCacheAndFolderRefresh() {
        // TileCache.invalidate evicts cached tile and rejects stale in-flight decodes.
        val game = Entry(Fixtures.ADVANCE, File("Star.gba"), emptyMap())
        val pending = ArrayDeque<Entry>()
        val cache = TileCache<String>(lowRam = false) { pending.addLast(it) }
        val browser = Browser()
        browser.items.add(game)
        cache.loadPage(browser, 1)
        check(pending.removeFirst() === game, "Initial decode should be queued")
        check(cache.complete(game, "v1"), "Initial decode should commit")
        check(cache[game] == "v1", "Cached tile should be v1")

        cache.invalidate(game)
        check(cache[game] == null, "Invalidated tile should be evicted")
        cache.loadPage(browser, 1)
        check(pending.removeFirst() === game, "Re-decode should be queued after invalidate")
        // Invalidate while decode is still in flight -> stale completion rejected, fresh decode queued.
        cache.invalidate(game)
        check(!cache.complete(game, "stale"), "In-flight decode before invalidate must be rejected")
        check(pending.removeFirst() === game, "Fresh decode should be queued after rejecting stale one")
        check(cache.complete(game, "v2"), "Fresh decode should commit")
        check(cache[game] == "v2", "Cached tile should be updated to v2")

        // Browser.refreshFoldersFor(item, force = true) refreshes folder snapshot even when file path is unchanged.
        val cover = File("custom-art/covers/same.png")
        val a = Entry(Fixtures.ADVANCE, File("A.gba"), emptyMap()).apply { this.cover = cover }
        val b = Entry(Fixtures.SNES, File("B.sfc"), emptyMap()).apply { this.cover = File("b.png") }
        val gbaFolder = Entry(Fixtures.ADVANCE.folder, "GBA", Fixtures.ADVANCE)
        val snesFolder = Entry(Fixtures.SNES.folder, "SNES", Fixtures.SNES)
        val lib =
            Library().apply {
                games.addAll(listOf(a, b))
                systems.addAll(listOf(gbaFolder, snesFolder))
            }
        val b2 = Browser()
        b2.rebuild(lib)
        b2.open(Shelf.HOME)
        val gbaBefore = checkNotNull(b2.index[Fixtures.ADVANCE.folder])
        val snesBefore = checkNotNull(b2.index[Fixtures.SNES.folder])

        // Non-forced refresh sees identical paths and keeps snapshot.
        b2.refreshFoldersFor(a)
        check(b2.index[Fixtures.ADVANCE.folder] === gbaBefore, "Non-forced refresh should keep unchanged snapshot")

        // Forced refresh (in-place overwrite of custom cover) allocates fresh snapshot for containing folder only.
        b2.refreshFoldersFor(a, force = true)
        val gbaAfter = checkNotNull(b2.index[Fixtures.ADVANCE.folder])
        check(gbaAfter !== gbaBefore, "Forced refresh must produce fresh folder snapshot")
        check(b2.index[Fixtures.SNES.folder] === snesBefore, "Unrelated folder snapshot must remain untouched")
        check(b2.items.any { it === gbaAfter }, "Home overview must reference refreshed folder snapshot")
    }

    @JvmStatic
    fun main(args: Array<String>) {
        testKeyHashing()
        testPathSafety()
        testWallpaperPersistenceAndCleanup()
        testPrecedenceFallbackAndRestoreInLibrary()
        testOrphanPruning()
        testScalingAndCenterCropMath()
        testLiveCacheAndFolderRefresh()
        println("Custom wallpapers, per-game artwork, fallback, cleanup and scaling tests passed")
    }
}
