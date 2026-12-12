package town.aly.luma;

import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;

/** Axis lock, distances and release velocity all use the drawing canvas's coordinate space. */
final class TouchDrag {
    private VelocityTracker tracker;
    private float lastX, lastY, slop;
    static final int HOLD_MS = 420;
    private long lastMove, started;
    float startX, startY, dx, dy, stepX, stepY, speedX, speedY;
    boolean horizontal, vertical, cancelled, ended, down;
    long time;

    boolean read(View view, MotionEvent event, float width, float height) {
        int action = event.getActionMasked();
        float sx = width / view.getWidth(), sy = height / view.getHeight();
        float x = event.getX() * sx, y = event.getY() * sy;
        down = action == MotionEvent.ACTION_DOWN;
        time = event.getEventTime();
        if (down) {
            stop();
            tracker = VelocityTracker.obtain();
            slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop() * sx;
            startX = lastX = x;
            startY = lastY = y;
            started = lastMove = time;
            speedX = speedY = 0;
            horizontal = vertical = false;
        }
        if (tracker == null) return false;
        cancelled =
                action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN;
        ended = cancelled || action == MotionEvent.ACTION_UP;
        stepX = stepY = 0;
        if (!cancelled) {
            tracker.addMovement(event);
            dx = x - startX;
            dy = y - startY;
            if (!horizontal && !vertical && Math.max(Math.abs(dx), Math.abs(dy)) > slop) {
                horizontal = Math.abs(dx) > Math.abs(dy);
                vertical = !horizontal;
            }
            if (horizontal || vertical) {
                // Include the entire distance on the first move, even across the tap threshold.
                stepX = x - lastX;
                stepY = y - lastY;
                lastX = x;
                lastY = y;
                if (!ended) lastMove = time;
                else if (time - lastMove <= 90) {
                    tracker.computeCurrentVelocity(1000);
                    speedX = tracker.getXVelocity() * sx;
                    speedY = tracker.getYVelocity() * sy;
                }
            }
        }
        if (ended) stop();
        return true;
    }

    boolean held() {
        return ended && !cancelled && !horizontal && !vertical && time - started >= HOLD_MS;
    }

    void stop() {
        if (tracker != null) tracker.recycle();
        tracker = null;
    }
}
