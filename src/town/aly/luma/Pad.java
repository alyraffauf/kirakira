package town.aly.luma;

import static android.view.KeyEvent.*;

import android.os.Handler;
import android.view.MotionEvent;

import java.util.function.IntConsumer;

/** Both Retroid controller profiles are supported. Hat axes take precedence over stick drift. */
final class Pad {
    private final Handler handler;
    private final IntConsumer step;
    private int held;
    private final Runnable repeat =
            new Runnable() {
                public void run() {
                    if (held == 0) return;
                    step.accept(held);
                    if (held != 0) handler.postDelayed(this, 115);
                }
            };

    Pad(Handler handler, IntConsumer step) {
        this.handler = handler;
        this.step = step;
    }

    void stop() {
        held = 0;
        handler.removeCallbacks(repeat);
    }

    static int direction(float hx, float hy, float x, float y, int held) {
        if (Math.max(Math.abs(hx), Math.abs(hy)) >= .5f) {
            x = hx;
            y = hy;
        } else if (Math.max(Math.abs(x), Math.abs(y)) < (held == 0 ? .66f : .44f)) return 0;
        if (Math.abs(x) > Math.abs(y)) return x > 0 ? KEYCODE_DPAD_RIGHT : KEYCODE_DPAD_LEFT;
        return y > 0 ? KEYCODE_DPAD_DOWN : KEYCODE_DPAD_UP;
    }

    private float axis(MotionEvent e, int code, int i) {
        return i == e.getHistorySize() ? e.getAxisValue(code) : e.getHistoricalAxisValue(code, i);
    }

    void motion(MotionEvent e) {
        if (e.getActionMasked() != MotionEvent.ACTION_MOVE) {
            stop();
            return;
        }
        // Android may batch a very quick tap and release into one MotionEvent.
        for (int i = 0; i <= e.getHistorySize(); i++) {
            int next =
                    direction(
                            axis(e, MotionEvent.AXIS_HAT_X, i),
                            axis(e, MotionEvent.AXIS_HAT_Y, i),
                            axis(e, MotionEvent.AXIS_X, i),
                            axis(e, MotionEvent.AXIS_Y, i),
                            held);
            if (next == held) continue;
            stop();
            if (next == 0) continue;
            held = next;
            step.accept(next);
            if (held != 0) handler.postDelayed(repeat, 360);
        }
    }
}
