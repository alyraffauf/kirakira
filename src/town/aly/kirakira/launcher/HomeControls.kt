package town.aly.kirakira

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/** Coordinates Home's hardware status, clock/network observers, volume HUD, and privileged actions. */
internal class HomeControls(
    private val context: Context,
    private val main: Handler,
    private val loader: Executor,
    private val isVisible: () -> Boolean,
    private val isDestroyed: () -> Boolean,
    private val isQuickControlsOpen: () -> Boolean,
    private val activeWindows: () -> List<Window>,
    private val showMessage: (String) -> Unit,
    private val onStatusChanged: () -> Unit,
    private val onConnectionChanged: () -> Unit,
) {
    private val monitor: HardwareStatusMonitor = HardwareStatusMonitor(context, main, ::onHardwareChanged)
    var status: HardwareStatus = HardwareStatus()
        private set
    var clock: String = ""
        private set
    var date: String = ""
        private set
    var network: NetworkStatus = NetworkStatus.Offline
        private set
    private val connectivity by lazy { context.getSystemService(ConnectivityManager::class.java) }
    private var defaultNetwork: Network? = null
    private var volumeHud: VolumeHud? = null
    private var brightnessOverride = -1
    private var handledVolumeKey = false
    @Volatile private var foregroundSession = 0
    private var pendingScreenshot: Runnable? = null

    private val networkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) {
                if (!isVisible()) return
                defaultNetwork = net
                setConnection(NetworkStatus.from(caps))
            }

            override fun onLost(net: Network) {
                if (!isVisible() || net != defaultNetwork) return
                defaultNetwork = null
                setConnection(NetworkStatus.Offline)
            }
        }

    fun hasActiveNetwork(): Boolean = connectivity.activeNetwork != null

    private var lastTimeFormat24: Boolean? = null
    private var cachedTimeFormat: java.text.DateFormat? = null
    private var cachedDateLocale: Locale? = null
    private var cachedDateTimeZoneId: String? = null
    private var cachedDatePattern: String = ""
    private var cachedDateDay: Long = Long.MIN_VALUE

    fun start(): HardwareStatus {
        status = monitor.start()
        connectivity.registerDefaultNetworkCallback(networkCallback, main)
        defaultNetwork = connectivity.activeNetwork
        setConnection(NetworkStatus.from(connectivity.getNetworkCapabilities(defaultNetwork)))
        refreshClock()
        return status
    }

    fun stop() {
        foregroundSession++
        pendingScreenshot?.let(main::removeCallbacks)
        pendingScreenshot = null
        volumeHud?.dismiss()
        volumeHud = null
        monitor.stop()
        try {
            connectivity.unregisterNetworkCallback(networkCallback)
        } catch (_: RuntimeException) {}
    }

    fun refreshClock() {
        val nowMs = System.currentTimeMillis()
        val now = Date(nowMs)
        val is24 = android.text.format.DateFormat.is24HourFormat(context)
        val tz = java.util.TimeZone.getDefault()
        val tzId = tz.id
        val existingFormat = cachedTimeFormat
        val formatter =
            if (existingFormat != null && lastTimeFormat24 == is24) {
                existingFormat.timeZone = tz
                existingFormat
            } else {
                android.text.format.DateFormat.getTimeFormat(context).also {
                    it.timeZone = tz
                    cachedTimeFormat = it
                    lastTimeFormat24 = is24
                }
            }
        clock = formatter.format(now)
        val locale = Locale.getDefault()
        val localDay = (nowMs + tz.getOffset(nowMs)) / 86_400_000L
        if (locale != cachedDateLocale || localDay != cachedDateDay || tzId != cachedDateTimeZoneId) {
            if (locale != cachedDateLocale) {
                cachedDatePattern =
                    android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEMMMd")
                cachedDateLocale = locale
            }
            date = android.text.format.DateFormat.format(cachedDatePattern, now).toString()
            cachedDateDay = localDay
            cachedDateTimeZoneId = tzId
        }
    }

    fun refresh(): HardwareStatus {
        status = monitor.refreshControllers()
        refreshClock()
        return status
    }

    private fun setConnection(next: NetworkStatus) {
        if (network == next) return
        network = next
        onConnectionChanged()
    }

    fun attachHud(host: FrameLayout, palette: Palette, panel: PanelLayout) {
        val hud = VolumeHud(host.context, palette, panel)
        volumeHud = hud
        host.addView(hud)
    }

    fun dismissHud() {
        volumeHud?.dismiss()
    }

    fun setVolumePercent(percent: Int) {
        monitor.setVolumePercent(percent)
        status = monitor.current
    }

    fun stepVolume(delta: Int) {
        monitor.stepVolume(delta)
        status = monitor.current
    }

    fun toggleMute() {
        monitor.toggleMute()
        status = monitor.current
    }

    private fun onHardwareChanged(next: HardwareStatus) {
        status = next
        onStatusChanged()
    }

    fun currentBrightnessPercent(): Int =
        if (brightnessOverride >= 0) {
            brightnessOverride
        } else {
            QuickControls.readPrimaryBrightnessPercent(context.contentResolver)
        }

    fun syncWindowBrightness() {
        if (brightnessOverride >= 0) {
            applyWindowBrightness(brightnessOverride / 100f)
        }
    }

    fun applyBrightnessPercent(percent: Int) {
        val clamped = percent.coerceIn(ScreenLevels.MIN_PERCENT, 100)
        if (QuickControls.writePrimaryBrightnessPercent(context, clamped)) {
            if (brightnessOverride >= 0) {
                brightnessOverride = -1
                applyWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
            }
            return
        }
        brightnessOverride = clamped
        applyWindowBrightness(clamped / 100f)
    }

    private fun applyWindowBrightness(level: Float) {
        for (target in activeWindows()) {
            val attrs = target.attributes
            if (attrs.screenBrightness != level) {
                attrs.screenBrightness = level
                target.attributes = attrs
            }
        }
    }

    fun handleVolumeKey(code: Int, action: Int): Boolean {
        if (
            code != KEYCODE_VOLUME_UP &&
                code != KEYCODE_VOLUME_DOWN &&
                code != KEYCODE_VOLUME_MUTE
        ) {
            return false
        }
        if (action == KeyEvent.ACTION_UP) {
            val consumed = handledVolumeKey
            handledVolumeKey = false
            return consumed
        }
        if (action != KeyEvent.ACTION_DOWN) return false
        val ok =
            when (code) {
                KEYCODE_VOLUME_UP -> monitor.stepVolume(1)
                KEYCODE_VOLUME_DOWN -> monitor.stepVolume(-1)
                KEYCODE_VOLUME_MUTE -> monitor.toggleMute()
                else -> false
            }
        if (!ok) {
            handledVolumeKey = false
            return false
        }
        handledVolumeKey = true
        status = monitor.current
        if (isQuickControlsOpen()) {
            onStatusChanged()
        } else if (isVisible()) {
            volumeHud?.show(status)
        }
        return true
    }

    fun runPrivilegedAction(action: QuickControls.Action) {
        if (!ShizukuBridge.isReadyCached()) return
        when (action) {
            QuickControls.Action.SCREENSHOT -> {
                pendingScreenshot?.let(main::removeCallbacks)
                val session = foregroundSession
                val task = Runnable {
                    pendingScreenshot = null
                    if (session != foregroundSession || !isVisible() || isDestroyed()) {
                        return@Runnable
                    }
                    try {
                        loader.execute {
                            if (session != foregroundSession || !isVisible() || isDestroyed()) {
                                return@execute
                            }
                            val ok = ShizukuBridge.takeScreenshot()
                            if (!ok) {
                                main.post {
                                    if (!isDestroyed()) {
                                        showMessage("Could not capture screenshot.")
                                    }
                                }
                            }
                        }
                    } catch (_: RejectedExecutionException) {}
                }
                pendingScreenshot = task
                main.postDelayed(task, 250L)
            }
            QuickControls.Action.SLEEP -> {
                try {
                    loader.execute {
                        val ok = ShizukuBridge.sleepDevice()
                        if (!ok) {
                            main.post {
                                if (!isDestroyed()) {
                                    showMessage("Could not put device to sleep.")
                                }
                            }
                        }
                    }
                } catch (_: RejectedExecutionException) {}
            }
            else -> Unit
        }
    }
}
