package town.aly.luma;

import static android.view.KeyEvent.*;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.hardware.display.DisplayManager;
import android.net.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.Toast;

import java.util.*;
import java.util.concurrent.*;

public final class Home extends Activity implements DisplayManager.DisplayListener {
    final Browser browser = new Browser();
    final ExecutorService loader = Executors.newSingleThreadExecutor();
    final Handler main = new Handler(Looper.getMainLooper());
    final Pad pad =
            new Pad(
                    main,
                    code -> {
                        KeyEvent press = new KeyEvent(KeyEvent.ACTION_DOWN, code);
                        if (Home.this.panels.open()) {
                            Home.this.panels.forward(press);
                            if (Home.this.panels.open())
                                Home.this.panels.forward(new KeyEvent(KeyEvent.ACTION_UP, code));
                        } else dispatchKeyEvent(press);
                    });
    Palette.Mode appearance;
    Palette palette;
    boolean glow;
    Artwork art;
    SharedPreferences prefs;
    Achievements achievements;
    Panels panels;
    String subtitle = "", clock = "", date = "", progress = "";
    int battery;
    boolean online;
    private DisplayManager displays;
    private Presentation second;
    Companion companion;
    private Grid grid;
    private Hero hero;
    private boolean swapped, visible, reading, fileAccess;
    boolean dense;
    int tool = -1;
    private long lastMove, scannedAt;
    private final Set<String> pendingEdits = new HashSet<>();
    private int stride = 1;

    // Warm just the page the user is likely to enter. Cancel on another directional press.
    private final Runnable warmFolder =
            () -> {
                Entry entry = browser.selected();
                if (!visible || tool >= 0 || browser.moving() || entry == null || !entry.folder())
                    return;
                List<Entry> games = browser.contents(entry.key);
                boolean wide = swapped || second == null;
                int size = dense ? (wide ? 36 : 18) : (wide ? 21 : 10);
                int position = browser.positions.getOrDefault(entry.key, 0);
                int start = position / size * size;
                for (int i = start; i < Math.min(games.size(), start + size); i++)
                    art.loadTile(games.get(i));
            };

