package town.aly.kirakira

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import town.aly.kirakira.Companion as GameCompanion

/** The launcher owns the library and session even while the other display is active. */
abstract class CompanionHost : Activity() {
    val browser = Browser()
    val loader: ExecutorService = Executors.newSingleThreadExecutor()
    val main = Handler(Looper.getMainLooper())
    internal val sessionTracker = SessionTracker()
    lateinit var nowPlaying: NowPlayingStore
    lateinit var art: Artwork
    lateinit var prefs: SharedPreferences
    lateinit var achievements: Achievements
    lateinit var palette: Palette
    var darkTheme: Palette.Theme = Palette.Theme.KIRAKIRA_DARK
    var companion: GameCompanion? = null

    protected fun hasArtwork() = ::art.isInitialized
    protected fun hasPalette() = ::palette.isInitialized

    protected fun restoreSession(state: Bundle) {
        val pendingKey = state.getString(STATE_SESSION_KEY).orEmpty()
        val pendingUptime = state.getLong(STATE_SESSION_UPTIME, 0L)
        if (pendingKey.isNotEmpty() && pendingUptime > 0L) {
            sessionTracker.restore(
                key = pendingKey,
                title = state.getString(STATE_SESSION_TITLE).orEmpty(),
                system = state.getString(STATE_SESSION_SYSTEM).orEmpty(),
                startedUptimeMs = pendingUptime,
                startedWallMs = state.getLong(STATE_SESSION_WALL, 0L),
                flushedMs = state.getLong(STATE_SESSION_FLUSHED, 0L),
                prefs = prefs,
            )
        }
    }

    protected fun saveSession(outState: Bundle) {
        val pending = sessionTracker.active
        if (pending != null) {
            outState.putString(STATE_SESSION_KEY, pending.key)
            outState.putString(STATE_SESSION_TITLE, pending.title)
            outState.putString(STATE_SESSION_SYSTEM, pending.system)
            outState.putLong(STATE_SESSION_UPTIME, pending.startedUptimeMs)
            outState.putLong(STATE_SESSION_WALL, pending.startedWallMs)
            outState.putLong(STATE_SESSION_FLUSHED, pending.flushedMs)
        }
    }

    private companion object {
        private const val STATE_SESSION_KEY = "home.session.key"
        private const val STATE_SESSION_TITLE = "home.session.title"
        private const val STATE_SESSION_SYSTEM = "home.session.system"
        private const val STATE_SESSION_UPTIME = "home.session.uptime"
        private const val STATE_SESSION_WALL = "home.session.wall"
        private const val STATE_SESSION_FLUSHED = "home.session.flushed"
    }

    internal abstract fun launchPoster(item: Entry): Bitmap?
    internal abstract fun onSessionRecorded(session: ActivityLog.Session)
    internal open fun performHaptic(cue: HapticCue, view: View? = null) = Unit
    internal open fun soundFocus(direction: Int = 0, view: View? = null) = Unit
    internal open fun soundBump(view: View? = null) = Unit
    internal open fun soundPage(direction: Int = 0, view: View? = null) = Unit
    internal open fun soundConfirm(view: View? = null) = Unit
    internal open fun soundBack(view: View? = null) = Unit
    abstract fun star(target: Entry)
    abstract fun openAppSettingsForPackage(packageName: String)
    abstract fun message(text: String)
    abstract fun quickKill(session: SuspendedGame, onComplete: (() -> Unit)? = null)
}

@Suppress("DEPRECATION")
internal fun immersive(w: Window) {
    if (Build.VERSION.SDK_INT < 35) {
        w.setDecorFitsSystemWindows(false)
    }
    val controller = w.decorView.windowInsetsController
    if (controller != null) {
        controller.setSystemBarsBehavior(
            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        )
        controller.hide(WindowInsets.Type.systemBars())
    }
}
