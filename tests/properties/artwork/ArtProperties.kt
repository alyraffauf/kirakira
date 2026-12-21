package town.aly.kirakira

import java.io.File
import java.util.*
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.integers
import org.quicktheories.generators.SourceDSL.lists

object ArtProperties {
    private const val ID = "folder:art"

    fun run(seed: Long, cases: Int) {
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(
                lists().of(integers().between(0, 63)).ofSizeBetween(0, 9),
                integers().between(-3, 10),
                integers().between(-3, 10),
                lists().of(integers().between(0, 39)).ofSizeBetween(1, 10),
            )
            .checkAssert(ArtProperties::history)

        // ImageFiles.coverDecodePlan invariants across wide/tall/tiny/huge source & target sizes.
        qt()
            .withFixedSeed(seed + 1L)
            .withExamples(cases)
            .forAll(
                integers().between(1, 8000),
                integers().between(1, 8000),
                integers().between(32, 3840),
                integers().between(32, 2160),
            )
            .checkAssert { srcW, srcH, targetW, targetH ->
                val plan = ImageFiles.coverDecodePlan(srcW, srcH, targetW, targetH)
                check(plan.targetWidth in 1..srcW && plan.targetHeight in 1..srcH) {
                    "Upscaled ${srcW}x$srcH -> ${plan.targetWidth}x${plan.targetHeight}"
                }
                check(plan.targetWidth.toLong() * plan.targetHeight.toLong() <= 4_194_304L) {
                    "Exceeded MAX_DECODE_PIXELS: ${plan.targetWidth}x${plan.targetHeight}"
                }
                val crop = plan.crop
                if (crop != null) {
                    check(
                        crop.left >= 0 &&
                            crop.top >= 0 &&
                            crop.right <= plan.targetWidth &&
                            crop.bottom <= plan.targetHeight &&
                            crop.width > 0 &&
                            crop.height > 0
                    ) {
                        "Invalid crop $crop for target ${plan.targetWidth}x${plan.targetHeight}"
                    }
                    check(crop.width < plan.targetWidth || crop.height < plan.targetHeight) {
                        "No-op crop should be null: $crop"
                    }
                }
            }

        // Studio.gameBoxMetrics asymmetric padding and body-center alignment invariants.
        qt()
            .withFixedSeed(seed + 2L)
            .withExamples(cases)
            .forAll(
                integers().between(25, 400),
                integers().between(0, 2),
            )
            .checkAssert { aspectPct, densityIdx ->
                val density = TileLayout.Density.entries[densityIdx]
                val maxInner = Studio.gameBoxMaxInner(density, wideGrid = true, lowRam = false)
                val m = Studio.gameBoxMetrics(aspectPct / 100f, maxInner)
                check(m.bmpW > 0 && m.bmpH > 0)
                check(m.bodyFractionX in 0.1f..1f && m.bodyFractionY in 0.1f..1f)
                check(m.bodyOffsetY > 0f)
                val drawnH = 200f / m.bodyFractionY
                val bmpTop = 500f + m.bodyOffsetY * drawnH - drawnH * .5f
                val bodyCenterOnScreen = bmpTop + (m.cy / m.bmpH) * drawnH
                check(kotlin.math.abs(bodyCenterOnScreen - 500f) < 1e-3f) {
                    "GameBox body center drifted: $bodyCenterOnScreen"
                }
            }
    }

    // The scanner matches art by stem. A zipped and a raw ROM can share both images.
    private fun games(masks: List<Int>): MutableList<Entry> {
        val games = ArrayList<Entry>()
        for (i in masks.indices) {
            val mask = masks[i]
            val name =
                when (i) {
                    2 -> "Mother 3"
                    4 -> "DemiKids - Dark Version"
                    5 -> "DemiKids - Light Version"
                    else -> "Game" + i
                }
            for (ext in (if (((mask and 4)) == 0) listOf(".gba") else listOf(".gba", ".zip"))) {
                val e = Entry(Fixtures.ADVANCE, File(name + ext), emptyMap())
                if (((mask and 1)) != 0) {
                    e.cover = File("covers", name + ".png")
                }
                if (((mask and 2)) != 0) {
                    e.hero = File("fanart", name + ".jpg")
                }
                if (((mask and 8)) != 0) {
                    e.favorite = true
                }
                val playSlot = (mask ushr 4) and 3
                if (playSlot != 0) {
                    e.lastPlayed = (playSlot * 100 + i).toLong()
                }
                games.add(e)
            }
        }
        return games
    }

    private fun boxArt(e: Entry?): File? = e?.cover ?: e?.hero

    private fun washArt(e: Entry?): File? = e?.hero ?: e?.cover

    private fun choice(games: List<Entry>, i: Int): Entry? {
        if (i < 0 || i >= games.size || boxArt(games[i]) == null) {
            return null
        }
        return games[i]
    }

    private fun seriesKey(title: String): String {
        var end = title.length
        for (sep in arrayOf(" - ", ": ", " (")) {
            val idx = title.indexOf(sep)
            if (idx in 2 until end) end = idx
        }
        return title.substring(0, end).trim().lowercase(Locale.ROOT)
    }

