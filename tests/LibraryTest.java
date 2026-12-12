package town.aly.luma;

import static android.view.KeyEvent.*;

import android.content.res.Configuration;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

public final class LibraryTest {
    private static Path temp;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static File raw(String name, byte[] bytes) throws IOException {
        return Files.write(temp.resolve(name), bytes).toFile();
    }

    private static File zip(String entry, byte[] bytes) throws IOException {
        File file = temp.resolve("test.zip").toFile();
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(file))) {
            out.putNextEntry(new ZipEntry("readme.txt"));
            out.write(new byte[20]);
            out.closeEntry();
            out.putNextEntry(new ZipEntry(entry));
            out.write(bytes);
            out.closeEntry();
        }
        return file;
    }

    private static String digest(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(data));
    }

    private static void hashTests() throws Exception {
        byte[] bytes = new byte[131072];
        new Random(54321).nextBytes(bytes);
        String expected = digest(bytes);
        check(
                expected.equals(RomHash.compute(Platform.ADVANCE, zip("dir/Example.gba", bytes))),
                "ZIP content hash");
        byte[] snes = new byte[bytes.length + 512];
        System.arraycopy(bytes, 0, snes, 512, bytes.length);
        check(
                expected.equals(RomHash.compute(Platform.SNES, raw("Headered.smc", snes))),
                "copier header");

        byte[] big = {(byte) 0x80, 0x37, 0x12, 0x40, 1, 2, 3, 4};
        byte[] little = {0x40, 0x12, 0x37, (byte) 0x80, 4, 3, 2, 1};
        byte[] swapped = {0x37, (byte) 0x80, 0x40, 0x12, 2, 1, 4, 3};
        check(
                digest(big).equals(RomHash.compute(Platform.N64, raw("Little.n64", little))),
                "N64 byte order");
        check(
                digest(big).equals(RomHash.compute(Platform.N64, zip("Pair.v64", swapped))),
                "N64 pair swap");

        ByteBuffer ds = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        ds.putInt(0x20, 4096)
                .putInt(0x2c, 500)
                .putInt(0x30, 1024)
                .putInt(0x3c, 30)
                .putInt(0x68, 8192);
        ByteArrayOutputStream wanted = new ByteArrayOutputStream();
        wanted.write(bytes, 0, 352);
        wanted.write(bytes, 4096, 500);
        wanted.write(bytes, 1024, 30);
        wanted.write(bytes, 8192, 2560);
        check(
                digest(wanted.toByteArray())
                        .equals(RomHash.compute(Platform.DS, zip("Example.nds", bytes))),
                "DS segments");
        ds.putInt(0x2c, Integer.MAX_VALUE);
        try {
            RomHash.compute(Platform.DS, raw("Bad.nds", bytes));
            throw new AssertionError("Bad DS header accepted");
        } catch (IOException expectedFailure) {
        }
    }

    private static Entry example(int i) {
        Entry e = new Entry(Platform.ADVANCE, new File("test" + i + ".gba"), Map.of());
        e.hero = new File("image" + i + ".jpg");
        e.cover = new File("box" + i + ".png");
        return e;
    }

    private static void shelfTests() {
        Entry gba = new Entry("gba", "Game Boy Advance", Platform.ADVANCE, null);
        Entry a = example(1), b = example(2);
        Shelf s = new Shelf();
        s.includeSystems(List.of(gba));
        check(s.add(Shelf.HOME, a.key), "first pin");
        check(!s.add(Shelf.HOME, a.key), "pin duplicated");
        s.includeSystems(List.of(gba));
        s.add(Shelf.HOME, b.key);
        Map<String, Entry> index = new HashMap<>(Map.of(gba.key, gba, b.key, b));
        check(s.resolve(Shelf.HOME, index).equals(List.of(gba, b)), "keep missing pins hidden");
        s.reorder(Shelf.HOME, List.of(b, gba));
        index.put(a.key, a);
        check(
                s.resolve(Shelf.HOME, index).equals(List.of(b, a, gba)),
                "restore missing pin at its slot");

        String mixed = s.create("Mixed");
        s.add(mixed, a.key);
        s.add(mixed, gba.key);
        check(s.resolve(mixed, index).equals(List.of(a)), "exclude recursive folders");
        s.covers.put(mixed, b.key);
        s.banners.put(mixed, a.key);
        s.delete(gba.key);
        check(s.order(Shelf.HOME).contains(gba.key), "protect system folders");
        s.delete(mixed);
        check(
                !s.custom(mixed)
                        && !s.rows.containsKey(mixed)
                        && s.covers.isEmpty()
                        && s.banners.isEmpty(),
                "delete only folder metadata");
        check(
                s.resolve(Shelf.HOME, index).equals(List.of(b, a, gba)),
                "deleting a folder removed a pin");

        FolderArt.select(gba, List.of(a, b), a, b);
        check(
                gba.cover.equals(a.hero)
                        && gba.hero.equals(b.hero)
                        && gba.previews.equals(List.of(a.hero)),
                "independent banner and tile");
        FolderArt.select(gba, List.of(b), null, a);
        check(
                gba.cover == null && gba.hero.equals(b.hero) && gba.previews.isEmpty(),
                "missing banner falls back without duplicating art");

        Browser grid = new Browser();
        grid.resize(false, false);
        for (int i = 0; i < 11; i++) {
            Entry e = example(i);
            grid.items.add(e);
            grid.shelf.add(Shelf.HOME, e.key);
        }
        List<Entry> before = List.copyOf(grid.items);
        grid.beginMove();
        grid.page(1);
        check(grid.cursor == 8 && grid.selected() == before.get(0), "move across pages");
        grid.finishMove(false);
        check(grid.items.equals(before) && grid.cursor == 0, "cancel restores order and cursor");
        grid.beginMove();
        grid.move(-1);
        grid.finishMove(true);
        check(grid.shelf.order(Shelf.HOME).get(10).equals(before.get(0).key), "save reordered pin");
        grid.resize(false, true);
        check(
                grid.capacity() == 18 && grid.pages() == 1 && grid.selected() == before.get(0),
                "density preserves selection");
        grid.tab = "apps";
        grid.resize(true, true);
        grid.beginMove();
        check(!grid.moving() && grid.capacity() == 36, "app directory is read only");
    }

    private static void trayTests() {
        Browser grid = new Browser();
        Entry daisy = new Entry("com.pokedaisy.app/.LibraryActivity", "PokéDaisy", null, null);
        Entry chrome = new Entry("com.android.chrome/.Main", "Chrome", null, null);
        Entry other = new Entry("com.android.chrome.beta/.Main", "Beta", null, null);
        List<Entry> apps = List.of(daisy, other, chrome);
        grid.shelf.initializeTray(apps);
        List<String> pins = grid.shelf.order(Shelf.TRAY);
        check(pins.equals(List.of(chrome.key, daisy.key)), "installed starter apps in tray order");
        for (Entry app : apps) grid.index.put(app.key, app);
        grid.refreshTray();
        grid.resize(false, false);
        for (int i = 0; i < 9; i++) grid.items.add(example(i));
        check(!grid.bottomRow(), "first row still has a row below it");
        grid.go(4);
        check(grid.bottomRow(), "tray below current page even with another page");
        grid.go(8);
        check(grid.bottomRow(), "tray below partial page");
        grid.quick = 1;
        check(
                grid.highlighted() == daisy && grid.selected() == grid.items.get(8),
                "independent tray selection");
        pins.remove(daisy.key);
        grid.refreshTray();
        check(grid.highlighted() == chrome, "focus surviving shortcut");
        pins.clear();
        grid.shelf.initializeTray(apps);
        grid.refreshTray();
        check(
                grid.tray.isEmpty() && grid.quick == -1 && grid.cursor == 8,
                "deleted shortcuts stay deleted");
        String folder = grid.shelf.create("Local");
        grid.shelf.add(Shelf.TRAY, folder);
        grid.shelf.delete(folder);
        check(pins.isEmpty(), "remove dangling tray folders");
        for (int i = 0; i < Shelf.TRAY_SIZE; i++)
            check(grid.shelf.add(Shelf.TRAY, example(i).key), "add game to tray");
        check(!grid.shelf.add(Shelf.TRAY, chrome.key), "enforce tray limit");
    }

    private static void padTests() {
        check(Pad.direction(-1, 0, .98f, .2f, 0) == KEYCODE_DPAD_LEFT, "hat wins over stick");
        check(Pad.direction(0, 1, .4f, -.9f, 0) == KEYCODE_DPAD_DOWN, "hat down");
        check(Pad.direction(0, -1, 0, 0, 0) == KEYCODE_DPAD_UP, "hat up");
        check(Pad.direction(1, 0, 0, 0, 0) == KEYCODE_DPAD_RIGHT, "hat right");
        check(Pad.direction(0, 0, 0, .55f, 0) == 0, "ignore small stick motion");
        check(Pad.direction(0, 0, 0, .55f, KEYCODE_DPAD_DOWN) == KEYCODE_DPAD_DOWN, "hysteresis");
        check(Pad.direction(0, 0, 0, 0, KEYCODE_DPAD_RIGHT) == 0, "release stops repeat");
    }

    private static void motionTests() {
        check(
                Motion.progress(-3, 198) == 0 && Motion.progress(501, 198) == 1,
                "clamp elapsed time");
        for (float bounce : new float[] {.55f, 1.08f, 1.24f}) {
            check(
                    Math.abs(Motion.spring(0, bounce)) < .00001f && Motion.spring(1, bounce) == 1,
                    "spring endpoints");
            for (int i = 0; i <= 100; i++) {
                float t = i / 100f;
                check(Motion.spring(t, bounce) < 1.07f, "overshoot must stay in tile margins");
                check(Motion.peak(t) >= 0 && Motion.peak(t) <= 1, "pulse bounds");
            }
        }
        check(
                Motion.wave(80, 50, 80, 50) == 0 && Motion.wave(1920, 1080, 0, 0) <= 80,
                "reveal delay");
    }

    private static void appearanceTests() throws IOException {
        for (boolean night : new boolean[] {false, true}) {
            int ui =
                    Configuration.UI_MODE_TYPE_NORMAL
                            | (night
                                    ? Configuration.UI_MODE_NIGHT_YES
                                    : Configuration.UI_MODE_NIGHT_NO);
            check(Palette.Mode.SYSTEM.night(ui) == night, "system appearance");
            check(
                    Palette.Mode.DARK.night(ui) && !Palette.Mode.LIGHT.night(ui),
                    "explicit appearance overrides");
        }
        // Menu icons are loaded by asset name. The Android linker cannot catch a missing one.
        String menus = Files.readString(Path.of("src/town/aly/luma/Panels.java"));
        Matcher icon =
                Pattern.compile("(?:new Choice|appearanceChoice)\\s*\\(\\s*\"([a-z-]+)\"")
                        .matcher(menus);
        Set<String> icons =
                new HashSet<>(List.of("push-pin", "push-pin-slash", "check-fat-duotone"));
        while (icon.find()) icons.add(icon.group(1));
        check(icons.contains("house-simple"), "Home settings icon missing from menu test");
        icons.addAll(
                List.of(
                        "caret-right-bold",
                        "caret-left-bold",
                        "link-bold",
                        "link-break-bold",
                        "squares-four-fill",
                        "arrow-left-bold",
                        "timer-duotone",
                        "trophy-fill",
                        "moon-stars-duotone",
                        "sun-duotone",
                        "x-bold"));
        for (Platform system : Platform.values())
            check(
                    Files.size(Path.of("assets", "systems", system.folder + ".png")) > 0,
                    "missing system artwork for " + system.folder);
        for (String name : icons)
            check(
                    Files.size(Path.of("assets", "glyphs", name + ".png")) > 0,
                    "missing menu icon " + name);
    }

    public static void main(String[] args) throws Exception {
        temp = Path.of(args[0]);
        check(
                Platform.DS.playable("Title.ZIP") && Platform.THREE_DS.playable("Name.zcci"),
                "allowed formats");
        for (String name :
                List.of(
                        "Chrono Trigger.sav",
                        "Game.dsv",
                        ".partial.zip",
                        "backup.srm",
                        "state.ml0"))
            for (Platform platform : Platform.values())
                check(!platform.playable(name), "Indexed " + name);
        check(!Platform.THREE_DS.playable("Archive.zip"), "3DS release archive");
        Browser browser = new Browser();
        for (int i = 0; i < 24; i++)
            browser.items.add(
                    new Entry(Platform.THREE_DS, new File("test" + i + ".zcci"), Map.of()));
        browser.move(-1);
        check(
                browser.cursor == 23 && browser.pages() == 3 && browser.start() == 20,
                "wrap to last page");
        browser.columns = 7;
        browser.rows = 3;
        check(browser.pages() == 2 && browser.start() == 21, "swap preserves selection");
        browser.move(1);
        check(browser.cursor == 0, "wrap to start");
        shelfTests();
        trayTests();
        padTests();
        appearanceTests();
        motionTests();
        hashTests();
        System.out.println(
                "Library, folders, tray, artwork, D-pad, appearance, motion, navigation and ROM"
                        + " hash tests passed");
    }
}
