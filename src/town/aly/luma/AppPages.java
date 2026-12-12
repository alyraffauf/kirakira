package town.aly.luma;

/** A separate page cursor keeps the companion from changing Home's selection. */
final class AppPages {
    static final int COLUMNS = 5, SIZE = 2 * COLUMNS;
    private final int count;
    final int pages;
    private int page;

    AppPages(int count) {
        this.count = count;
        pages = (count + SIZE - 1) / SIZE;
    }

    int page() {
        return page;
    }

    int start() {
        return page * SIZE;
    }

    int end() {
        return Math.min(count, start() + SIZE);
    }

    boolean move(int direction) {
        if (pages <= 1) return false;
        page = Math.floorMod(page + direction, pages);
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