    private final Runnable tick =
            new Runnable() {
                @Override
                public void run() {
                    updateStatus();
                    if (hero != null) {
                        hero.controlsChanged();
                        hero.bind();
                    }
                    main.postDelayed(this, 60000 - System.currentTimeMillis() % 60000);
                }
            };

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("luma", MODE_PRIVATE);
        swapped = prefs.getBoolean("swap", false);
        dense = prefs.getBoolean("dense", false);
        browser.shelf = ShelfStore.read(prefs);
        displays = getSystemService(DisplayManager.class);
        appearance = Palette.Mode.valueOf(prefs.getString("appearance", "SYSTEM"));
        glow = prefs.getBoolean("glow", true);
        prepareUi();
        achievements = new Achievements(this);
        immersive(getWindow());
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0, this::back);
    }

    private boolean night() {
        return appearance.night(getResources().getConfiguration().uiMode);
    }

    private void prepareUi() {
        if (art != null) art.close();
        palette = new Palette(night());
        getWindow()
                .setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(palette.canvas));
        panels = new Panels(this);
        art =
                new Artwork(
                        this,
                        palette,
                        this::paint,
                        () -> {
                            if (visible) {
                                grid.assetsReady();
                                hero.refreshPreview();
                            }
                            if (companion != null) companion.refresh();
                        },
                        () -> {
                            if (visible) hero.bind();
                        });
    }

    void appearance(Palette.Mode mode) {
        appearance = mode;
        prefs.edit().putString("appearance", mode.name()).apply();
        main.post(this::refreshAppearance);
    }

    void focusStyle(boolean glow) {
        this.glow = glow;
        prefs.edit().putBoolean("glow", glow).apply();
        grid.selected();
    }

    void refreshAppearance() {
        // Preserve an in-progress edit. The dialog dismissal callback applies a pending change.
        if (isDestroyed()
                || companion != null
                || palette == null
                || palette.dark == night()
                || panels.open()) return;
        prepareUi();
        if (visible) attach();
    }

    @Override
    public void onConfigurationChanged(Configuration change) {
        super.onConfigurationChanged(change);
        refreshAppearance();
    }

    @SuppressWarnings("deprecation")
    static void immersive(Window w) {
        if (Build.VERSION.SDK_INT < 35) w.setDecorFitsSystemWindows(false);
        WindowInsetsController controller = w.getDecorView().getWindowInsetsController();
        if (controller != null) {
            controller.setSystemBarsBehavior(
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsets.Type.systemBars());
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        Companion.close(this);
        refreshAppearance();
        visible = true;
        displays.registerDisplayListener(this, main);
        attach();
        tick.run();
        if (browser.library == null
                || fileAccess != Environment.isExternalStorageManager()
                || SystemClock.elapsedRealtime() - scannedAt > 300000) scan();
        else achievements.refresh(false);
    }

    void scan() {
        if (reading) return;
        reading = true;
        fileAccess = Environment.isExternalStorageManager();
        loader.execute(
                () -> {
                    Library library = new Library(this, prefs);
                    main.post(
                            () -> {
                                reading = false;
                                scannedAt = SystemClock.elapsedRealtime();
                                if (isDestroyed()) return;
                                String tab = browser.library == null ? Shelf.HOME : browser.tab;
                                String key =
                                        browser.library == null
                                                ? prefs.getString("homeFocus", "")
                                                : browser.selected() == null
                                                        ? ""
                                                        : browser.selected().key;
                                browser.library = library;
                                boolean firstTray = !browser.shelf.rows.containsKey(Shelf.TRAY);
                                browser.rebuild();
                                // Replay only edits made while the worker was scanning.
                                for (String id : pendingEdits) {
                                    Entry entry = browser.index.get(id);
                                    if (entry != null) Library.readPreferences(entry, prefs);
                                }
                                pendingEdits.clear();
                                if (firstTray) ShelfStore.save(prefs, browser.shelf);
                                browser.open(tab);
                                browser.focus(key);
                                changed();
                                if (!fileAccess && visible) panels.permission();
                                else if (!library.warnings.isEmpty())
                                    message(library.warnings.get(0));
                                achievements.refresh(false);
                            });
                });
    }

    private void attach() {
        if (!visible) return;
        if (second != null) {
            second.dismiss();
            second = null;
        }
        Display[] screens = displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (screens.length > 0) {
            Display target = screens[0];
            for (Display d : screens) if (d.getMode().getPhysicalWidth() == 1280) target = d;
            second =
                    new Presentation(
                            this, target, android.R.style.Theme_Material_NoActionBar_Fullscreen) {
                        @Override
                        public boolean dispatchKeyEvent(KeyEvent event) {
                            if (panels.open()) return panels.forward(event);
                            return Home.this.dispatchKeyEvent(event);
                        }

                        @Override
                        public boolean dispatchGenericMotionEvent(MotionEvent event) {
                            return Home.this.dispatchGenericMotionEvent(event);
                        }
                    };
            second.setCancelable(false);
            second.getWindow()
                    .setBackgroundDrawable(
                            new android.graphics.drawable.ColorDrawable(palette.canvas));
            second.getWindow().setTitle("town.aly.luma/Touch");
            second.getWindow().addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);
        }
        boolean wideGrid = swapped || second == null;
        Context other = second == null ? this : second.getContext();
        grid = new Grid(wideGrid ? this : other, this, wideGrid);
        hero = new Hero(wideGrid ? other : this, this, !wideGrid);
        browser.resize(wideGrid, dense);
        setContentView(wideGrid ? grid : hero.frame);
        immersive(getWindow());
        if (second != null) {
            second.setContentView(wideGrid ? hero.frame : grid);
            try {
                second.show();
                immersive(second.getWindow());
            } catch (WindowManager.InvalidDisplayException e) {
                second = null;
                browser.resize(true, dense);
                grid = new Grid(this, this, true);
                setContentView(grid);
            }
        }
        changed();
    }

    @Override
    public void onDisplayAdded(int id) {
        main.post(this::attach);
    }

    @Override
    public void onDisplayRemoved(int id) {
        main.post(this::attach);
    }

    @Override
    public void onDisplayChanged(int id) {}

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) immersive(getWindow());
        else pad.stop();
    }

    @Override
    protected void onStop() {
        pad.stop();
        if (browser.moving()) browser.finishMove(false);
        visible = false;
        remember();
        main.removeCallbacks(tick);
        main.removeCallbacks(warmFolder);
        displays.unregisterDisplayListener(this);
        if (second != null) {
            second.dismiss();
            second = null;
        }
        art.releaseScenes();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        Companion.close(this);
        main.removeCallbacksAndMessages(null);
        loader.shutdown();
        achievements.close();
        art.close();
        super.onDestroy();
    }

    void swap() {
        tool = -1;
        swapped = !swapped;
        prefs.edit().putBoolean("swap", swapped).apply();
        attach();
    }

    private void updateStatus() {
        Date now = new Date();
        clock = android.text.format.DateFormat.getTimeFormat(this).format(now);
        date = android.text.format.DateFormat.format("EEE, MMM d", now).toString();
        battery =
                Math.max(
                        0,
                        getSystemService(BatteryManager.class)
                                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY));
        ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
        online = connectivity.getActiveNetwork() != null;
    }

    private void remember() {
        Entry item = browser.selected();
        if (item == null) return;
        if (browser.overview() || browser.isFolder())
            prefs.edit()
                    .putString("homeFocus", browser.overview() ? item.key : browser.tab)
                    .apply();
    }

    void paint() {
        if (companion != null) companion.refresh();
        if (!visible) return;
        grid.assetsReady();
        hero.bind();
    }

    void updateProgress() {
        progress = achievements.progress(browser.highlighted());
        if (visible) hero.controlsChanged();
        paint();
    }

    void changed() {
        if (browser.library == null || !visible) return;
        boolean large = second == null || swapped;
        browser.resize(large, dense);
        Entry item = browser.highlighted();
        subtitle = "";
        // Changing display dimensions clears the previous page before the new tiles load.
        Entry next =
                !browser.inTray() && item != null && (item.rom != null || item.folder())
                        ? browser.predicted(stride)
                        : null;
        hero.selectionChanged();
        art.select(item, next, !large);
        if (item != null) {
            if (item.folder()) subtitle = item.count + (item.count == 1 ? " title" : " titles");
            art.loadTile(item);
        }
        art.loadPage(browser, stride);
        main.removeCallbacks(warmFolder);
        if (browser.overview() && !browser.inTray()) main.postDelayed(warmFolder, 165);
        grid.selected();
        updateProgress();
    }

    void focusTray(int index) {
        tool = -1;
        browser.quick = index;
        changed();
    }

    void saveTray() {
        browser.refreshTray();
        ShelfStore.save(prefs, browser.shelf);
        changed();
    }

    void shiftTray(int delta) {
        int previous = browser.quick;
        int next = Math.floorMod(previous + delta, browser.tray.size());
        Collections.swap(browser.tray, previous, next);
        browser.quick = next;
        browser.shelf.reorder(Shelf.TRAY, browser.tray);
        saveTray();
    }

    void controlsChanged() {
        if (!visible) return;
        grid.getAccessibilityNodeProvider().changed();
        hero.controlsChanged();
    }

    void toolbar(int index) {
        tool = index;
        grid.describeFocus();
        grid.assetsReady();
    }

    void shortcut(int index) {
        if (browser.inTray()) focusTray(-1);
        toolbar(-1);
        switch (index) {
            case 0 -> {
                if (browser.overview()) panels.menu();
                else back();
            }
            case 1 -> tab("favorite");
            case 2 -> tab("recent");
            case 3 -> tab("all");
            case 4 -> panels.search();
            case 5 -> tab("apps");
            case 6 -> {
                dense = !dense;
                prefs.edit().putBoolean("dense", dense).apply();
                changed();
            }
        }
    }

    void tab(String name) {
        toolbar(-1);
        if (browser.library == null || browser.moving()) return;
        if (name.equals("settings")) panels.settings();
        else if (name.equals("search")) panels.search();
        else {
            browser.open(name);
            changed();
        }
    }

    void updateShelf(String tab, String key) {
        ShelfStore.save(prefs, browser.shelf);
        browser.rebuild();
        browser.open(tab);
        browser.focus(key);
        changed();
    }

    void arrange() {
        tool = -1;
        browser.beginMove();
        changed();
    }

    void drop(boolean commit) {
        browser.finishMove(commit);
        if (commit) ShelfStore.save(prefs, browser.shelf);
        changed();
    }

    void pick(int index) {
        if (browser.inTray() || tool >= 0) {
            browser.go(index);
            focusTray(-1);
            return;
        }
        if (index < 0 || index >= browser.items.size()) return;
        if (browser.moving()) {
            browser.go(index);
            drop(true);
        } else if (browser.cursor == index) launch();
        else {
            browser.go(index);
            changed();
        }
    }

    void page(int direction) {
        if (browser.inTray()) focusTray(-1);
        if (tool >= 0) toolbar(-1);
        if (browser.pages() == 1) return;
        browser.page(direction);
        changed();
    }

    void move(int delta) {
        if (browser.inTray()) {
            if (delta < -1) focusTray(-1);
            else if (Math.abs(delta) == 1)
                focusTray(Math.floorMod(browser.quick + delta, browser.tray.size()));
            return;
        }
        if (tool >= 0) {
            if (delta > 1) toolbar(-1);
            else if (Math.abs(delta) == 1) toolbar(Math.floorMod(tool + delta, 7));
            return;
        }
        if (delta < -1 && browser.cursor - browser.start() < browser.columns && !browser.moving()) {
            toolbar(grid.nearestTool());
            return;
        }
        if (delta > 1 && browser.bottomRow() && !browser.tray.isEmpty() && !browser.moving()) {
            focusTray(grid.nearestShortcut());
            return;
        }
        int before = browser.cursor;
        String tab = browser.tab;
        stride = delta;
        browser.move(delta);
        if (before != browser.cursor || !tab.equals(browser.tab)) {
            if (Math.abs(delta) == 1) grid.turnDirection = delta;
            changed();
        }
    }

    void back() {
        if (browser.inTray()) {
            focusTray(-1);
            return;
        }
        if (tool >= 0) {
            toolbar(-1);
            return;
        }
        if (browser.moving()) {
            drop(false);
            return;
        }
        if (browser.library == null) return;
        if (!browser.overview()) {
            String previous = browser.tab;
            browser.open(Shelf.HOME);
            browser.focus(previous);
            changed();
        } else if (!isTaskRoot() || !isHome()) finish();
    }

    private boolean isHome() {
        return getSystemService(android.app.role.RoleManager.class)
                .isRoleHeld(android.app.role.RoleManager.ROLE_HOME);
    }

    void toggleLogo() {
        Entry item = browser.highlighted();
        if (item == null || item.hero == null || item.logo == null) return;
        item.hideLogo = !item.hideLogo;
        prefs.edit().putBoolean("hideLogo/" + item.key, item.hideLogo).apply();
        if (reading) pendingEdits.add(item.key);
        art.forget(item);
        changed();
        message(item.hideLogo ? "Logo hidden for this game" : "Logo restored");
    }

    void star(Entry target) {
        Entry item = browser.index.get(target.key);
        if (item == null || item.folder()) return;
        item.favorite = !item.favorite;
        prefs.edit().putBoolean("star/" + item.key, item.favorite).apply();
        if (reading) pendingEdits.add(item.key);
        browser.refreshCollection("favorite");
        changed();
    }

    void launch() {
        if (tool >= 0) {
            shortcut(tool);
            return;
        }
        if (browser.moving()) {
            drop(true);
            return;
        }
        if (browser.items.isEmpty() && !browser.inTray()) {
            panels.menu();
            return;
        }
        Entry item = browser.highlighted();
        if (item == null) return;
        if (item.rom == null && item.app == null) {
            tab(item.key);
            return;
        }
        try {
            Intent intent = Players.intent(this, item);
            String player = intent.getComponent().getPackageName();
            if (second != null
                    && prefs.getBoolean("companion", true)
                    && PlaySession.supported(item.system, player)
                    && !prefs.getBoolean("dual/" + item.key, false))
                Companion.start(this, item, player, second.getDisplay());
            remember();
            ActivityOptions options =
                    ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY);
            startActivity(intent, options.toBundle());
            if (item.rom != null) {
                item.lastPlayed = System.currentTimeMillis();
                if (browser.tab.equals("recent")) {
                    browser.refreshCollection("recent");
                    changed();
                }
                prefs.edit().putLong("play/" + item.key, item.lastPlayed).apply();
                if (reading) pendingEdits.add(item.key);
            }
        } catch (java.io.IOException e) {
            Companion.close(this);
            message(e.getMessage());
        } catch (ActivityNotFoundException | SecurityException e) {
            Companion.close(this);
            message(
                    "Could not start "
                            + (item.app == null ? item.system.playerName() : item.title)
                            + ". Check the app and folder permissions.");
        }
    }

    void details() {
        if (tool >= 0) toolbar(-1);
        Entry item = browser.highlighted();
        if (item == null) return;
        if (browser.moving()) return;
        if (item.rom != null) panels.details(item);
        else if (item.app != null)
            startActivity(
                    new Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + item.app.getPackageName())));
        else tab(item.key);
    }

    void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KEYCODE_VOLUME_UP || code == KEYCODE_VOLUME_DOWN || code == KEYCODE_VOLUME_MUTE)
            return super.dispatchKeyEvent(event);
        if (event.getAction() != KeyEvent.ACTION_DOWN || browser.library == null) return true;
        if (event.getRepeatCount() > 0
                && (code < KEYCODE_DPAD_UP
                        || code > KEYCODE_DPAD_RIGHT
                        || event.getEventTime() - lastMove < 90)) return true;
        lastMove = event.getEventTime();
        switch (code) {
            case KEYCODE_DPAD_LEFT -> move(-1);
            case KEYCODE_DPAD_RIGHT -> move(1);
            case KEYCODE_DPAD_UP -> move(-grid.navColumns());
            case KEYCODE_DPAD_DOWN -> move(grid.navColumns());
            case KEYCODE_DPAD_CENTER, KEYCODE_ENTER, KEYCODE_BUTTON_A -> launch();
            case KEYCODE_BACK, KEYCODE_ESCAPE, KEYCODE_BUTTON_B -> back();
            case KEYCODE_BUTTON_L1, KEYCODE_BUTTON_L2 -> page(-1);
            case KEYCODE_BUTTON_R1, KEYCODE_BUTTON_R2 -> page(1);
            case KEYCODE_BUTTON_X -> {
                if (tool < 0) details();
            }
            case KEYCODE_BUTTON_Y -> panels.organize();
            case KEYCODE_BUTTON_START, KEYCODE_MENU -> panels.menu();
            case KEYCODE_BUTTON_SELECT -> swap();
            case KEYCODE_BUTTON_THUMBL -> tab("apps");
            case KEYCODE_BUTTON_THUMBR, KEYCODE_SEARCH -> tab("search");
            default -> {
                return super.dispatchKeyEvent(event);
            }
        }
        return true;
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK))
            return super.dispatchGenericMotionEvent(event);
        pad.motion(event);
        return true;
    }
}
