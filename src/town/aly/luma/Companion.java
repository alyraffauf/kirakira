package town.aly.luma;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;

import java.lang.ref.WeakReference;

/** Independent task on the second display. The game keeps the primary display and controller. */
public final class Companion extends Activity {
    // The activity is private and only makes sense while its launching Home still exists.
    // An intent restored after process death must never resurrect a previous game.
    private static WeakReference<Home> owner = new WeakReference<>(null);
    private static long serial;

    static void start(Home home, Entry item, String running, Display lower) {
        if (lower.getDisplayId() == Display.DEFAULT_DISPLAY || !lower.isValid()) return;
        close(home);
        owner = new WeakReference<>(home);
        Intent intent =
                new Intent(home, Companion.class)
                        .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK
                                        | Intent.FLAG_ACTIVITY_CLEAR_TASK
                                        | Intent.FLAG_ACTIVITY_NO_ANIMATION)
                        .putExtra("session", ++serial)
                        .putExtra("key", item.key)
                        .putExtra("running", running)
                        .putExtra("started", SystemClock.uptimeMillis());
        try {
            home.startActivity(intent, options(lower.getDisplayId()));
        } catch (ActivityNotFoundException | SecurityException | IllegalArgumentException e) {
            close(home); // A disconnected display must not prevent a game from launching.
        }
    }

    private static Bundle options(int display) {
        return ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle();
    }

    static void close(Home home) {
        if (owner.get() != home) return;
        owner.clear();
        if (home.companion != null) {
            home.companion.finishAndRemoveTask();
            home.companion = null;
        }
    }

    Home home;
    Entry item;
    long started;
    private FrameLayout root;
    private CompanionView view;
    CompanionLight light;
    private boolean visible, sleeping, loading;
    private long nextCheck;
    private String badges;
    private TextView list;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        home = owner.get();
        if (home == null
                || home.isDestroyed()
                || getDisplay().getDisplayId() == Display.DEFAULT_DISPLAY
                || serial != getIntent().getLongExtra("session", 0)
                || (item = home.browser.index.get(getIntent().getStringExtra("key"))) == null) {
            finishAndRemoveTask();
            return;
        }
        home.companion = this;
        started = getIntent().getLongExtra("started", SystemClock.uptimeMillis());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
        light = new CompanionLight(this);
        root = new FrameLayout(this);
        setContentView(root);
        Home.immersive(getWindow());
        showArt();
    }

    private void showArt() {
        view = new CompanionView(this);
        root.addView(view);
        home.art.loadTile(item);
        for (Entry entry : home.browser.tray) home.art.loadTile(entry);
        if (home.palette.dark) {
            view.field = home.art.field;
            view.glass = home.art.glass;
        }
        boolean needsField = view.field == null || view.glass == null;
        if (item.hero != null || item.cover != null || needsField) {
            home.loader.execute(
                    () -> {
                        Porcelain material = new Porcelain(view.colors);
                        Bitmap field = needsField ? material.backdrop(1280, 960, false) : null;
                        Bitmap glass = needsField ? material.glass(false) : null;
                        Bitmap banner = Artwork.decode(item.hero, 1280);
                        Bitmap cover = Artwork.decode(item.cover, 360);
                        if (banner != null) banner.prepareToDraw();
                        if (cover != null) cover.prepareToDraw();
                        handler.post(
                                () -> {
                                    if (!isDestroyed() && !isFinishing()) {
                                        if (needsField) {
                                            view.field = field;
                                            view.glass = glass;
                                        }
                                        view.banner = banner;
                                        view.cover = cover;
                                        refresh();
                                    }
                                });
                    });
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        if (view == null) return;
        visible = true;
        light.start();
        controlsChanged();
        Home.immersive(getWindow());
        tick.run();
    }

    @Override
    public void onStop() {
        visible = false;
        if (favoritePrompt != null) favoritePrompt.dismiss();
        if (light != null) light.stop();
        handler.removeCallbacks(tick);
        super.onStop();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (home != null && home.companion == this) home.companion = null;
        super.onDestroy();
    }

    void controlsChanged() {
        if (view != null) view.controlsChanged();
    }

    void refresh() {
        if (visible && !sleeping && view != null) view.invalidate();
    }

    private final Runnable tick =
            new Runnable() {
                @Override
                public void run() {
                    if (!visible || sleeping || isFinishing()) return;
                    long now = SystemClock.uptimeMillis();
                    if (now >= nextCheck && !loading && home.achievements.score(item) != null) {
                        loading = true;
                        home.achievements.list(
                                item,
                                result -> {
                                    if (isDestroyed() || isFinishing()) return;
                                    boolean changed = !result.equals(badges);
                                    badges = result;
                                    nextCheck = SystemClock.uptimeMillis() + 60_000;
                                    loading = false;
                                    if (changed) controlsChanged();
                                    if (changed && list != null)
                                        list.setText(Panels.badgeLabels(result, view.colors));
                                    refresh();
                                });
                    }
                    if (!reading()) refresh();
                    handler.postDelayed(this, 1000 - Math.floorMod(now - started, 1000));
                }
            };

    void toggleBlack() {
        sleeping = !sleeping;
        light.apply();
        handler.removeCallbacks(tick);
        if (!sleeping) tick.run();
        view.invalidate();
    }

    boolean sleeping() {
        return sleeping;
    }

    boolean reading() {
        return list != null || view.drawer != null || favoritePrompt != null;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        // Non-focusable prompts let Android send outside touches to the window below.
        if (favoritePrompt != null) {
            if (action == MotionEvent.ACTION_UP) favoritePrompt.dismiss();
            return true;
        }
        if (light != null && action == MotionEvent.ACTION_DOWN) light.touch(false);
        boolean consumed = super.dispatchTouchEvent(event);
        if (light != null
                && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL))
            light.touch(true);
        return consumed;
    }

    void toggleBadges() {
        if (list != null) {
            root.removeViewAt(1);
            list = null;
        } else {
            ScrollView scroll = new ScrollView(this);
            list = new TextView(this);
            list.setTypeface(view.draw.regular);
            list.setTextSize(
                    android.util.TypedValue.COMPLEX_UNIT_PX,
                    34 * getResources().getDisplayMetrics().widthPixels / 1280f);
            list.setTextColor(view.colors.muted);
            list.setLineSpacing(4, 1.12f);
            list.setText(
                    badges == null
                            ? "Loading achievements…"
                            : Panels.badgeLabels(badges, view.colors));
            scroll.addView(list);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1);
            lp.setMargins(68, 155, 68, 46);
            root.addView(scroll, lp);
        }
        view.badgesOpen = list != null;
        view.invalidate();
    }

    void goHome(Entry target) {
        if (target != null) {
            if (target.folder()) home.browser.open(target.key);
            else {
                home.browser.open(target.app == null ? "all" : "apps");
                home.browser.focus(target.key);
            }
        }
        Intent intent =
                new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME)
                        .setClass(this, Home.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent, options(Display.DEFAULT_DISPLAY));
    }

    // The controller stays with the running game, including while this prompt is open.
    private AlertDialog favoritePrompt;

    boolean promptOpen() {
        return favoritePrompt != null;
    }

    void askFavorite(Entry entry) {
        if (entry.folder()) return;
        AlertDialog prompt =
                new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle(entry.title)
                        .setIcon(
                                view.draw.glyphs.drawable(
                                        this,
                                        entry.favorite ? "heart-fill" : "heart",
                                        0xffff7694,
                                        51))
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton(
                                entry.favorite ? "Remove from favorites" : "Add to favorites",
                                (d, which) -> {
                                    home.star(entry);
                                    refresh();
                                })
                        .create();
        favoritePrompt = prompt;
        prompt.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        prompt.setOnDismissListener(
                d -> {
                    favoritePrompt = null;
                    controlsChanged();
                    if (visible) light.touch(true);
                });
        prompt.show();
        controlsChanged();
        Panels.decorate(prompt, view.colors, view.draw);
        prompt.getWindow().setLayout(Math.min(view.getWidth() - 80, 940), -2);
    }

    private boolean openingApp;

    void shortcut(Entry entry) {
        String target = entry.app == null ? null : entry.app.getPackageName();
        switch (PlaySession.shortcut(
                getIntent().getStringExtra("running"),
                target,
                home.prefs.getBoolean("dual/" + entry.key, false))) {
            case LIBRARY -> goHome(entry);
            case ALREADY_RUNNING ->
                    Toast.makeText(this, "Already on the top screen", Toast.LENGTH_SHORT).show();
            case LOWER -> {
                try {
                    Intent intent =
                            Intent.makeMainActivity(entry.app)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    openingApp = true;
                    startActivity(intent, options(getDisplay().getDisplayId()));
                } catch (ActivityNotFoundException
                        | SecurityException
                        | IllegalArgumentException e) {
                    openingApp = false;
                    Toast.makeText(this, "Could not open this shortcut here", Toast.LENGTH_SHORT)
                            .show();
                }
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!openingApp || isFinishing()) return;
        openingApp = false;
        // After Back from an app, Android can leave the controller on a display with no
        // focusable window. Return focus without restarting the emulator or sending it a key.
        if (home != null && home.companion == this)
            startActivity(
                    new Intent(this, ReturnFocus.class)
                            .addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK
                                            | Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    options(Display.DEFAULT_DISPLAY));
    }

    public static final class ReturnFocus extends Activity {
        @Override
        public void onCreate(Bundle state) {
            super.onCreate(state);
            getWindow().getDecorView().postDelayed(this::finish, 300);
        }

        @Override
        public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (focused) finish();
        }
    }
}
