package town.aly.kirakira

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt
import town.aly.kirakira.PanelStyle.surface

/** Pure state, capability logic, and settings launch helpers for the Quick Controls overlay. */
internal object QuickControls {
    const val BRIGHTNESS_STEP = 5

    enum class Action {
        WIFI,
        BLUETOOTH,
        SWAP_SCREENS,
        DUAL_SCREEN,
        BLANK_LOWER,
        SCREENSHOT,
        SLEEP,
    }

    data class State(
        val hardware: HardwareStatus = HardwareStatus(),
        val network: NetworkStatus = NetworkStatus.Offline,
        val brightnessPercent: Int = 50,
        val linkedBrightness: Boolean = true,
        val canWriteBrightness: Boolean = false,
        val hasSecondDisplay: Boolean = false,
        val hasPhysicalSecondDisplay: Boolean = false,
        val singleScreen: Boolean = false,
        val swapped: Boolean = false,
        val enhancedAccess: Boolean = false,
        val inCompanion: Boolean = false,
    )

    data class TileSpec(
        val action: Action,
        val title: String,
        val subtitle: String,
        val active: Boolean = false,
    )

    internal fun availableActions(state: State): List<Action> = buildList {
        add(Action.WIFI)
        add(Action.BLUETOOTH)
        if (!state.inCompanion && state.hasSecondDisplay) {
            add(Action.SWAP_SCREENS)
        }
        if (!state.inCompanion && state.hasPhysicalSecondDisplay) {
            add(Action.DUAL_SCREEN)
        }
        if (state.inCompanion) {
            add(Action.BLANK_LOWER)
        }
        if (state.enhancedAccess) {
            add(Action.SCREENSHOT)
            add(Action.SLEEP)
        }
    }

    internal fun tileSpec(action: Action, state: State): TileSpec =
        when (action) {
            Action.WIFI ->
                TileSpec(
                    action = action,
                    title = "Wi-Fi",
                    subtitle = state.network.label,
                    active = state.network.access == NetworkStatus.Access.ONLINE,
                )
            Action.BLUETOOTH ->
                TileSpec(
                    action = action,
                    title = "Bluetooth",
                    subtitle = state.hardware.bluetoothSummary(),
                    active = state.hardware.bluetoothAudio,
                )
            Action.SWAP_SCREENS ->
                TileSpec(
                    action = action,
                    title = "Swap screens",
                    subtitle = if (state.swapped) "Swapped" else "Default",
                    active = state.swapped,
                )
            Action.DUAL_SCREEN ->
                TileSpec(
                    action = action,
                    title = "Second screen",
                    subtitle = if (state.singleScreen) "Off" else "On",
                    active = !state.singleScreen,
                )
            Action.BLANK_LOWER ->
                TileSpec(
                    action = action,
                    title = "Blank screen",
                    subtitle = "Tap to wake",
                    active = false,
                )
            Action.SCREENSHOT ->
                TileSpec(
                    action = action,
                    title = "Screenshot",
                    subtitle = "Capture screen",
                    active = false,
                )
            Action.SLEEP ->
                TileSpec(
                    action = action,
                    title = "Sleep",
                    subtitle = "Turn screen off",
                    active = false,
                )
        }

    internal fun volumeReadout(hardware: HardwareStatus): String =
        if (hardware.muted) "Muted" else "${hardware.volumePercent}%"

    internal fun brightnessReadout(percent: Int): String =
        "${percent.coerceIn(ScreenLevels.MIN_PERCENT, 100)}%"

    internal fun brightnessScopeLabel(state: State): String =
        when {
            state.inCompanion && state.linkedBrightness -> "Both screens"
            state.inCompanion -> "Lower screen"
            state.hasSecondDisplay && state.linkedBrightness -> "Both screens"
            state.canWriteBrightness -> "System"
            else -> "Allow system"
        }

    internal fun stepBrightness(currentPercent: Int, deltaSteps: Int): Int =
        (currentPercent + deltaSteps * BRIGHTNESS_STEP).coerceIn(ScreenLevels.MIN_PERCENT, 100)

    internal fun brightnessToSystemValue(percent: Int): Int {
        val clamped = percent.coerceIn(ScreenLevels.MIN_PERCENT, 100)
        return (1 + ((clamped / 100f) * 254f).roundToInt()).coerceIn(1, 255)
    }

