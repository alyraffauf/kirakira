package town.aly.luma;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;

import java.util.List;

/** The lower Apps page. The upper activity retains the controller while it is open. */
final class AppDrawer {
    private final CompanionView view;
    private final Companion activity;
    private final List<Entry> apps;
    private final AppPages pages;
    private final Studio draw;
    private final Palette colors;
    private float downX, downY;
    private int pressed = -1;
    private boolean caught;

    AppDrawer(CompanionView view, Companion activity) {
        this.activity = activity;
        this.view = view;
        apps = activity.home.browser.library.apps;
        pages = new AppPages(apps.size());
        draw = view.draw;
        colors = view.colors;
        activity.home.art.loadApps(apps, pages);
    }

    void describe(CanvasAccess out) {
        out.add("back", "Close apps", 0, 0, 200, 130, view::dismissDrawer);
        if (apps.isEmpty()) out.add("empty", "No apps available", 0, 130, 1280, 680, null);
        for (int i = pages.start(); i < pages.end(); i++) {
            float x = AppPages.x(i), y = AppPages.y(i);
            view.shortcut(out, apps.get(i), false, x - 110, y - 106, x + 110, y + 141);
        }
        if (pages.pages <= 1) return;
        out.pages(this::turn);
        String position = ", page " + (pages.page() + 1) + " of " + pages.pages;
        out.add("previous", "Previous page" + position, 0, 685, 210, 810, () -> turn(-1));
        out.add("next", "Next page" + position, 1070, 685, 1280, 810, () -> turn(1));
    }

    private void turn(int direction) {
        pages.settle(direction, android.os.SystemClock.uptimeMillis());
        pageChanged();
    }

    private void pageChanged() {
        activity.home.art.loadApps(apps, pages);
        view.controlsChanged();
    }

    void render(Canvas c) {
        draw.hinge(c, 1280, colors);
        draw.glyphs.draw(c, "arrow-left-bold", 100, 64, 62, 0xff9ab6d7);
        draw.glyphs.draw(c, "squares-four-fill", 572, 64, 58, 0xffb28cff);
        draw.label(c, "Apps", 617, 79, 43, colors.ink, draw.bold, Paint.Align.LEFT);
        if (apps.isEmpty()) draw.center(c, "No apps available", 640, 444, 44, colors.muted);
        boolean enabled = ValueAnimator.areAnimatorsEnabled();
        long now = view.getDrawingTime();
        int before = pages.page();
        if (pages.animate(now, enabled)) view.postInvalidateOnAnimation();
        if (before != pages.page()) pageChanged();

        float dx = pages.offset();
        int neighbor = dx < 0 ? 1 : -1;
        page(c, pages.page(), dx);
        if (dx != 0) page(c, pages.relative(neighbor), dx + neighbor * AppPages.WIDTH);
        if (pages.pages > 1) footer(c, pages.relative(neighbor), Math.abs(dx) / AppPages.WIDTH);
    }

    private void page(Canvas c, int page, float offset) {
        int start = page * AppPages.SIZE;
        int end = Math.min(start + AppPages.SIZE, apps.size());
        for (int i = start; i < end; i++) {
            float x = AppPages.x(i) + offset, y = AppPages.y(i);
            if (x < -110 || x > AppPages.WIDTH + 110) continue;
            Entry app = apps.get(i);
            draw.icon(c, activity.home.art, app, view.glass, colors, x, y, pressed == i ? 77 : 85);
            if (app.favorite) draw.heart(c, x + 73, y - 71, 19, colors);
            draw.fit(c, app.title, x, y + 132, 32, 219, colors.ink, Paint.Align.CENTER);
        }
    }

    private void footer(Canvas c, int neighbor, float fraction) {
        draw.glyphs.draw(c, "caret-left-bold", 100, 748, 46, colors.muted);
        draw.glyphs.draw(c, "caret-right-bold", 1180, 748, 46, colors.muted);
        int current = pages.page();
        if (pages.pages > 20) {
            int nearest = fraction > .5f ? neighbor : current;
            draw.center(c, (nearest + 1) + " / " + pages.pages, 640, 759, 32, colors.muted);
        } else {
            float left = 640 - 15 * (pages.pages - 1);
            for (int p = 0; p < pages.pages; p++)
                c.drawCircle(left + 30 * p, 748, 5, draw.fill(0x66afbdcc));
            if (Math.abs(neighbor - current) == 1) {
                marker(c, left + 30 * (current + (neighbor - current) * fraction), 1);
            } else {
                // Wrap from the last page to the first without sweeping over unrelated dots.
                marker(c, left + 30 * current, 1 - fraction);
                marker(c, left + 30 * neighbor, fraction);
            }
        }
    }

    private void marker(Canvas c, float x, float size) {
        draw.box(c, x - 13 * size, 743, x + 13 * size, 753, 5, 0xff5de3c3);
    }

    void touch(TouchDrag drag, float x, float y, QuickTray tray) {
        int page = pages.page();
        if (drag.down) {
            downX = x;
            downY = y;
            caught = pages.grab();
            pressed = caught ? -1 : pages.hit(x, y);
        }
        if (drag.horizontal || drag.vertical) pressed = -1;
        if (drag.horizontal) pages.dragBy(drag.stepX);
        // CompanionView owns the rest of a vertical gesture, including its UP.
        if (drag.ended || drag.vertical) {
            if (drag.cancelled || drag.horizontal || drag.vertical)
                pages.finish(drag.cancelled || drag.vertical, drag.speedX, drag.time);
            else if (caught) pages.settle(0, drag.time);
            else tap(x, y, tray, drag.time);
            pressed = -1;
        }
        if (page != pages.page()) pageChanged();
        else view.invalidate();
    }

    private void tap(float x, float y, QuickTray tray, long now) {
        int pin = tray.hit(x, y);
        if (downY < 130 && y < 130 && downX < 200 && x < 200) view.dismissDrawer();
        else if (pressed >= 0 && pressed == pages.hit(x, y)) view.pick(apps.get(pressed));
        else if (pin >= 0 && pin == tray.hit(downX, downY))
            view.pick(activity.home.browser.tray.get(pin));
        else if (y > 685 && y < 810 && (x < 210 || x > 1070)) pages.settle(x < 640 ? -1 : 1, now);
    }
}
