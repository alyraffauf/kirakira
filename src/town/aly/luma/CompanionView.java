package town.aly.luma;

import static android.graphics.Paint.Align.*;

import android.graphics.*;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.*;

/** Touch surface laid out in the native 1280 x 960 coordinate space. */
final class CompanionView extends View {
    private final Companion activity;
    private final Home home;
    private final Entry item;
    final Studio draw;
    final Palette colors;
    private final QuickTray tray;
    private final Paint shade = new Paint();
    Bitmap banner, cover;
    private final Path clip = new Path();
    boolean black, badgesOpen;
    float level = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
    private boolean slider;
    private float defaultLevel, trophyLeft = Float.NaN;

    private enum Target {
        NONE,
        WAKE,
        HOME,
        SUN,
        MOON,
        TROPHY,
        SLIDER,
        PIN,
        CLOSE
    }

    private Target down = Target.NONE;
    private int pin = -1;

    CompanionView(Companion activity) {
        super(activity);
        this.activity = activity;
        home = activity.home;
        item = activity.item;
        colors = new Palette(home.appearance.night(getResources().getConfiguration().uiMode));
        draw = new Studio(activity);
        tray = new QuickTray(home, draw, 1280, 916);
        int base = colors.canvas;
        shade.setShader(
                new LinearGradient(
                        0,
                        0,
                        0,
                        680,
                        new int[] {
                            0x46061423,
                            0x00061423,
                            base & 0x00ffffff,
                            (base & 0xffffff) | 0xb5000000,
                            base
                        },
                        new float[] {0, .24f, .41f, .76f, 1},
                        Shader.TileMode.CLAMP));
        setContentDescription("Companion for " + item.title);
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(black ? Color.BLACK : colors.canvas);
        if (black) return;
        c.save();
        c.scale(getWidth() / 1280f, getHeight() / 960f);
        if (badgesOpen) {
            draw.glyphs.draw(c, "trophy-fill", 92, 78, 53, 0xffffb634);
            draw.fit(c, item.title, 146, 94, 45, 922, colors.ink, LEFT);
            button(c, 1182, "x-bold", colors.ink);
        } else {
            if (banner == null) draw.bitmap(c, home.art.wallpaper, 0, 0, 1280, 960, true);
            if (item.rom != null && banner != null) game(c);
            else app(c);
            if (!home.browser.tray.isEmpty()) tray.render(c, 1, -1);
            button(c, 96, "house-simple", colors.ink);
            button(c, 1184, "moon-stars-duotone", colors.color(0xff6351af, 0xffc5b3ff));
            if (slider) {
                glass(c, 605, 34, 1124, 126, 46);
                draw.glyphs.draw(c, "sun-duotone", 655, 80, 50, colors.ink);
                draw.box(c, 716, 73, 1076, 87, 7, colors.hairline);
                float x = 716 + 360 * (level < 0 ? defaultLevel : level);
                draw.box(c, 716, 73, x, 87, 7, colors.color(0xff02a888, 0xff5ee9c4));
                c.drawCircle(x, 80, 21, draw.fill(colors.ink));
            } else button(c, 1068, "sun-duotone", colors.color(0xffaa5900, 0xffffc567));
        }
        c.restore();
    }

    private void button(Canvas c, float x, String name, int color) {
        glass(c, x - 46, 34, x + 46, 126, 46);
        draw.glyphs.draw(c, name, x, 80, 49, color);
    }

    private void glass(Canvas c, float l, float t, float r, float b, float radius) {
        draw.box(c, l, t + 5, r, b + 5, radius, 0x14051122);
        draw.box(c, l, t, r, b, radius, colors.color(0xeefbfcff, 0xcf14202e));
        draw.edge(c, l, t, r, b, radius, colors.color(0xdfffffff, 0x48e4f5ff), 2);
    }

