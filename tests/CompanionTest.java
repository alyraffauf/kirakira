package town.aly.luma;

public final class CompanionTest {
    public static void main(String[] args) {
        // Include empty, exact and partially filled pages, up to 3-digit page counts.
        for (int count = 0; count <= 1000; count++) verifyPages(count);
        for (int setting = 1; setting <= 255; setting++) verifyLight(setting);
        System.out.println(
                "Companion app pages, touch targets, linking, blanking and idle levels passed");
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
