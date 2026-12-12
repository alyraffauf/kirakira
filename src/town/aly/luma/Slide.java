package town.aly.luma;

/** A single axis that moves immediately while held and eases only after release. */
final class Slide {
    float position;
    private float start, target;
    private long released;
    private int duration;

    Slide(float initial) {
        position = target = initial;
    }

    boolean grab() {
        boolean moving = duration != 0;
        duration = 0;
        return moving;
    }

    void drag(float distance, float min, float max) {
        position = Math.max(min, Math.min(max, position + distance));
    }

    void settle(float destination, long now) {
        start = position;
        target = destination;
        released = now;
        duration =
                position == target
                        ? 0
                        : 100 + Math.min(150, Math.round(Math.abs(target - position) * .16f));
    }

    boolean animate(long now, boolean enabled) {
        if (duration == 0) return false;
        float t = enabled ? Motion.progress(now - released, duration) : 1;
        float remaining = 1 - t;
        position = target + (start - target) * remaining * remaining * remaining;
        if (t == 1) duration = 0;
        return duration != 0;
    }
}
