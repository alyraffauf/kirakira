package town.aly.kirakira

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.BatteryState
import android.hardware.input.InputManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.view.InputDevice
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Immutable render snapshot of handheld hardware state.
 * Only distinct state transitions request a redraw, keeping idle rendering at zero frames.
 */
internal data class HardwareStatus(
    val battery: Int = UNKNOWN_BATTERY,
    val charging: Boolean = false,
    val volume: Int = 0,
    val maxVolume: Int = DEFAULT_MAX_VOLUME,
    val muted: Boolean = false,
    val bluetoothAudio: Boolean = false,
    val bluetoothDeviceName: String = "",
    val externalControllers: Int = 0,
    val controllerBattery: Int = UNKNOWN_BATTERY,
    val controllerCharging: Boolean = false,
    val controllerName: String = "",
) {
    val hasBattery: Boolean
        get() = battery in 0..100

    val volumePercent: Int
        get() = percentFromVolume(volume, maxVolume, muted)

    val hasExternalController: Boolean
        get() = externalControllers > 0

    val hasControllerBattery: Boolean
        get() = hasExternalController && controllerBattery in 0..100

    val hasBadges: Boolean
        get() = muted || bluetoothAudio || hasExternalController

    fun bluetoothSummary(): String =
        when {
            bluetoothAudio && bluetoothDeviceName.isNotEmpty() -> bluetoothDeviceName
            bluetoothAudio -> "Audio connected"
            else -> "Open settings"
        }

    fun controllerSummary(): String =
        when {
            externalControllers <= 0 -> "Built-in controls"
            externalControllers == 1 -> {
                val base = controllerName.ifEmpty { "External controller" }
                if (hasControllerBattery) {
                    val suffix = if (controllerCharging) " charging" else ""
                    "$base · $controllerBattery%$suffix"
                } else {
                    base
                }
            }
            else -> {
                val base = "$externalControllers controllers"
                if (hasControllerBattery) "$base · $controllerBattery%" else base
            }
        }

    fun badgeDescriptions(): List<String> = buildList {
        if (muted) add("muted")
        if (bluetoothAudio) {
            add(
                if (bluetoothDeviceName.isNotEmpty()) "Bluetooth audio $bluetoothDeviceName connected"
                else "Bluetooth audio connected"
            )
        }
        if (hasExternalController) {
            val base =
                if (externalControllers == 1) "external controller connected"
                else "$externalControllers external controllers connected"
            val batteryPart =
                if (hasControllerBattery) {
                    if (controllerCharging) ", controller battery $controllerBattery percent, charging"
                    else ", controller battery $controllerBattery percent"
                } else ""
            add(base + batteryPart)
        }
    }

    companion object {
        const val UNKNOWN_BATTERY = -1
        const val DEFAULT_MAX_VOLUME = 15
        const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val ACTION_STREAM_MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION"

        internal fun parseBatteryIntent(
            level: Int,
            scale: Int,
            status: Int,
            plugged: Int,
            fallbackLevel: Int = UNKNOWN_BATTERY,
        ): Pair<Int, Boolean> {
            val pct =
                if (level >= 0 && scale > 0) {
                    ((level * 100f) / scale).roundToInt().coerceIn(0, 100)
                } else if (fallbackLevel in 0..100) {
                    fallbackLevel
                } else {
                    UNKNOWN_BATTERY
                }
            val charging =
                status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    (plugged != 0 &&
                        status != BatteryManager.BATTERY_STATUS_DISCHARGING &&
                        status != BatteryManager.BATTERY_STATUS_NOT_CHARGING)
            return pct to charging
        }

        internal fun isBluetoothAudioType(deviceType: Int): Boolean =
            when (deviceType) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST,
                AudioDeviceInfo.TYPE_HEARING_AID -> true
                else -> false
            }

        internal fun isExternalController(
            sources: Int,
            external: Boolean,
            virtual: Boolean,
            enabled: Boolean,
        ): Boolean {
            if (!external || virtual || !enabled) return false
            val gamepad = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
            val joystick = (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            return gamepad || joystick
        }

        internal fun parseControllerBattery(present: Boolean, capacity: Float): Int {
            if (!present || capacity.isNaN() || capacity < 0f || capacity > 1f) return UNKNOWN_BATTERY
            return (capacity * 100f).roundToInt().coerceIn(0, 100)
        }

        internal fun percentFromVolume(volume: Int, maxVolume: Int, muted: Boolean): Int {
            if (muted || maxVolume <= 0 || volume <= 0) return 0
            return ((volume.coerceIn(0, maxVolume) * 100f) / maxVolume).roundToInt().coerceIn(0, 100)
        }

        internal fun volumeFromPercent(percent: Int, maxVolume: Int): Int {
            if (maxVolume <= 0) return 0
            val clamped = percent.coerceIn(0, 100)
            if (clamped == 0) return 0
            return ((clamped * maxVolume) / 100f).roundToInt().coerceIn(1, maxVolume)
        }

        internal fun stepVolume(current: Int, maxVolume: Int, delta: Int): Int {
            if (maxVolume <= 0) return 0
            return (current + delta).coerceIn(0, maxVolume)
        }
    }
}

