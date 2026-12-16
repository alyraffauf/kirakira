package town.aly.kirakira

import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

/**
 * Model-based property tests for CustomArt:
 * - Stateful lifecycle of custom wallpapers & per-entry cover/hero overrides, original-artwork
 *   fallback, orphan pruning, path-traversal defense, and disk deletion resilience.
 * - Geometry invariants for fitWithinBounds (never upscales, stays within bounds) and
 *   centerCropRect (covers target completely, symmetric centering, aspect preservation).
 */
object CustomArtProperties {
    private enum class Op {
        SET_WALLPAPER_LOWER,
        SET_WALLPAPER_UPPER,
        CLEAR_WALLPAPER_LOWER,
        CLEAR_WALLPAPER_UPPER,
        CLEAR_ALL_WALLPAPERS,
        SET_COVER,
        SET_HERO,
        RESTORE_ENTRY,
        DELETE_ACTIVE_FILE,
        EMPTY_ACTIVE_FILE,
        INJECT_TRAVERSAL_PREF,
        ADD_ORPHAN_FILE,
        PRUNE_ORPHANS,
    }

    private data class Step(val op: Op, val entryIdx: Int, val tag: Int)

    fun run(seed: Long, cases: Int) {
        // 1. Geometry properties: fitWithinBounds and centerCropRect
        val srcDims = integers().between(1, 8000).zip(integers().between(1, 8000), ::Pair)
        val dstDims = integers().between(1, 4096).zip(integers().between(1, 4096), ::Pair)
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(srcDims, dstDims)
            .checkAssert { (srcW, srcH), (dstW, dstH) ->
                val fit = CustomArt.fitWithinBounds(srcW, srcH, dstW, dstH)
                check(fit.width in 1..minOf(srcW, dstW)) {
                    "fitWithinBounds width ${fit.width} out of 1..${minOf(srcW, dstW)}"
                }
                check(fit.height in 1..minOf(srcH, dstH)) {
                    "fitWithinBounds height ${fit.height} out of 1..${minOf(srcH, dstH)}"
                }
                if (srcW <= dstW && srcH <= dstH) {
                    check(fit.width == srcW && fit.height == srcH) {
                        "fitWithinBounds unexpectedly scaled image already within bounds"
                    }
                }

                val crop = CustomArt.centerCropRect(srcW, srcH, dstW, dstH)
                check(crop.left <= 1e-3f && crop.top <= 1e-3f) {
                    "centerCropRect did not cover top-left: $crop"
                }
                check(crop.right >= dstW - 1e-3f && crop.bottom >= dstH - 1e-3f) {
                    "centerCropRect did not cover bottom-right ($dstW x $dstH): $crop"
                }
                // Symmetric centering around destination center (accounting for Float ULP at extreme aspect ratios)
                val hTol = maxOf(1e-2f, 2f * Math.ulp(maxOf(abs(crop.left), abs(crop.right))))
                val vTol = maxOf(1e-2f, 2f * Math.ulp(maxOf(abs(crop.top), abs(crop.bottom))))
                check(abs((crop.left + crop.right) - dstW) <= hTol) {
                    "centerCropRect horizontal asymmetry: $crop for dstW=$dstW"
                }
                check(abs((crop.top + crop.bottom) - dstH) <= vTol) {
                    "centerCropRect vertical asymmetry: $crop for dstH=$dstH"
                }
            }

        // 2. Path traversal safety property
        val badPaths =
            arbitrary()
                .pick(
                    listOf(
                        "",
                        "   ",
                        "/etc/passwd",
                        "../escape.png",
                        "covers/../../escape.png",
                        "covers/./a.png",
                        "covers//a.png",
                        "covers\\a.png",
                        "covers/a\u0000.png",
                        "..",
                        ".",
                    )
                )
        val work = Files.createTempDirectory("kirakira-customart-prop").toFile()
        try {
            qt()
                .withFixedSeed(seed xor 0x1111L)
                .withExamples(minOf(cases, 200))
                .forAll(badPaths)
                .checkAssert { bad ->
                    check(CustomArt.safeResolve(work, bad) == null) {
                        "Unsafe path was resolved: $bad"
                    }
                }

            // 3. Stateful storage, fallback, and orphan pruning model
            val stepGen =
                arbitrary()
                    .enumValues(Op::class.java)
                    .zip(integers().between(0, 2), integers().between(1, 5)) { op, idx, tag ->
                        Step(op, idx, tag)
                    }
            qt()
                .withFixedSeed(seed xor 0x2222L)
                .withExamples(minOf(cases, 150))
                .forAll(lists().of(stepGen).ofSizeBetween(5, 45))
                .checkAssert { trace ->
                    val dir = Files.createTempDirectory(work.toPath(), "ca-sm").toFile()
                    try {
                        val baseDir = File(dir, CustomArt.DIR_NAME)
                        val prefs = Preferences.create()
                        val origCovers = Array(3) { i ->
                            File(dir, "orig_cover_$i.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
                        }
                        val origHeroes = Array(3) { i ->
                            File(dir, "orig_hero_$i.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
                        }
                        val entries =
                            Array(3) { i ->
                                Entry(Fixtures.ADVANCE, File("game_$i.gba"), emptyMap()).apply {
                                    cover = if (i != 2) origCovers[i] else null
                                    hero = if (i != 1) origHeroes[i] else null
                                    captureOriginalArtwork()
                                }
                            }

                        // Independent reference model: active relative paths (non-empty valid files on disk)
                        var modelLower: String? = null
                        var modelUpper: String? = null
                        val modelCovers = arrayOfNulls<String>(3)
                        val modelHeroes = arrayOfNulls<String>(3)
                        val liveFiles = hashSetOf<String>()
                        val orphanFiles = hashSetOf<String>()

                        fun writeValid(rel: String) {
                            val f = checkNotNull(CustomArt.safeResolve(baseDir, rel))
                            f.parentFile?.mkdirs()
                            f.writeBytes(byteArrayOf(9, 8, 7, 6))
                            liveFiles.add(rel)
                        }

                        fun verify() {
                            val expLower =
                                modelLower?.takeIf { it in liveFiles }?.let { CustomArt.safeResolve(baseDir, it) }
                            val expUpper =
                                modelUpper?.takeIf { it in liveFiles }?.let { CustomArt.safeResolve(baseDir, it) }
                            check(CustomArt.resolveWallpaper(CustomArt.WallpaperSlot.LOWER, prefs, baseDir) == expLower) {
                                "Lower wallpaper mismatch: expected=$expLower"
                            }
                            check(CustomArt.resolveWallpaper(CustomArt.WallpaperSlot.UPPER, prefs, baseDir) == expUpper) {
                                "Upper wallpaper mismatch: expected=$expUpper"
                            }
                            check(CustomArt.hasAnyWallpaper(prefs, baseDir) == (expLower != null || expUpper != null))

                            for (i in entries.indices) {
                                val e = entries[i]
                                CustomArt.apply(e, prefs, baseDir)
                                val expCover =
                                    modelCovers[i]?.takeIf { it in liveFiles }
                                        ?.let { CustomArt.safeResolve(baseDir, it) }
                                        ?: e.originalCover
                                val expHero =
                                    modelHeroes[i]?.takeIf { it in liveFiles }
                                        ?.let { CustomArt.safeResolve(baseDir, it) }
                                        ?: e.originalHero
                                check(e.cover == expCover) {
                                    "Entry $i cover mismatch: expected=$expCover actual=${e.cover}"
                                }
                                check(e.hero == expHero) {
                                    "Entry $i hero mismatch: expected=$expHero actual=${e.hero}"
                                }
                            }
                        }

                        verify()
                        for (step in trace) {
                            val i = step.entryIdx
                            val e = entries[i]
                            when (step.op) {
                                Op.SET_WALLPAPER_LOWER -> {
                                    val rel = "wallpapers/lower_${step.tag}.jpg"
                                    writeValid(rel)
                                    val prev = modelLower
                                    CustomArt.recordWallpaper(CustomArt.WallpaperSlot.LOWER, rel, prefs, baseDir)
                                    if (prev != null && prev != rel) liveFiles.remove(prev)
                                    modelLower = rel
                                }
                                Op.SET_WALLPAPER_UPPER -> {
                                    val rel = "wallpapers/upper_${step.tag}.jpg"
                                    writeValid(rel)
                                    val prev = modelUpper
                                    CustomArt.recordWallpaper(CustomArt.WallpaperSlot.UPPER, rel, prefs, baseDir)
                                    if (prev != null && prev != rel) liveFiles.remove(prev)
                                    modelUpper = rel
                                }
                                Op.CLEAR_WALLPAPER_LOWER -> {
                                    CustomArt.clearWallpaper(CustomArt.WallpaperSlot.LOWER, prefs, baseDir)
                                    modelLower?.let { liveFiles.remove(it) }
                                    modelLower = null
                                }
                                Op.CLEAR_WALLPAPER_UPPER -> {
                                    CustomArt.clearWallpaper(CustomArt.WallpaperSlot.UPPER, prefs, baseDir)
                                    modelUpper?.let { liveFiles.remove(it) }
                                    modelUpper = null
                                }
                                Op.CLEAR_ALL_WALLPAPERS -> {
                                    CustomArt.clearAllWallpapers(prefs, baseDir)
                                    modelLower?.let { liveFiles.remove(it) }
                                    modelUpper?.let { liveFiles.remove(it) }
                                    orphanFiles.removeAll { it.startsWith("wallpapers/") }
                                    modelLower = null
                                    modelUpper = null
                                }
                                Op.SET_COVER -> {
                                    val rel = "covers/${CustomArt.keyHash(e.key)}_${step.tag}.png"
                                    writeValid(rel)
                                    val prev = modelCovers[i]
                                    CustomArt.recordEntryArt(e.key, CustomArt.Kind.COVER, rel, prefs, baseDir)
                                    if (prev != null && prev != rel) liveFiles.remove(prev)
                                    modelCovers[i] = rel
                                }
                                Op.SET_HERO -> {
                                    val rel = "heroes/${CustomArt.keyHash(e.key)}_${step.tag}.jpg"
                                    writeValid(rel)
                                    val prev = modelHeroes[i]
                                    CustomArt.recordEntryArt(e.key, CustomArt.Kind.HERO, rel, prefs, baseDir)
                                    if (prev != null && prev != rel) liveFiles.remove(prev)
                                    modelHeroes[i] = rel
                                }
                                Op.RESTORE_ENTRY -> {
                                    CustomArt.restoreEntryArt(e.key, prefs, baseDir)
                                    modelCovers[i]?.let { liveFiles.remove(it) }
                                    modelHeroes[i]?.let { liveFiles.remove(it) }
                                    modelCovers[i] = null
                                    modelHeroes[i] = null
                                }
                                Op.DELETE_ACTIVE_FILE -> {
                                    val rel = modelCovers[i] ?: modelLower
                                    if (rel != null) {
                                        CustomArt.safeResolve(baseDir, rel)?.delete()
                                        liveFiles.remove(rel)
                                    }
                                }
                                Op.EMPTY_ACTIVE_FILE -> {
                                    val rel = modelHeroes[i] ?: modelUpper
                                    if (rel != null) {
                                        CustomArt.safeResolve(baseDir, rel)?.writeBytes(ByteArray(0))
                                        liveFiles.remove(rel)
                                    }
                                }
                                Op.INJECT_TRAVERSAL_PREF -> {
                                    prefs.edit().putString(CustomArt.Kind.COVER.prefKey(e.key), "../escape.png").apply()
                                    modelCovers[i] = null
                                }
                                Op.ADD_ORPHAN_FILE -> {
                                    val rel = "covers/orphan_${step.tag}.tmp"
                                    val f = checkNotNull(CustomArt.safeResolve(baseDir, rel))
                                    f.parentFile?.mkdirs()
                                    f.writeBytes(byteArrayOf(1))
                                    orphanFiles.add(rel)
                                }
                                Op.PRUNE_ORPHANS -> {
                                    CustomArt.pruneOrphans(prefs, baseDir)
                                    // Every orphan must be removed; every referenced live file must survive!
                                    for (o in orphanFiles) {
                                        val f = CustomArt.safeResolve(baseDir, o)
                                        check(f == null || !f.exists()) { "Orphan survived pruneOrphans: $o" }
                                    }
                                    orphanFiles.clear()
                                    val referenced =
                                        listOfNotNull(modelLower, modelUpper) +
                                            modelCovers.filterNotNull() +
                                            modelHeroes.filterNotNull()
                                    for (ref in referenced) {
                                        if (ref in liveFiles) {
                                            val f = CustomArt.safeResolve(baseDir, ref)
                                            check(f != null && f.isFile && f.length() > 0L) {
                                                "pruneOrphans deleted active file: $ref"
                                            }
                                        }
                                    }
                                }
                            }
                            verify()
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
