package town.aly.kirakira

import kotlin.math.abs

object TileMotionTest {
    private data class Pose(val lift: Float, val zoom: Float)

    // Sample the whole row, including tiles already back on the static layer.
    private fun TileMotion.row(selected: Int, elapsed: Long): List<Pose> {
        val result = Array<Pose?>(4) { i ->
            if (i == selected || departing(i) != null) null else Pose(0f, 0f)
        }
        val spring = TileMotion.spring(elapsed)
        result[selected] = Pose(lift(spring), zoom(elapsed, spring))
        forEachDeparture { tile ->
            check(result[tile.index] == null) { "Two copies of tile ${tile.index}" }
            val decay = tile.remaining(elapsed)
            result[tile.index] = Pose(tile.lift * decay, tile.zoom * decay)
        }
        return result.mapIndexed { i, pose -> checkNotNull(pose) { "Missing tile $i" } }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        // The underline arrives before the selected tile finishes its zoom.
        val focus = TileMotion()
        focus.move(0, 0, jump = true)
        focus.move(1, 500, jump = false)
        val hop = focus.row(1, TileMotion.HOP.toLong())[1]
        check(hop.lift == 1f && hop.zoom > TileLayout.ZOOM)
        val settled = focus.row(1, TileMotion.DURATION.toLong())
        check(settled[1] == Pose(1f, TileLayout.ZOOM))
        check(focus.row(1, TileMotion.DURATION - 1L) != settled) { "Redrawing after focus settled" }
        check(focus.row(1, 500) == settled)

        // Reverse at every millisecond of the hop and zoom, including the first frame.
        for (delay in 0L..TileMotion.DURATION.toLong()) {
            val motion = TileMotion()
            var selected = 0
            motion.move(selected, 0, jump = true)
            fun step(next: Int, elapsed: Long) {
                val before = motion.row(selected, elapsed)
                motion.move(next, elapsed, jump = false)
                val after = motion.row(next, 0)
                for (i in before.indices) {
                    check(
                        abs(before[i].lift - after[i].lift) < .00001f &&
                            abs(before[i].zoom - after[i].zoom) < .00001f
                    ) { "Tile $i jumped on $selected → $next at $elapsed ms: ${before[i]} → ${after[i]}" }
                }
                selected = next
            }
            step(1, 500)
            step(0, delay)
            step(2, 17)
            val uninterrupted = motion.row(2, 110)[0]
            step(3, 35)
            check(motion.row(3, 75)[0] == uninterrupted) { "Extra input restarted tile 0's return" }
            check(motion.row(3, TileMotion.HOP.toLong()).take(3).all { it == Pose(0f, 0f) }) {
                "Returning a tile to the cached page would change its geometry"
            }
            check(motion.finishDepartures())
            check(!motion.finishDepartures() && !motion.hasDepartures())
            motion.move(0, 0, jump = false)
            motion.move(1, 8, jump = true)
            check(motion.row(1, 0).all { abs(it.lift) < .00001f && abs(it.zoom) < .00001f }) {
                "A different page inherited the old row's motion"
            }
        }
        println("Tile reversals, overlapping returns and page changes passed")
    }
}
