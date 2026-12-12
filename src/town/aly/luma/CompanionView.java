package town.aly.luma;

import static android.graphics.Paint.Align.*;

import android.graphics.*;
import android.os.SystemClock;
import android.view.*;

/** Touch surface laid out in the native 1280 x 960 coordinate space. */
final class CompanionView extends View {
    private final Companion activity;
    private final Home home;
    private final Entry item;
    final Studio draw;
    final Palette colors;
    private final QuickTray tray;
    private final CanvasAccess access;
    private final Paint shade = new Paint();
    Bitmap banner, cover, field, glass;
    AppDrawer drawer;
    private final Path clip = new Path();
    boolean badgesOpen;
    private boolean slider;
    private float trophyLeft = Float.NaN;
    private final TouchDrag drag = new TouchDrag();
    private final Slide drawerY;
    private final int drawerHeight;
    private boolean pulling, wasOpen;
    private final Runnable hideSlider =
            () -> {
                slider = false;
                controlsChanged();
            };

    private enum Target {
        NONE,
        WAKE,
        HOME,
        APPS,
        LINK,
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
        colors = new Palette(true);
        draw = new Studio(activity);
        tray = new QuickTray(home, draw, 1280, 960, colors);
        drawerHeight = home.browser.tray.isEmpty() ? 960 : 811;
        drawerY = new Slide(drawerHeight);
        int base = colors.canvas;
        shade.setShader(
                new LinearGradient(
                        0,
                        130,
                        0,
                        774,
                        new int[] {
                            0x19061423,
                            0x00061423,
                            base & 0x00ffffff,
                            (base & 0xffffff) | 0xce000000,
                            base
                        },
                        new float[] {0, .20f, .33f, .73f, 1},
                        Shader.TileMode.CLAMP));
        access = new CanvasAccess(this, 1280, 960, this::describe);
    }

    @Override
    public CanvasAccess getAccessibilityNodeProvider() {
        return access;
    }

    @Override
    protected boolean dispatchHoverEvent(MotionEvent event) {
        return access.hover(event) || super.dispatchHoverEvent(event);
    }

    void controlsChanged() {
        access.changed();
        invalidate();
    }

    private void describe(CanvasAccess out) {
        if (activity.promptOpen()) return;
        if (activity.sleeping()) {
            out.add("wake", "Wake lower screen", 0, 0, 1280, 960, () -> activate(Target.WAKE));
            return;
        }
        if (badgesOpen) {
            out.add("title", item.title + " achievements", 0, 0, 1060, 145, null);
            out.add(
                    "close",
                    "Close achievements",
                    1060,
                    0,
                    1280,
                    145,
                    () -> activate(Target.CLOSE));
            return;
        }
        if (drawer != null) drawer.describe(out);
        else {
            out.add("home", "Home", 0, 0, 211, 135, () -> activate(Target.HOME));
            if (slider) {
                ScreenLevels levels = activity.light.levels;
                out.add(
                        "link",
                        levels.linked()
                                ? "Both screens, unlink brightness"
                                : "Lower screen, link brightness",
                        211,
                        0,
                        478,
                        135,
                        () -> activate(Target.LINK));
                out.add(
                                "level",
                                levels.linked()
                                        ? "Brightness of both screens"
                                        : "Lower screen brightness",
                                478,
                                0,
                                893,
                                135,
                                null)
                        .slider(
                                ScreenLevels.MIN_PERCENT,
                                Math.round(levels.level() * 100),
                                value -> {
                                    activity.light.touch(false);
                                    activity.light.slide(value / 100f);
                                    activity.light.finishSlide();
                                    activity.light.touch(true);
                                    controlsChanged();
                                });
            } else out.add("apps", "Apps", 211, 0, 478, 135, () -> activate(Target.APPS));
            out.add(
                    "sun",
                    slider ? "Hide brightness" : "Brightness",
                    893,
                    0,
                    1069,
                    135,
                    () -> activate(Target.SUN));
            out.add("moon", "Blank lower screen", 1069, 0, 1280, 135, () -> activate(Target.MOON));
            String playing = "Playing " + CanvasAccess.label(item);
            out.add("playing", playing, 0, 135, 1280, 673, null)
                    .liveLabel(
                            () ->
                                    playing
                                            + ", elapsed "
                                            + PlaySession.elapsed(
                                                    SystemClock.uptimeMillis() - activity.started));
            Achievements.Score score = home.achievements.score(item);
            if (score != null)
                out.add(
                        "achievements",
                        "Achievements, " + score.earned() + " of " + score.total() + " earned",
                        0,
                        673,
                        1280,
                        790,
                        () -> activate(Target.TROPHY));
        }
        for (int i = 0; i < home.browser.tray.size(); i++) {
            float x = tray.x(i);
            shortcut(
                    out,
                    home.browser.tray.get(i),
                    true,
                    x - tray.step / 2,
                    tray.y - 69,
                    x + tray.step / 2,
                    tray.y + 69);
        }
    }

