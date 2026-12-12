package town.aly.luma;

import android.content.res.Configuration;

/** Home shares a palette across displays. The in-game companion always uses dark colors. */
final class Palette {
    enum Mode {
        SYSTEM,
        LIGHT,
        DARK;

        boolean night(int uiMode) {
            return this == DARK
                    || (this == SYSTEM
                            && (uiMode & Configuration.UI_MODE_NIGHT_MASK)
                                    == Configuration.UI_MODE_NIGHT_YES);
        }
    }

    final boolean dark;
    final int ink, muted, canvas, tile, panel, hairline, selection, blue;

    Palette(boolean dark) {
        this.dark = dark;
        ink = color(0xff283241, 0xfff2f6ff);
        muted = color(0xff52647b, 0xffbac5d7);
        canvas = color(0xffe5e9f0, 0xff0e1320);
        tile = color(0xfff7fcff, 0xff293141);
        panel = color(0xfaf8fafd, 0xfc202633);
        hairline = color(0x30465c79, 0x36d5def1);
        selection = color(0xffb5f4e7, 0xff185c58);
        blue = color(0xff118ee5, 0xff65c5ff);
    }

    int color(int light, int night) {
        return dark ? night : light;
    }
}
