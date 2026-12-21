package town.aly.kirakira

import android.media.AudioDeviceInfo
import android.os.BatteryManager
import android.view.InputDevice

object QuickControlsAndStatusTest {
    @JvmStatic
    fun main(args: Array<String>) {
        verifyBatteryParsing()
        verifyAudioAndControllerParsing()
        verifyVolumeMath()
        verifyStatusBarLayoutAndLabels()
        verifyQuickControlsCapabilitiesAndFormatting()
        verifyPrivilegedActions()
        println("Hardware status, status bar layout/labels, Quick Controls, and privileged actions passed")
    }

    private fun verifyBatteryParsing() {
        check(
            HardwareStatus.parseBatteryIntent(
                level = 50,
                scale = 100,
                status = BatteryManager.BATTERY_STATUS_CHARGING,
                plugged = BatteryManager.BATTERY_PLUGGED_USB,
            ) == (50 to true)
        )
        check(
            HardwareStatus.parseBatteryIntent(
                level = 100,
                scale = 100,
                status = BatteryManager.BATTERY_STATUS_FULL,
                plugged = BatteryManager.BATTERY_PLUGGED_AC,
            ) == (100 to true)
        )
        check(
            HardwareStatus.parseBatteryIntent(
                level = 80,
                scale = 100,
                status = BatteryManager.BATTERY_STATUS_NOT_CHARGING,
                plugged = BatteryManager.BATTERY_PLUGGED_USB,
            ) == (80 to false)
        )
        check(
            HardwareStatus.parseBatteryIntent(
                level = 42,
                scale = 100,
                status = BatteryManager.BATTERY_STATUS_DISCHARGING,
                plugged = 0,
            ) == (42 to false)
        )
        check(
            HardwareStatus.parseBatteryIntent(
                level = -1,
                scale = 0,
                status = BatteryManager.BATTERY_STATUS_UNKNOWN,
                plugged = 0,
                fallbackLevel = 73,
            ) == (73 to false)
        )
        check(
            HardwareStatus.parseBatteryIntent(
                level = -1,
                scale = -1,
                status = BatteryManager.BATTERY_STATUS_UNKNOWN,
                plugged = 0,
                fallbackLevel = Int.MIN_VALUE,
            ) == (HardwareStatus.UNKNOWN_BATTERY to false)
        )
        check(
            HardwareStatus.parseBatteryIntent(
                level = 0,
                scale = 100,
                status = BatteryManager.BATTERY_STATUS_DISCHARGING,
                plugged = 0,
                fallbackLevel = HardwareStatus.UNKNOWN_BATTERY,
            ) == (0 to false)
        )
        check(
            HardwareStatus.parseBatteryIntent(
                level = 250,
                scale = 100,
                status = BatteryManager.BATTERY_STATUS_CHARGING,
                plugged = 0,
            ) == (100 to true)
        )
    }