/**
 * Event-driven hardware status observer for battery/charging, media volume/mute, Bluetooth audio,
 * and external game controllers. Requires no runtime permissions and schedules no idle frames.
 */
internal class HardwareStatusMonitor(
    context: Context,
    private val handler: Handler,
    private val onChanged: (HardwareStatus) -> Unit,
) {
    private val appContext = context.applicationContext ?: context
    private val batteryManager = appContext.getSystemService(BatteryManager::class.java)
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val inputManager = appContext.getSystemService(InputManager::class.java)

    private var started = false
    private var lastNonZeroVolume = 0
    var current: HardwareStatus = HardwareStatus()
        private set

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!started) return
                when (intent.action) {
                    Intent.ACTION_BATTERY_CHANGED -> updateFromBatteryIntent(intent)
                    HardwareStatus.ACTION_VOLUME_CHANGED,
                    HardwareStatus.ACTION_STREAM_MUTE_CHANGED -> updateVolume()
                    AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                        updateBluetooth()
                        updateVolume()
                    }
                }
            }
        }

    private val audioCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (started) updateBluetooth()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (started) updateBluetooth()
            }
        }

    private val inputListener =
        object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) {
                if (started) updateControllers()
            }

            override fun onInputDeviceRemoved(deviceId: Int) {
                if (started) updateControllers()
            }

            override fun onInputDeviceChanged(deviceId: Int) {
                if (started) updateControllers()
            }
        }

    fun start(): HardwareStatus {
        if (started) return refresh()
        started = true
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(HardwareStatus.ACTION_VOLUME_CHANGED)
                addAction(HardwareStatus.ACTION_STREAM_MUTE_CHANGED)
                addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            }
        val stickyBattery =
            try {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } catch (_: RuntimeException) {
                null
            }
        try {
            audioManager?.registerAudioDeviceCallback(audioCallback, handler)
        } catch (_: RuntimeException) {}
        try {
            inputManager?.registerInputDeviceListener(inputListener, handler)
        } catch (_: RuntimeException) {}
        return refresh(stickyBattery)
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            appContext.unregisterReceiver(receiver)
        } catch (_: RuntimeException) {}
        try {
            audioManager?.unregisterAudioDeviceCallback(audioCallback)
        } catch (_: RuntimeException) {}
        try {
            inputManager?.unregisterInputDeviceListener(inputListener)
        } catch (_: RuntimeException) {}
    }

    fun refresh(batteryIntent: Intent? = null): HardwareStatus {
        val intent =
            batteryIntent
                ?: try {
                    appContext.registerReceiver(
                        null,
                        IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                        Context.RECEIVER_NOT_EXPORTED,
                    )
                } catch (_: RuntimeException) {
                    null
                }
        val snapshot = readSnapshot(intent)
        publish(snapshot)
        return current
    }

    private fun updateFromBatteryIntent(intent: Intent) {
        val (level, charging) = readBattery(intent)
        publish(current.copy(battery = level, charging = charging))
    }

    private fun updateVolume() {
        val (volume, maxVolume, muted) = readVolume()
        publish(current.copy(volume = volume, maxVolume = maxVolume, muted = muted))
    }

    private fun updateBluetooth() {
        val (btAudio, btName) = readBluetoothAudio()
        publish(current.copy(bluetoothAudio = btAudio, bluetoothDeviceName = btName))
    }

    fun refreshControllers(): HardwareStatus {
        updateControllers()
        return current
    }

    private fun updateControllers() {
        val controllers = readExternalControllers()
        publish(
            current.copy(
                externalControllers = controllers.count,
                controllerBattery = controllers.battery,
                controllerCharging = controllers.charging,
                controllerName = controllers.name,
            )
        )
    }

    private fun publish(next: HardwareStatus) {
        if (next.volume > 0 && !next.muted) {
            lastNonZeroVolume = next.volume
        }
        if (next == current) return
        current = next
        onChanged(next)
    }

    private fun readSnapshot(batteryIntent: Intent?): HardwareStatus {
        val (battery, charging) = readBattery(batteryIntent)
        val (volume, maxVolume, muted) = readVolume()
        val (btAudio, btName) = readBluetoothAudio()
        val controllers = readExternalControllers()
        return HardwareStatus(
            battery = battery,
            charging = charging,
            volume = volume,
            maxVolume = maxVolume,
            muted = muted,
            bluetoothAudio = btAudio,
            bluetoothDeviceName = btName,
            externalControllers = controllers.count,
            controllerBattery = controllers.battery,
            controllerCharging = controllers.charging,
            controllerName = controllers.name,
        )
    }

    private fun readBattery(intent: Intent?): Pair<Int, Boolean> {
        fun fallbackCapacity(): Int {
            val raw =
                try {
                    batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                        ?: HardwareStatus.UNKNOWN_BATTERY
                } catch (_: RuntimeException) {
                    HardwareStatus.UNKNOWN_BATTERY
                }
            return if (raw in 0..100) raw else HardwareStatus.UNKNOWN_BATTERY
        }
        if (intent == null) {
            val charging =
                try {
                    batteryManager?.isCharging == true
                } catch (_: RuntimeException) {
                    false
                }
            return fallbackCapacity() to charging
        }
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val fallback =
            if (level >= 0 && scale > 0) HardwareStatus.UNKNOWN_BATTERY else fallbackCapacity()
        return HardwareStatus.parseBatteryIntent(
            level = level,
            scale = scale,
            status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1),
            plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
            fallbackLevel = fallback,
        )
    }

    private data class VolumeReading(val volume: Int, val maxVolume: Int, val muted: Boolean)

    private fun readVolume(): VolumeReading {
        val am = audioManager ?: return VolumeReading(0, HardwareStatus.DEFAULT_MAX_VOLUME, false)
        return try {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val vol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
            val muted = vol <= 0 || am.isStreamMute(AudioManager.STREAM_MUSIC)
            VolumeReading(vol, max, muted)
        } catch (_: RuntimeException) {
            VolumeReading(0, HardwareStatus.DEFAULT_MAX_VOLUME, false)
        }
    }

    private fun readBluetoothAudio(): Pair<Boolean, String> {
        val am = audioManager ?: return false to ""
        return try {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            var found = false
            var label = ""
            for (device in outputs) {
                if (HardwareStatus.isBluetoothAudioType(device.type)) {
                    found = true
                    val candidate = device.productName?.toString()?.trim().orEmpty()
                    if (candidate.isNotEmpty()) {
                        label = candidate
                        break
                    }
                }
            }
            found to label
        } catch (_: RuntimeException) {
            false to ""
        }
    }

    private data class ControllerReading(
        val count: Int,
        val battery: Int,
        val charging: Boolean,
        val name: String,
    )

    private fun readExternalControllers(): ControllerReading {
        val im = inputManager ?: return ControllerReading(0, HardwareStatus.UNKNOWN_BATTERY, false, "")
        return try {
            var count = 0
            var bestBattery = HardwareStatus.UNKNOWN_BATTERY
            var bestCharging = false
            var firstName = ""
            for (id in im.inputDeviceIds) {
                val device = im.getInputDevice(id) ?: continue
                if (
                    !HardwareStatus.isExternalController(
                        sources = device.sources,
                        external = device.isExternal,
                        virtual = device.isVirtual,
                        enabled = device.isEnabled,
                    )
                ) {
                    continue
                }
                count++
                if (firstName.isEmpty()) {
                    firstName = device.name?.trim().orEmpty()
                }
                val state = device.batteryState
                val pct = HardwareStatus.parseControllerBattery(state.isPresent, state.capacity)
                if (pct in 0..100 && (bestBattery == HardwareStatus.UNKNOWN_BATTERY || pct < bestBattery)) {
                    bestBattery = pct
                    bestCharging = state.status == BatteryState.STATUS_CHARGING
                }
            }
            ControllerReading(count, bestBattery, bestCharging, firstName)
        } catch (_: RuntimeException) {
            ControllerReading(0, HardwareStatus.UNKNOWN_BATTERY, false, "")
        }
    }

    fun setVolumeIndex(index: Int): Boolean {
        val am = audioManager ?: return false
        return try {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val clamped = index.coerceIn(0, max)
            if (clamped > 0 && am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
            am.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
            updateVolume()
            true
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    fun setVolumePercent(percent: Int): Boolean {
        val max = current.maxVolume.coerceAtLeast(1)
        return setVolumeIndex(HardwareStatus.volumeFromPercent(percent, max))
    }

    fun stepVolume(delta: Int): Boolean {
        if (delta == 0) return true
        val am = audioManager ?: return false
        return try {
            val direction =
                if (delta > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            repeat(abs(delta)) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
            }
            updateVolume()
            true
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    fun toggleMute(): Boolean {
        val am = audioManager ?: return false
        return try {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val currentlyMuted =
                am.getStreamVolume(AudioManager.STREAM_MUSIC) <= 0 ||
                    am.isStreamMute(AudioManager.STREAM_MUSIC)
            if (currentlyMuted) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                if (am.getStreamVolume(AudioManager.STREAM_MUSIC) <= 0) {
                    val restore =
                        if (lastNonZeroVolume in 1..max) lastNonZeroVolume
                        else maxOf(1, (max * 0.35f).roundToInt())
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, restore, 0)
                }
            } else {
                val vol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (vol > 0) lastNonZeroVolume = vol
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
            }
            updateVolume()
            true
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }
}
