package town.aly.luma

import android.content.*
import android.database.ContentObserver
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.widget.Toast
import town.aly.luma.Companion as GameCompanion

/** Owns the companion window override and optional primary brightness sync. */
class CompanionLight {
    private val activity: GameCompanion
    private val handler = Handler(Looper.getMainLooper())
    private val resolver: ContentResolver
    val levels: ScreenLevels
    private var pending = -1
    private var dragging = false

    constructor(activity: GameCompanion) {
        this.activity = activity
        resolver = activity.contentResolver
        val prefs = activity.home.prefs
        val link = linked(activity.home)
        levels =
            ScreenLevels((if (link) primary() else secondary()), link, prefs.getBoolean(DIM, true))
        apply()
    }

    private fun primary(): Float =
        ScreenLevels.primaryLevel(
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 120)
        )

    private fun secondary(): Float {
        try {
            val lower = Settings.System.getInt(resolver, "dual_screen_brightness_level", -1)
            if (lower >= 0 && lower <= 100) return maxOf(.01f, lower / 100f)
        } catch (_: SecurityException) {}
        return primary()
    }

    fun toggle() {
        if (!Settings.System.canWrite(activity)) {
            Toast.makeText(
                    activity,
                    "Enable linked brightness in Luma Settings → Companion",
                    Toast.LENGTH_LONG,
                )
                .show()
            levels.link(false, 0f)
        } else {
            toggle(activity.home)
            levels.link(linked(activity.home), primary())
        }
        apply()
    }

    private val observer: ContentObserver =
        object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                if (!dragging && levels.linked()) {
                    levels.follow(primary())
                    apply()
                    activity.controlsChanged()
                }
            }
        }

    fun start() {
        levels.idle(!activity.reading())
        levels.link(linked(activity.home), primary())
        resolver.registerContentObserver(
            Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
            false,
            observer,
        )
        apply()
    }

    fun stop() {
        resolver.unregisterContentObserver(observer)
        finishSlide()
        handler.removeCallbacksAndMessages(null)
    }

    private val idle: Runnable = Runnable(::dim)

    private fun dim() {
        if (!activity.reading()) {
            levels.idle(true)
            apply()
        }
    }

    fun touch(finished: Boolean) {
        handler.removeCallbacks(idle)
        levels.idle(false)
        apply()
        if (finished) {
            handler.postDelayed(idle, 12_000.toLong())
        }
    }

    fun apply() {
        val value = levels.bottom(activity.sleeping())
        val attrs = activity.window.getAttributes()
        if (attrs.screenBrightness == value) return
        attrs.screenBrightness = value
        activity.window.setAttributes(attrs)
    }

    fun slide(value: Float) {
        dragging = true
        pending = levels.slide(value)
        apply()
        if (pending >= 0 && !handler.hasCallbacks(write)) {
            handler.postDelayed(write, 60L)
        }
    }

    fun finishSlide() {
        handler.removeCallbacks(write)
        write.run()
        dragging = false
    }

    private val write: Runnable = Runnable(::writePrimary)

    private fun writePrimary() {
        if (pending < 0) return
        val value = pending
        pending = -1
        try {
            if (
                Settings.System.canWrite(activity) &&
                    Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value)
            )
                return
        } catch (_: SecurityException) {}
        levels.link(false, 0f)
        Toast.makeText(activity, "Only the lower screen could be adjusted.", Toast.LENGTH_SHORT)
            .show()
        activity.controlsChanged()
    }

    companion object {
        private const val LINK = "linkBrightness"
        const val DIM = "dimCompanion"

        fun linked(home: Home): Boolean =
            home.prefs.getBoolean(LINK, true) && Settings.System.canWrite(home)

        fun toggle(home: Home) {
            if (!Settings.System.canWrite(home)) {
                try {
                    home.prefs.edit().putBoolean(LINK, true).apply()
                    home.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + home.packageName),
                        )
                    )
                } catch (_: ActivityNotFoundException) {
                    home.message("Allow Modify system settings for Luma in Android settings.")
                } catch (_: SecurityException) {
                    home.message("Allow Modify system settings for Luma in Android settings.")
                }
            } else {
                home.prefs.edit().putBoolean(LINK, !linked(home)).apply()
            }
        }
    }
}