    private fun verifyAudioAndControllerParsing() {
        check(HardwareStatus.isBluetoothAudioType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        check(HardwareStatus.isBluetoothAudioType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        check(HardwareStatus.isBluetoothAudioType(AudioDeviceInfo.TYPE_BLE_HEADSET))
        check(HardwareStatus.isBluetoothAudioType(AudioDeviceInfo.TYPE_BLE_SPEAKER))
        check(HardwareStatus.isBluetoothAudioType(AudioDeviceInfo.TYPE_BLE_BROADCAST))
        check(HardwareStatus.isBluetoothAudioType(AudioDeviceInfo.TYPE_HEARING_AID))
        check(!HardwareStatus.isBluetoothAudioType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        check(!HardwareStatus.isBluetoothAudioType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        check(!HardwareStatus.isBluetoothAudioType(AudioDeviceInfo.TYPE_USB_HEADSET))

        check(
            HardwareStatus.isExternalController(
                sources = InputDevice.SOURCE_GAMEPAD,
                external = true,
                virtual = false,
                enabled = true,
            )
        )
        check(
            HardwareStatus.isExternalController(
                sources = InputDevice.SOURCE_JOYSTICK,
                external = true,
                virtual = false,
                enabled = true,
            )
        )
        // Built-in handheld controls must not show the external controller badge.
        check(
            !HardwareStatus.isExternalController(
                sources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK,
                external = false,
                virtual = false,
                enabled = true,
            )
        )
        check(
            !HardwareStatus.isExternalController(
                sources = InputDevice.SOURCE_GAMEPAD,
                external = true,
                virtual = true,
                enabled = true,
            )
        )
        check(
            !HardwareStatus.isExternalController(
                sources = InputDevice.SOURCE_GAMEPAD,
                external = true,
                virtual = false,
                enabled = false,
            )
        )
        check(
            !HardwareStatus.isExternalController(
                sources = InputDevice.SOURCE_KEYBOARD,
                external = true,
                virtual = false,
                enabled = true,
            )
        )

        check(HardwareStatus.parseControllerBattery(true, 0.85f) == 85)
        check(HardwareStatus.parseControllerBattery(true, 0f) == 0)
        check(HardwareStatus.parseControllerBattery(true, 1f) == 100)
        check(HardwareStatus.parseControllerBattery(false, 0.85f) == HardwareStatus.UNKNOWN_BATTERY)
        check(HardwareStatus.parseControllerBattery(true, Float.NaN) == HardwareStatus.UNKNOWN_BATTERY)
        check(HardwareStatus.parseControllerBattery(true, -0.1f) == HardwareStatus.UNKNOWN_BATTERY)
        check(HardwareStatus.parseControllerBattery(true, 1.2f) == HardwareStatus.UNKNOWN_BATTERY)
    }

    private fun verifyVolumeMath() {
        check(HardwareStatus.percentFromVolume(0, 15, false) == 0)
        check(HardwareStatus.percentFromVolume(15, 15, false) == 100)
        check(HardwareStatus.percentFromVolume(8, 15, true) == 0)
        check(HardwareStatus.percentFromVolume(5, 0, false) == 0)
        check(HardwareStatus.volumeFromPercent(0, 15) == 0)
        check(HardwareStatus.volumeFromPercent(1, 15) == 1)
        check(HardwareStatus.volumeFromPercent(100, 15) == 15)
        check(HardwareStatus.volumeFromPercent(50, 0) == 0)
        check(HardwareStatus.stepVolume(0, 15, -1) == 0)
        check(HardwareStatus.stepVolume(15, 15, 1) == 15)
        check(HardwareStatus.stepVolume(7, 15, 1) == 8)
    }

    private fun verifyStatusBarLayoutAndLabels() {
        check(StatusBar.hardwareWidth(true, false, false, false, 0f) == 0f)
        val mutedOnly = StatusBar.hardwareWidth(true, true, false, false, 0f)
        val mutedAndBt = StatusBar.hardwareWidth(true, true, true, false, 0f)
        val allWide = StatusBar.hardwareWidth(true, true, true, true, 64f)
        val allNarrow = StatusBar.hardwareWidth(false, true, true, true, 64f)
        check(mutedOnly > 0f && mutedAndBt > mutedOnly && allWide > mutedAndBt)
        // Narrow panels omit the controller battery percentage text to preserve clock readability.
        check(allNarrow < allWide && allNarrow > mutedAndBt)

        // Wide panel with all hardware badges must still leave centered Now Playing room.
        val wideBar =
            StatusBar.layout(
                width = 1920f,
                wide = true,
                shortcuts = true,
                networkWidth = 180f,
                dateWidth = 260f,
                timeWidth = 200f,
                extra = 320f,
                hardwareWidth = allWide,
            )
        val pill = checkNotNull(wideBar.nowPlaying(480f))
        check(pill.left > wideBar.leftEnd && pill.right < wideBar.right)
        val targets = wideBar.targets(pill)
        check(targets.map { it.action } == StatusAction.entries)
        check(targets.zipWithNext().all { (a, b) -> a.right <= b.left })
        check(targets.minBy { kotlin.math.abs(it.center - 960f) }.action == StatusAction.NOW_PLAYING)
        check(wideBar.targets(null).map { it.action } ==
            listOf(StatusAction.HOME, StatusAction.QUICK_CONTROLS, StatusAction.SETTINGS))
        check(wideBar.contentStart == wideBar.dateStart - allWide)
        check(wideBar.clockScale in 0.55f..1f)

        // Narrow swapped 4:3 panel with all badges keeps pills separated and scales inside bounds.
        val narrowBar =
            StatusBar.layout(
                width = 1280f,
                wide = false,
                shortcuts = true,
                networkWidth = 180f,
                dateWidth = 260f,
                timeWidth = 200f,
                extra = 200f,
                hardwareWidth = allNarrow,
            )
        check(narrowBar.leftEnd < 640f && narrowBar.right > 640f)
        check(narrowBar.clockScale in 0.50f..1f)

        val richHw =
            HardwareStatus(
                battery = 64,
                charging = true,
                volume = 0,
                maxVolume = 15,
                muted = true,
                bluetoothAudio = true,
                bluetoothDeviceName = "AirPods",
                externalControllers = 1,
                controllerBattery = 82,
                controllerCharging = false,
                controllerName = "Pro Controller",
            )
        val quickLabel = StatusBar.quickControlsLabel("Fri, Dec 18", "10:15", richHw)
        check(quickLabel.startsWith("Quick controls, Fri, Dec 18, 10:15, battery 64 percent, charging"))
        check("muted" in quickLabel)
        check("Bluetooth audio AirPods connected" in quickLabel)
        check("external controller connected, controller battery 82 percent" in quickLabel)

        val companionLabel = CompanionView.formatQuickControlsAccessibility("10:15", richHw)
        check(companionLabel.startsWith("Quick controls, 10:15, battery 64 percent, charging"))
        check("muted" in companionLabel)
        check("Bluetooth audio AirPods connected" in companionLabel)

        // Unknown battery omits percentage; valid 0% battery still formats explicitly.
        val unknownHw = HardwareStatus(battery = HardwareStatus.UNKNOWN_BATTERY, charging = false)
        check(!unknownHw.hasBattery)
        check(StatusBar.statusDetails("Fri, Dec 18", "10:15", unknownHw.battery, unknownHw) == "Fri, Dec 18, 10:15")
        check(CompanionView.formatStatus("10:15", unknownHw.battery) == "10:15")
        check(CompanionView.formatQuickControlsAccessibility("10:15", unknownHw) == "Quick controls, 10:15")
        check(QuickControls.batterySummary(unknownHw) == "")
        check(QuickControls.batterySummary(unknownHw.copy(charging = true)) == "Charging")

        val zeroHw = HardwareStatus(battery = 0, charging = false)
        check(zeroHw.hasBattery)
        check(
            StatusBar.statusDetails("Fri, Dec 18", "10:15", zeroHw.battery, zeroHw) ==
                "Fri, Dec 18, 10:15, battery 0 percent"
        )
        check(CompanionView.formatStatus("10:15", zeroHw.battery) == "10:15  ·  0%")
        check(QuickControls.batterySummary(zeroHw) == "Battery 0%")

        // CanvasAccess supports multiple extra actions without clobbering earlier ones.
        check(CanvasAccess.extraActionIndex(CanvasAccess.EXTRA_BASE, 2) == 0)
        check(CanvasAccess.extraActionIndex(CanvasAccess.EXTRA_BASE + 1, 2) == 1)
        check(CanvasAccess.extraActionIndex(CanvasAccess.EXTRA_BASE + 2, 2) == -1)
        check(CanvasAccess.extraActionIndex(CanvasAccess.EXTRA_BASE - 1, 2) == -1)

        // Volume HUD live-region announcements.
        check(VolumeHud.announcement(40, false) == "Media volume 40%")
        check(VolumeHud.announcement(0, true) == "Media volume muted")
    }

    private fun verifyQuickControlsCapabilitiesAndFormatting() {
        val singleHome =
            QuickControls.State(
                hardware = HardwareStatus(battery = 50, volume = 9, maxVolume = 15),
                network = NetworkStatus.connected(NetworkStatus.Transport.WIFI, true, false, 5180, -55),
                brightnessPercent = 70,
                canWriteBrightness = false,
                hasSecondDisplay = false,
                hasPhysicalSecondDisplay = false,
                singleScreen = false,
                enhancedAccess = false,
                inCompanion = false,
            )
        check(
            QuickControls.availableActions(singleHome) ==
                listOf(QuickControls.Action.WIFI, QuickControls.Action.BLUETOOTH)
        )
        check(QuickControls.brightnessScopeLabel(singleHome) == "Allow system")
        check(QuickControls.tileSpec(QuickControls.Action.WIFI, singleHome).subtitle == "5 GHz")

        val dualHomeEnhanced =
            singleHome.copy(
                canWriteBrightness = true,
                hasSecondDisplay = true,
                hasPhysicalSecondDisplay = true,
                linkedBrightness = true,
                swapped = true,
                enhancedAccess = true,
            )
        check(
            QuickControls.availableActions(dualHomeEnhanced) ==
                listOf(
                    QuickControls.Action.WIFI,
                    QuickControls.Action.BLUETOOTH,
                    QuickControls.Action.SWAP_SCREENS,
                    QuickControls.Action.DUAL_SCREEN,
                    QuickControls.Action.SCREENSHOT,
                    QuickControls.Action.SLEEP,
                )
        )
        check(QuickControls.brightnessScopeLabel(dualHomeEnhanced) == "Both screens")
        check(QuickControls.tileSpec(QuickControls.Action.SWAP_SCREENS, dualHomeEnhanced).subtitle == "Swapped")
        check(QuickControls.tileSpec(QuickControls.Action.DUAL_SCREEN, dualHomeEnhanced).subtitle == "On")

        // When second screen is disabled via singleScreen=true, keep DUAL_SCREEN so user can re-enable it.
        val disabledDual = dualHomeEnhanced.copy(hasSecondDisplay = false, singleScreen = true)
        check(QuickControls.Action.DUAL_SCREEN in QuickControls.availableActions(disabledDual))
        check(QuickControls.Action.SWAP_SCREENS !in QuickControls.availableActions(disabledDual))
        check(QuickControls.tileSpec(QuickControls.Action.DUAL_SCREEN, disabledDual).subtitle == "Off")

        val companionState =
            dualHomeEnhanced.copy(
                inCompanion = true,
                linkedBrightness = false,
                enhancedAccess = false,
            )
        check(
            QuickControls.availableActions(companionState) ==
                listOf(
                    QuickControls.Action.WIFI,
                    QuickControls.Action.BLUETOOTH,
                    QuickControls.Action.BLANK_LOWER,
                )
        )
        check(QuickControls.brightnessScopeLabel(companionState) == "Lower screen")
        check(
            QuickControls.availableActions(companionState.copy(enhancedAccess = true)) ==
                listOf(
                    QuickControls.Action.WIFI,
                    QuickControls.Action.BLUETOOTH,
                    QuickControls.Action.BLANK_LOWER,
                    QuickControls.Action.SCREENSHOT,
                    QuickControls.Action.SLEEP,
                )
        )

        check(QuickControls.stepBrightness(10, -5) == ScreenLevels.MIN_PERCENT)
        check(QuickControls.stepBrightness(98, 1) == 100)
        check(QuickControls.stepBrightness(50, 1) == 55)
        check(QuickControls.brightnessToSystemValue(ScreenLevels.MIN_PERCENT) in 1..10)
        check(QuickControls.brightnessToSystemValue(100) == 255)
        check(QuickControls.volumeReadout(HardwareStatus(volume = 0, maxVolume = 15, muted = true)) == "Muted")
        check(QuickControls.volumeReadout(HardwareStatus(volume = 15, maxVolume = 15, muted = false)) == "100%")
        check(QuickControls.batterySummary(HardwareStatus(battery = 92, charging = true)) == "Battery 92% · Charging")
        check(QuickControls.batterySummary(HardwareStatus(battery = 92, charging = false)) == "Battery 92%")

        // Wired external controller must not mark Bluetooth active or label Bluetooth with controller name.
        val wiredControllerHw =
            HardwareStatus(
                battery = 75,
                bluetoothAudio = false,
                externalControllers = 1,
                controllerName = "USB Gamepad",
            )
        check(wiredControllerHw.bluetoothSummary() == "Open settings")
        check(wiredControllerHw.controllerSummary() == "USB Gamepad")
        val btTileWired = QuickControls.tileSpec(QuickControls.Action.BLUETOOTH, singleHome.copy(hardware = wiredControllerHw))
        check(!btTileWired.active && btTileWired.subtitle == "Open settings")
        val btAudioHw = wiredControllerHw.copy(bluetoothAudio = true, bluetoothDeviceName = "Buds")
        val btTileAudio = QuickControls.tileSpec(QuickControls.Action.BLUETOOTH, singleHome.copy(hardware = btAudioHw))
        check(btTileAudio.active && btTileAudio.subtitle == "Buds")

        // 2D focus movement across slider rows (1 col) and action tile rows (2 cols, odd tail).
        val rows = intArrayOf(1, 1, 2, 1)
        check(QuickControls.moveFocus(0, 0, rows, 0, 1) == (1 to 0))
        check(QuickControls.moveFocus(1, 0, rows, 0, 1) == (2 to 0))
        check(QuickControls.moveFocus(2, 0, rows, 1, 0) == (2 to 1))
        check(QuickControls.moveFocus(2, 1, rows, 1, 0) == (2 to 0))
        check(QuickControls.moveFocus(2, 1, rows, 0, 1) == (3 to 0))
        check(QuickControls.moveFocus(3, 0, rows, 0, 1) == (0 to 0))
        check(QuickControls.moveFocus(0, 0, rows, 0, -1) == (3 to 0))
    }

    private fun verifyPrivilegedActions() {
        check(ShizukuBridge.screenshotCommand().contentEquals(arrayOf("input", "keyevent", "120")))
        check(ShizukuBridge.sleepCommand().contentEquals(arrayOf("input", "keyevent", "223")))

        val recorded = mutableListOf<List<String>>()
        val readyBackend =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = true

                override fun runCommand(cmd: Array<String>, timeoutMs: Long): ShizukuBridge.CommandResult {
                    recorded.add(cmd.toList())
                    return ShizukuBridge.CommandResult(0)
                }
            }
        check(ShizukuBridge.takeScreenshot(readyBackend))
        check(ShizukuBridge.sleepDevice(readyBackend))
        check(recorded == listOf(listOf("input", "keyevent", "120"), listOf("input", "keyevent", "223")))

        val unreadyBackend =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = false

                override fun runCommand(cmd: Array<String>, timeoutMs: Long): ShizukuBridge.CommandResult {
                    error("Must not invoke command when backend is not ready")
                }
            }
        check(!ShizukuBridge.takeScreenshot(unreadyBackend))
        check(!ShizukuBridge.sleepDevice(unreadyBackend))

        val failingBackend =
            object : ShizukuBridge.Backend {
                override fun isReady(): Boolean = true

                override fun runCommand(cmd: Array<String>, timeoutMs: Long): ShizukuBridge.CommandResult =
                    ShizukuBridge.CommandResult(1, stderr = "denied")
            }
        check(!ShizukuBridge.takeScreenshot(failingBackend))
        check(!ShizukuBridge.sleepDevice(failingBackend))
    }
}