    void shortcut(CanvasAccess out, Entry entry, boolean pin, float l, float t, float r, float b) {
        CanvasAccess.Control control =
                out.add(
                        (pin ? "pin/" : "app/") + entry.key,
                        (pin ? "Tray, " : "") + CanvasAccess.label(entry),
                        l,
                        t,
                        r,
                        b,
                        () -> open(entry));
        if (!entry.folder())
            control.hold(
                    entry.favorite ? "Remove from favorites" : "Add to favorites",
                    () -> activity.askFavorite(entry));
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(activity.sleeping() ? Color.BLACK : colors.canvas);
        if (activity.sleeping()) return;
        c.save();
        c.scale(getWidth() / 1280f, getHeight() / 960f);
        if (drawerY.animate(
                getDrawingTime(), android.animation.ValueAnimator.areAnimatorsEnabled()))
            postInvalidateOnAnimation();
        else if (drawer != null && drawerY.position == drawerHeight && !pulling) closeDrawer();
        if (banner == null || badgesOpen) draw.bitmap(c, field, 0, 0, 1280, 960, true);
        if (badgesOpen) {
            draw.hinge(c, 1280, colors);
            draw.glyphs.draw(c, "trophy-fill", 94, 64, 56, 0xffffb634);
            draw.fit(c, item.title, 153, 79, 44, 926, colors.ink, LEFT);
            draw.glyphs.draw(c, "x-bold", 1180, 64, 54, colors.muted);
        } else {
            if (drawer == null || drawerY.position > 0) {
                if (item.rom != null && banner != null) game(c);
                else app(c);
                header(c);
            }
            if (drawer != null) {
                c.save();
                c.translate(0, drawerY.position);
                c.drawRect(0, 0, 1280, 960, draw.fill(colors.canvas));
                draw.bitmap(c, field, 0, 0, 1280, 960, true);
                c.clipRect(0, 0, 1280, drawerHeight - drawerY.position);
                drawer.render(c);
                c.restore();
            }
            if (!home.browser.tray.isEmpty()) tray.render(c, 1, -1, glass);
        }
        c.restore();
    }

    private void header(Canvas c) {
        draw.hinge(c, 1280, colors);
        draw.glyphs.draw(c, "house-simple", 100, 64, 64, 0xff9ab6d7);
        c.drawRect(210, 32, 212, 96, draw.fill(colors.hairline));
        c.drawRect(1068, 32, 1070, 96, draw.fill(colors.hairline));
        draw.glyphs.draw(c, "moon-stars-duotone", 1180, 64, 66, 0xffc5b3ff);
        draw.glyphs.draw(c, "sun-duotone", 960, 64, 70, 0xffffc567);
        if (!slider) {
            draw.glyphs.draw(c, "squares-four-fill", 309, 64, 63, 0xffb28cff);
            draw.label(c, "Apps", 362, 78, 40, colors.ink, draw.bold, LEFT);
            return;
        }
        ScreenLevels levels = activity.light.levels;
        boolean linked = levels.linked();
        draw.glyphs.draw(
                c,
                linked ? "link-bold" : "link-break-bold",
                292,
                64,
                54,
                linked ? 0xff62ebc9 : colors.muted);
        draw.label(c, linked ? "Both" : "Lower", 342, 77, 36, colors.ink, draw.bold, LEFT);
        draw.box(c, 522, 57, 837, 71, 7, colors.hairline);
        float x = 522 + 315 * levels.level();
        draw.box(c, 522, 57, x, 71, 7, 0xff5ee9c4);
        c.drawCircle(x, 64, 22, draw.fill(colors.ink));
    }

    private void glass(Canvas c, float l, float t, float r, float b, float radius) {
        draw.box(c, l, t + 5, r, b + 5, radius, 0x14051122);
        draw.box(c, l, t, r, b, radius, colors.color(0xeefbfcff, 0xcf14202e));
        draw.edge(c, l, t, r, b, radius, colors.color(0xdfffffff, 0x48e4f5ff), 2);
    }

