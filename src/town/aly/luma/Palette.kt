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

    val ink = color(0xff283241.toInt(), 0xfff2f6ff.toInt())
    val muted = color(0xff52647b.toInt(), 0xffbac5d7.toInt())
    val canvas = color(0xffe5e9f0.toInt(), 0xff0e1320.toInt())
    val tile = color(0xfff7fcff.toInt(), 0xff293141.toInt())
    val panel = color(0xfaf8fafd.toInt(), 0xfc202633.toInt())
    val hairline = color(0x30465c79, 0x36d5def1)
    val selection = color(0xffb5f4e7.toInt(), 0xff185c58.toInt())
    val blue = color(0xff118ee5.toInt(), 0xff65c5ff.toInt())

    fun color(light: Int, night: Int): Int = if (dark) night else light
}
