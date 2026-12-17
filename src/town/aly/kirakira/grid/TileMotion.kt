package town.aly.kirakira

/** A fast reversal can catch a tile partway through either its lift or its return. */
internal class TileMotion {
    class Departure(val index: Int, val lift: Float, val zoom: Float) {
        var age = 0L

        fun remaining(elapsed: Long) = 1f - Motion.smooth(Motion.progress(age + elapsed, 145))
    }

    private val departures = ArrayList<Departure>()

    fun hasDepartures() = departures.isNotEmpty()

    fun finishDepartures(): Boolean {
        if (departures.isEmpty()) return false
        departures.clear()
        return true
    }

    inline fun forEachDeparture(visit: (Departure) -> Unit) {
        for (i in departures.indices) visit(departures[i])
    }

    private var index = -1
    private var initialLift = 0f
    private var initialZoom = 0f

    fun departing(i: Int): Departure? {
        for (n in departures.indices) if (departures[n].index == i) return departures[n]
        return null
    }

    fun move(next: Int, elapsed: Long, jump: Boolean) {
        var nextLift = 0f
        var nextZoom = 0f
        if (jump || next < 0 || index < 0) {
            departures.clear()
        } else {
            // Keep the original return time even across several inputs in one animation.
            for (n in departures.indices.reversed()) {
                val tile = departures[n]
                tile.age += elapsed
                val remaining = tile.remaining(0)
                if (tile.index == next) {
                    nextLift = tile.lift * remaining
                    nextZoom = tile.zoom * remaining
                }
                if (tile.index == next || remaining == 0f) departures.removeAt(n)
            }
            val spring = spring(elapsed)
            if (index == next) {
                nextLift = lift(spring)
                nextZoom = zoom(elapsed, spring)
            } else {
                departures.add(Departure(index, lift(spring), zoom(elapsed, spring)))
            }
        }
        index = next
        initialLift = nextLift
        initialZoom = nextZoom
    }

    fun lift(spring: Float) = initialLift + (1f - initialLift) * spring

    fun zoom(elapsed: Long, spring: Float): Float {
        val pop = .062f * Motion.peak(Motion.progress(elapsed, DURATION))
        return initialZoom + (TileLayout.ZOOM - initialZoom) * spring + pop * (1f - initialLift)
    }

    companion object {
        const val HOP = 198
        const val DURATION = 310

        fun spring(elapsed: Long) = Motion.spring(Motion.progress(elapsed, HOP), 1.08f)
    }
}
