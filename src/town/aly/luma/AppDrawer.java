package town.aly.luma;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.MotionEvent;

import java.util.List;

/** A touch-only Apps page. The upper activity retains the controller while it is open. */
final class AppDrawer {
    private final CompanionView view;
    private final Companion activity;
    private final List<Entry> apps;
    private final AppPages pages;
    private final Studio draw;
    private final Palette colors;
    private float downX, downY;
    private int pressed = -1, direction;
    private long transition;
    private boolean touching;

    AppDrawer(CompanionView view, Companion activity) {
        this.activity = activity;
        this.view = view;
        apps = activity.home.browser.library.apps;
        pages = new AppPages(apps.size());
        draw = view.draw;
        colors = view.colors;
        show(0);
    }

    private void show(int step) {
        if (step != 0 && !pages.move(step)) return;
        direction = step;
        transition = SystemClock.uptimeMillis();
        activity.home.art.loadApps(apps, pages.start(), pages.end());
        view.invalidate();
    }

    void render(Canvas c) {
        draw.hinge(c, 1280, colors);
        draw.glyphs.draw(c, "arrow-left-bold", 100, 64, 62, 0xff9ab6d7);
        draw.glyphs.draw(c, "squares-four-fill", 572, 64, 58, 0xffb28cff);
        draw.label(c, "Apps", 617, 79, 43, colors.ink, draw.bold, Paint.Align.LEFT);
        if (apps.isEmpty()) draw.center(c, "No apps available", 640, 444, 44, colors.muted);
        float t =
                ValueAnimator.areAnimatorsEnabled()
                        ? Motion.progress(view.getDrawingTime() - transition, 200)
                        : 1;
        if (t < 1) view.postInvalidateOnAnimation();
        float offset = (1 - Motion.spring(t, .45f)) * 90;
        c.save();
        c.translate(direction * offset, direction == 0 ? offset : 0);
        for (int i = pages.start(); i < pages.end(); i++) {
            Entry app = apps.get(i);
            float x = AppPages.x(i), y = AppPages.y(i);
            draw.icon(c, activity.home.art, app, view.glass, colors, x, y, pressed == i ? 77 : 85);
            draw.fit(c, app.title, x, y + 132, 32, 219, colors.ink, Paint.Align.CENTER);
        }
        c.restore();
        if (pages.pages <= 1) return;
        draw.glyphs.draw(c, "caret-left-bold", 100, 748, 46, colors.muted);
        draw.glyphs.draw(c, "caret-right-bold", 1180, 748, 46, colors.muted);
        if (pages.pages > 20) {
            draw.center(c, (pages.page() + 1) + " / " + pages.pages, 640, 759, 32, colors.muted);
        } else {
            for (int p = 0; p < pages.pages; p++) {
                float x = 640 + 30 * (p - (pages.pages - 1) * .5f);
                if (p == pages.page()) draw.box(c, x - 13, 743, x + 13, 753, 5, 0xff5de3c3);
                else c.drawCircle(x, 748, 5, draw.fill(0x66afbdcc));
            }
        }
    }

    void touch(int action, float x, float y, QuickTray tray) {
        if (action == MotionEvent.ACTION_DOWN) {
            downX = x;
            downY = y;
            pressed = pages.hit(x, y);
            touching = true;
        } else if (action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_DOWN) {
            pressed = -1;
            touching = false;
        } else if (touching && action == MotionEvent.ACTION_UP) {
            touching = false;
            int selected = pressed;
            pressed = -1;
            float dx = x - downX, dy = y - downY;
            int pin = tray.hit(x, y);
            if (Math.abs(dx) > 100 && Math.abs(dx) > Math.abs(dy)) show(dx < 0 ? 1 : -1);
            else if (dy > 115 || (downY < 130 && y < 130 && downX < 200 && x < 200))
                view.closeDrawer();
            else if (Math.abs(dx) < 60 && Math.abs(dy) < 60) {
                if (selected >= 0 && selected == pages.hit(x, y)) launch(apps.get(selected));
                else if (pin >= 0 && pin == tray.hit(downX, downY))
                    launch(activity.home.browser.tray.get(pin));
                else if (y > 685 && y < 810 && (x < 210 || x > 1070)) show(x < 640 ? -1 : 1);
            }
        }
        view.invalidate();
    }

    private void launch(Entry entry) {
        view.closeDrawer();
        activity.shortcut(entry);
    }
}