    // Reference model matching FolderArt's priority: manual override -> lastPlayed -> favorite ->
    // system defaultBanner -> folder order, with distinct-series box-art flanks.
    private fun check(folder: Entry, order: List<Entry>, tile: Entry?, banner: Entry?) {
        val cover =
            if (tile != null && order.contains(tile) && boxArt(tile) != null) boxArt(tile)
            else if (folder.system == null) order.firstNotNullOfOrNull(::boxArt) else null

        val avoid = if (order.size == 1) null else cover
        val lead: Entry? =
            when {
                banner != null && order.contains(banner) && boxArt(banner) != null -> banner
                order.any { it.lastPlayed > 0 && boxArt(it) != null } ->
                    order
                        .filter { it.lastPlayed > 0 && boxArt(it) != null }
                        .maxWith(compareBy<Entry> { it.lastPlayed }.thenBy { -order.indexOf(it) })
                order.any { it.favorite && boxArt(it) != null } ->
                    order.first { it.favorite && boxArt(it) != null }
                folder.system == Fixtures.ADVANCE &&
                    order.any {
                        it.rom?.name?.contains("mother 3", ignoreCase = true) == true &&
                            boxArt(it) != null &&
                            boxArt(it) != avoid
                    } ->
                    order.first {
                        it.rom?.name?.contains("mother 3", ignoreCase = true) == true &&
                            boxArt(it) != null &&
                            boxArt(it) != avoid
                    }
                else ->
                    order.firstOrNull { boxArt(it) != null && boxArt(it) != avoid }
                        ?: order.firstOrNull { boxArt(it) != null }
            }
        val hero = boxArt(lead)
        val ambient = washArt(lead)

        val pool =
            order.filter { e ->
                e !== lead &&
                    boxArt(e) != null &&
                    (hero == null || (boxArt(e) != hero && e.hero != hero && e.cover != hero))
            }
        val ranked = ArrayList<Entry>(pool.size)
        val seen = Collections.newSetFromMap(IdentityHashMap<Entry, Boolean>())
        pool.filter { it.lastPlayed > 0 }
            .sortedByDescending { it.lastPlayed }
            .forEach { if (seen.add(it)) ranked.add(it) }
        pool.filter { it.favorite }.forEach { if (seen.add(it)) ranked.add(it) }
        val rest = pool.filter { it !in seen }
        if (folder.system == null || rest.size <= 4) {
            ranked.addAll(rest)
        } else {
            val n = rest.size
            val used = BooleanArray(n)
            var offset = 0
            while (ranked.size < pool.size) {
                var added = false
                for (b in 0 until 4) {
                    val idx = (b * n) / 4 + offset
                    if (idx < n && !used[idx]) {
                        used[idx] = true
                        ranked.add(rest[idx])
                        added = true
                    }
                }
                if (!added) break
                offset++
            }
            for (i in 0 until n) if (!used[i]) ranked.add(rest[i])
        }

        val previews = ArrayList<File>(4)
        val usedSeries = hashSetOf<String>()
        lead?.let { usedSeries.add(seriesKey(it.title)) }
        for (e in ranked) {
            val pic = boxArt(e) ?: continue
            if (pic == hero || previews.contains(pic)) continue
            val s = seriesKey(e.title)
            if (s.isNotEmpty() && !usedSeries.add(s)) continue
            previews.add(pic)
            if (previews.size == 4) break
        }
        if (previews.size < 4) {
            for (e in ranked) {
                val pic = boxArt(e) ?: continue
                if (pic == hero || previews.contains(pic)) continue
                previews.add(pic)
                if (previews.size == 4) break
            }
        }

        if (
            !Objects.equals(cover, folder.cover) ||
                !Objects.equals(hero, folder.hero) ||
                !Objects.equals(ambient, folder.ambient) ||
                previews != folder.previews
        ) {
            throw AssertionError(
                order.map { it.key } +
                    " expected " +
                    Arrays.asList(cover, hero, ambient, previews) +
                    " got " +
                    Arrays.asList(folder.cover, folder.hero, folder.ambient, folder.previews)
            )
        }
    }

    private fun history(masks: List<Int>, t: Int, h: Int, moves: List<Int>) {
        val order = games(masks)
        val tile = choice(order, t)
        val banner = choice(order, h)
        val system = Entry("gba", "GBA", Fixtures.ADVANCE)
        FolderArt.select(system, order, tile, banner)
        check(system, order, tile, banner)
        FolderArt.select(system, order, null, null)
        check(system, order, null, null)
        val b = Browser()
        b.shelf.names.put(ID, "Art")
        b.shelf.add(Shelf.HOME, ID)
        b.shelf.add(Shelf.TRAY, ID)
        val folder = Entry(ID, "Art")
        b.index.put(ID, folder)
        for (e in order) {
            b.shelf.add(ID, e.key)
            b.index.put(e.key, e)
        }
        if (tile != null) {
            b.shelf.covers.put(ID, tile.key)
        }
        if (banner != null) {
            b.shelf.banners.put(ID, banner.key)
        }
        b.refreshTray()
        folder.count = order.size
        FolderArt.select(folder, order, tile, banner)
        check(folder, order, tile, banner)
        if (order.size < 2) {
            return
        }
        for (move in moves) {
            b.open(ID)
            val from = (move / 2) % order.size
            val to = (if (move < 20) (from + 1) % order.size else 0)
            val save = move % 2 == 0
            b.go(from)
            b.beginMove()
            b.go(to)
            b.finishMove(save)
            if (save) {
                order.add(to, order.removeAt(from))
            }
            b.open(Shelf.HOME)
            check(checkNotNull(b.selected()), order, tile, banner)
            check(b.tray[0], order, tile, banner)
        }
        // A removed shortcut may still resolve in the library. Reuse the destination across reads.
        val removed = order.removeAt(0)
        FolderArt.select(system, order, tile, banner)
        check(system, order, tile, banner)
        FolderArt.select(folder, order, tile, banner)
        check(folder, order, tile, banner)
        order.add(removed)
        FolderArt.select(folder, order, tile, banner)
        check(folder, order, tile, banner)
    }
}
