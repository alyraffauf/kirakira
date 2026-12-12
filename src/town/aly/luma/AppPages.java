package town.aly.luma;

/** A separate page cursor keeps the companion from changing Home's selection. */
final class AppPages {
    static final int WIDTH = 1280, COLUMNS = 5, SIZE = 2 * COLUMNS;
    private final int count;
    final int pages;
    private int page;
    private float offset, releasedAt;
    private long released;
    private int duration;

    AppPages(int count) {
        this.count = count;
        pages = (count + SIZE - 1) / SIZE;
    }

    int page() {
        return page;
    }

    int relative(int step) {
        return pages <= 1 ? 0 : Math.floorMod(page + step, pages);
    }

    int start() {
        return page * SIZE;
    }

    int end() {
        return Math.min(count, start() + SIZE);
    }

    float offset() {
        return offset;
    }

    // Change which page we measure from without moving anything on screen.
    private void anchor(int step) {
        if (move(step)) offset += step * WIDTH;
    }

    boolean grab() {
        duration = 0;
        if (Math.abs(offset) > WIDTH / 2) anchor(offset < 0 ? 1 : -1);
        return offset != 0;
    }

    void dragBy(float dx) {
        if (pages <= 1) return;
        offset += dx;
        // A second swipe can catch a settling page and continue past its far edge.
        if (Math.abs(offset) >= WIDTH) anchor(offset < 0 ? 1 : -1);
    }

    void release(float velocity, long now) {
        // Prefer the nearest page on a slow drag. A short flick may cross the midpoint,
        // but a reversal toward the starting page must not advance from stale distance.
        boolean flick = Math.abs(velocity) >= 900 && Math.abs(offset) >= 32;
        boolean advance = flick ? velocity * offset > 0 : Math.abs(offset) >= WIDTH / 2;
        settle(advance ? (offset < 0 ? 1 : -1) : 0, now);
    }

    void settle(int step, long now) {
        if (step != 0) anchor(step);
        released = now;
        releasedAt = offset;
        duration = offset == 0 ? 0 : 110 + Math.round(Math.abs(offset) * 150 / WIDTH);
    }

    boolean animate(long now, boolean enabled) {
        if (duration == 0) return false;
        float t = enabled ? Motion.progress(now - released, duration) : 1;
        float remaining = 1 - t;
        offset = releasedAt * remaining * remaining * remaining;
        if (t == 1) duration = 0;
        return duration != 0;
    }

    boolean move(int direction) {
        if (pages <= 1) return false;
        page = relative(direction);
        return true;
    }

    static float x(int i) {
        return 168 + (i % COLUMNS) * 236;
    }

    static float y(int i) {
        return 263 + (i % SIZE / COLUMNS) * 265;
    }

    int hit(float x, float y) {
        for (int i = start(); i < end(); i++)
            if (Math.abs(x - x(i)) <= 110 && y >= y(i) - 106 && y <= y(i) + 141) return i;
        return -1;
    }
}
