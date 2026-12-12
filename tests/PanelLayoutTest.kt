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
