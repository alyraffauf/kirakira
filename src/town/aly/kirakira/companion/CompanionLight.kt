package town.aly.kirakira

import android.content.*
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.View
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import android.widget.Toast
import town.aly.kirakira.Companion as GameCompanion

/** Owns the companion window override and optional primary brightness sync. */
class CompanionLight(private val activity: GameCompanion, root: View) {
    private val shade = ColorDrawable(Color.BLACK)
    private var resumed = false
    private val handler = Handler(Looper.getMainLooper())
    private val resolver = activity.contentResolver
    private val primaryUri = Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS)
    private var lastSecondary = readSecondaryBrightness()
    val levels: ScreenLevels
    private var pending = -1
    private var dragging = false

    init {
        root.foreground = shade
        val prefs = activity.home.prefs
        val link = linked(activity.home)
        val initial = if (link) primary() else lastSecondary ?: primary()
        levels = ScreenLevels(initial, link, prefs.getBoolean(DIM, true))
        apply()
    }

    private fun primary(): Float =
        ScreenLevels.primaryLevel(
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 120)
        )

    internal fun readSecondaryBrightness(): Float? =
        readSecondaryBrightness { key ->
            try {
                Settings.System.getInt(resolver, key)
            } catch (_: Settings.SettingNotFoundException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }

    fun toggle() {
        if (!Settings.System.canWrite(activity)) {
            Toast.makeText(
                    activity,
                    "Enable linked brightness in KiraKira Settings → Companion",
                    Toast.LENGTH_LONG,
                )
                .show()
            cancelPendingWrite()
            levels.link(false, 0f)
        } else {
            toggle(activity.home)
            val nowLinked = linked(activity.home)
            if (!nowLinked) cancelPendingWrite()
            levels.link(nowLinked, primary())
        }
        apply()
    }

    private fun cancelPendingWrite() {
        pending = -1
        handler.removeCallbacks(write)
    }

    private val observer: ContentObserver =
        object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                if (dragging) return
                when {
                    uri != primaryUri -> if (!syncSecondary()) return
                    levels.linked() -> levels.follow(primary())
                    lastSecondary == null -> if (!levels.usePrimaryFallback(primary())) return
                    else -> return
                }
                touch(true)
                activity.controlsChanged()
            }
        }

    private fun syncSecondary(): Boolean {
        val next = readSecondaryBrightness()
        if (lastSecondary == next) return false
        lastSecondary = next
        levels.useSystemLevel(next ?: primary())
        return true
    }

    fun start() {
        if (activity.reading()) levels.wake() else levels.dim()
        levels.link(linked(activity.home), primary())
        resolver.registerContentObserver(primaryUri, false, observer)
        for (spec in SECONDARY_BRIGHTNESS_KEYS) {
            resolver.registerContentObserver(Settings.System.getUriFor(spec.key), false, observer)
        }
        if (syncSecondary()) touch(true) else apply()
    }

    fun setResumed(value: Boolean) {
        resumed = value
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
            levels.dim()
            apply()
        }
    }

    fun touch(finished: Boolean) {
        handler.removeCallbacks(idle)
        levels.wake()
        apply()
        if (finished) {
            handler.postDelayed(idle, 12_000.toLong())
        }
    }

    fun apply() {
        shade.alpha = levels.shadeAlpha(activity.sleeping())
        val value = levels.windowLevel(resumed) ?: BRIGHTNESS_OVERRIDE_NONE
        val attrs = activity.window.attributes
        if (attrs.screenBrightness == value) return
        attrs.screenBrightness = value
        activity.window.attributes = attrs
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
        if (pending < 0 || !levels.linked()) {
            pending = -1
            return
        }
        val value = pending
        pending = -1
        try {
            if (
                Settings.System.canWrite(activity) &&
                    Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value)
            )
                return
        } catch (_: SecurityException) {}
        activity.home.prefs.edit().putBoolean(LINK, false).apply()
        levels.link(false, 0f)
        Toast.makeText(activity, "Only the lower screen could be adjusted.", Toast.LENGTH_SHORT)
            .show()
        activity.controlsChanged()
    }

    companion object {
        private const val LINK = "linkBrightness"
        const val DIM = "dimCompanion"

        private data class OemBrightnessKey(val key: String, val maxValue: Int)

        private val SECONDARY_BRIGHTNESS_KEYS =
            listOf(
                OemBrightnessKey("dual_screen_brightness_level", 100),
                OemBrightnessKey("sub_screen_brightness", 255),
                OemBrightnessKey("secondary_screen_brightness", 255),
            )

        internal fun readSecondaryBrightness(readInt: (String) -> Int?): Float? {
            for (spec in SECONDARY_BRIGHTNESS_KEYS) {
                val raw = readInt(spec.key) ?: continue
                if (raw in 0..spec.maxValue) {
                    return if (spec.maxValue == 255) {
                        ScreenLevels.primaryLevel(raw.coerceAtLeast(1))
                    } else {
                        maxOf(.01f, raw / spec.maxValue.toFloat())
                    }
                }
            }
            return null
        }

        fun linked(home: CompanionHost): Boolean =
            home.prefs.getBoolean(LINK, true) && Settings.System.canWrite(home)

        fun toggle(home: CompanionHost) {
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
                    home.message("Allow Modify system settings for KiraKira in Android settings.")
                } catch (_: SecurityException) {
                    home.message("Allow Modify system settings for KiraKira in Android settings.")
                }
            } else {
                home.prefs.edit().putBoolean(LINK, !linked(home)).apply()
            }
        }
    }
}