    internal fun readPrimaryBrightnessPercent(resolver: ContentResolver): Int {
        val raw =
            try {
                Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            } catch (_: RuntimeException) {
                128
            }
        return (ScreenLevels.primaryLevel(raw) * 100f)
            .roundToInt()
            .coerceIn(ScreenLevels.MIN_PERCENT, 100)
    }

    internal fun writePrimaryBrightnessPercent(context: Context, percent: Int): Boolean {
        if (!Settings.System.canWrite(context)) return false
        return try {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                brightnessToSystemValue(percent),
            )
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    @Suppress("DEPRECATION")
    internal fun openWifiPanel(context: Context, onError: (String) -> Unit) {
        val intents =
            listOf(
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY),
                Intent(Settings.ACTION_WIFI_SETTINGS),
                Intent(Settings.ACTION_SETTINGS),
            )
        launchFirst(context, intents, "Could not open Wi-Fi settings.", onError)
    }

    internal fun openBluetoothSettings(context: Context, onError: (String) -> Unit) {
        val intents =
            listOf(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                Intent(Settings.ACTION_SETTINGS),
            )
        launchFirst(context, intents, "Could not open Bluetooth settings.", onError)
    }

    private fun launchFirst(
        context: Context,
        intents: List<Intent>,
        errorMessage: String,
        onError: (String) -> Unit,
    ) {
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                // Try the next fallback screen.
            } catch (_: SecurityException) {
                // Try the next fallback screen.
            }
        }
        onError(errorMessage)
    }

    internal fun batterySummary(hardware: HardwareStatus): String =
        when {
            hardware.hasBattery && hardware.charging -> "Battery ${hardware.battery}% · Charging"
            hardware.hasBattery -> "Battery ${hardware.battery}%"
            hardware.charging -> "Charging"
            else -> ""
        }

    /** Deterministic 2D focus step across slider rows (size 1) and action tile rows (size 1..2). */
    internal fun moveFocus(
        row: Int,
        col: Int,
        rowSizes: IntArray,
        dx: Int,
        dy: Int,
    ): Pair<Int, Int> {
        if (rowSizes.isEmpty()) return 0 to 0
        val safeRow = row.coerceIn(0, rowSizes.lastIndex)
        val curSize = rowSizes[safeRow].coerceAtLeast(1)
        val safeCol = col.coerceIn(0, curSize - 1)
        if (dy != 0) {
            val nextRow = Math.floorMod(safeRow + dy, rowSizes.size)
            val nextSize = rowSizes[nextRow].coerceAtLeast(1)
            return nextRow to safeCol.coerceIn(0, nextSize - 1)
        }
        if (dx != 0 && curSize > 1) {
            return safeRow to Math.floorMod(safeCol + dx, curSize)
        }
        return safeRow to safeCol
    }
}

/**
 * Shared Quick Controls view rendered inside both the Home controller-navigable dialog and the
 * non-focusable in-game Companion overlay.
 */
