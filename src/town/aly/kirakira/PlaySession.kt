package town.aly.kirakira

import android.content.SharedPreferences
import java.util.Locale

/** Single-screen policy and elapsed awake time, independent of Home's grid position. */
object PlaySession {
    private val BOTH =
        setOf(
            "com.seedlessds.app",
            "com.pokedaisy.app",
            "io.github.rfandango.azahar",
            "org.azahar_emu.azahar",
            "org.citra.citra_emu",
            "org.citra.citra_emu.mmj",
            "io.github.lime3ds.android",
            "io.github.mandarine3ds.mandarine",
            "info.cemu.cemu",
            "me.magnum.melonds",
            "me.magnum.melondualds",
            "com.dsemu.drastic",
            "rip.moth.cocoonshell",
            "com.retroidpocket.dualscreen.assistant",
        )

    enum class Mode {
        AUTO,
        COMPANION,
        BOTH,
    }

    fun mode(item: Entry, prefs: SharedPreferences): Mode {
        val saved = prefs.getString("dualMode/" + item.key, null)
        if (saved != null) {
            Mode.entries.firstOrNull { it.name == saved }?.let { return it }
        }
        val legacyDual =
            if (prefs.contains("dual/" + item.key)) {
                prefs.getBoolean("dual/" + item.key, false)
            } else {
                val legacy = item.app?.legacyKey
                if (legacy != null) prefs.getBoolean("dual/$legacy", false) else false
            }
        return if (legacyDual) Mode.BOTH else Mode.AUTO
    }

    fun setMode(item: Entry, prefs: SharedPreferences, mode: Mode) {
        val edit = prefs.edit().putString("dualMode/" + item.key, mode.name)
        when (mode) {
            Mode.BOTH -> edit.putBoolean("dual/" + item.key, true)
            Mode.COMPANION,
            Mode.AUTO -> edit.remove("dual/" + item.key)
        }
        item.app?.legacyKey?.let { edit.remove("dual/$it") }
        edit.apply()
    }

    fun usesBothScreens(item: Entry, prefs: SharedPreferences): Boolean =
        when (mode(item, prefs)) {
            Mode.BOTH -> true
            Mode.COMPANION -> false
            Mode.AUTO -> item.system?.dual == true || item.app?.packageName in BOTH
        }

    fun supported(platform: Platform?, pkg: String): Boolean =
        platform?.dual != true && pkg !in BOTH

    enum class Destination {
        LIBRARY,
        LOWER,
        ALREADY_RUNNING,
    }

    fun shortcut(running: String?, target: String?, dual: Boolean): PlaySession.Destination {
        if (target == null || dual || !supported(null, target)) return Destination.LIBRARY
        return if (target == running) Destination.ALREADY_RUNNING else Destination.LOWER
    }

    fun recordPlaytime(item: Entry, prefs: SharedPreferences, elapsedMs: Long) {
        if (elapsedMs <= 0L) return
        val key = "playtime/" + item.key
        val current = prefs.getLong(key, 0L).coerceAtLeast(0L)
        val total = if (Long.MAX_VALUE - current < elapsedMs) Long.MAX_VALUE else current + elapsedMs
        prefs.edit().putLong(key, total).apply()
    }

    fun playtime(item: Entry, prefs: SharedPreferences): Long =
        prefs.getLong("playtime/" + item.key, 0L).coerceAtLeast(0L)

    fun formatPlaytime(ms: Long): String {
        val safe = maxOf(0L, ms)
        if (safe < 60_000L) return "<1m"
        val totalMinutes = safe / 60_000L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        if (hours == 0L) return "${minutes}m"
        return if (minutes == 0L) "${hours}h" else "${hours}h ${minutes}m"
    }

    fun elapsed(millis: Long): String {
        val seconds = maxOf(0L, millis / 1000)
        if (seconds < 3600) return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
        return String.format(
            Locale.ROOT,
            "%d:%02d:%02d",
            seconds / 3600,
            seconds / 60 % 60,
            seconds % 60,
        )
    }
}
