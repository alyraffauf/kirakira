package town.aly.kirakira.check

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.*

/** A separate client of the installed launcher. No debug hooks or coordinates. */
class Reader : Instrumentation() {
    private lateinit var ui: UiAutomation
    private var screen = "home"
    private val nodes = mutableListOf<AccessibilityNodeInfo>()

    override fun onCreate(args: Bundle) {
        screen = args.getString("screen", "home")
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            val service = ui.serviceInfo
            service.flags =
                (service.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS) and
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS.inv()
            ui.serviceInfo = service
            when (screen) {
                "companion" -> checkCompanion()
                "details" -> checkDetails()
                "item-menu" -> checkItemMenu()
                "options" -> checkOptions()
                "sessions" -> checkSessions()
                "settings" -> checkSettingsActions()
                "swap" -> checkSwapScreens()
                "status" -> checkStatusControls()
                "empty-tray" -> checkEmptyTray()
                else -> checkHome()
            }
            result.putString("stream", "\nKiraKira accessibility passed\n")
            finish(Activity.RESULT_OK, result)
        } catch (error: Throwable) {
            result.putString("stream", "\n" + error.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private val AccessibilityNodeInfo.label: String
        get() = (contentDescription ?: text)?.toString().orEmpty()

    private fun collect(node: AccessibilityNodeInfo?, rootBounds: Rect) {
        if (node == null || node.packageName?.toString() != "town.aly.kirakira") return
        if (node.isVisibleToUser) {
            if (node.isScreenReaderFocusable) {
                val bounds = Rect().also(node::getBoundsInScreen)
                check(!bounds.isEmpty && rootBounds.contains(bounds)) {
                    "Invalid control bounds $bounds in $rootBounds on display ${node.window?.displayId}"
                }
                check(node.label.isNotBlank()) { "Missing control label" }
            }
            nodes.add(node)
        }
        repeat(node.childCount) { collect(node.getChild(it), rootBounds) }
    }

    private fun await(
        name: String,
        condition: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 4000
        do {
            nodes.clear()
            val displays = ui.windowsOnAllDisplays
            repeat(displays.size()) { index ->
                // Include the secondary Presentation and companion dialogs.
                for (window in displays.valueAt(index)) {
                    // On the Thor the accessibility region can omit a pixel at either edge.
                    // Compare the controls with the actual view hierarchy in screen coordinates.
                    val root = window.root ?: continue
                    // A new presentation can publish its children before the first window layout.
                    val bounds = Rect().also(root::getBoundsInScreen)
                    if (!bounds.isEmpty) collect(root, bounds)
                }
            }
            nodes.firstOrNull(condition)?.let {
                return it
            }
            SystemClock.sleep(75)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Missing $name among ${nodes.size} visible KiraKira nodes")
    }

    private fun find(name: String) = await(name) { it.label == name }

    private fun AccessibilityNodeInfo.act(action: Int = ACTION_CLICK) {
        check(performAction(action)) { "Rejected action $action" }
    }

    private fun checkHome() {
        val grid = find("Settings").window.displayId
        val art = await("Home network status") { it.label.startsWith("Home, ") }.window.displayId
        check(grid != art) { "Expected separate grid and artwork displays" }
        find("Apps").act()
        find("Library")
        val app =
            await("app tile") {
                it.isLongClickable &&
                    !it.isSelected &&
                    ", app" in it.label &&
                    !it.label.startsWith("Tray, ")
            }
        val tile = Rect().also(app::getBoundsInScreen)
        check(tile.width() > 0 && kotlin.math.abs(tile.width() - tile.height()) <= 1) {
            "Distorted app tile on display $grid $tile"
        }
        app.act(ACTION_ACCESSIBILITY_FOCUS)
        await("accessibility focus") { it == app && it.isAccessibilityFocused }
        app.act(app.actionList.first { it.label == "Preview" }.id)
        await("selected tile") { it == app && it.isSelected }
        await("matching artwork") {
            it.window?.displayId == art && it.label == "App info for ${app.label}"
        }
        checkPaging(app)
        find("Library").act()
        checkMenu()
        find("Settings").act()
        val appearance = find("Appearance")
        check(appearance.window.displayId == grid)
        check(nodes.none { it.label == "Apps" }) { "Library controls exposed behind Settings" }
        await("upper display preview") {
            it.window?.displayId == art && it.label.startsWith("Appearance, ")
        }
        appearance.act()
        await("native settings list") { it.className == "android.widget.ListView" }
        await("selected mode") { it.className == "android.widget.RadioButton" && it.isChecked }
        val light = await("light theme") { it.label.startsWith("Light theme, ") }
        check(light.window.displayId == grid)
        light.act()
        find("Back to Appearance").act()
        find("Back to Settings").act()
        find("Companion").act()
        val toggle = find("Dim when idle")
        check(toggle.className == "android.widget.Switch" && toggle.isCheckable)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        await("controller on dim switch") { it.label == toggle.label && it.isSelected }
        find("Back to Settings").act()
        find("Back to Home").act()
        find("Settings")
    }

    /** Start on the first grid row with default displays, an empty tray and no sessions. */
    private fun checkStatusControls() {
        val grid = find("Settings").window.displayId
        val art = find("Open settings").window.displayId
        val tile = await("selected tile") { it.window?.displayId == grid && it.isSelected }.label
        fun status(display: Int) = await("status focus") {
            it.window?.displayId == display && it.isSelected
        }
        fun selected(name: String) = await(name) { it.label == name && it.isSelected }
        fun openQuickControls() {
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("volume control") { it.label.startsWith("Volume, ") }
            key(KeyEvent.KEYCODE_BACK)
        }

        // UiAutomation injects joystick motion on display 0 even when only the other display has focus.
        if (ui.windowsOnAllDisplays[0]?.any { it.isFocused } == true) {
            stick(0f, -1f, 650)
        } else {
            key(KeyEvent.KEYCODE_DPAD_UP)
        }
        val tool = await("toolbar focus") { it.window?.displayId == grid && it.isSelected && it.label != tile }.label
        key(KeyEvent.KEYCODE_DPAD_UP)
        var current = status(art)
        repeat(3) {
            if (!current.label.startsWith("Quick controls,")) {
                key(KeyEvent.KEYCODE_DPAD_RIGHT)
                current = status(art)
            }
        }
        check(current.label.startsWith("Quick controls,"))
        openQuickControls()
        check(status(art).label.startsWith("Quick controls,"))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        selected("Open settings")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        find("Appearance")
        key(KeyEvent.KEYCODE_BACK)
        selected("Open settings")
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        check(status(art).label.startsWith("Home,"))
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        selected(tool)
        key(KeyEvent.KEYCODE_DPAD_UP)
        status(art)
        key(KeyEvent.KEYCODE_BACK)
        selected(tile)

        key(KeyEvent.KEYCODE_BUTTON_START)
        val quick = selected("Quick controls")
        val bounds = Rect().also(quick::getBoundsInScreen)
        val settings = Rect().also(find("Settings")::getBoundsInScreen)
        check(bounds.bottom < settings.top)
        openQuickControls()
        selected("Quick controls")
        key(KeyEvent.KEYCODE_BACK)
        selected(tile)

        key(KeyEvent.KEYCODE_BUTTON_SELECT)
        await("swapped status") { it.label == "Open settings" && it.window?.displayId == grid }
        repeat(5) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        status(grid)
        key(KeyEvent.KEYCODE_DPAD_UP)
        selected("Shortcut options")
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        status(grid)
        key(KeyEvent.KEYCODE_BACK)
        selected(tile)
        key(KeyEvent.KEYCODE_BUTTON_SELECT)
        await("restored displays") { it.label == "Open settings" && it.window?.displayId == art }
    }

    private fun checkSwapScreens() {
        val settings = find("Settings")
        val original = settings.window.displayId
        settings.act()
        find("System").act()
        val swap = await("swap hint") { it.label == "A, Swap screens" || it.label == "B, Swap screens" }
        swap.act()
        await("swap hint on the other screen") {
            it.label == swap.label && it.window?.displayId != original
        }
        find("Back to Settings").act()
        find("Back to Home").act()
        check(find("Settings").window.displayId != original) { "Grid did not follow the swap" }
    }

    private fun checkSettingsActions() {
        fun hint(action: String) = await(action) { it.label == "A, $action" || it.label == "B, $action" }

        find("Settings").act()
        val system = find("System")
        val dual = nodes.any { it.label == "Companion" }
        system.act()
        hint(if (dual) "Swap screens" else "Toggle Swap A / B buttons")
        repeat(if (dual) 7 else 5) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        hint("Check for updates")
        find("Back to Settings").act()

        fun wallpapers(): AccessibilityNodeInfo {
            find("Appearance").act()
            await("theme picker") { it.label.endsWith(", Open Light theme") || it.label.endsWith(", Open Dark theme") }
            repeat(if (dual) 11 else 9) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            if (dual) {
                find("Lower screen wallpaper, Custom")
                find("Upper screen wallpaper, Custom")
            } else {
                find("Home wallpaper, Custom")
            }
            return hint("Reset wallpapers")
        }

        wallpapers().act()
        find("Reset wallpapers?")
        await("Cancel focused") { it.label == "Cancel" && it.isFocused }.act()
        hint("Reset wallpapers")
        // Reopen the page so both rows read the saved wallpapers again.
        find("Back to Settings").act()
        wallpapers()
        find("Back to Settings").act()
        find("Back to Home").act()
    }

    private fun checkMenu() {
        val toolbar = find("Settings")
        toolbar.act(toolbar.actionList.first { it.label == "Menu" }.id)
        find("New folder")
        val settings = find("Settings")
        val dock = Rect().also(settings::getBoundsInScreen)
        for (node in nodes) {
            if (node == settings || !node.isClickable || node.windowId != settings.windowId) continue
            val bounds = Rect().also(node::getBoundsInScreen)
            check(!Rect.intersects(bounds, dock)) { "Settings overlaps ${node.label}" }
        }
        find("Back to Home").act()
        find("Apps")
    }

    private fun checkEmptyTray() {
        find("Apps").act()
        find("Library")
        find("Shortcut options")
        val app = await("app tile") { it.isLongClickable && ", app" in it.label }
        // Even the tallest docked grid has only five rows.
        repeat(5) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        await("empty tray focus") { it.label == "Shortcut options" && it.isSelected }
        app.act(ACTION_SELECT)
        await("tile focus after leaving empty tray") { it == app && it.isSelected }
        find("Library").act()
        find("Settings")
    }

    private fun checkPaging(old: AccessibilityNodeInfo? = null) {
        val next = await("multiple pages of apps") { it.label.startsWith("Next page,") }
        val previous = next.label
        next.act()
        val turned = await("new page") { it.label.startsWith("Next page,") && it.label != previous }
        if (old != null)
            check(!old.performAction(ACTION_SELECT)) { "Stale app survived a page turn" }
        val pager = turned.parent
        check(pager.isScrollable) { "Missing app page scroll action" }
        pager.act(ACTION_SCROLL_BACKWARD)
        find(previous)
    }

    private fun key(code: Int) {
        val down = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0)
            event.source = InputDevice.SOURCE_GAMEPAD
            check(ui.injectInputEvent(event, true)) { "Could not send key $code" }
        }
    }

    private fun stick(x: Float, y: Float = 0f, holdMs: Long = 0) {
        for (held in listOf(true, false)) {
            if (!held && holdMs > 0) SystemClock.sleep(holdMs)
            val now = SystemClock.uptimeMillis()
            val event =
                MotionEvent.obtain(
                    now, now, MotionEvent.ACTION_MOVE, if (held) x else 0f, if (held) y else 0f, 0
                )
            event.source = InputDevice.SOURCE_JOYSTICK
            check(ui.injectInputEvent(event, true)) { "Could not send stick movement" }
            event.recycle()
        }
    }

    private fun checkItemMenu() {
        val item = await("selected tile") { it.isSelected && it.isLongClickable }.label
        key(KeyEvent.KEYCODE_BUTTON_Y)
        val list = await("item options") {
            it.className == "android.widget.ListView" && it.childCount >= 2
        }
        val first = list.getChild(0).label
        val second = list.getChild(1).label
        fun selected(label: String) = await("selected option $label") {
            it.isSelected && it.label == label
        }

        selected(first)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        selected(second)
        key(KeyEvent.KEYCODE_DPAD_UP)
        selected(first)

        // Forwarded stick steps must restore the list selection after touch input.
        setInTouchMode(true)
        stick(0f, -1f)
        selected(first)
        stick(0f, 1f)
        selected(second)
        key(KeyEvent.KEYCODE_BACK)
        await("original tile") { it.isSelected && it.label == item }
    }

    private fun checkOptions() {
        fun AccessibilityNodeInfo.bounds() = Rect().also(::getBoundsInScreen)
        val game = await("selected game") {
            it.isSelected && it.actionList.any { action -> action.label == "Game details" }
        }.label
        key(KeyEvent.KEYCODE_BUTTON_Y)
        val list = await("scrollable game options") {
            it.className == "android.widget.ListView" && it.isScrollable && it.childCount >= 4
        }
        val viewport = list.bounds()
        val rows = List(list.childCount) { list.getChild(it) }
        val height = rows.first().bounds().height()
        val edge = rows.last()
        check(edge.bounds().height() < height || edge.bounds().bottom > viewport.bottom) {
            "Use a game with a partially visible last row"
        }
        // The dialog scales in. Compare bounds from the same frame as the selected row.
        fun selected(row: AccessibilityNodeInfo) = await("selected option ${row.label}") {
            if (!it.isSelected || it.label != row.label) return@await false
            val parent = it.parent ?: return@await false
            val fullHeight = parent.getChild(1)?.bounds()?.height() ?: return@await false
            parent.bounds().contains(it.bounds()) && it.bounds().height() >= fullHeight - 1
        }

        selected(rows.first())
        key(KeyEvent.KEYCODE_DPAD_UP)
        selected(rows.first())
        repeat(rows.size - 2) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        val before = rows[rows.lastIndex - 1]
        val focused = selected(before)
        // ListView may scroll just enough to show two pixels of the next row.
        val preview = viewport.bottom - before.bounds().bottom
        val after = focused.parent.bounds().bottom - focused.bounds().bottom
        check(after in preview..maxOf(preview, 2)) {
            "Scrolled while the option still fit: ${before.bounds()} to ${focused.bounds()}"
        }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        selected(edge)
        key(KeyEvent.KEYCODE_DPAD_UP)
        key(KeyEvent.KEYCODE_DPAD_UP)
        selected(rows[rows.lastIndex - 2])
        stick(0f, 1f, holdMs = 430)
        selected(edge)
        key(KeyEvent.KEYCODE_BACK)
        await("original game") { it.isSelected && it.label == game }
    }

    private fun checkDetails() {
        fun focused(label: String) = await("controller focus on $label") {
            it.label == label && it.isFocused
        }
        fun game() = await("selected game") {
            it.isSelected && it.actionList.any { action -> action.label == "Game details" }
        }
        val selected = game().label
        key(KeyEvent.KEYCODE_BUTTON_X)
        val primary = await("focused game action") {
            it.isFocused && it.label in listOf("Play", "Resume")
        }.label
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        focused(primary)
        key(KeyEvent.KEYCODE_DPAD_UP)
        stick(1f)
        val screenshots =
            nodes.firstOrNull { it.isClickable && it.label.startsWith("Screenshots,") }
        if (screenshots != null) {
            focused(screenshots.label)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            find("Close screenshot viewer")
            val total =
                Regex("""Screenshots, (\d+) available""")
                    .find(screenshots.label)
                    ?.groupValues
                    ?.get(1)
                    ?.toIntOrNull() ?: 1
            find("Screenshot 1 of $total")
            val shot = await("gallery image") { it.label.startsWith("Screenshot 1 of $total for ") }
            val image = Rect().also(shot::getBoundsInScreen)
            val dialog = Rect().also(shot.window::getBoundsInScreen)
            check(image.height() > dialog.height() / 2) { "Swipe area $image too small for $dialog" }
            if (total > 1) {
                key(KeyEvent.KEYCODE_DPAD_RIGHT)
                find("Screenshot 2 of $total")
                key(KeyEvent.KEYCODE_DPAD_LEFT)
                find("Screenshot 1 of $total")
            }
            key(KeyEvent.KEYCODE_BACK)
            focused(screenshots.label)
            stick(1f)
        }
        if (nodes.any { it.label == "Options" && it.isClickable }) {
            focused("Options")
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("game options") { it.isFocused && it.label != "Options" }
            key(KeyEvent.KEYCODE_BACK)
            focused("Options")
            stick(1f)
        }
        focused("Back")
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        focused("Back")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        check(game().label == selected) { "Back changed the selected game" }
    }

    private fun checkSessions() {
        key(KeyEvent.KEYCODE_BUTTON_START)
        await("Now playing menu tile") { it.label.startsWith("Now playing") && it.isSelected }
        val playing = Rect().also(find("Now playing")::getBoundsInScreen)
        val quick = Rect().also(find("Quick controls")::getBoundsInScreen)
        check(playing.right < quick.left && playing.centerY() == quick.centerY())
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        await("Quick controls next to Now playing") { it.label == "Quick controls" && it.isSelected }
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        await("Now playing reselected") { it.label == "Now playing" && it.isSelected }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        find("Session options")
        val count = nodes.count { it.isClickable && it.label.startsWith("Close ") }
        check(count > 0) { "Expected a close target for the active session" }
        if (count > 1) key(KeyEvent.KEYCODE_DPAD_DOWN)
        key(KeyEvent.KEYCODE_BUTTON_Y)
        val first = await("Resume or return to app") { it.label in listOf("Resume", "Return to app") }.label
        find("Game management")
        key(KeyEvent.KEYCODE_BACK)
        find("Session options")
        key(KeyEvent.KEYCODE_BUTTON_Y)
        find(first)
        key(KeyEvent.KEYCODE_BACK)
        find("Session options")
        key(KeyEvent.KEYCODE_BACK)
        await("Now playing focus restored") { it.label == "Now playing" && it.isSelected }
        key(KeyEvent.KEYCODE_BACK)
        find("Apps")
        // Single-screen layouts and compact status bars may omit the live pill.
        val pill = nodes.firstOrNull { it.label.startsWith("Now playing, ") } ?: return
        if (pill.window.displayId != 0) return
        // D-pad events follow the focused display even after Android moves focus to a Presentation.
        repeat(6) { key(KeyEvent.KEYCODE_DPAD_UP) }
        repeat(4) {
            val current = await("selected status control") { it.isSelected && it.window?.displayId == 0 }
            if (current.label != pill.label) key(KeyEvent.KEYCODE_DPAD_RIGHT)
        }
        await("focused live session") { it.isSelected && it.label == pill.label }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        find("Session options")
        key(KeyEvent.KEYCODE_BACK)
        await("live session focus restored") { it.isSelected && it.label == pill.label }
        key(KeyEvent.KEYCODE_BACK)
    }

    private fun checkCompanion() {
        find("Blank lower screen")
        find("Apps").act()
        find("Close apps")
        checkPaging()
        await("drawer app") { it.isLongClickable && !it.label.startsWith("Tray, ") }
            .act(ACTION_LONG_CLICK)
        val cancel = find("Cancel")
        check(nodes.none { it.label == "Close apps" }) { "Drawer behind dialog" }
        cancel.act()
        find("Close apps").act()
        find("Brightness").act()
        val level = await("native brightness slider") {
            it.className == "android.widget.SeekBar" && it.rangeInfo != null
        }
        check(nodes.count { it.rangeInfo != null } == 1) { "Duplicate brightness slider" }
        check(AccessibilityAction.ACTION_SET_PROGRESS in level.actionList) {
            "Missing slider action"
        }
        find("Blank lower screen").act()
        val wake = find("Wake lower screen")
        check(nodes.count { it.isClickable } == 1) { "Controls behind blank screen" }
        wake.act()
        find("Apps")
    }
}