    private void game(Canvas c) {
        c.save();
        c.clipRect(0, 130, 1280, 774);
        draw.bitmap(c, banner, 0, 130, 1280, 774, true);
        c.drawPaint(shade);
        c.restore();
        Bitmap tile = cover == null ? home.art.tile(item) : cover;
        float left = 72;
        if (tile != null) {
            float aspect = tile.getWidth() / (float) tile.getHeight();
            float w = Math.min(280, 212 * aspect), h = w / aspect;
            float top = 645 - h / 2;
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
        draw.label(c, item.system.title, left, 586, 34, colors.ink, draw.bold, LEFT);
        draw.fit(c, item.title, left, 662, 61, 1210 - left, colors.ink, LEFT);
        stats(c, left, 725);
    }

    private void app(Canvas c) {
        draw.icon(c, home.art, item, glass, colors, 640, 389, 143);
        draw.fit(c, item.title, 640, 632, 66, 1110, colors.ink, CENTER);
        stats(c, 0, 712);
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

    private Target hit(float x, float y) {
        if (activity.sleeping()) return Target.WAKE;
        if (badgesOpen) return y < 145 && x > 1060 ? Target.CLOSE : Target.NONE;
        if (y < 135) {
            if (x < 211) return Target.HOME;
            if (x > 1069) return Target.MOON;
            if (x >= 893) return Target.SUN;
            if (x < 478) return slider ? Target.LINK : Target.APPS;
            if (slider) return Target.SLIDER;
        }
        if (tray.hit(x, y) >= 0) return Target.PIN;
        if (y > 673 && y < 790 && x >= trophyLeft && x < trophyLeft + 620) return Target.TROPHY;
        return Target.NONE;
    }

    void pick(Entry entry) {
        if (drag.held()) {
            if (!entry.folder()) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                activity.askFavorite(entry);
            }
            return;
        }
        open(entry);
    }

    private void open(Entry entry) {
        if (drawer != null) closeDrawer();
        activity.shortcut(entry);
    }

    private void openDrawer() {
        slider = false;
        drawer = new AppDrawer(this, activity);
        drawerY.settle(0, SystemClock.uptimeMillis());
    }

    void dismissDrawer() {
        drawerY.settle(drawerHeight, SystemClock.uptimeMillis());
        invalidate();
    }

    void closeDrawer() {
        drawerY.grab();
        drawerY.position = drawerHeight;
        drawer = null;
        home.art.loadTile(item);
        for (Entry entry : home.browser.tray) home.art.loadTile(entry);
        controlsChanged();
    }

    private void activate(Target target) {
        removeCallbacks(hideSlider);
        // Accessibility actions bypass the activity's touch dispatcher.
        activity.light.touch(true);
        switch (target) {
            case WAKE, MOON -> {
                slider = false;
                activity.toggleBlack();
            }
            case HOME -> activity.goHome(null);
            case APPS -> openDrawer();
            case LINK -> activity.light.toggle();
            case TROPHY, CLOSE -> {
                slider = false;
                activity.toggleBadges();
            }
            case SUN -> slider = !slider;
            case NONE -> slider = false;
            default -> {}
        }
        controlsChanged();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX() * 1280 / getWidth(), y = e.getY() * 960 / getHeight();
        int action = e.getActionMasked();
        if (!drag.read(this, e, 1280, 960)) return true;
        if (drag.down) {
            wasOpen = drawer != null && drawerY.position < drawerHeight / 2f;
            pulling = drawerY.grab();
        }
        if (drag.vertical
                && !pulling
                && !activity.sleeping()
                && !badgesOpen
                && (drawer != null
                        || (down != Target.SLIDER && drag.startY > 135 && drag.dy < 0))) {
            if (drawer == null) {
                slider = false;
                drawer = new AppDrawer(this, activity);
            } else drawer.touch(drag, x, y, tray);
            pulling = true;
        }
        if (pulling) {
            if (drag.vertical) drawerY.drag(drag.stepY, 0, drawerHeight);
            if (drag.ended) {
                boolean open = drawerY.position < drawerHeight / 2f;
                if (drag.cancelled) open = wasOpen;
                else if (Math.abs(drag.speedY) >= 900 && Math.abs(drag.dy) > 32)
                    open = drag.speedY < 0;
                drawerY.settle(open ? 0 : drawerHeight, drag.time);
                pulling = false;
                down = Target.NONE;
                access.changed();
            }
            invalidate();
            return true;
        }
        if (drawer != null) {
            drawer.touch(drag, x, y, tray);
            return true;
        }
        switch (action) {
            case MotionEvent.ACTION_DOWN -> {
                removeCallbacks(hideSlider);
                down = hit(x, y);
                pin = tray.hit(x, y);
            }
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                if (down == Target.SLIDER) activity.light.finishSlide();
                down = Target.NONE;
                if (slider && !access.exploring()) postDelayed(hideSlider, 4000);
                access.changed();
                return true;
            }
        }
        if (down == Target.SLIDER) {
            activity.light.slide((x - 522) / 315);
            invalidate();
        }
        if (action == MotionEvent.ACTION_UP) {
            if (down == Target.SLIDER) {
                activity.light.finishSlide();
                access.changed();
            } else if (!drag.horizontal && !drag.vertical && down == hit(x, y)) {
                if (down == Target.PIN) {
                    slider = false;
                    if (pin >= 0 && pin == tray.hit(x, y)) pick(home.browser.tray.get(pin));
                    access.changed();
                } else activate(down);
            }
            down = Target.NONE;
            if (slider && !access.exploring()) postDelayed(hideSlider, 4000);
            invalidate();
        }
        return true;
    }
}
