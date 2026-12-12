package town.aly.luma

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
            "me.magnum.melonds",
            "me.magnum.melondualds",
            "com.dsemu.drastic",
            "rip.moth.cocoonshell",
            "com.retroidpocket.dualscreen.assistant",
        )

    @JvmStatic
    fun supported(platform: Platform?, pkg: String): Boolean =
        platform?.dual != true && pkg !in BOTH

    enum class Destination {
        LIBRARY,
        LOWER,
        ALREADY_RUNNING,
    }

    @JvmStatic
    fun shortcut(running: String?, target: String?, dual: Boolean): PlaySession.Destination {
        if (target == null || dual || !supported(null, target)) return Destination.LIBRARY
        return if (target == running) Destination.ALREADY_RUNNING else Destination.LOWER
    }

    @JvmStatic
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
