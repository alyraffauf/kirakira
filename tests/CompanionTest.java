package town.aly.luma;

public final class CompanionTest {
    public static void main(String[] args) {
        // Include empty, exact and partially filled pages, up to 3-digit page counts.
        for (int count = 0; count <= 1000; count++) verifyPages(count);
        verifySwipes();
        for (int setting = 1; setting <= 255; setting++) verifyLight(setting);
        System.out.println(
                "Companion app pages, swipes, touch targets, linking, blanking and idle levels"
                        + " passed");
    }

    private static void verifyPages(int count) {
        AppPages pages = new AppPages(count);
        if (count == 0) {
            assert !pages.move(1) && pages.hit(168, 263) == -1;
            return;
        }
        int visited = 0;
        do {
            assert pages.start() == visited;
            for (int row = 0; row < 2; row++) {
                for (int col = 0; col < 5; col++) {
                    int hit = pages.hit(168 + col * 236, 263 + row * 265);
                    if (visited < count) {
                        assert hit == visited;
                        assert pages.hit(AppPages.x(hit), AppPages.y(hit) + 123) == hit;
                        visited++;
                    } else assert hit == -1 : "empty slot launched an app";
                }
            }
            assert pages.end() == visited;
            assert pages.hit(640, 64) == -1
                    && pages.hit(640, 748) == -1
                    && pages.hit(640, 884) == -1;
            assert pages.move(1) == (count > 10);
        } while (pages.page() != 0);
        assert visited == count;
        pages.move(-1);
        assert pages.end() == count;
        pages.move(1);
        assert pages.start() == 0;
    }

    private static void verifySwipes() {
        for (int count : new int[] {0, 1, 10}) {
            AppPages single = new AppPages(count);
            single.dragBy(-775);
            single.release(-2000, 0);
            assert single.offset() == 0 && !single.animate(5, true);
        }
        for (int direction : new int[] {-1, 1}) {
            for (int distance = 0; distance < 1280; distance++) {
                AppPages pages = new AppPages(22);
                pages.dragBy(-direction * distance);
                assert pages.offset() == -direction * distance;
                assert !pages.animate(400, true) : "holding the drawer should stop all motion";
                int step = distance >= 640 ? direction : 0;
                pages.release(0, 500);
                assert pages.page() == Math.floorMod(step, 3);
                assert pages.offset() == direction * -distance + step * 1280 : "jump on release";
                float before = pages.offset();
                for (int time = 500; time <= 800; time += 16) {
                    pages.animate(time, true);
                    float after = pages.offset();
                    assert after * before >= 0 && Math.abs(after) <= Math.abs(before);
                    before = after;
                }
                assert pages.offset() == 0;
            }
        }

        AppPages pages = new AppPages(22);
        pages.dragBy(-400);
        pages.dragBy(250);
        assert pages.offset() == -150;
        pages.release(-1800, 100);
        assert pages.page() == 1 && pages.offset() == 1130 : "short flick";
        assert pages.animate(116, true);
        float old = pages.offset();
        assert old > 640 && pages.grab();
        assert pages.page() == 0 && pages.offset() == old - 1280
                : "re-grab must preserve positions";
        assert !pages.animate(600, true);
        pages.dragBy(-700);
        assert pages.offset() == old - 1980;
        pages.release(1300, 610);
        assert pages.page() == 0 : "fling back toward the starting page";
        assert !pages.animate(611, false) && pages.offset() == 0;

        pages.dragBy(720);
        pages.settle(0, 650);
        assert pages.page() == 0 : "cancel";
        assert !pages.animate(1000, true) && pages.offset() == 0;
        pages.settle(-1, 1100);
        assert pages.page() == 2 && pages.offset() == -1280 : "wrap with the left arrow";
        assert !pages.animate(1500, true) && pages.offset() == 0;
    }

    private static void verifyLight(int setting) {
        float top = ScreenLevels.primaryLevel(setting);
        ScreenLevels levels = new ScreenLevels(top, true, true);
        float dimmed = levels.bottom(false);
        assert dimmed >= .01f && dimmed <= .12f && dimmed <= top;
        if (top > .02f) assert dimmed < top;
        assert levels.bottom(true) == .01f;
        levels.idle(false);
        assert levels.bottom(false) == top;
        assert levels.bottom(true) == .01f && levels.level() == top;
        levels.link(false, top);
        assert !levels.linked() && levels.slide(.75f) == -1;
        levels.follow(top);
        assert levels.bottom(false) == .75f;
        levels.link(true, top);
        assert levels.bottom(false) == top;
        int requested = levels.slide(top);
        if (setting >= 7) assert requested == setting;
        assert levels.bottom(false) == ScreenLevels.primaryLevel(requested);
        levels.idle(true);
        levels.follow(top);
        assert levels.bottom(false) == dimmed && levels.level() == top;

        ScreenLevels fixed = new ScreenLevels(top, false, false);
        assert fixed.bottom(false) == top;
        assert fixed.slide(-1) == -1 && fixed.level() == .02f;
        assert fixed.slide(2) == -1 && fixed.level() == 1;
        assert fixed.bottom(true) == .01f;
    }
}
