package town.aly.luma;

import android.content.*;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.WindowManager;
import android.widget.Toast;

/** Owns the companion window override and optional primary brightness sync. */
final class CompanionLight {
    private static final String LINK = "linkBrightness";
    static final String DIM = "dimCompanion";
    private final Companion activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ContentResolver resolver;
    final ScreenLevels levels;
    private int pending = -1;
    private boolean dragging;

    CompanionLight(Companion activity) {
        this.activity = activity;
        resolver = activity.getContentResolver();
        SharedPreferences prefs = activity.home.prefs;
        boolean link = linked(activity.home);
        levels =
                new ScreenLevels(link ? primary() : secondary(), link, prefs.getBoolean(DIM, true));
        apply();
    }

    private float primary() {
        return ScreenLevels.primaryLevel(
                Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 120));
    }

    private float secondary() {
        try {
            int lower = Settings.System.getInt(resolver, "dual_screen_brightness_level", -1);
            if (lower >= 0 && lower <= 100) return Math.max(.01f, lower / 100f);
        } catch (SecurityException ignored) {
            // Some Android builds restrict access to vendor settings.
        }
        return primary();
    }

    static boolean linked(Home home) {
        return home.prefs.getBoolean(LINK, true) && Settings.System.canWrite(home);
    }

    static void toggle(Home home) {
        if (!Settings.System.canWrite(home)) {
            try {
                home.prefs.edit().putBoolean(LINK, true).apply();
                home.startActivity(
                        new Intent(
                                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                                Uri.parse("package:" + home.getPackageName())));
            } catch (ActivityNotFoundException | SecurityException ignored) {
                home.message("Allow Modify system settings for Luma in Android settings.");
            }
        } else home.prefs.edit().putBoolean(LINK, !linked(home)).apply();
    }

    void toggle() {
        if (!Settings.System.canWrite(activity)) {
            Toast.makeText(
                            activity,
                            "Enable linked brightness in Luma Settings → Companion",
                            Toast.LENGTH_LONG)
                    .show();
            levels.link(false, 0);
        } else {
            toggle(activity.home);
            levels.link(linked(activity.home), primary());
        }
        apply();
    }

    private final ContentObserver observer =
            new ContentObserver(handler) {
                @Override
                public void onChange(boolean selfChange) {
                    if (!dragging && levels.linked()) {
                        levels.follow(primary());
                        apply();
                        activity.controlsChanged();
                    }
                }
            };

    void start() {
        levels.idle(!activity.reading());
        levels.link(linked(activity.home), primary());
        resolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, observer);
        apply();
    }

    void stop() {
        resolver.unregisterContentObserver(observer);
        finishSlide();
        handler.removeCallbacksAndMessages(null);
    }

    private final Runnable idle = this::dim;

    private void dim() {
        if (!activity.reading()) {
            levels.idle(true);
            apply();
        }
    }

    void touch(boolean finished) {
        handler.removeCallbacks(idle);
        levels.idle(false);
        apply();
        if (finished) handler.postDelayed(idle, 12_000);
    }

    void apply() {
        float value = levels.bottom(activity.sleeping());
        WindowManager.LayoutParams attrs = activity.getWindow().getAttributes();
        if (attrs.screenBrightness == value) return;
        attrs.screenBrightness = value;
        activity.getWindow().setAttributes(attrs);
    }

    void slide(float value) {
        dragging = true;
        pending = levels.slide(value);
        apply();
        if (pending >= 0 && !handler.hasCallbacks(write)) handler.postDelayed(write, 60);
    }

    void finishSlide() {
        handler.removeCallbacks(write);
        write.run();
        dragging = false;
    }

    private final Runnable write = this::writePrimary;

    private void writePrimary() {
        if (pending < 0) return;
        int value = pending;
        pending = -1;
        try {
            if (Settings.System.canWrite(activity)
                    && Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value))
                return;
        } catch (SecurityException ignored) {
            // Permission can be revoked with a slider gesture in flight.
        }
        levels.link(false, 0);
        Toast.makeText(activity, "Only the lower screen could be adjusted.", Toast.LENGTH_SHORT)
                .show();
        activity.controlsChanged();
    }
}
