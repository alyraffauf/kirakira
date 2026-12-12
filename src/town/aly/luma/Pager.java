package town.aly.luma;

/** Wraparound pages in logical display pixels. Offset always refers to the current anchor. */
class Pager {
    final int pages;
    final float width;
    private int page, crossed, destination;
    private float offset, releaseOffset;
    private long released;
    private int duration;

    Pager(int pages, int page, float width) {
        this.pages = pages;
        this.page = page;
        this.width = width;
    }

    int page() {
        return page;
    }

    int relative(int step) {
        return pages <= 1 ? 0 : Math.floorMod(page + step, pages);
    }

    float offset() {
        return offset;
    }

    // Change which page we measure from without moving anything on screen.
    private void anchor(int step) {
        if (move(step)) {
            offset += step * width;
            crossed += step;
        }
    }

    boolean grab() {
        duration = 0;
        if (Math.abs(offset) > width / 2) anchor(offset < 0 ? 1 : -1);
        return offset != 0;
    }

    void dragBy(float dx) {
        if (pages <= 1) return;
        offset += dx;
        // A second swipe can catch a settling page and continue past its far edge.
        if (Math.abs(offset) >= width) anchor(offset < 0 ? 1 : -1);
    }

    // Dragging past an edge changes the drawing anchor, not the start of this gesture.
    int finish(boolean cancelled, float velocity, long now) {
        if (!cancelled) {
            release(velocity, now);
            return page;
        }
        settle(-crossed, now);
        if (Math.abs(offset) > width) anchor(offset < 0 ? 1 : -1);
        return destination;
    }

    void release(float velocity, long now) {
        // Prefer the nearest page on a slow drag. A short flick may cross the midpoint,
        // but a reversal toward the starting page must not advance from stale distance.
        boolean flick = Math.abs(velocity) >= 900 && Math.abs(offset) >= 32;
        boolean advance = flick ? velocity * offset > 0 : Math.abs(offset) >= width / 2;
        settle(advance ? (offset < 0 ? 1 : -1) : 0, now);
    }

    void settle(int step, long now) {
        if (step != 0) anchor(step);
        destination = page;
        crossed = 0;
        released = now;
        releaseOffset = offset;
        duration = offset == 0 ? 0 : 110 + Math.round(Math.abs(offset) * 150 / width);
    }

    boolean animate(long now, boolean enabled) {
        if (duration == 0) return false;
        float t = enabled ? Motion.progress(now - released, duration) : 1;
        float remaining = 1 - t;
        offset = releaseOffset * remaining * remaining * remaining;
        // A cancelled drag may have more than one screen left to travel.
        page = destination;
        crossed = 0;
        if (Math.abs(offset) > width) anchor(offset < 0 ? 1 : -1);
        if (t == 1) duration = 0;
        return duration != 0;
    }

    boolean move(int direction) {
        if (pages <= 1) return false;
        page = relative(direction);
        return true;
    }
}