internal class QuickControlsSheet(
    private val ctx: Context,
    private val hostContext: Context,
    private val colors: Palette,
    private val type: Studio,
    private val scale: Float,
    private val focusableForController: Boolean,
    private val buttons: ControllerButtons,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onVolumePercent(percent: Int)
        fun onVolumeStep(delta: Int)
        fun onToggleMute()
        fun onBrightnessPercent(percent: Int, finished: Boolean)
        fun onBrightnessStep(deltaSteps: Int)
        fun onToggleBrightnessLink()
        fun onAction(action: QuickControls.Action)
    }

    private var lastMuted: Boolean? = null
    private var lastLinkHighlighted: Boolean? = null
    private var lastWifiOffline: Boolean? = null
    private val lastTileSpecs = HashMap<QuickControls.Action, QuickControls.TileSpec>()

    private val scrollView = ScrollView(ctx)
    private lateinit var batteryChip: TextView
    private lateinit var deviceStatusRow: TextView
    private lateinit var volumeCard: LinearLayout
    private lateinit var volumeValue: TextView
    private lateinit var volumeBar: SeekBar
    private lateinit var muteButton: Button
    private lateinit var brightnessCard: LinearLayout
    private lateinit var brightnessValue: TextView
    private lateinit var brightnessBar: SeekBar
    private lateinit var linkButton: Button
    private lateinit var actionGridHost: LinearLayout
    private val tileViews = LinkedHashMap<QuickControls.Action, TileHolder>()
    private val focusRows = ArrayList<List<View>>()
    private val tileActionsByView = HashMap<View, QuickControls.Action>()
    private var currentActions: List<QuickControls.Action> = emptyList()
    private var focusRow = 0
    private var focusCol = 0
    private var draggingVolume = false
    private var draggingBrightness = false
    private var currentState = QuickControls.State()

    val root: View get() = scrollView
    val initialFocusView: View get() = volumeCard

    fun focusInitial() {
        focusRow = 0
        focusCol = 0
        volumeCard.requestFocusFromTouch()
    }

    /**
     * Handle forwarded controller D-pad and confirm keys explicitly so cross-display
     * Presentation dialogs navigate smoothly without relying on ViewRootImpl focus search.
     */
    fun handleControllerKey(code: Int, event: KeyEvent): Boolean {
        if (!focusableForController || focusRows.isEmpty()) return false
        val isDirectional =
            code == KeyEvent.KEYCODE_DPAD_UP ||
                code == KeyEvent.KEYCODE_DPAD_DOWN ||
                code == KeyEvent.KEYCODE_DPAD_LEFT ||
                code == KeyEvent.KEYCODE_DPAD_RIGHT
        val isConfirmKey = buttons.isConfirm(code)
        if (!isDirectional && !isConfirmKey) return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val current = currentFocusedView()
        if (current === volumeCard) {
            when {
                code == KeyEvent.KEYCODE_DPAD_LEFT -> {
                    callbacks.onVolumeStep(-1)
                    return true
                }
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    callbacks.onVolumeStep(1)
                    return true
                }
                isConfirmKey -> {
                    callbacks.onToggleMute()
                    return true
                }
            }
        } else if (current === brightnessCard) {
            when {
                code == KeyEvent.KEYCODE_DPAD_LEFT -> {
                    callbacks.onBrightnessStep(-1)
                    return true
                }
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    callbacks.onBrightnessStep(1)
                    return true
                }
                isConfirmKey -> {
                    callbacks.onToggleBrightnessLink()
                    return true
                }
            }
        } else if (isConfirmKey) {
            tileActionsByView[current]?.let { callbacks.onAction(it) }
            return true
        }
        val dx =
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -1
                KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                else -> 0
            }
        val dy =
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> -1
                KeyEvent.KEYCODE_DPAD_DOWN -> 1
                else -> 0
            }
        val sizes = IntArray(focusRows.size) { focusRows[it].size }
        val (nextRow, nextCol) = QuickControls.moveFocus(focusRow, focusCol, sizes, dx, dy)
        focusRow = nextRow
        focusCol = nextCol
        val target = focusRows[nextRow][nextCol]
        target.requestFocusFromTouch()
        target.requestRectangleOnScreen(
            android.graphics.Rect(0, 0, target.width, target.height),
            false,
        )
        return true
    }

    private fun currentFocusedView(): View? {
        for (r in focusRows.indices) {
            val row = focusRows[r]
            for (c in row.indices) {
                if (row[c].isFocused) {
                    focusRow = r
                    focusCol = c
                    return row[c]
                }
            }
        }
        return focusRows.getOrNull(focusRow)?.getOrNull(focusCol)
    }

    private data class TileHolder(
        val container: LinearLayout,
        val icon: View,
        val title: TextView,
        val subtitle: TextView,
    )

    private fun px(base: Int): Int = (base * scale).roundToInt().coerceAtLeast(1)

    fun build(initial: QuickControls.State): View {
        currentState = initial
        val body =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(26), px(16), px(26), px(14))
                isFocusable = false
                isFocusableInTouchMode = false
            }

        if (!initial.inCompanion) {
            body.addView(buildHeader(initial), LinearLayout.LayoutParams(-1, -2))
        } else {
            body.addView(buildCompactStatusBar(initial), LinearLayout.LayoutParams(-1, -2))
        }

        deviceStatusRow =
            makeText("", 27, colors.muted, type.bold).apply {
                setPadding(px(8), px(2), px(8), px(6))
                visibility = View.GONE
            }
        body.addView(deviceStatusRow, LinearLayout.LayoutParams(-1, -2))

        volumeCard = buildVolumeCard(initial)
        body.addView(
            volumeCard,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) },
        )

        brightnessCard = buildBrightnessCard(initial)
        body.addView(
            brightnessCard,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) },
        )

        actionGridHost =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = false
            }
        rebuildActionGrid(QuickControls.availableActions(initial), initial)
        body.addView(
            actionGridHost,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12) },
        )

        scrollView.apply {
            isVerticalScrollBarEnabled = true
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(px(40))
            isFocusable = false
            isFocusableInTouchMode = false
            setDefaultFocusHighlightEnabled(false)
            removeAllViews()
            addView(body, ViewGroup.LayoutParams(-1, -2))
        }
        update(initial)
        return scrollView
    }

    private fun buildHeader(state: QuickControls.State): View {
        val row =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(8), px(4), px(8), px(10))
                isFocusable = false
            }
        val title =
            makeText("Quick controls", 46, colors.ink, type.heavy).apply {
                isAccessibilityHeading = true
            }
        row.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        batteryChip = makeStatusPill(QuickControls.batterySummary(state.hardware))
        row.addView(batteryChip, LinearLayout.LayoutParams(-2, -2))
        return row
    }

    private fun buildCompactStatusBar(state: QuickControls.State): View {
        val row =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(8), 0, px(8), px(8))
                isFocusable = false
            }
        batteryChip = makeStatusPill(QuickControls.batterySummary(state.hardware))
        row.addView(batteryChip, LinearLayout.LayoutParams(-2, -2))
        return row
    }

    private fun makeStatusPill(text: String): TextView =
        makeText(text, 28, colors.ink, type.bold).apply {
            background = surface(colors.buttonSecondary, px(24))
            setPadding(px(20), px(10), px(20), px(10))
        }

    private fun buildVolumeCard(state: QuickControls.State): LinearLayout {
        val card = makeSliderCard(
            onLeft = { callbacks.onVolumeStep(-1) },
            onRight = { callbacks.onVolumeStep(1) },
            onConfirm = { callbacks.onToggleMute() },
        )
        val top =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = false
            }
        val speakerIcon = type.drawable(hostContext, "speaker-high-duotone", colors.toolbar[2], px(38))
        val label =
            makeText("Volume", 34, colors.ink, type.bold).apply {
                setCompoundDrawablesRelative(speakerIcon, null, null, null)
                compoundDrawablePadding = px(14)
            }
        top.addView(label, LinearLayout.LayoutParams(0, -2, 1f))

        volumeValue =
            makeText(QuickControls.volumeReadout(state.hardware), 32, colors.accentInk, type.bold).apply {
                setPadding(0, 0, px(18), 0)
            }
        top.addView(volumeValue, LinearLayout.LayoutParams(-2, -2))

        muteButton = makePillButton("Mute") { callbacks.onToggleMute() }
        top.addView(muteButton, LinearLayout.LayoutParams(-2, -2))
        card.addView(top, LinearLayout.LayoutParams(-1, -2))

        volumeBar =
            makeSeekBar(0, 100, state.hardware.volumePercent, "Media volume").apply {
                setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onStartTrackingTouch(bar: SeekBar) {
                            draggingVolume = true
                        }

                        override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                            if (!fromUser) return
                            volumeValue.text = if (progress <= 0) "Muted" else "$progress%"
                            callbacks.onVolumePercent(progress)
                        }

                        override fun onStopTrackingTouch(bar: SeekBar) {
                            draggingVolume = false
                        }
                    }
                )
            }
        card.addView(
            volumeBar,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) },
        )
        return card
    }

    private fun buildBrightnessCard(state: QuickControls.State): LinearLayout {
        val card = makeSliderCard(
            onLeft = { callbacks.onBrightnessStep(-1) },
            onRight = { callbacks.onBrightnessStep(1) },
            onConfirm = { callbacks.onToggleBrightnessLink() },
        )
        val top =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = false
            }
        val sunIcon = type.drawable(hostContext, "sun-duotone", colors.toolbar[0], px(38))
        val label =
            makeText("Brightness", 34, colors.ink, type.bold).apply {
                setCompoundDrawablesRelative(sunIcon, null, null, null)
                compoundDrawablePadding = px(14)
            }
        top.addView(label, LinearLayout.LayoutParams(0, -2, 1f))

        brightnessValue =
            makeText(QuickControls.brightnessReadout(state.brightnessPercent), 32, colors.accentInk, type.bold)
                .apply { setPadding(0, 0, px(18), 0) }
        top.addView(brightnessValue, LinearLayout.LayoutParams(-2, -2))

        linkButton =
            makePillButton(QuickControls.brightnessScopeLabel(state)) {
                callbacks.onToggleBrightnessLink()
            }
        top.addView(linkButton, LinearLayout.LayoutParams(-2, -2))
        card.addView(top, LinearLayout.LayoutParams(-1, -2))

        brightnessBar =
            makeSeekBar(
                    ScreenLevels.MIN_PERCENT,
                    100,
                    state.brightnessPercent,
                    "Screen brightness",
                )
                .apply {
                    setOnSeekBarChangeListener(
                        object : SeekBar.OnSeekBarChangeListener {
                            override fun onStartTrackingTouch(bar: SeekBar) {
                                draggingBrightness = true
                            }

                            override fun onProgressChanged(
                                bar: SeekBar,
                                progress: Int,
                                fromUser: Boolean,
                            ) {
                                if (!fromUser) return
                                brightnessValue.text = QuickControls.brightnessReadout(progress)
                                callbacks.onBrightnessPercent(progress, !draggingBrightness)
                            }

                            override fun onStopTrackingTouch(bar: SeekBar) {
                                draggingBrightness = false
                                callbacks.onBrightnessPercent(bar.progress, true)
                            }
                        }
                    )
                }
        card.addView(
            brightnessBar,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) },
        )
        return card
    }

    private fun makeSliderCard(
        onLeft: () -> Unit,
        onRight: () -> Unit,
        onConfirm: () -> Unit,
    ): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground(active = false)
            setPadding(px(24), px(15), px(24), px(14))
            isFocusable = focusableForController
            isFocusableInTouchMode = false
            setDefaultFocusHighlightEnabled(false)
            if (focusableForController) {
                setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when {
                        keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> {
                            onLeft()
                            true
                        }
                        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            onRight()
                            true
                        }
                        buttons.isConfirm(keyCode) -> {
                            onConfirm()
                            true
                        }
                        else -> false
                    }
                }
            }
        }

    private fun rebuildActionGrid(
        actions: List<QuickControls.Action>,
        state: QuickControls.State,
    ) {
        val hadFocus = focusableForController && scrollView.findFocus() != null
        val previousFocusedView = if (hadFocus) currentFocusedView() else null
        val previousAction = previousFocusedView?.let(tileActionsByView::get)

        actionGridHost.removeAllViews()
        tileViews.clear()
        tileActionsByView.clear()
        focusRows.clear()
        focusRows.add(listOf(volumeCard))
        focusRows.add(listOf(brightnessCard))
        currentActions = actions

        var i = 0
        while (i < actions.size) {
            val row =
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    isFocusable = false
                }
            val first = actions[i]
            val firstHolder = buildTile(first, QuickControls.tileSpec(first, state))
            tileViews[first] = firstHolder
            tileActionsByView[firstHolder.container] = first
            val rowViews = ArrayList<View>(2)
            rowViews.add(firstHolder.container)
            val firstLp =
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (i + 1 < actions.size) marginEnd = px(14)
                }
            row.addView(firstHolder.container, firstLp)

            if (i + 1 < actions.size) {
                val second = actions[i + 1]
                val secondHolder = buildTile(second, QuickControls.tileSpec(second, state))
                tileViews[second] = secondHolder
                tileActionsByView[secondHolder.container] = second
                rowViews.add(secondHolder.container)
                row.addView(secondHolder.container, LinearLayout.LayoutParams(0, -2, 1f))
            }
            focusRows.add(rowViews)
            val rowLp =
                LinearLayout.LayoutParams(-1, -2).apply {
                    if (i > 0) topMargin = px(10)
                }
            actionGridHost.addView(row, rowLp)
            i += 2
        }

        if (hadFocus && focusRows.isNotEmpty()) {
            val restored =
                previousAction?.let { action ->
                    val targetView = tileViews[action]?.container
                    findFocusPosition(targetView)
                }
            if (restored != null) {
                focusRow = restored.first
                focusCol = restored.second
            } else {
                focusRow = focusRow.coerceIn(0, focusRows.lastIndex)
                focusCol = focusCol.coerceIn(0, focusRows[focusRow].lastIndex)
            }
            focusRows[focusRow][focusCol].requestFocusFromTouch()
        } else if (focusRows.isNotEmpty()) {
            focusRow = focusRow.coerceIn(0, focusRows.lastIndex)
            focusCol = focusCol.coerceIn(0, focusRows[focusRow].lastIndex)
        }
    }

    private fun findFocusPosition(view: View?): Pair<Int, Int>? {
        if (view == null) return null
        for (r in focusRows.indices) {
            val c = focusRows[r].indexOf(view)
            if (c >= 0) return r to c
        }
        return null
    }

    private fun buildTile(action: QuickControls.Action, spec: QuickControls.TileSpec): TileHolder {
        val iconView =
            View(ctx).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = tileIcon(action, spec.active)
            }
        val title =
            makeText(spec.title, 33, colors.ink, type.bold).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        val subtitle =
            makeText(
                spec.subtitle,
                26,
                if (spec.active) colors.accentInk else colors.muted,
                if (spec.active) type.bold else type.regular,
            ).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        val textCol =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = false
                addView(title)
                addView(subtitle)
            }
        val container =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = px(94)
                setPadding(px(20), px(13), px(20), px(13))
                background = cardBackground(spec.active)
                isClickable = true
                isFocusable = focusableForController
                isFocusableInTouchMode = false
                setDefaultFocusHighlightEnabled(false)
                addView(iconView, LinearLayout.LayoutParams(px(58), px(58)).apply { marginEnd = px(16) })
                addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { callbacks.onAction(action) }
                if (focusableForController) {
                    setOnKeyListener { _, keyCode, event ->
                        if (event.action == KeyEvent.ACTION_DOWN && buttons.isConfirm(keyCode)) {
                            callbacks.onAction(action)
                            true
                        } else {
                            false
                        }
                    }
                }
            }
        return TileHolder(container, iconView, title, subtitle)
    }

    private fun tileIcon(action: QuickControls.Action, active: Boolean): Drawable {
        val tint =
            when (action) {
                QuickControls.Action.WIFI ->
                    if (active) colors.accentInk else colors.muted
                QuickControls.Action.BLUETOOTH ->
                    if (active) colors.blue else colors.muted
                QuickControls.Action.SWAP_SCREENS,
                QuickControls.Action.DUAL_SCREEN ->
                    if (active) colors.color(0xff8053db.toInt(), 0xffbc9df9.toInt()) else colors.muted
                QuickControls.Action.BLANK_LOWER,
                QuickControls.Action.SLEEP ->
                    colors.color(0xff4a63c3.toInt(), 0xffc5b3ff.toInt())
                QuickControls.Action.SCREENSHOT ->
                    colors.color(0xff009878.toInt(), 0xff57ebbc.toInt())
            }
        val palette = colors
        val bubble =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Palette.withAlpha(tint, if (palette.dark) 0x36 else 0x26))
            }
        val inner: Drawable =
            if (action == QuickControls.Action.BLUETOOTH) {
                BluetoothGlyphDrawable(tint)
            } else {
                val glyphName =
                    when (action) {
                        QuickControls.Action.WIFI ->
                            if (currentState.network.access == NetworkStatus.Access.OFFLINE) "link-break-bold"
                            else "wifi-high-bold"
                        QuickControls.Action.SWAP_SCREENS -> "swap"
                        QuickControls.Action.DUAL_SCREEN -> "monitor-play-duotone"
                        QuickControls.Action.BLANK_LOWER,
                        QuickControls.Action.SLEEP -> "moon-stars-duotone"
                        QuickControls.Action.SCREENSHOT -> "image-square-bold"
                        QuickControls.Action.BLUETOOTH -> "link-bold"
                    }
                type.drawable(hostContext, glyphName, tint, px(38))
            }
        val inset = px(12)
        return LayerDrawable(arrayOf(bubble, inner)).apply {
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    private fun cardBackground(active: Boolean): StateListDrawable {
        val palette = colors
        val radius = px(28)
        val strokeW = px(3)
        val focused =
            surface(palette.selection, radius).apply {
                setStroke(strokeW, palette.accent)
            }
        val pressed =
            surface(palette.buttonPress, radius).apply {
                setStroke(strokeW, Palette.withAlpha(palette.accent, 0xb0))
            }
        val idle =
            surface(palette.tile, radius).apply {
                setStroke(
                    px(2),
                    if (active) Palette.withAlpha(palette.accent, if (palette.dark) 0x52 else 0x42)
                    else palette.hairline,
                )
            }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), idle)
        }
    }

    private fun pillChipSurface(highlighted: Boolean): GradientDrawable {
        val palette = colors
        return surface(if (highlighted) palette.selection else palette.buttonSecondary, px(999)).apply {
            setStroke(
                px(2),
                if (highlighted) Palette.withAlpha(palette.accent, 140) else palette.hairline,
            )
        }
    }

    private fun makePillButton(text: String, onClick: () -> Unit): Button =
        Button(ctx).apply {
            this.text = text
            isAllCaps = false
            typeface = type.bold
            letterSpacing = PanelStyle.LETTER_SPACING
            setTextColor(colors.ink)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 26f * scale)
            setPadding(px(22), px(8), px(22), px(8))
            minHeight = px(56)
            minimumHeight = px(56)
            minWidth = px(108)
            minimumWidth = px(108)
            background = pillChipSurface(highlighted = false)
            isFocusable = false
            isFocusableInTouchMode = false
            setDefaultFocusHighlightEnabled(false)
            setOnClickListener { onClick() }
        }

    private fun makeSeekBar(minVal: Int, maxVal: Int, initial: Int, description: String): SeekBar =
        SeekBar(ctx).apply {
            min = minVal
            max = maxVal
            progress = initial.coerceIn(minVal, maxVal)
            contentDescription = description
            thumbTintList = ColorStateList.valueOf(colors.ink)
            progressTintList = ColorStateList.valueOf(colors.accent)
            progressBackgroundTintList = ColorStateList.valueOf(colors.hairline)
            isFocusable = false
            isFocusableInTouchMode = false
            setDefaultFocusHighlightEnabled(false)
            setPadding(px(16), px(8), px(16), px(8))
        }

    private fun makeText(value: String, size: Int, color: Int, face: android.graphics.Typeface): TextView =
        TextView(ctx).apply {
            text = value
            typeface = face
            letterSpacing = PanelStyle.LETTER_SPACING
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale)
            isFocusable = false
            isFocusableInTouchMode = false
        }

    fun update(state: QuickControls.State) {
        currentState = state
        val batteryText = QuickControls.batterySummary(state.hardware)
        if (batteryText.isEmpty()) {
            batteryChip.visibility = View.GONE
        } else {
            batteryChip.text = batteryText
            batteryChip.visibility = View.VISIBLE
            batteryChip.setTextColor(
                if (state.hardware.charging) colors.color(0xff008f54.toInt(), 0xff36e89b.toInt())
                else colors.ink
            )
        }
        val details = buildList {
            if (state.hardware.bluetoothAudio) {
                add(
                    if (state.hardware.bluetoothDeviceName.isNotEmpty()) {
                        "Bluetooth: ${state.hardware.bluetoothDeviceName}"
                    } else {
                        "Bluetooth audio connected"
                    }
                )
            }
            if (state.hardware.hasExternalController) {
                add(state.hardware.controllerSummary())
            }
        }
        if (details.isEmpty()) {
            deviceStatusRow.visibility = View.GONE
        } else {
            deviceStatusRow.text = details.joinToString("  ·  ")
            deviceStatusRow.visibility = View.VISIBLE
        }

        val volText = QuickControls.volumeReadout(state.hardware)
        volumeValue.text = volText
        if (lastMuted != state.hardware.muted) {
            lastMuted = state.hardware.muted
            muteButton.text = if (state.hardware.muted) "Unmute" else "Mute"
            muteButton.background = pillChipSurface(highlighted = state.hardware.muted)
            muteButton.setTextColor(if (state.hardware.muted) colors.accentInk else colors.ink)
            muteButton.contentDescription = if (state.hardware.muted) "Unmute volume" else "Mute volume"
        }
        if (!draggingVolume) {
            volumeBar.progress = state.hardware.volumePercent
        }
        volumeCard.contentDescription =
            "Volume, $volText. Use left or right to adjust, ${buttons.confirm} to ${if (state.hardware.muted) "unmute" else "mute"}"

        val brightText = QuickControls.brightnessReadout(state.brightnessPercent)
        brightnessValue.text = brightText
        val scopeLabel = QuickControls.brightnessScopeLabel(state)
        linkButton.text = scopeLabel
        val showLink = state.inCompanion || state.hasSecondDisplay || !state.canWriteBrightness
        linkButton.visibility = if (showLink) View.VISIBLE else View.GONE
        val linkHighlighted = state.linkedBrightness && (state.inCompanion || state.hasSecondDisplay)
        if (lastLinkHighlighted != linkHighlighted) {
            lastLinkHighlighted = linkHighlighted
            linkButton.background = pillChipSurface(highlighted = linkHighlighted)
            linkButton.setTextColor(if (linkHighlighted) colors.accentInk else colors.ink)
        }
        linkButton.contentDescription =
            when {
                state.inCompanion && state.linkedBrightness -> "Both screens, unlink brightness"
                state.inCompanion -> "Lower screen, link brightness"
                state.hasSecondDisplay && state.linkedBrightness -> "Both screens, unlink brightness"
                !state.canWriteBrightness -> "Allow system brightness access"
                else -> "System brightness"
            }
        if (!draggingBrightness) {
            brightnessBar.progress = state.brightnessPercent.coerceIn(ScreenLevels.MIN_PERCENT, 100)
        }
        brightnessCard.contentDescription =
            "Brightness, $brightText, $scopeLabel. Use left or right to adjust"

        val nextActions = QuickControls.availableActions(state)
        if (nextActions != currentActions) {
            lastTileSpecs.clear()
            lastWifiOffline = null
            rebuildActionGrid(nextActions, state)
        }
        val wifiOffline = state.network.access == NetworkStatus.Access.OFFLINE
        for ((action, holder) in tileViews) {
            val spec = QuickControls.tileSpec(action, state)
            val prev = lastTileSpecs[action]
            val wifiIconChanged =
                action == QuickControls.Action.WIFI && lastWifiOffline != wifiOffline
            if (prev == spec && !wifiIconChanged) continue
            lastTileSpecs[action] = spec
            if (action == QuickControls.Action.WIFI) {
                lastWifiOffline = wifiOffline
            }
            holder.title.text = spec.title
            holder.subtitle.text = spec.subtitle
            if (prev == null || prev.active != spec.active) {
                holder.subtitle.setTextColor(if (spec.active) colors.accentInk else colors.muted)
                holder.subtitle.typeface = if (spec.active) type.bold else type.regular
                holder.icon.background = tileIcon(action, spec.active)
                holder.container.background = cardBackground(spec.active)
            } else if (wifiIconChanged) {
                holder.icon.background = tileIcon(action, spec.active)
            }
            holder.container.contentDescription = "${spec.title}, ${spec.subtitle}"
        }
    }

    /** Crisp vector Bluetooth rune matching StatusBar without requiring extra PNG assets. */
    private class BluetoothGlyphDrawable(private val tint: Int) : Drawable() {
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tint
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
        private val path = Path()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val r = minOf(b.width(), b.height()) * 0.42f
            if (r <= 0f) return
            paint.strokeWidth = maxOf(2f, r * 0.22f)
            path.rewind()
            path.moveTo(cx - r * 0.54f, cy - r * 0.46f)
            path.lineTo(cx + r * 0.58f, cy + r * 0.46f)
            path.lineTo(cx, cy + r)
            path.lineTo(cx, cy - r)
            path.lineTo(cx + r * 0.58f, cy - r * 0.46f)
            path.lineTo(cx - r * 0.54f, cy + r * 0.46f)
            canvas.drawPath(path, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
