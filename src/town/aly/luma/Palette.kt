package town.aly.luma

import android.content.res.Configuration

/** Home shares a palette across displays. The in-game companion always uses dark colors. */
class Palette(@JvmField val dark: Boolean) {
    enum class Mode {
        SYSTEM,
        LIGHT,
        DARK;

        fun night(uiMode: Int): Boolean =
            this == DARK ||
                (this == SYSTEM &&
                    ((uiMode and Configuration.UI_MODE_NIGHT_MASK)) ==
                        Configuration.UI_MODE_NIGHT_YES)
    }

    @JvmField val ink = color(0xff283241.toInt(), 0xfff2f6ff.toInt())
    @JvmField val muted = color(0xff52647b.toInt(), 0xffbac5d7.toInt())
    @JvmField val canvas = color(0xffe5e9f0.toInt(), 0xff0e1320.toInt())
    @JvmField val tile = color(0xfff7fcff.toInt(), 0xff293141.toInt())
    @JvmField val panel = color(0xfaf8fafd.toInt(), 0xfc202633.toInt())
    @JvmField val hairline = color(0x30465c79, 0x36d5def1)
    @JvmField val selection = color(0xffb5f4e7.toInt(), 0xff185c58.toInt())
    @JvmField val blue = color(0xff118ee5.toInt(), 0xff65c5ff.toInt())

    fun color(light: Int, night: Int): Int = if (dark) night else light
}
