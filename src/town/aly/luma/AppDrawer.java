package town.aly.luma;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;

import java.util.List;

/** A touch-only Apps page. The upper activity retains the controller while it is open. */
final class AppDrawer {
    private final CompanionView view;
    private final Companion activity;
    private final List<Entry> apps;
    private final AppPages pages;
    private final Studio draw;
    private final Palette colors;
    private final float scale, slop;
    private final long opened = SystemClock.uptimeMillis();
    private float downX, downY, lastX;
    private long lastMove;
    private int pressed = -1;
    private boolean horizontal, vertical, caught;
    private VelocityTracker velocity;

    AppDrawer(CompanionView view, Companion activity) {
        this.activity = activity;
        this.view = view;
        apps = activity.home.browser.library.apps;
        pages = new AppPages(apps.size());
        draw = view.draw;
        colors = view.colors;
        scale = AppPages.WIDTH / (float) view.getWidth();
        slop = ViewConfiguration.get(activity).getScaledTouchSlop() * scale;
        activity.home.art.loadApps(apps, pages);
    }

    void render(Canvas c) {
        draw.hinge(c, 1280, colors);
        draw.glyphs.draw(c, "arrow-left-bold", 100, 64, 62, 0xff9ab6d7);
        draw.glyphs.draw(c, "squares-four-fill", 572, 64, 58, 0xffb28cff);
        draw.label(c, "Apps", 617, 79, 43, colors.ink, draw.bold, Paint.Align.LEFT);
        if (apps.isEmpty()) draw.center(c, "No apps available", 640, 444, 44, colors.muted);
        boolean enabled = ValueAnimator.areAnimatorsEnabled();
        long now = view.getDrawingTime();
        float entrance = enabled ? Motion.progress(now - opened, 200) : 1;
        if (pages.animate(now, enabled) || entrance < 1) view.postInvalidateOnAnimation();

        float dx = pages.offset();
        int neighbor = dx < 0 ? 1 : -1;
        c.save();
        c.translate(0, (1 - Motion.spring(entrance, .45f)) * 90);
        page(c, pages.page(), dx);
        if (dx != 0) page(c, pages.relative(neighbor), dx + neighbor * AppPages.WIDTH);
        c.restore();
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

    void touch(MotionEvent event, float x, float y, QuickTray tray) {
        int page = pages.page();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (velocity != null) velocity.recycle();
            velocity = VelocityTracker.obtain();
            velocity.addMovement(event);
            downX = lastX = x;
            downY = y;
            lastMove = event.getEventTime();
            horizontal = vertical = false;
            caught = pages.grab();
            pressed = caught ? -1 : pages.hit(x, y);
        } else if (velocity == null) return;
        else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
            pages.settle(0, event.getEventTime());
            endTouch();
        } else {
            velocity.addMovement(event);
            float dx = Math.abs(x - downX), dy = Math.abs(y - downY);
            if (!horizontal && !vertical && Math.max(dx, dy) > slop) {
                horizontal = dx > dy;
                vertical = !horizontal;
                pressed = -1;
            }
            if (horizontal) {
                // Include the slop distance on the first move. Do not ease while held.
                pages.dragBy(x - lastX);
                lastX = x;
                if (action == MotionEvent.ACTION_MOVE) lastMove = event.getEventTime();
            }
            if (action == MotionEvent.ACTION_UP) {
                long now = event.getEventTime();
                if (horizontal) {
                    velocity.computeCurrentVelocity(1000);
                    float speed = now - lastMove > 90 ? 0 : velocity.getXVelocity() * scale;
                    pages.release(speed, now);
                } else if (vertical || caught) {
                    pages.settle(0, now);
                    if (y - downY > 115) view.closeDrawer();
                } else tap(x, y, tray, now);
                endTouch();
            }
        }
        if (page != pages.page()) activity.home.art.loadApps(apps, pages);
        view.invalidate();
    }

    private void endTouch() {
        pressed = -1;
        velocity.recycle();
        velocity = null;
    }

    private void tap(float x, float y, QuickTray tray, long now) {
        int pin = tray.hit(x, y);
        if (downY < 130 && y < 130 && downX < 200 && x < 200) view.closeDrawer();
        else if (pressed >= 0 && pressed == pages.hit(x, y)) launch(apps.get(pressed));
        else if (pin >= 0 && pin == tray.hit(downX, downY))
            launch(activity.home.browser.tray.get(pin));
        else if (y > 685 && y < 810 && (x < 210 || x > 1070)) pages.settle(x < 640 ? -1 : 1, now);
    }

    private void launch(Entry entry) {
        view.closeDrawer();
        activity.shortcut(entry);
    }
}