    private void game(Canvas c) {
        c.save();
        c.clipRect(0, 0, 1280, 680);
        draw.bitmap(c, banner, 0, 0, 1280, 680, true);
        c.drawPaint(shade);
        c.restore();
        Bitmap tile = cover == null ? home.art.tile(item) : cover;
        float left = 72;
        if (tile != null) {
            float aspect = tile.getWidth() / (float) tile.getHeight();
            float w = Math.min(280, 212 * aspect), h = w / aspect;
            float top = 590 - h / 2;
            float radius = Math.min(w, h) * .12f;
            glass(c, 65, top - 6, 77 + w, top + h + 6, radius + 6);
            clip.rewind();
            clip.addRoundRect(71, top, 71 + w, top + h, radius, radius, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            draw.bitmap(c, tile, 71, top, 71 + w, top + h, false);
            c.restore();
            left = 111 + w;
        }
        draw.label(c, item.system.title, left, 531, 34, colors.ink, draw.bold, LEFT);
        draw.fit(c, item.title, left, 607, 61, 1210 - left, colors.ink, LEFT);
        stats(c, left, 670);
    }

    private void app(Canvas c) {
        Bitmap tile = home.art.tile(item);
        if (tile != null) {
            draw.bitmap(c, tile, 504, 208, 776, 480, false);
        }
        draw.fit(c, item.title, 640, 594, 68, 1110, colors.ink, CENTER);
        stats(c, 0, 678);
    }

    private void stats(Canvas c, float x, float y) {
        String time = PlaySession.elapsed(SystemClock.uptimeMillis() - activity.started);
        Achievements.Score score = home.achievements.score(item);
        float width = 58 + draw.measure(time, 37, draw.bold);
        float space = Math.max(255, width + 42);
        if (x == 0) x = (1280 - (score == null ? width : space + 550)) / 2;
        draw.glyphs.draw(c, "timer-duotone", x + 22, y, 46, colors.color(0xff007b69, 0xff62ebc9));
        draw.label(c, time, x + 58, y + 13, 37, colors.ink, draw.bold, LEFT);
        trophyLeft = score == null ? Float.NaN : x + space - 24;
        if (score == null) return;
        float start = x + space;
        String count = score.earned() + " / " + score.total();
        draw.glyphs.draw(c, "trophy-fill", start + 20, y, 46, colors.color(0xffb36c00, 0xffffbf45));
        draw.label(c, count, start + 57, y + 13, 37, colors.ink, draw.bold, LEFT);
        float l = start + 86 + draw.measure(count, 37, draw.bold), r = start + 495;
        draw.box(c, l, y - 7, r, y + 7, 7, colors.hairline);
        if (score.earned() > 0 && score.total() > 0)
            draw.box(
                    c,
                    l,
                    y - 7,
                    l + (r - l) * Math.min(1, score.earned() / (float) score.total()),
                    y + 7,
                    7,
                    colors.color(0xff009879, 0xff5ee8bf));
        draw.glyphs.draw(c, "caret-right-bold", r + 40, y, 30, colors.muted);
    }

    private float displayLevel() {
        var resolver = getContext().getContentResolver();
        try {
            int lower = Settings.System.getInt(resolver, "dual_screen_brightness_level", -1);
            if (lower >= 0 && lower <= 100) return lower / 100f;
        } catch (SecurityException ignored) {
            // Some Android builds restrict access to vendor settings.
        }
        return Math.min(
                1, Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 120) / 255f);
    }

    private Target hit(float x, float y) {
        if (black) return Target.WAKE;
        if (badgesOpen) return y < 152 ? Target.CLOSE : Target.NONE;
        if (y < 149) {
            if (x < 165) return Target.HOME;
            if (x > 1130) return Target.MOON;
            if (slider && x >= 596) return x < 698 ? Target.SUN : Target.SLIDER;
            if (!slider && x >= 1005) return Target.SUN;
        }
        if (tray.hit(x, y) >= 0) return Target.PIN;
        if (y > 620 && y < 749 && x >= trophyLeft && x < trophyLeft + 620) return Target.TROPHY;
        return Target.NONE;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX() * 1280 / getWidth(), y = e.getY() * 960 / getHeight();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                down = hit(x, y);
                pin = tray.hit(x, y);
            }
            case MotionEvent.ACTION_CANCEL -> down = Target.NONE;
            case MotionEvent.ACTION_UP -> {
                if (down == hit(x, y)) {
                    switch (down) {
                        case WAKE, MOON -> activity.toggleBlack();
                        case HOME -> activity.goHome(null);
                        case TROPHY, CLOSE -> activity.toggleBadges();
                        case PIN -> {
                            if (pin >= 0 && pin == tray.hit(x, y))
                                activity.shortcut(home.browser.tray.get(pin));
                        }
                        case SUN -> {
                            slider = !slider;
                            if (slider && level < 0) defaultLevel = displayLevel();
                        }
                        case NONE -> slider = false;
                        default -> {}
                    }
                }
                down = Target.NONE;
                invalidate();
            }
        }
        if (down == Target.SLIDER) {
            level = Math.max(.02f, Math.min(1, (x - 716) / 360));
            activity.brightness(level);
            invalidate();
        }
        return true;
    }
}
