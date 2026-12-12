package town.aly.luma

import android.content.res.Configuration

/** Home shares a palette across displays. The in-game companion always uses dark colors. */
class Palette(val dark: Boolean) {
    enum class Mode {
        SYSTEM,
        LIGHT,
        DARK;

        fun night(uiMode: Int): Boolean =
            this == DARK ||
                this == SYSTEM &&
                    (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    val ink = color(0xff283241.toInt(), 0xfff5f6f8.toInt())
    val muted = color(0xff52647b.toInt(), 0xffa6acb8.toInt())
    val canvas = color(0xffe5e9f0.toInt(), 0xff08090c.toInt())
    val tile = color(0xfff7fcff.toInt(), 0xff1c1e24.toInt())
    val panel = color(0xfaf8fafd.toInt(), 0xfc15171c.toInt())
    val hairline = color(0x30465c79, 0x2ce4e8f0)
    val selection = color(0xffb5f4e7.toInt(), 0xff164842.toInt())
    val blue = color(0xff118ee5.toInt(), 0xff65c5ff.toInt())

    fun color(light: Int, night: Int): Int = if (dark) night else light
}
