package town.aly.luma;

import static android.graphics.Shader.TileMode.CLAMP;

import android.graphics.*;

/** A small persistent row. Focus never changes the grid's remembered position. */
final class QuickTray {
    private final Browser browser;
    private final Home home;
    private final Studio draw;
    private final Palette colors;
    final float middle, y, step;
    private final Paint glass = new Paint(Paint.ANTI_ALIAS_FLAG);

    QuickTray(Home home, Studio draw, float width, float height) {
        this(home, draw, width, height, home.palette);
    }

    QuickTray(Home home, Studio draw, float width, float height, Palette palette) {
        this.home = home;
        browser = home.browser;
        this.draw = draw;
        colors = palette;
        middle = width / 2;
        y = height - 76;
        step = width > 1400 ? 116 : 105;
        glass.setShader(
                new LinearGradient(
                        0,
                        y - 57,
                        0,
                        y + 57,
                        colors.dark
                                ? new int[] {0xd0343f50, 0xe5202734, 0xeb262f3e}
                                : new int[] {0xeaffffff, 0x98f8fbff, 0xccebf2fa},
                        null,
                        CLAMP));
    }

    private float x(int i) {
        return middle + (i - (browser.tray.size() - 1) * .5f) * step;
    }

    int closest(float px) {
        return Math.max(0, Math.min(browser.tray.size() - 1, Math.round((px - x(0)) / step)));
    }

    int hit(float px, float py) {
        if (browser.tray.isEmpty() || Math.abs(py - y) > 69) return -1;
        int i = closest(px);
        return Math.abs(px - x(i)) <= step * .5f ? i : -1;
    }

    void render(Canvas c, float progress) {
        render(c, progress, browser.quick, home.art.glass);
    }

    void render(Canvas c, float progress, int focused, Bitmap base) {
        int count = browser.tray.size();
        if (count == 0) {
            if (browser.selected() == null) return;
            c.drawCircle(middle, y, 42, glass);
            draw.glyphs.draw(c, "plus-bold", middle, y, 42, colors.muted);
            return;
        }
        float radius = step * (count - 1) / 2 + 68;
        draw.box(
                c,
                middle - radius - 2,
                y - 53,
                middle + radius + 2,
                y + 62,
                58,
                colors.color(0x11395875, 0x4102060e));
        c.drawRoundRect(middle - radius, y - 56, middle + radius, y + 56, 56, 56, glass);
        draw.edge(
                c,
                middle - radius,
                y - 56,
                middle + radius,
                y + 56,
                56,
                colors.color(0xdfffffff, 0x3ad1e5ff),
                2.25f);
        for (int i = 0; i < count; i++) {
            Entry entry = browser.tray.get(i);
            boolean picked = i == focused;
            float t = picked ? Motion.spring(progress, 1.4f) : 0;
            float x = x(i), cy = y - 13 * t, r = 37 + 10 * t;
            if (picked) {
                draw.bitmap(c, home.art.halo, x - 66, cy - 66, x + 66, cy + 66, false);
                draw.box(
                        c, x - 14, y + 43, x + 14, y + 50, 4, colors.color(0xff01877b, 0xff60ffe2));
            }
            if (entry.folder()) {
                float edge = 1.25f * r;
                draw.bitmap(
                        c,
                        picked ? home.art.litGlass : base,
                        x - edge,
                        cy - edge,
                        x + edge,
                        cy + edge,
                        false);
            }
            Bitmap icon = home.art.tile(entry);
            if (icon != null) draw.bitmap(c, icon, x - r, cy - r, x + r, cy + r, false);
            else draw.box(c, x - r, cy - r, x + r, cy + r, 19, colors.tile);
            if (entry.favorite) draw.heart(c, x + r - 5, cy - r + 6, 14, colors);
        }
    }
}
