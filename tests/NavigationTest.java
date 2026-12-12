package town.aly.luma;

import java.io.File;
import java.util.List;
import java.util.Map;

public final class NavigationTest {
    public static void main(String[] args) {
        for (boolean wide : new boolean[] {false, true}) {
            for (boolean dense : new boolean[] {false, true}) {
                systems(wide, dense);
            }
        }
        Browser search = new Browser();
        search.library = new Library(null, new File("."), null, null);
        search.library.games.add(new Entry(Platform.ADVANCE, new File("Only.gba"), Map.of()));
        search.search(" missing ");
        assert search.items.isEmpty() && search.query.equals("missing");
        search.search("  ");
        assert search.tab.equals("all") && search.items.equals(search.library.games);

        // Exercise every displacement in both orientations and check the first held
        // frame after grabbing an in-flight animation.
        for (int width : new int[] {1280, 1920}) {
            for (int distance = -width + 1; distance < width; distance++) {
                Pager pager = new Pager(5, 2, width);
                pager.dragBy(distance);
                assert pager.offset() == distance;
                pager.release(0, 100);
                int expected = Math.abs(distance) < width / 2 ? 2 : distance < 0 ? 3 : 1;
                assert pager.page() == expected;
                assert pager.offset() == distance + (expected - 2) * width;
                pager.animate(128, true);
                float old = pager.offset() - pager.page() * width;
                pager.grab();
                pager.dragBy(31);
                assert !pager.animate(500, true);
                assert Math.abs(pager.offset() - pager.page() * width - old - 31) < .001f;
            }
        }

        // Catch a moving page, cross a seam, then cancel with a second finger.
        for (int direction : new int[] {-1, 1}) {
            for (int pages : new int[] {2, 3, 8}) {
                for (int speed : new int[] {0, 1200}) {
                    Pager pager = new Pager(pages, 0, 1280);
                    pager.dragBy(-direction * 480);
                    pager.release(direction * -speed, 100);
                    int committed = pager.page();
                    assert pager.animate(116, true) && pager.grab();
                    pager.dragBy(-direction * 1050);
                    assert pager.finish(true, 0, 170) == committed;
                    assert !pager.animate(900, true);
                    assert pager.page() == committed && pager.offset() == 0;
                }
            }
        }

        Slide slide = new Slide(811);
        slide.drag(-330, 0, 811);
        slide.drag(115, 0, 811);
        assert slide.position == 596;
        slide.settle(0, 100);
        assert slide.animate(120, true);
        float held = slide.position;
        assert slide.grab();
        assert !slide.animate(400, true) && slide.position == held;
        slide.drag(-910, 0, 811);
        assert slide.position == 0;
        slide.settle(811, 410);
        assert !slide.animate(411, false) && slide.position == 811;
        System.out.println(
                "System order, same-row navigation, page drags and drawer movement passed");
    }

    private static void systems(boolean wide, boolean dense) {
        Browser b = new Browser();
        b.library = new Library(null, new File("."), null, null);
        b.tab = "gba";
        b.resize(wide, dense);
        int page = b.capacity(), columns = b.columns;
        for (Platform platform :
                List.of(Platform.DS, Platform.ADVANCE, Platform.N64, Platform.COLOR)) {
            b.library.systems.add(new Entry(platform.folder, platform.title, platform, null));
            int size = platform == Platform.N64 ? 3 : page * 2;
            for (int i = 0; i < size; i++)
                b.library.games.add(new Entry(platform, new File("test" + i), Map.of()));
        }

        // Home layout deliberately differs from platform order and includes non-systems.
        b.shelf.add(Shelf.HOME, "gba");
        b.shelf.add(Shelf.HOME, b.library.games.get(0).key);
        b.shelf.create("Collection");
        b.shelf.add(Shelf.HOME, "missing");
        b.shelf.add(Shelf.HOME, "gbc");
        b.shelf.add(Shelf.HOME, "n64");
        b.rebuild();
        for (int row = 0; row < b.rows; row++) {
            b.open("gba");
            int left = columns * row, right = left + columns - 1;
            b.go(right);
            step(b, 1, "gba", page + left);
            step(b, -1, "gba", right);
            b.go(page + right);
            step(b, 1, "gbc", left);
            step(b, -1, "gba", page + right);
            step(b, 1, "gbc", left);
            b.go(page + right);
            step(b, 1, "n64", 0);
            b.go(2);
            step(b, 1, "nds", 0);
            b.go(page + right);
            step(b, 1, "gba", left);
            step(b, -1, "nds", page + right);
        }
    }

    private static void step(Browser b, int delta, String tab, int position) {
        Entry predicted = b.predicted(delta);
        b.move(delta);
        assert b.tab.equals(tab) && b.cursor == position : b.tab + " " + b.cursor;
        assert b.selected() == predicted;
    }
}
