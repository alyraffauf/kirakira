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
                lists().of(integers().between(0, 7)).ofSizeBetween(0, 9),
                integers().between(-3, 10),
                integers().between(-3, 10),
                lists().of(integers().between(0, 39)).ofSizeBetween(1, 10),
            )
            .checkAssert(ArtProperties::history)
    }

    // The scanner matches art by stem. A zipped and a raw ROM can share both images.
    private fun games(masks: List<Int>): MutableList<Entry> {
        val games = ArrayList<Entry>()
        for (i in masks.indices) {
            val mask = masks[i]
            val name = (if (i == 2) "Mother 3" else "Game" + i)
            for (ext in (if (((mask and 4)) == 0) listOf(".gba") else listOf(".gba", ".zip"))) {
                val e = Entry(Fixtures.ADVANCE, File(name + ext), emptyMap())
                if (((mask and 1)) != 0) {
                    e.cover = File("covers", name + ".png")
                }
                if (((mask and 2)) != 0) {
                    e.hero = File("fanart", name + ".jpg")
                }
                games.add(e)
            }
        }
        return games
    }

    private fun choice(games: List<Entry>, i: Int): Entry? {
        if (i < 0 || i >= games.size || picture(games[i]) == null) {
            return null
        }
        return games[i]
    }

    private fun picture(e: Entry?): File? {
        return e?.hero ?: e?.cover
    }

    // Rank the complete candidate set, preserving the first occurrence of each path.
    private fun check(folder: Entry, order: List<Entry>, tile: Entry?, banner: Entry?) {
        val ranked = linkedSetOf<File>()
        for (e in order) {
            e.hero?.let(ranked::add)
        }
        for (e in order) {
            e.cover?.let(ranked::add)
        }

        val cover =
            (if (order.contains(tile)) picture(tile)
            else
                (if (folder.system == null && ranked.isNotEmpty()) ranked.iterator().next()
                else null))
        if (order.size > 1) {
            ranked.remove(cover)
        }
        var hero = (if (ranked.isEmpty()) cover else ranked.iterator().next())
        if (folder.system == Fixtures.ADVANCE) {
            for (e in order) {
                if ((e.title == "Mother 3") && e.hero in ranked) {
                    hero = e.hero
                }
            }
        }
        if (order.contains(banner)) {
            hero = picture(banner)
        }
        val main = hero
        val previews =
            order
                .stream()
                .filter({ e -> main == null || !((main == e.hero) || (main == e.cover)) })
                .map(ArtProperties::picture)
                .filter(Objects::nonNull)
                .distinct()
                .limit(4L)
                .toList()
        if (
            !Objects.equals(cover, folder.cover) ||
                !Objects.equals(hero, folder.hero) ||
                previews != folder.previews
        ) {
            throw AssertionError(
                order.map { it.key } +
                    " expected " +
                    Arrays.asList(cover, hero, previews) +
                    " got " +
                    Arrays.asList(folder.cover, folder.hero, folder.previews)
            )
        }
    }

    private fun history(masks: List<Int>, t: Int, h: Int, moves: List<Int>) {
        val order = games(masks)
        val tile = choice(order, t)
        val banner = choice(order, h)
        val system = Entry("gba", "GBA", Fixtures.ADVANCE, null)
        FolderArt.select(system, order, tile, banner)
        check(system, order, tile, banner)
        FolderArt.select(system, order, null, null)
        check(system, order, null, null)
        val b = Browser()
        b.shelf.names.put(ID, "Art")
        b.shelf.add(Shelf.HOME, ID)
        b.shelf.add(Shelf.TRAY, ID)
        val folder = Entry(ID, "Art", null, null)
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
