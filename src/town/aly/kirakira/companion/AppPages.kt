package town.aly.kirakira

import kotlin.math.abs

/** A separate page cursor keeps the companion from changing Home's selection. */
class AppPages(private val count: Int) :
    Pager(if (count <= 0) 0 else (count - 1) / SIZE + 1, 0, WIDTH.toFloat()) {
    fun start(): Int = selectedPage * SIZE

    fun end(): Int = pageEnd(start(), SIZE, count)

    fun hit(x: Float, y: Float): Int {
        for (i in start() until end()) {
            if (abs(x - x(i)) <= 110 && y >= y(i) - 106 && y <= y(i) + 141) return i
        }
        return -1
    }

    companion object {
        const val WIDTH = 1280
        const val COLUMNS = 5
        const val SIZE: Int = 2 * COLUMNS

        fun x(i: Int): Float = (168 + i % COLUMNS * 236).toFloat()

        fun y(i: Int): Float = (263 + i % SIZE / COLUMNS * 265).toFloat()
    }
}
