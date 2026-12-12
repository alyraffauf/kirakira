package town.aly.kirakira

import kotlin.math.abs

object PanelLayoutTest {
    @JvmStatic
    fun main(args: Array<String>) {
        // Include small windows, noninteger scales, square and ultrawide panels in either role.
        for (width in listOf(480, 960, 1240, 1280, 1600, 1920, 2560, 3440)) {
            for (height in listOf(480, 720, 800, 960, 1080, 1200, 1440)) {
                for (wide in listOf(true, false)) {
                    val layout = PanelLayout(wide, width, height)
                    check(layout.inset >= 0 && layout.extraHeight >= 0)
                    check(abs(layout.width * layout.scale - width) < .001f)
                    check(abs(layout.height * layout.scale - height) < .001f)
                    for (rows in 2..4) {
                        check(abs(layout.rowGap(rows) * (rows + 1) - layout.extraHeight) < .001f)
                    }
                    for (dense in listOf(false, true)) {
                        val tiles = TileLayout.forPanel(wide, dense, overview = true)
                        val barEdge = PanelLayout.BAR_INSET + PanelLayout.BAR_HEIGHT / 2
                        val radius = tiles.tile * .61f
                        for (i in 0 until 6) {
                            val x = tiles.x(i, 6)
                            val y = tiles.y(i, 6, layout)
                            check(abs(x) + radius < layout.width / 2)
                            check(y - radius > barEdge && y + radius < layout.height - barEdge)
                        }
                    }
                    val center = if (wide) 960f else 640f
                    check(abs(layout.contentX(width / 2f) - center) < .001f)
                    for (x in listOf(0f, 100f, center, 2 * center)) {
                        val pixel = (layout.inset + x) * layout.scale
                        check(abs(layout.contentX(pixel) - x) < .001f)
                    }
                }
            }
        }
        println("Panel scale, row spacing and touch alignment passed")
    }
}
