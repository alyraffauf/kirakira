package town.aly.kirakira

import android.animation.ValueAnimator
import android.app.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.widget.*
import java.io.File
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class Panels(private val home: Home) {
    // WindowManager.LayoutParams.TYPE_PRESENTATION is hidden; dialogs shown with the
    // Presentation's window context must use its matching window type.
    private val colors = home.palette
    private val type = Studio(home)
    private val WINDOW_TYPE_PRESENTATION = 2037
    private val stack = ArrayDeque<AlertDialog>()
    private var switcher: AlertDialog? = null
    private var refreshSwitcher: (() -> Unit)? = null

    fun sessionsChanged() {
        refreshSwitcher?.invoke()
    }

    fun open(): Boolean = stack.any { it.isShowing }

    fun dismiss() {
        val active = stack.toList()
        stack.clear()
        for (dialog in active.asReversed()) {
            dialog.dismiss()
        }
    }

    fun forward(event: KeyEvent): Boolean = stack.lastOrNull()?.dispatchKeyEvent(event) == true

    private fun dialogTheme(): Int =
        if (colors.dark) android.R.style.Theme_Material_Dialog_Alert
        else android.R.style.Theme_Material_Light_Dialog_Alert

    private fun builder(ctx: Context): AlertDialog.Builder = AlertDialog.Builder(ctx, dialogTheme())

    private fun hostMetrics(context: Context): Pair<Int, Int> {
        val bounds =
            context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        return bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
    }

    private fun uiScale(context: Context): Float {
        val (w, h) = hostMetrics(context)
        return minOf(1f, w / 1920f, h / 1080f).coerceAtLeast(0.55f)
    }

    // A nearly square lower screen has room for full-size text. Reflow the content
    // instead of fitting an entire 16:9 layout into the available width.
    private fun panelScale(ctx: Context): Float {
        val (w, h) = hostMetrics(ctx)
        return minOf(1f, w / 1200f, h / 960f).coerceAtLeast(.55f)
    }

    private fun touchSize(ctx: Context) = Math.round(48 * ctx.resources.displayMetrics.density)

    private fun panelText(ctx: Context, size: Int, scale: Float): Int =
        Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            size * scale / ctx.resources.displayMetrics.density,
            ctx.resources.displayMetrics,
        ))

    private fun px(base: Int, scale: Float): Int = Math.round(base * scale).coerceAtLeast(1)

    private fun px(base: Float, scale: Float): Float = base * scale

    private fun boundWindow(
        dialog: AlertDialog,
        desiredW: Int,
        desiredH: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
    ) {
        val window = dialog.window ?: return
        val (metricsW, metricsH) = hostMetrics(dialog.context)
        val maxW = (metricsW * 0.92f).toInt()
        val maxH = (metricsH * 0.90f).toInt()
        val w = if (desiredW > 0) minOf(desiredW, maxW) else desiredW
        val h = if (desiredH > 0) minOf(desiredH, maxH) else desiredH
        window.setLayout(w, h)
    }

    private fun showDialog(
        onSecond: Boolean = home.hasSecondDisplay() && !home.isSwapped,
        stackOnTop: Boolean = false,
        onDismiss: (() -> Unit)? = null,
        build: (AlertDialog.Builder) -> Unit,
    ): AlertDialog {
        home.bumpUiInteraction()
        home.pad.stop()
        if (home.tool >= 0) {
            home.toolbar(-1)
        }
        if (!stackOnTop) {
            dismiss()
        }
        val ctx = if (onSecond) home.secondContext() ?: home else home
        val b = builder(ctx)
        build(b)
        val dialog = b.create()
        if (ctx !== home) {
            dialog.window?.setType(WINDOW_TYPE_PRESENTATION)
        }
        stack.addLast(dialog)
        dialog.setOnDismissListener {
            val removed = stack.remove(dialog)
            onDismiss?.invoke()
            if (removed) {
                home.pad.stop()
                home.controlsChanged()
                if (stack.isEmpty()) {
                    home.main.post(home::refreshAppearance)
                }
            }
        }
        try {
            dialog.show()
        } catch (e: WindowManager.BadTokenException) {
            stack.remove(dialog)
            if (ctx === home) throw e
            return showDialog(
                onSecond = false,
                stackOnTop = stackOnTop,
                onDismiss = onDismiss,
                build = build,
            )
        } catch (e: IllegalArgumentException) {
            stack.remove(dialog)
            if (ctx === home) throw e
            return showDialog(
                onSecond = false,
                stackOnTop = stackOnTop,
                onDismiss = onDismiss,
                build = build,
            )
        }
        // Intercept joystick and hat-axis motion at the window level before ListView consumes it.
        dialog.window?.let { window ->
            val base = window.callback
            if (base != null) {
                window.callback =
                    object : Window.Callback by base {
                        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
                            if (
                                event.isFromSource(InputDevice.SOURCE_JOYSTICK) ||
                                    event.isFromSource(InputDevice.SOURCE_GAMEPAD)
                            ) {
                                home.pad.motion(event)
                                return true
                            }
                            return base.dispatchGenericMotionEvent(event)
                        }
                    }
            }
        }
        home.controlsChanged()
        decorate(dialog, colors, type, uiScale(dialog.context))
        dialog.setOnKeyListener { _, code, event -> handle(dialog, code, event) }
        return dialog
    }

    private fun handle(dialog: AlertDialog, code: Int, event: KeyEvent): Boolean {
        if (
            home.isConfirm(code) &&
                code != KeyEvent.KEYCODE_DPAD_CENTER &&
                code != KeyEvent.KEYCODE_ENTER
        ) {
            val mapped =
                KeyEvent(event.action, KeyEvent.KEYCODE_DPAD_CENTER).also {
                    it.source = InputDevice.SOURCE_DPAD
                }
            return dialog.dispatchKeyEvent(mapped)
        }
        if (
            home.isCancel(code) &&
                code != KeyEvent.KEYCODE_BACK &&
                code != KeyEvent.KEYCODE_ESCAPE
        ) {
            if (event.action == KeyEvent.ACTION_UP) {
                dialog.dismiss()
            }
            return true
        }
        return false
    }

    fun permission() {
        showDialog { b ->
            b.setTitle("Open your library")
                .setMessage(
                    "Allow file access to read your games and ES-DE artwork. KiraKira" +
                        " keeps your favorites and play history separately."
                )
                .setPositiveButton("File access") { _, _ ->
                    try {
                        home.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + home.packageName),
                            )
                        )
                    } catch (_: ActivityNotFoundException) {
                        fallbackSettings("This device doesn’t provide that settings screen.")
                    } catch (_: SecurityException) {
                        fallbackSettings("Android blocked access to this setting.")
                    }
                }
                .setNegativeButton("Later", null)
        }
    }

    private fun fallbackSettings(errorMessage: String) {
        try {
            home.startActivity(Intent(Settings.ACTION_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            home.message(errorMessage)
        } catch (_: SecurityException) {
            home.message(errorMessage)
        }
    }

    private data class Choice(
        val icon: String,
        val name: String,
        val action: () -> Unit,
        val active: Boolean = false,
        val muted: Boolean = false,
    )

    private fun choices(
        title: String,
        options: List<Choice>,
        initialSelection: Int = 0,
        stackOnTop: Boolean = false,
        description: String? = null,
    ): AlertDialog {
        var selected = initialSelection.coerceIn(0, (options.size - 1).coerceAtLeast(0))
        lateinit var adapter: ArrayAdapter<Choice>
        val dialog =
            showDialog(stackOnTop = stackOnTop) { b ->
                val ctx = b.context
                val scale = panelScale(ctx)
                adapter =
                    object :
                        ArrayAdapter<Choice>(
                            ctx,
                            android.R.layout.simple_list_item_1,
                            options,
                        ) {
                        override fun getView(i: Int, view: View?, parent: ViewGroup): View {
                            val row = super.getView(i, view, parent) as TextView
                            val option = options[i]
                            row.setText(option.name)
                            row.contentDescription =
                                if (option.active) "${option.name}, selected" else option.name
                            row.typeface = type.bold
                            row.setTextSize(TypedValue.COMPLEX_UNIT_PX, panelText(ctx, 40, scale).toFloat())
                            row.setSingleLine(false)
                            row.maxLines = 2
                            row.ellipsize = android.text.TextUtils.TruncateAt.END
                            row.setTextColor(
                                if (option.muted && !option.active) colors.muted else colors.ink
                            )
                            row.minHeight = maxOf(touchSize(ctx), px(124, scale))
                            row.setPadding(px(36, scale), 0, px(33, scale), 0)
                            row.background =
                                if (i == selected) surface(colors.selection, px(32, scale))
                                else null
                            val tint = iconColor(option.icon)
                            val bubbleTint =
                                (tint and 0x00ffffff) or
                                    (if (colors.dark) 0x2c000000 else 0x22000000)
                            val bubble =
                                GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(bubbleTint)
                                }
                            val glyph =
                                type.glyphs.drawable(home, option.icon, tint, px(44, scale))
                            val inset = px(12, scale)
                            val box = px(68, scale)
                            val icon =
                                LayerDrawable(arrayOf(bubble, glyph)).apply {
                                    setLayerInset(1, inset, inset, inset, inset)
                                    setBounds(0, 0, box, box)
                                }
                            row.setCompoundDrawables(icon, null, null, null)
                            row.compoundDrawablePadding = px(24, scale)
                            return row
                        }
                    }
                val name = text(title, panelText(ctx, 52, scale), colors.ink, type.heavy, ctx)
                name.maxLines = 2
                name.ellipsize = android.text.TextUtils.TruncateAt.END
                name.setPadding(
                    px(36, scale),
                    px(22, scale),
                    px(30, scale),
                    px(23, scale),
                )
                name.isAccessibilityHeading = true
                val header = column(ctx)
                header.addView(name)
                if (description != null) {
                    val detail = text(description, panelText(ctx, 36, scale), colors.muted, type.regular, ctx)
                    detail.setPadding(px(36, scale), 0, px(30, scale), px(24, scale))
                    header.addView(detail)
                }
                b.setCustomTitle(header).setAdapter(adapter) { _, i ->
                    if (i in options.indices) {
                        home.main.post { options[i].action() }
                    }
                }
            }
        val scale = panelScale(dialog.context)
        val rowHeight = maxOf(touchSize(dialog.context), px(124, scale))
        val height = if (rowHeight * options.size > hostMetrics(dialog.context).second * .8f) {
            hostMetrics(dialog.context).second
        } else ViewGroup.LayoutParams.WRAP_CONTENT
        boundWindow(dialog, px(1140, scale), height)
        val list = dialog.listView
        list.setSelector(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        list.setDivider(null)
        list.setScrollBarFadeDuration(350)
        list.isFocusable = true
        list.requestFocus()
        if (options.isNotEmpty()) {
            list.setSelection(selected)
        }
        dialog.setOnKeyListener { _, code, event ->
            if (options.isEmpty()) return@setOnKeyListener handle(dialog, code, event)
            when {
                code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val delta = if (code == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                        selected = Math.floorMod(selected + delta, options.size)
                        adapter.notifyDataSetChanged()
                        if (ValueAnimator.areAnimatorsEnabled()) {
                            list.smoothScrollToPosition(selected)
                        } else {
                            list.setSelection(selected)
                        }
                    }
                    true
                }
                home.isConfirm(code) -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        val picked = selected
                        dialog.dismiss()
                        home.main.post { options[picked].action() }
                    }
                    true
                }
                else -> handle(dialog, code, event)
            }
        }
        return dialog
    }

    private fun iconColor(name: String): Int {
        return when (name) {
            "heart",
            "heart-fill",
            "trash",
            "minus-circle",
            "link-break-bold",
            "x-bold" -> colors.color(0xffe23557.toInt(), 0xffff7694.toInt())
            "trophy",
            "clock-counter-clockwise" -> colors.color(0xffc6730b.toInt(), 0xffffbe58.toInt())
            "timer-duotone" -> colors.accentInk
            "folder-open",
            "folder-simple-plus",
            "push-pin",
            "arrows-clockwise",
            "magnifying-glass" -> colors.color(0xff147fda.toInt(), 0xff7ac1ff.toInt())
            "squares-four",
            "monitor-play-duotone",
            "sparkle-duotone",
            "swap" -> colors.color(0xff8053db.toInt(), 0xffbc9df9.toInt())
            "game-controller",
            "check-fat-duotone",
            "arrows-out-cardinal" -> colors.color(0xff009878.toInt(), 0xff57ebbc.toInt())
            else -> colors.muted
        }
    }

    // A rescan can replace the selection, close a system folder or clear tray focus.
    private fun shelfChoices(
        title: String,
        options: List<Choice>,
        initialSelection: Int = 0,
        stackOnTop: Boolean = false,
    ) {
        val opened = home.browser.library
        val guarded =
            options.map { option ->
                option.copy(
                    action = {
                        if (home.browser.library === opened) {
                            option.action()
                        } else {
                            home.message("Library refreshed. Choose the item again.")
                        }
                    }
                )
            }
        choices(title, guarded, initialSelection, stackOnTop)
    }

    private fun trayChoice(item: Entry): Choice {
        val order = home.browser.shelf.order(Shelf.TRAY)
        val pinned = order.contains(item.key)
        return Choice(
            if (pinned) "push-pin-slash" else "push-pin",
            if (pinned) "Unpin from tray" else "Pin to tray",
            {
                if (pinned) {
                    order.remove(item.key)
                } else if (!home.browser.shelf.add(Shelf.TRAY, item.key)) {
                    val slots = mutableListOf<Choice>()
                    for (key in order) {
                        val shortcut = home.browser.index[key]
                        slots.add(
                            Choice(
                                "swap",
                                shortcut?.title ?: "Unavailable shortcut",
                                {
                                    order[order.indexOf(key)] = item.key
                                    home.saveTray()
                                },
                            )
                        )
                    }
                    shelfChoices("Replace a tray shortcut", slots)
                    return@Choice
                }
                home.saveTray()
            },
        )
    }

    private fun closeLabel(session: SuspendedGame): String {
        if (!ShizukuBridge.isReadyCached()) return "Close or dismiss"
        val label = if (session.isRom) "Close game" else "Close app"
        val count = session.companionPackages.size
        if (count == 0 || !NowPlaying.closeCompanionOnQuit(home.prefs)) return label
        return "$label + $count companion " + if (count == 1) "app" else "apps"
    }

    fun organize() {
        val b = home.browser
        if (b.moving() || home.tool >= 0) return
        val item = b.highlighted()
        if (item == null) {
            home.pages.menu()
            return
        }
        val shelf = b.shelf
        val actions = mutableListOf<Choice>()
        val suspended = if (!item.folder()) home.nowPlaying.findByKey(item.key) else null
        if (suspended != null) {
            val resume = if (suspended.isRom) "Resume" else "Return to app"
            actions.add(Choice("game-controller", resume, { home.resumeSuspended(suspended) }, active = true))
            if (suspended.isRom) {
                actions.add(Choice("arrows-clockwise", "Launch again", { home.launchFresh(item) }))
            }
            actions.add(
                Choice(
                    "x-bold",
                    closeLabel(suspended),
                    { home.quickKill(suspended) },
                )
            )
        }
        if (!item.folder()) {
            actions.add(
                Choice(
                    if (item.favorite) "heart-fill" else "heart",
                    if (item.favorite) "Remove from favorites" else "Add to favorites",
                    { home.star(item) },
                )
            )
        }
        if (b.inTray()) {
            actions.add(trayChoice(item))
            if (b.tray.size > 1) {
                actions.add(Choice("arrow-left-bold", "Move left", { home.shiftTray(-1) }))
                actions.add(Choice("arrow-right-bold", "Move right", { home.shiftTray(1) }))
            }
            shelfChoices(item.title, actions)
            return
        }
        if (b.sortable() && b.items.size > 1) {
            actions.add(Choice("arrows-out-cardinal", "Move", home::arrange))
        }
        if (item.folder()) {
            item.system?.takeIf { it.commands.isNotEmpty() }?.let { system ->
                val playerLabel = Players.systemPlayerName(home, system, home.prefs)
                actions.add(
                    Choice(
                        "game-controller",
                        "Emulator: $playerLabel",
                        { chooseSystemEmulator(system) },
                    )
                )
            }
            actions.add(trayChoice(item))
            actions.add(Choice("pencil-simple", "Rename folder", { nameFolder(item, null) }))
            actions.add(Choice("folder-simple-plus", "New folder", { nameFolder(null, null) }))
            if (shelf.custom(item.key)) {
                actions.add(Choice("trash", "Delete folder", { confirmDelete(item) }))
            }
        } else {
            val pinned = shelf.order(Shelf.HOME).contains(item.key)
            actions.add(
                Choice(
                    if (pinned) "push-pin-slash" else "push-pin",
                    if (pinned) "Unpin from Home" else "Pin to Home",
                    {
                        if (pinned) {
                            shelf.order(Shelf.HOME).remove(item.key)
                        } else {
                            shelf.add(Shelf.HOME, item.key)
                        }
                        home.updateShelf(b.tab, item.key)
                        home.message(if (pinned) "Unpinned" else "Pinned to Home")
                    },
                )
            )
            actions.add(trayChoice(item))
            if (b.isFolder() && shelf.order(b.tab).contains(item.key)) {
                actions.add(
                    Choice(
                        "minus-circle",
                        "Remove from this folder",
                        {
                            shelf.order(b.tab).remove(item.key)
                            home.updateShelf(b.tab, "")
                        },
                    )
                )
            }
            actions.add(Choice("folder-open", "Add to folder", { chooseFolder(item) }))
            if (item.rom != null && item.system != null && item.system.commands.isNotEmpty()) {
                val playerLabel = Players.playerName(home, item, home.prefs)
                actions.add(
                    Choice(
                        "game-controller",
                        "Emulator: $playerLabel",
                        { chooseGameEmulator(item) },
                    )
                )
            }
            if (home.hasSecondDisplay()) {
                val currentMode = PlaySession.mode(item, home.prefs)
                val modeLabel =
                    when (currentMode) {
                        PlaySession.Mode.AUTO -> "Auto"
                        PlaySession.Mode.COMPANION -> "Companion"
                        PlaySession.Mode.BOTH -> "Both screens"
                    }
                actions.add(
                    Choice(
                        "monitor-play-duotone",
                        "Second screen: $modeLabel",
                        { chooseDisplayMode(item) },
                    )
                )
            }
            if (item.rom != null) {
                val hasScraped = home.scraper.hasScrapedMedia(item)
                actions.add(
                    Choice(
                        "sparkle-duotone",
                        if (hasScraped) "Rescrape artwork" else "Scrape artwork",
                        { home.scrapeGame(item) },
                    )
                )
            }
            if (item.rom != null && b.isFolder() && (item.hero != null || item.cover != null)) {
                actions.add(Choice("squares-four", "Folder artwork", { artwork(item) }))
            }
            actions.add(Choice("sparkle-duotone", "Custom artwork", { customArtwork(item) }))
        }
        shelfChoices(item.title, actions)
    }

    fun wallpaperOptions(slot: CustomArt.WallpaperSlot, title: String) {
        choices(
            title,
            listOf(
                Choice("folder-open", "Choose image", action = { home.pickWallpaper(slot) }),
                Choice("trash", "Clear wallpaper", action = { home.clearWallpaper(slot) }),
            ),
        )
    }

    private fun customArtwork(item: Entry) {
        val options =
            mutableListOf(
                Choice("squares-four", "Set custom cover", action = {
                    home.pickCustomArtwork(item, CustomArt.Kind.COVER)
                }),
                Choice("monitor-play-duotone", "Set custom hero", action = {
                    home.pickCustomArtwork(item, CustomArt.Kind.HERO)
                }),
            )
        if (home.hasCustomArtwork(item)) {
            options.add(
                Choice("arrows-clockwise", "Restore original artwork", action = {
                    home.restoreCustomArtwork(item)
                })
            )
        }
        shelfChoices("Custom artwork", options)
    }

    private fun chooseSystemEmulator(system: Platform) {
        val pm = home.packageManager
        val entries =
            Players.systemOptions(system, home.prefs) { Players.isCommandAvailable(pm, system, it) }
        val options =
            entries.map { option ->
                val icon =
                    when {
                        option.active -> "check-fat-duotone"
                        option.commandLabel == null -> "sliders-horizontal"
                        else -> "game-controller"
                    }
                Choice(
                    icon = icon,
                    name = option.label,
                    action = {
                        Players.setSystemOverride(system, home.prefs, option.commandLabel)
                        val summary =
                            if (option.commandLabel != null && !option.installed) {
                                option.label
                            } else {
                                Players.systemPlayerName(home, system, home.prefs)
                            }
                        home.message("Emulator: $summary")
                    },
                    active = option.active,
                    muted = option.commandLabel != null && !option.installed,
                )
            }
        val initial = options.indexOfFirst { it.active }.coerceAtLeast(0)
        shelfChoices("${system.title} emulator", options, initial)
    }

    private fun chooseGameEmulator(item: Entry, onUpdated: (() -> Unit)? = null) {
        val system = item.system ?: return
        val pm = home.packageManager
        val entries =
            Players.gameOptions(item, home.prefs) { Players.isCommandAvailable(pm, system, it) }
        val options =
            entries.map { option ->
                val icon =
                    when {
                        option.active -> "check-fat-duotone"
                        option.commandLabel == null -> "sliders-horizontal"
                        else -> "game-controller"
                    }
                Choice(
                    icon = icon,
                    name = option.label,
                    action = {
                        Players.setGameOverride(item, home.prefs, option.commandLabel)
                        val summary =
                            if (option.commandLabel != null && !option.installed) {
                                option.label
                            } else {
                                Players.playerName(home, item, home.prefs)
                            }
                        onUpdated?.invoke()
                        home.message("Emulator: $summary")
                    },
                    active = option.active,
                    muted = option.commandLabel != null && !option.installed,
                )
            }
        val initial = options.indexOfFirst { it.active }.coerceAtLeast(0)
        shelfChoices("Emulator", options, initial, stackOnTop = onUpdated != null)
    }

    private fun chooseDisplayMode(item: Entry) {
        val current = PlaySession.mode(item, home.prefs)
        val options =
            listOf(
                PlaySession.Mode.AUTO to "Auto",
                PlaySession.Mode.COMPANION to "Companion",
                PlaySession.Mode.BOTH to "Both screens",
            ).map { (mode, label) ->
                Choice(
                    icon = if (mode == current) "check-fat-duotone" else "monitor-play-duotone",
                    name = label,
                    action = {
                        PlaySession.setMode(item, home.prefs, mode)
                        home.message("Second screen: $label")
                    },
                    active = mode == current,
                )
            }
        val initial = options.indexOfFirst { it.active }.coerceAtLeast(0)
        shelfChoices("Second screen", options, initial)
    }

    private fun artwork(game: Entry) {
        val b = home.browser
        shelfChoices(
            "Folder artwork",
            mutableListOf(
                Choice(
                    "squares-four",
                    "Use as folder tile",
                    {
                        b.shelf.covers.put(b.tab, game.key)
                        home.updateShelf(b.tab, game.key)
                        home.back()
                    },
                ),
                Choice(
                    "game-controller",
                    "Use as folder banner",
                    {
                        b.shelf.banners.put(b.tab, game.key)
                        home.updateShelf(b.tab, game.key)
                        home.back()
                    },
                ),
                Choice(
                    "arrows-clockwise",
                    "Restore original artwork",
                    {
                        b.shelf.covers.remove(b.tab)
                        b.shelf.banners.remove(b.tab)
                        home.updateShelf(b.tab, game.key)
                        home.back()
                    },
                ),
            ),
        )
    }

    private fun chooseFolder(item: Entry) {
        val b = home.browser
        val options = mutableListOf<Choice>()
        options.add(Choice("folder-simple-plus", "New folder", { nameFolder(null, item) }))
        for (f in b.folders()) {
            if (
                item.rom != null && item.system === f.system ||
                    b.shelf.order(f.key).contains(item.key)
            )
                continue
            options.add(
                Choice(
                    "folder-open",
                    f.title,
                    {
                        b.shelf.add(f.key, item.key)
                        home.updateShelf(b.tab, item.key)
                        home.message("Added to " + f.title)
                    },
                )
            )
        }
        shelfChoices("Add to folder", options)
    }

    fun nameFolder(folder: Entry?, first: Entry?) {
        if (home.browser.moving()) return
        lateinit var field: EditText
        val dialog =
            showDialog { b ->
                field = input("Folder name", b.context)
                field.setFilters(arrayOf(android.text.InputFilter.LengthFilter(30)))
                if (folder != null) {
                    field.setText(folder.title)
                }
                field.selectAll()
                b.setTitle(if (folder == null) "New folder" else "Rename folder")
                    .setView(field)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton(if (folder == null) "Create" else "Save", null)
            }
        val ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        ok.setOnClickListener {
            val value = field.text.toString().trim()
            if (!dialog.isShowing) return@setOnClickListener
            if (value.isEmpty()) {
                field.setError("Enter a name")
                return@setOnClickListener
            }
            dialog.dismiss()
            val shelf = home.browser.shelf
            val id = if (folder == null) shelf.create(value) else folder.key
            shelf.names.put(id, value)
            if (first != null) {
                shelf.add(id, first.key)
                home.updateShelf(home.browser.tab, first.key)
                home.message("Added to $value")
            } else {
                home.updateShelf(Shelf.HOME, id)
            }
        }
        field.setOnEditorActionListener { _, _, _ ->
            ok.performClick()
            true
        }
        field.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    private fun confirmDelete(folder: Entry) {
        val dialog =
            showDialog { b ->
                b.setTitle("Delete " + folder.title + "?")
                    .setMessage(
                        "Only the folder and its shortcuts will be removed. Games," +
                            " apps and saves stay where they are."
                    )
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete folder") { _, _ ->
                        home.browser.shelf.delete(folder.key)
                        home.updateShelf(Shelf.HOME, "")
                    }
            }
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus()
    }

    private fun input(hint: String, ctx: Context): EditText {
        val scale = uiScale(ctx)
        val field = EditText(ctx)
        field.setHint(hint)
        field.setHintTextColor(colors.muted)
        field.setSingleLine()
        field.setPadding(px(54, scale), px(26, scale), px(54, scale), px(26, scale))
        field.setTextColor(colors.ink)
        field.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(34f, scale))
        field.typeface = type.bold
        return field
    }

    fun search() {
        lateinit var query: EditText
        val dialog =
            showDialog { b ->
                query = input("Game title", b.context)
                query.setText(home.browser.query)
                query.selectAll()
                b.setTitle("Search all systems")
                    .setView(query)
                    .setPositiveButton("Search") { _, _ ->
                        home.browser.search(query.text.toString())
                        home.changed()
                    }
                    .setNegativeButton("Cancel", null)
            }
        query.setOnEditorActionListener { _, _, _ ->
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            true
        }
        query.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    private fun text(
        value: String,
        size: Int,
        color: Int,
        face: Typeface,
        ctx: Context = home,
    ): TextView {
        val line = TextView(ctx)
        line.typeface = face
        line.setTextColor(color)
        line.setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        line.setText(value)
        line.setLineSpacing(3f, 1.09f)
        return line
    }

    private fun column(ctx: Context): LinearLayout {
        val layout = LinearLayout(ctx)
        layout.orientation = LinearLayout.VERTICAL
        return layout
    }

    private fun findScrollView(view: View?): ScrollView? {
        var current: ViewParent? = view?.parent
        while (current != null) {
            if (current is ScrollView) return current
            current = current.parent
        }
        return null
    }

    fun screenshotFolder() {
        val currentPath = home.screenshotFolder()
        val defaultDir = home.defaultScreenshotFolder()
        val title =
            if (currentPath.isEmpty()) "Screenshots folder"
            else "Screenshots: " + Screenshots.shortFolderLabel(currentPath)
        val options = mutableListOf<Choice>()
        options.add(Choice("folder-open", "Choose folder…", home::pickScreenshotFolder))
        options.add(Choice("pencil-simple", "Enter folder path…", ::enterScreenshotFolder))
        if (!currentPath.equals(defaultDir.absolutePath, ignoreCase = true)) {
            options.add(
                Choice("squares-four", "Use Pictures/Screenshots", action = {
                    home.setScreenshotFolder(defaultDir.absolutePath)
                })
            )
        }
        if (currentPath.isNotEmpty()) {
            options.add(
                Choice("trash", "Clear screenshots folder", action = {
                    home.setScreenshotFolder(null)
                })
            )
        }
        choices(title, options)
    }

    private fun enterScreenshotFolder() {
        lateinit var field: EditText
        val dialog =
            showDialog { b ->
                field = input("/storage/emulated/0/Pictures/Screenshots", b.context)
                val initial =
                    home.screenshotFolder().ifEmpty { home.defaultScreenshotFolder().absolutePath }
                field.setText(initial)
                field.selectAll()
                b.setTitle("Screenshots folder path")
                    .setView(field)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Save", null)
            }
        val ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        ok.setOnClickListener {
            if (!dialog.isShowing) return@setOnClickListener
            val value = field.text.toString().trim()
            if (value.isNotEmpty() && !File(value).isDirectory) {
                field.error = "Folder does not exist"
                return@setOnClickListener
            }
            dialog.dismiss()
            home.setScreenshotFolder(value.ifEmpty { null })
        }
        field.setOnEditorActionListener { _, _, _ ->
            ok.performClick()
            true
        }
        field.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    fun details(item: Entry) {
        val system = requireNotNull(item.system)
        val progress = home.achievements.progress(item)
        val shots = item.screenshots.toList()
        val dismissed = AtomicBoolean(false)
        lateinit var scroll: ScrollView
        lateinit var dialog: AlertDialog
        val session = home.nowPlaying.findByKey(item.key)
        val actions = ArrayList<Button>(5)
        var focusedIndex = 0
        val thumbViews = ArrayList<ImageView>(minOf(shots.size, MAX_STRIP_THUMBS))

        fun focusAction(index: Int) {
            if (actions.isEmpty()) return
            focusedIndex = index.coerceIn(actions.indices)
            actions[focusedIndex].requestFocusFromTouch()
        }

        var resolvedOnSecond = false

        fun openViewer(startIndex: Int) {
            if (shots.isEmpty() || !dialog.isShowing) return
            val returnIndex = actions.indexOfFirst { it.hasFocus() }.takeIf { it >= 0 } ?: focusedIndex
            screenshotViewer(item, shots, startIndex, resolvedOnSecond) {
                if (dialog.isShowing) {
                    dialog.window?.decorView?.post {
                        if (dialog.isShowing) focusAction(returnIndex)
                    }
                }
            }
        }

        fun actionButton(
            ctx: Context,
            label: String,
            tint: Int,
            scale: Float,
            description: String? = null,
            weight: Float = 1f,
            onClick: () -> Unit,
        ): Button {
            val btn = Button(ctx)
            btn.text = label
            if (description != null) btn.contentDescription = description
            btn.isSingleLine = true
            btn.ellipsize = TextUtils.TruncateAt.END
            btn.layoutParams = LinearLayout.LayoutParams(0, -2, weight)
            style(btn, tint, colors, type, scale)
            btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, panelText(ctx, 40, scale).toFloat())
            btn.minHeight = maxOf(touchSize(ctx), px(118, scale))
            btn.setPadding(px(12, scale), 0, px(12, scale), 0)
            btn.setOnClickListener { onClick() }
            actions.add(btn)
            return btn
        }

        dialog =
            showDialog(onDismiss = { dismissed.set(true) }) { b ->
                val ctx = b.context
                resolvedOnSecond = ctx.display?.displayId != home.display.displayId
                actions.clear()
                thumbViews.clear()
                val scale = panelScale(ctx)
                val root = column(ctx)
                val copy = column(ctx)
                val inset = px(38, scale)
                copy.setPadding(inset, px(28, scale), inset, px(24, scale))
                val card = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
                val coverSize = px(248, scale)
                val image = ImageView(ctx)
                image.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                image.scaleType = ImageView.ScaleType.FIT_CENTER
                image.background = surface(colors.tile, px(26, scale))
                image.clipToOutline = true
                image.setImageBitmap(home.art.tile(item))
                card.addView(image, coverSize, coverSize)
                home.loader.execute {
                    if (dismissed.get()) return@execute
                    val cover = Artwork.decode(home.art.coverFile(item), 640) ?: return@execute
                    if (dismissed.get()) {
                        cover.recycle()
                        return@execute
                    }
                    home.main.post {
                        if (!dismissed.get() && image.isAttachedToWindow) {
                            image.setImageBitmap(cover)
                        } else {
                            cover.recycle()
                        }
                    }
                }
                val heading = column(ctx)
                heading.setPadding(inset, 0, 0, 0)
                val accent = if (session != null) iconColor("game-controller") else colors.accentInk
                val status = if (session != null) "●  Suspended  ·  " else ""
                heading.addView(text(status + system.title, panelText(ctx, 33, scale), accent, type.bold, ctx))
                heading.addView(
                    text(item.title, panelText(ctx, 56, scale), colors.ink, type.heavy, ctx).apply {
                        isAccessibilityHeading = true
                        setPadding(0, px(6, scale), 0, px(10, scale))
                    }
                )
                val playerLabel = session?.playerName?.takeIf { it.isNotBlank() }
                    ?: Players.playerName(home, item, home.prefs)
                heading.addView(text(playerLabel, panelText(ctx, 35, scale), colors.muted, type.bold, ctx))
                card.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
                copy.addView(card)
                val data = StringJoiner("    ")
                if (!item.year().isEmpty()) {
                    data.add(item.year())
                }
                if (!item.field("genre").isEmpty()) {
                    data.add(item.field("genre"))
                }
                if (!item.field("players").isEmpty()) {
                    val players = item.field("players")
                    data.add(players + if (players == "1") " player" else " players")
                }
                try {
                    val rating = item.field("rating").toFloat()
                    if (rating > 0 && rating <= 1) {
                        data.add("★ " + Math.round(rating * 100) + "%")
                    }
                } catch (_: NumberFormatException) {}
                val playtimeMs = PlaySession.playtime(item, home.prefs)
                val playCount = PlaySession.playCount(item, home.prefs)
                val playSummary = PlaySession.formatPlayStats(playtimeMs, playCount)
                if (playSummary.isNotEmpty()) {
                    heading.addView(text(playSummary, panelText(ctx, 32, scale), colors.muted, type.regular, ctx))
                }
                if (data.length() > 0) {
                    copy.addView(
                        text(data.toString(), panelText(ctx, 33, scale), colors.muted, type.bold, ctx).apply {
                            setPadding(0, px(28, scale), 0, px(22, scale))
                        }
                    )
                }
                if (item.field("desc").isNotEmpty()) {
                    val body = text(item.field("desc"), panelText(ctx, 38, scale), colors.ink, type.regular, ctx)
                    body.setPadding(0, px(12, scale), 0, px(24, scale))
                    copy.addView(body)
                }
                val developer = item.field("developer")
                val publisher = item.field("publisher")
                if (developer.isNotEmpty()) {
                    copy.addView(
                        text("Developed by " + developer, panelText(ctx, 32, scale), colors.muted, type.bold, ctx)
                    )
                }
                if (publisher.isNotEmpty() && publisher != developer) {
                    copy.addView(
                        text("Published by " + publisher, panelText(ctx, 32, scale), colors.muted, type.bold, ctx)
                    )
                }
                if (shots.isNotEmpty()) {
                    val headerText =
                        if (shots.size == 1) "Screenshot" else "Screenshots  ·  ${shots.size}"
                    val stripHeader =
                        text(headerText, panelText(ctx, 34, scale), colors.muted, type.bold, ctx).apply {
                            setPadding(0, px(26, scale), 0, px(12, scale))
                            isAccessibilityHeading = true
                        }
                    copy.addView(stripHeader)
                    val strip =
                        LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, px(2, scale), px(8, scale), px(12, scale))
                        }
                    val thumbW = px(236, scale)
                    val thumbH = px(133, scale)
                    val thumbRadius = px(18, scale)
                    val thumbGap = px(16, scale)
                    val thumbStroke = colors.hairline
                    val stripCount = minOf(shots.size, MAX_STRIP_THUMBS)
                    for (i in 0 until stripCount) {
                        val file = shots[i]
                        val thumbBg =
                            surface(colors.tile, thumbRadius).apply {
                                setStroke(px(2, scale), thumbStroke)
                            }
                        val thumb =
                            ImageView(ctx).apply {
                                scaleType = ImageView.ScaleType.CENTER_CROP
                                background = thumbBg
                                clipToOutline = true
                                isFocusable = false
                                isFocusableInTouchMode = false
                                isClickable = true
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                                contentDescription =
                                    Screenshots.thumbnailDescription(
                                        i,
                                        shots.size,
                                        Screenshots.caption(file),
                                    )
                                setOnClickListener { openViewer(i) }
                            }
                        val lp = LinearLayout.LayoutParams(thumbW, thumbH)
                        if (i < stripCount - 1 || shots.size > stripCount) {
                            lp.marginEnd = thumbGap
                        }
                        strip.addView(thumb, lp)
                        thumbViews.add(thumb)
                    }
                    if (shots.size > stripCount) {
                        val remaining = shots.size - stripCount
                        val more =
                            text("+$remaining more", panelText(ctx, 34, scale), colors.ink, type.bold, ctx).apply {
                                gravity = Gravity.CENTER
                                setPadding(px(24, scale), 0, px(24, scale), 0)
                                background =
                                    surface(colors.buttonSecondary, thumbRadius).apply {
                                        setStroke(px(2, scale), thumbStroke)
                                    }
                                isFocusable = false
                                isClickable = true
                                contentDescription = "Open remaining $remaining screenshots"
                                setOnClickListener { openViewer(stripCount) }
                            }
                        strip.addView(more, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, thumbH))
                    }
                    val stripScroll =
                        HorizontalScrollView(ctx).apply {
                            isHorizontalScrollBarEnabled = false
                            isFocusable = false
                            isFocusableInTouchMode = false
                            setDefaultFocusHighlightEnabled(false)
                            addView(strip)
                        }
                    copy.addView(
                        stripScroll,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                }
                scroll = ScrollView(ctx)
                scroll.addView(copy)
                scroll.isVerticalFadingEdgeEnabled = true
                scroll.setFadingEdgeLength(px(38, scale))
                scroll.setDefaultFocusHighlightEnabled(false)
                scroll.setFocusable(false)
                scroll.setVerticalScrollBarEnabled(true)
                root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
                root.addView(View(ctx).apply { setBackgroundColor(colors.hairline) }, -1, px(2, scale))
                val bar = LinearLayout(ctx).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(14, scale), px(22, scale), px(14, scale), px(12, scale))
                }
                val primary = if (session != null) "Resume" else "Play"
                bar.addView(
                    actionButton(ctx, primary, colors.buttonPrimary, scale) {
                        dialog.dismiss()
                        if (session != null) {
                            home.resumeSuspended(session)
                        } else if (item === home.browser.highlighted()) {
                            home.launch()
                        } else {
                            home.message("Library refreshed. Choose the game again.")
                        }
                    }
                )
                if (shots.isNotEmpty()) {
                    val label = if (shots.size == 1) "Screenshot" else "Screenshots"
                    bar.addView(
                        actionButton(
                            ctx,
                            label,
                            colors.buttonSecondary,
                            scale,
                            description = "Screenshots, ${shots.size} available",
                            weight = 1.45f,
                        ) {
                            openViewer(0)
                        }
                    )
                }
                val extras = buildList {
                    if (progress.isNotEmpty()) {
                        add(Choice("trophy", "Achievements  $progress", { badges(item, progress) }))
                    }
                    if (system.commands.isNotEmpty()) {
                        add(Choice("game-controller", "Change emulator", {
                            chooseGameEmulator(item) { details(item) }
                        }))
                    }
                    if (session != null) {
                        if (isEmpty()) add(Choice("arrow-left-bold", "Back", {}))
                        add(Choice("x-bold", closeLabel(session), {
                            dialog.dismiss()
                            home.quickKill(session)
                        }))
                    }
                }
                if (extras.isNotEmpty()) {
                    bar.addView(actionButton(ctx, "Options", colors.buttonSecondary, scale) {
                        choices(item.title, extras, stackOnTop = true)
                    })
                }
                bar.addView(actionButton(ctx, "Back", colors.buttonSecondary, scale) { dialog.dismiss() })
                root.addView(
                    bar,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                b.setView(root)
            }
        val scale = panelScale(dialog.context)
        boundWindow(dialog, px(1500, scale), px(980, scale))
        if (thumbViews.isNotEmpty()) {
            val thumbMax = px(320, scale).coerceIn(192, 360)
            home.loader.execute {
                for (i in thumbViews.indices) {
                    if (dismissed.get()) break
                    val bmp = Artwork.decode(shots[i], thumbMax, lowRam = true) ?: continue
                    if (dismissed.get()) {
                        bmp.recycle()
                        break
                    }
                    val target = thumbViews[i]
                    home.main.post {
                        if (!dismissed.get() && target.isAttachedToWindow) {
                            target.setImageBitmap(bmp)
                        } else {
                            bmp.recycle()
                        }
                    }
                }
            }
        }
        for (i in actions.indices) {
            actions[i].setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) focusedIndex = i
            }
        }
        actions.first().post { if (dialog.isShowing) focusAction(0) }
        val scrollStep = px(180, scale)
        dialog.setOnKeyListener { _, code, event ->
            when {
                code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    // Stick and hat events forwarded by Pad bypass Android's focus traversal.
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val currentIdx =
                            actions.indexOfFirst { it.hasFocus() }.takeIf { it >= 0 }
                                ?: focusedIndex
                        val step = if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                        focusAction(currentIdx + step)
                    }
                    true
                }
                code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val dy = if (code == KeyEvent.KEYCODE_DPAD_UP) -scrollStep else scrollStep
                        if (ValueAnimator.areAnimatorsEnabled()) {
                            scroll.smoothScrollBy(0, dy)
                        } else {
                            scroll.scrollBy(0, dy)
                        }
                    }
                    true
                }
                home.isConfirm(code) -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        actions.getOrNull(focusedIndex)?.performClick()
                    }
                    true
                }
                code == KeyEvent.KEYCODE_BUTTON_Y -> {
                    if (system.commands.isNotEmpty()) {
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            chooseGameEmulator(item) { details(item) }
                        }
                        true
                    } else {
                        false
                    }
                }
                else -> handle(dialog, code, event)
            }
        }
    }

    private fun screenshotViewer(
        item: Entry,
        shots: List<File>,
        initialIndex: Int,
        onSecond: Boolean,
        onClosed: () -> Unit,
    ) {
        if (shots.isEmpty()) return
        var index = initialIndex.coerceIn(shots.indices)
        val closed = AtomicBoolean(false)
        val generation = AtomicInteger(0)
        lateinit var dialog: AlertDialog
        lateinit var captionView: TextView
        lateinit var counterView: TextView
        lateinit var stageImage: ImageView
        lateinit var statusView: TextView
        val dotViews = ArrayList<View>()
        val viewerInk = 0xfff5f7fb.toInt()
        val viewerMuted = 0xffb4bccb.toInt()

        fun circleIconButton(
            ctx: Context,
            icon: android.graphics.drawable.Drawable,
            size: Int,
            glyphSize: Int,
            fill: Int,
            pressedFill: Int,
            description: String,
            onClick: () -> Unit,
        ): ImageButton {
            val states = StateListDrawable()
            states.addState(intArrayOf(android.R.attr.state_pressed), surface(pressedFill, size))
            states.addState(intArrayOf(android.R.attr.state_focused), surface(colors.buttonFocus, size))
            states.addState(
                intArrayOf(),
                surface(fill, size).apply { setStroke(2, 0x38ffffff) },
            )
            val pad = ((size - glyphSize) / 2).coerceAtLeast(0)
            return ImageButton(ctx).apply {
                background = states
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(pad, pad, pad, pad)
                setImageDrawable(icon)
                contentDescription = description
                isFocusable = false
                setDefaultFocusHighlightEnabled(false)
                setOnClickListener { onClick() }
            }
        }

        var loadForCurrent: (() -> Unit)? = null

        fun step(delta: Int) {
            if (shots.size <= 1) return
            index = Screenshots.stepIndex(index, delta, shots.size)
            loadForCurrent?.invoke()
        }

        dialog =
            showDialog(
                onSecond = onSecond,
                stackOnTop = true,
                onDismiss = {
                    closed.set(true)
                    generation.incrementAndGet()
                    onClosed()
                },
            ) { b ->
                val ctx = b.context
                val scale = uiScale(ctx)
                val root =
                    column(ctx).apply {
                        setPadding(px(28, scale), px(22, scale), px(28, scale), px(20, scale))
                        accessibilityPaneTitle = "Screenshot viewer, ${item.title}"
                    }

                val topBar =
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(px(8, scale), 0, px(4, scale), px(14, scale))
                    }
                val titleCol = column(ctx)
                val titleView =
                    text(item.title, px(36, scale), viewerInk, type.heavy, ctx).apply {
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                    }
                captionView =
                    text("", px(27, scale), viewerMuted, type.bold, ctx).apply {
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                    }
                titleCol.addView(titleView)
                titleCol.addView(captionView)
                topBar.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                counterView =
                    text("", px(29, scale), viewerInk, type.bold, ctx).apply {
                        background = surface(0x28ffffff, px(999, scale))
                        setPadding(px(22, scale), px(10, scale), px(22, scale), px(10, scale))
                    }
                val counterLp =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        marginStart = px(16, scale)
                        marginEnd = px(14, scale)
                    }
                topBar.addView(counterView, counterLp)

                val closeSize = px(72, scale)
                val closeGlyph = px(32, scale)
                val closeBtn =
                    circleIconButton(
                        ctx,
                        type.glyphs.drawable(home, "x-bold", viewerInk, closeGlyph),
                        closeSize,
                        closeGlyph,
                        0x28ffffff,
                        0x52ffffff,
                        "Close screenshot viewer",
                    ) {
                        dialog.dismiss()
                    }
                topBar.addView(closeBtn, LinearLayout.LayoutParams(closeSize, closeSize))
                root.addView(
                    topBar,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )

                val stage = FrameLayout(ctx)
                stageImage =
                    ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        setPadding(px(12, scale), px(6, scale), px(12, scale), px(6, scale))
                    }
                stage.addView(
                    stageImage,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
                statusView =
                    text("Loading…", px(30, scale), viewerMuted, type.bold, ctx).apply {
                        gravity = Gravity.CENTER
                    }
                stage.addView(
                    statusView,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    ),
                )

                var downX = 0f
                var downY = 0f
                val swipeThreshold = px(72, scale).toFloat()
                val tapSlop = px(24, scale).toFloat()
                stage.setOnTouchListener { _, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.x
                            downY = event.y
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            val dx = event.x - downX
                            val dy = event.y - downY
                            if (shots.size > 1 && abs(dx) >= swipeThreshold && abs(dx) > abs(dy) * 1.2f) {
                                step(if (dx < 0f) 1 else -1)
                            } else if (abs(dx) < tapSlop && abs(dy) < tapSlop) {
                                dialog.dismiss()
                            }
                            true
                        }
                        else -> true
                    }
                }

                if (shots.size > 1) {
                    val navSize = px(82, scale)
                    val navGlyph = px(38, scale)
                    val navMargin = px(12, scale)
                    val prevBtn =
                        circleIconButton(
                            ctx,
                            type.glyphs.drawable(home, "caret-left-bold", viewerInk, navGlyph),
                            navSize,
                            navGlyph,
                            0x66121620,
                            0x99262d3d.toInt(),
                            "Previous screenshot",
                        ) {
                            step(-1)
                        }
                    stage.addView(
                        prevBtn,
                        FrameLayout.LayoutParams(navSize, navSize, Gravity.START or Gravity.CENTER_VERTICAL).apply {
                            marginStart = navMargin
                        },
                    )
                    val nextBtn =
                        circleIconButton(
                            ctx,
                            type.glyphs.drawable(home, "caret-right-bold", viewerInk, navGlyph),
                            navSize,
                            navGlyph,
                            0x66121620,
                            0x99262d3d.toInt(),
                            "Next screenshot",
                        ) {
                            step(1)
                        }
                    stage.addView(
                        nextBtn,
                        FrameLayout.LayoutParams(navSize, navSize, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                            marginEnd = navMargin
                        },
                    )
                }

                root.addView(
                    stage,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
                )

                val bottomBar =
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                        setPadding(0, px(14, scale), 0, px(2, scale))
                    }
                if (shots.size in 2..12) {
                    val dotSize = px(12, scale)
                    val dotGap = px(10, scale)
                    for (i in shots.indices) {
                        val dot =
                            View(ctx).apply {
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            }
                        val lp = LinearLayout.LayoutParams(dotSize, dotSize)
                        lp.marginEnd = if (i < shots.lastIndex) dotGap else px(24, scale)
                        bottomBar.addView(dot, lp)
                        dotViews.add(dot)
                    }
                }
                val cancelLabel = home.buttons.cancel.name
                val hint =
                    if (shots.size > 1) "◀ ▶  Switch    ·    $cancelLabel  Close"
                    else "$cancelLabel  Close"
                bottomBar.addView(
                    text(hint, px(26, scale), viewerMuted, type.bold, ctx).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                )
                root.addView(
                    bottomBar,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                b.setView(root)
            }

        val scale = uiScale(dialog.context)
        val (metricsW, metricsH) = hostMetrics(dialog.context)
        dialog.window?.let { window ->
            window.setLayout((metricsW * 0.96f).toInt(), (metricsH * 0.94f).toInt())
            val frame = surface(0xf50c0f16.toInt(), px(34, scale))
            frame.setStroke(px(2, scale), 0x38ffffff)
            window.setBackgroundDrawable(frame)
            window.setDimAmount(0.84f)
        }

        val maxDecode = maxOf(metricsW, metricsH).coerceIn(1024, 1920)
        loadForCurrent = {
            val reqIndex = index
            val reqGen = generation.incrementAndGet()
            val file = shots[reqIndex]
            val cap = Screenshots.caption(file)
            captionView.text = cap
            counterView.text = Screenshots.counter(reqIndex, shots.size)
            counterView.contentDescription = "Screenshot ${reqIndex + 1} of ${shots.size}"
            stageImage.contentDescription =
                Screenshots.viewerDescription(item.title, reqIndex, shots.size, cap)
            for (i in dotViews.indices) {
                val active = i == reqIndex
                dotViews[i].background =
                    surface(if (active) colors.accent else 0x4cffffff, px(99, scale))
            }
            statusView.text = "Loading…"
            statusView.visibility = View.VISIBLE
            home.loader.execute {
                if (closed.get() || generation.get() != reqGen) return@execute
                val bmp = Artwork.decode(file, maxDecode, lowRam = false)
                if (closed.get() || generation.get() != reqGen) {
                    bmp?.recycle()
                    return@execute
                }
                home.main.post {
                    if (closed.get() || generation.get() != reqGen || !dialog.isShowing) {
                        bmp?.recycle()
                        return@post
                    }
                    if (bmp != null) {
                        stageImage.setImageBitmap(bmp)
                        statusView.visibility = View.GONE
                    } else {
                        stageImage.setImageDrawable(null)
                        statusView.text = "Could not load screenshot"
                        statusView.visibility = View.VISIBLE
                    }
                }
            }
        }
        loadForCurrent?.invoke()

        dialog.setOnKeyListener { _, code, event ->
            when {
                code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_BUTTON_L1 -> {
                    if (event.action == KeyEvent.ACTION_DOWN && shots.size > 1) {
                        step(-1)
                    }
                    true
                }
                code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_BUTTON_R1 -> {
                    if (event.action == KeyEvent.ACTION_DOWN && shots.size > 1) {
                        step(1)
                    }
                    true
                }
                code == KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN && shots.size > 1) {
                        step(-1)
                    }
                    true
                }
                code == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN && shots.size > 1) {
                        step(1)
                    }
                    true
                }
                home.isCancel(code) &&
                    code != KeyEvent.KEYCODE_BACK &&
                    code != KeyEvent.KEYCODE_ESCAPE -> {
                    if (event.action == KeyEvent.ACTION_UP) {
                        dialog.dismiss()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun badges(game: Entry, progress: String) {
        val list =
            showDialog(stackOnTop = true) { b ->
                b.setTitle(game.title + "    " + progress)
                    .setMessage("Getting achievements…")
                    .setPositiveButton("Done", null)
            }
        val scale = uiScale(list.context)
        boundWindow(list, px(1440, scale), px(932, scale))
        val scrollStep = px(180, scale)
        list.setOnKeyListener { _, code, event ->
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val scroller =
                            findScrollView(list.findViewById<TextView>(android.R.id.message))
                        val dy = if (code == KeyEvent.KEYCODE_DPAD_UP) -scrollStep else scrollStep
                        if (ValueAnimator.areAnimatorsEnabled()) {
                            scroller?.smoothScrollBy(0, dy)
                        } else {
                            scroller?.scrollBy(0, dy)
                        }
                    }
                    true
                }
                else -> handle(list, code, event)
            }
        }
        home.achievements.list(
            game,
            { rows ->
                if (!list.isShowing) return@list
                list.setMessage(badgeLabels(rows, colors))
            },
        )
    }

    fun activityLog() {
        val summary = ActivityLog.summarize(home.prefs, home.browser.index)
        val nowMs = System.currentTimeMillis()
        lateinit var scroll: ScrollView
        val dialog =
            showDialog { b ->
                val ctx = b.context
                val scale = uiScale(ctx)

                val heading = text("Activity log", px(43, scale), colors.ink, type.heavy, ctx)
                heading.isAccessibilityHeading = true
                heading.setPadding(px(36, scale), px(24, scale), px(36, scale), px(18, scale))
                heading.setCompoundDrawablesRelative(
                    type.glyphs.drawable(home, "timer-duotone", colors.accentInk, px(48, scale)),
                    null,
                    null,
                    null,
                )
                heading.compoundDrawablePadding = px(20, scale)

                val body = column(ctx)
                body.setPadding(px(32, scale), px(6, scale), px(32, scale), px(20, scale))

                // Summary totals strip: Total time · Games played · Sessions
                val statsRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                fun statCard(value: String, caption: String, accentValue: Boolean, gapStart: Boolean) {
                    val card =
                        column(ctx).apply {
                            gravity = Gravity.CENTER
                            background =
                                surface(colors.tile, px(24, scale)).apply {
                                    setStroke(px(2, scale), this@Panels.colors.hairline)
                                }
                            setPadding(px(20, scale), px(22, scale), px(20, scale), px(20, scale))
                            isScreenReaderFocusable = true
                            contentDescription = "$caption: $value"
                        }
                    val v =
                        text(
                            value,
                            px(42, scale),
                            if (accentValue) colors.accentInk else colors.ink,
                            type.heavy,
                            ctx,
                        )
                    v.gravity = Gravity.CENTER
                    v.maxLines = 1
                    v.ellipsize = android.text.TextUtils.TruncateAt.END
                    val c = text(caption, px(26, scale), colors.muted, type.bold, ctx)
                    c.gravity = Gravity.CENTER
                    c.maxLines = 1
                    c.ellipsize = android.text.TextUtils.TruncateAt.END
                    c.setPadding(0, px(6, scale), 0, 0)
                    card.addView(v)
                    card.addView(c)
                    val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    if (gapStart) lp.marginStart = px(16, scale)
                    statsRow.addView(card, lp)
                }

                val totalTimeText =
                    if (summary.totalPlaytimeMs > 0L) {
                        PlaySession.formatPlaytime(summary.totalPlaytimeMs)
                    } else {
                        "0m"
                    }
                statCard(totalTimeText, "Total time", accentValue = true, gapStart = false)
                statCard(
                    summary.gamesPlayed.toString(),
                    if (summary.gamesPlayed == 1) "Game played" else "Games played",
                    accentValue = false,
                    gapStart = true,
                )
                statCard(
                    summary.totalSessions.toString(),
                    if (summary.totalSessions == 1) "Session" else "Sessions",
                    accentValue = false,
                    gapStart = true,
                )
                body.addView(
                    statsRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )

                fun addSectionTitle(label: String) {
                    val header = text(label, px(34, scale), colors.ink, type.heavy, ctx)
                    header.isAccessibilityHeading = true
                    header.setPadding(px(6, scale), px(30, scale), px(6, scale), px(12, scale))
                    body.addView(header)
                }

                fun addEntryRow(
                    primary: String,
                    secondary: String,
                    rightPrimary: String,
                    rightSecondary: String,
                    accentRight: Boolean,
                    description: String,
                ) {
                    val row =
                        LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background =
                                surface(colors.tile, px(22, scale)).apply {
                                    setStroke(px(2, scale), this@Panels.colors.hairline)
                                }
                            setPadding(px(26, scale), px(18, scale), px(26, scale), px(18, scale))
                            isScreenReaderFocusable = true
                            contentDescription = description
                        }
                    val leftCol = column(ctx)
                    val titleView = text(primary, px(31, scale), colors.ink, type.bold, ctx)
                    titleView.maxLines = 1
                    titleView.ellipsize = android.text.TextUtils.TruncateAt.END
                    leftCol.addView(titleView)
                    if (secondary.isNotEmpty()) {
                        val subView = text(secondary, px(25, scale), colors.muted, type.regular, ctx)
                        subView.maxLines = 1
                        subView.ellipsize = android.text.TextUtils.TruncateAt.END
                        subView.setPadding(0, px(4, scale), 0, 0)
                        leftCol.addView(subView)
                    }
                    val leftLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    leftLp.marginEnd = px(20, scale)
                    row.addView(leftCol, leftLp)

                    val rightCol = column(ctx).apply { gravity = Gravity.END }
                    val rpView =
                        text(
                            rightPrimary,
                            px(31, scale),
                            if (accentRight) colors.accentInk else colors.ink,
                            type.heavy,
                            ctx,
                        )
                    rpView.gravity = Gravity.END
                    rpView.maxLines = 1
                    rightCol.addView(rpView)
                    if (rightSecondary.isNotEmpty()) {
                        val rsView =
                            text(rightSecondary, px(24, scale), colors.muted, type.regular, ctx)
                        rsView.gravity = Gravity.END
                        rsView.maxLines = 1
                        rsView.setPadding(0, px(4, scale), 0, 0)
                        rightCol.addView(rsView)
                    }
                    row.addView(
                        rightCol,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                    val rowLp =
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                    rowLp.bottomMargin = px(12, scale)
                    body.addView(row, rowLp)
                }

                if (summary.mostPlayed.isEmpty() && summary.recentSessions.isEmpty()) {
                    val empty =
                        text(
                            "No play sessions recorded yet. Launch any game or app to start" +
                                " tracking your playtime.",
                            px(32, scale),
                            colors.muted,
                            type.regular,
                            ctx,
                        )
                    empty.gravity = Gravity.CENTER
                    empty.setPadding(px(28, scale), px(54, scale), px(28, scale), px(42, scale))
                    body.addView(empty)
                } else {
                    if (summary.mostPlayed.isNotEmpty()) {
                        addSectionTitle("Most played")
                        val topLimit = 15
                        for ((i, stat) in summary.mostPlayed.take(topLimit).withIndex()) {
                            val timeLabel =
                                if (stat.playtimeMs > 0L) PlaySession.formatPlaytime(stat.playtimeMs)
                                else "<1m"
                            val countLabel =
                                when (stat.playCount) {
                                    0 -> ""
                                    1 -> "1 session"
                                    else -> "${stat.playCount} sessions"
                                }
                            val desc =
                                buildString {
                                    append("${i + 1}. ${stat.title}")
                                    if (stat.system.isNotEmpty()) append(", ${stat.system}")
                                    append(", $timeLabel")
                                    if (countLabel.isNotEmpty()) append(", $countLabel")
                                }
                            addEntryRow(
                                primary = stat.title,
                                secondary = stat.system,
                                rightPrimary = timeLabel,
                                rightSecondary = countLabel,
                                accentRight = true,
                                description = desc,
                            )
                        }
                        if (summary.mostPlayed.size > topLimit) {
                            val extra = summary.mostPlayed.size - topLimit
                            val more =
                                text(
                                    "+ $extra more ${if (extra == 1) "title" else "titles"}",
                                    px(26, scale),
                                    colors.muted,
                                    type.bold,
                                    ctx,
                                )
                            more.setPadding(px(8, scale), px(4, scale), px(8, scale), px(8, scale))
                            body.addView(more)
                        }
                    }

                    if (summary.recentSessions.isNotEmpty()) {
                        addSectionTitle("Recent sessions")
                        val recentLimit = 50
                        for (session in summary.recentSessions.take(recentLimit)) {
                            val whenText = ActivityLog.formatSessionTime(session.startedAt, nowMs)
                            val sub =
                                listOf(whenText, session.system)
                                    .filter { it.isNotEmpty() }
                                    .joinToString("  ·  ")
                            val dur = PlaySession.formatPlaytime(session.durationMs)
                            val desc =
                                buildString {
                                    append(session.title)
                                    if (sub.isNotEmpty()) append(", $sub")
                                    append(", $dur")
                                }
                            addEntryRow(
                                primary = session.title,
                                secondary = sub,
                                rightPrimary = dur,
                                rightSecondary = "",
                                accentRight = false,
                                description = desc,
                            )
                        }
                    }
                }

                scroll = ScrollView(ctx)
                scroll.addView(body)
                scroll.setDefaultFocusHighlightEnabled(false)
                scroll.setFocusable(false)
                scroll.setVerticalScrollBarEnabled(true)

                b.setCustomTitle(heading)
                    .setView(scroll)
                    .setPositiveButton("Close", null)
            }

        val scale = uiScale(dialog.context)
        val hasActivity = summary.mostPlayed.isNotEmpty() || summary.recentSessions.isNotEmpty()
        boundWindow(
            dialog,
            px(1480, scale),
            if (hasActivity) px(920, scale) else ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        val closeButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        closeButton?.post { if (dialog.isShowing) closeButton.requestFocusFromTouch() }
        val scrollStep = px(180, scale)
        val pageStep = px(480, scale)
        dialog.setOnKeyListener { _, code, event ->
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val dy = if (code == KeyEvent.KEYCODE_DPAD_UP) -scrollStep else scrollStep
                        if (ValueAnimator.areAnimatorsEnabled()) {
                            scroll.smoothScrollBy(0, dy)
                        } else {
                            scroll.scrollBy(0, dy)
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_BUTTON_L1,
                KeyEvent.KEYCODE_BUTTON_L2,
                KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_BUTTON_R1,
                KeyEvent.KEYCODE_BUTTON_R2,
                KeyEvent.KEYCODE_PAGE_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val up =
                            code == KeyEvent.KEYCODE_BUTTON_L1 ||
                                code == KeyEvent.KEYCODE_BUTTON_L2 ||
                                code == KeyEvent.KEYCODE_PAGE_UP
                        val dy = if (up) -pageStep else pageStep
                        if (ValueAnimator.areAnimatorsEnabled()) {
                            scroll.smoothScrollBy(0, dy)
                        } else {
                            scroll.scrollBy(0, dy)
                        }
                    }
                    true
                }
                else -> handle(dialog, code, event)
            }
        }
    }

    fun updateAvailable(current: UpdateCheck.SemVer, release: UpdateCheck.Release) {
        lateinit var scroll: ScrollView
        val dialog =
            showDialog { b ->
                val ctx = b.context
                val scale = uiScale(ctx)
                val root = column(ctx)
                root.setPadding(px(42, scale), px(34, scale), px(42, scale), px(16, scale))

                val heading = text("Update available", px(48, scale), colors.ink, type.heavy, ctx)
                heading.isAccessibilityHeading = true
                root.addView(heading)

                val versions =
                    text(
                        "KiraKira $current  →  ${release.version}",
                        px(34, scale),
                        colors.accentInk,
                        type.bold,
                        ctx,
                    )
                versions.contentDescription =
                    "Current version $current, new version ${release.version}"
                versions.setPadding(0, px(8, scale), 0, px(18, scale))
                root.addView(versions)

                val notesColumn = column(ctx)
                notesColumn.setPadding(0, 0, px(12, scale), px(8, scale))
                if (release.apkUrl == null) {
                    val fallback =
                        text(
                            "Direct APK download wasn’t found on this release. Open the release page to download.",
                            px(30, scale),
                            colors.muted,
                            type.bold,
                            ctx,
                        )
                    fallback.setPadding(0, 0, 0, px(18, scale))
                    notesColumn.addView(fallback)
                }
                val notes =
                    text(
                        release.formattedNotes,
                        px(32, scale),
                        colors.ink,
                        type.regular,
                        ctx,
                    )
                notes.isScreenReaderFocusable = true
                notesColumn.addView(notes)

                scroll = ScrollView(ctx)
                scroll.addView(notesColumn)
                scroll.setDefaultFocusHighlightEnabled(false)
                scroll.isFocusable = false
                scroll.isVerticalScrollBarEnabled = true
                root.addView(
                    scroll,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f,
                    ),
                )

                b.setView(root).setNegativeButton("Later", null)
                if (release.apkUrl != null) {
                    b.setPositiveButton("Download APK") { _, _ ->
                        openReleaseUrl(release.apkUrl, release.tagName, allowDownloadHost = true)
                    }
                        .setNeutralButton("Release page") { _, _ ->
                            openReleaseUrl(release.htmlUrl, release.tagName, allowDownloadHost = false)
                        }
                } else {
                    b.setPositiveButton("Release page") { _, _ ->
                        openReleaseUrl(release.htmlUrl, release.tagName, allowDownloadHost = false)
                    }
                }
            }
        val scale = uiScale(dialog.context)
        boundWindow(dialog, px(1400, scale))
        val actions =
            listOfNotNull(
                dialog.getButton(DialogInterface.BUTTON_NEUTRAL),
                dialog.getButton(DialogInterface.BUTTON_NEGATIVE),
                dialog.getButton(DialogInterface.BUTTON_POSITIVE),
            ).filter { it.visibility == View.VISIBLE }
        val initial =
            dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.takeIf {
                it.visibility == View.VISIBLE
            } ?: actions.firstOrNull()
        initial?.post { if (dialog.isShowing) initial.requestFocusFromTouch() }
        val scrollStep = px(180, scale)
        dialog.setOnKeyListener { _, code, event ->
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN && actions.isNotEmpty()) {
                        val index = actions.indexOfFirst { it.hasFocus() }.coerceAtLeast(0)
                        val step = if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                        actions[(index + step).coerceIn(actions.indices)].requestFocusFromTouch()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val dy = if (code == KeyEvent.KEYCODE_DPAD_UP) -scrollStep else scrollStep
                        if (ValueAnimator.areAnimatorsEnabled()) {
                            scroll.smoothScrollBy(0, dy)
                        } else {
                            scroll.scrollBy(0, dy)
                        }
                    }
                    true
                }
                else -> handle(dialog, code, event)
            }
        }
    }

    private fun openReleaseUrl(url: String, expectedTag: String, allowDownloadHost: Boolean) {
        val trusted =
            if (allowDownloadHost) UpdateCheck.isTrustedDownloadUrl(url, expectedTag)
            else UpdateCheck.isTrustedReleaseUrl(url, expectedTag)
        if (!trusted) {
            home.message("Blocked untrusted release link.")
            return
        }
        try {
            home.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            home.message("No browser is available to open this link.")
        } catch (_: SecurityException) {
            home.message("Android blocked opening this link.")
        }
    }

    fun disconnect() {
        showDialog { b ->
            b.setTitle("Disconnect RetroAchievements?")
                .setMessage("Remove the account from KiraKira on this device.")
                .setPositiveButton("Disconnect") { _, _ -> home.achievements.disconnect() }
                .setNegativeButton("Cancel", null)
        }.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus()
    }

    fun signin() {
        lateinit var user: EditText
        lateinit var key: EditText
        val dialog =
            showDialog { b ->
                val ctx = b.context
                val fields = LinearLayout(ctx)
                fields.orientation = LinearLayout.VERTICAL
                user = input("Username", ctx)
                key = input("Web API key", ctx)
                key.setInputType(
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                )
                user.setText(home.achievements.account.username())
                fields.addView(user)
                fields.addView(key)
                b.setTitle("RetroAchievements")
                    .setView(fields)
                    .setPositiveButton("Connect", null)
                    .setNegativeButton("Cancel", null)
            }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        ok.setOnClickListener {
            if (!dialog.isShowing) return@setOnClickListener
            val username = user.text.toString().trim()
            val apiKey = key.text.toString().trim()
            user.error = null
            key.error = null
            if (username.isEmpty()) {
                user.error = "Enter a username"
                user.requestFocus()
                return@setOnClickListener
            }
            if (apiKey.isEmpty()) {
                key.error = "Enter a Web API key"
                key.requestFocus()
                return@setOnClickListener
            }
            dialog.dismiss()
            home.achievements.connect(username, apiKey)
        }
        key.setOnEditorActionListener { _, _, _ ->
            ok.performClick()
            true
        }
        val firstEmpty = if (user.text.isNullOrBlank()) user else key
        firstEmpty.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    fun steamGridDbSignin() {
        lateinit var key: EditText
        val dialog =
            showDialog { b ->
                val ctx = b.context
                val fields = LinearLayout(ctx)
                fields.orientation = LinearLayout.VERTICAL
                key = input("SteamGridDB API key", ctx)
                key.setInputType(
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                )
                fields.addView(key)
                b.setTitle("SteamGridDB")
                    .setView(fields)
                    .setPositiveButton("Connect", null)
                    .setNegativeButton("Cancel", null)
            }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        ok.setOnClickListener {
            if (!dialog.isShowing) return@setOnClickListener
            val apiKey = key.text.toString().trim()
            key.error = null
            if (apiKey.isEmpty()) {
                key.error = "Enter an API key"
                key.requestFocus()
                return@setOnClickListener
            }
            dialog.dismiss()
            home.scraper.connectSteamGridDb(apiKey)
        }
        key.setOnEditorActionListener { _, _, _ ->
            ok.performClick()
            true
        }
        key.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    fun steamGridDbManage() {
        choices(
            "SteamGridDB",
            listOf(
                Choice("pencil-simple", "Change API key", ::steamGridDbSignin),
                Choice(
                    "link-break-bold",
                    "Disconnect SteamGridDB",
                    action = {
                        showDialog { b ->
                            b.setTitle("Disconnect SteamGridDB?")
                                .setMessage("Remove the SteamGridDB API key from this device.")
                                .setPositiveButton("Disconnect") { _, _ ->
                                    home.scraper.disconnectSteamGridDb()
                                }
                                .setNegativeButton("Cancel", null)
                        }.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus()
                    },
                ),
            ),
        )
    }

    fun screenScraperSignin() {
        lateinit var user: EditText
        lateinit var pass: EditText
        lateinit var devId: EditText
        lateinit var devPass: EditText
        val dialog =
            showDialog { b ->
                val ctx = b.context
                val fields = LinearLayout(ctx)
                fields.orientation = LinearLayout.VERTICAL
                user = input("Username", ctx)
                pass = input("Password", ctx)
                pass.setInputType(
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                )
                devId = input("Developer ID", ctx)
                devPass = input("Developer password", ctx)
                devPass.setInputType(
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                )
                user.setText(home.scraper.account.screenScraperUsername())
                devId.setText(home.scraper.account.screenScraperDevId())
                fields.addView(user)
                fields.addView(pass)
                fields.addView(devId)
                fields.addView(devPass)
                val scroll = ScrollView(ctx)
                scroll.addView(fields)
                b.setTitle("ScreenScraper")
                    .setView(scroll)
                    .setPositiveButton("Connect", null)
                    .setNegativeButton("Cancel", null)
            }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        ok.setOnClickListener {
            if (!dialog.isShowing) return@setOnClickListener
            val username = user.text.toString().trim()
            val password = pass.text.toString().trim()
            val dev = devId.text.toString().trim()
            val devPassword = devPass.text.toString().trim()
            user.error = null
            pass.error = null
            devId.error = null
            devPass.error = null
            if (username.isEmpty()) {
                user.error = "Enter a username"
                user.requestFocus()
                return@setOnClickListener
            }
            if (password.isEmpty()) {
                pass.error = "Enter a password"
                pass.requestFocus()
                return@setOnClickListener
            }
            if (dev.isEmpty()) {
                devId.error = "Enter a developer ID"
                devId.requestFocus()
                return@setOnClickListener
            }
            if (devPassword.isEmpty()) {
                devPass.error = "Enter a developer password"
                devPass.requestFocus()
                return@setOnClickListener
            }
            dialog.dismiss()
            home.scraper.connectScreenScraper(username, password, dev, devPassword)
        }
        devPass.setOnEditorActionListener { _, _, _ ->
            ok.performClick()
            true
        }
        val firstEmpty = if (user.text.isNullOrBlank()) user else pass
        firstEmpty.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    fun screenScraperManage() {
        choices(
            "ScreenScraper",
            listOf(
                Choice("pencil-simple", "Change account", ::screenScraperSignin),
                Choice(
                    "link-break-bold",
                    "Disconnect ScreenScraper",
                    action = {
                        showDialog { b ->
                            b.setTitle("Disconnect ScreenScraper?")
                                .setMessage("Remove the ScreenScraper account from this device.")
                                .setPositiveButton("Disconnect") { _, _ ->
                                    home.scraper.disconnectScreenScraper()
                                }
                                .setNegativeButton("Cancel", null)
                        }.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus()
                    },
                ),
            ),
        )
    }

    companion object {
        private const val MAX_STRIP_THUMBS = 24

        internal fun surface(tint: Int, radius: Int): GradientDrawable {
            val shape = GradientDrawable()
            shape.setColor(tint)
            shape.setCornerRadius(radius.toFloat())
            return shape
        }

        internal fun style(
            button: Button?,
            tint: Int,
            colors: Palette,
            type: Studio,
            scale: Float = 1f,
        ) {
            if (button == null) return
            val s = scale.coerceAtLeast(0.55f)
            button.typeface = type.bold
            button.setTextColor(colors.ink)
            button.setAllCaps(false)
            button.setTextSize(TypedValue.COMPLEX_UNIT_PX, 33f * s)
            val states = StateListDrawable()
            states.addState(
                intArrayOf(android.R.attr.state_pressed),
                surface(colors.buttonPress, 999),
            )
            states.addState(
                intArrayOf(android.R.attr.state_focused),
                surface(colors.buttonFocus, 999),
            )
            states.addState(intArrayOf(), surface(tint, 999))
            button.background = states
            val hPad = Math.round(44 * s).coerceAtLeast(16)
            val vPad = Math.round(16 * s).coerceAtLeast(8)
            button.setPadding(hPad, vPad, hPad, vPad)
            button.minimumWidth = Math.round(176 * s).coerceAtLeast(96)
            val hMargin = Math.round(10 * s).coerceAtLeast(4)
            val vMargin = Math.round(4 * s).coerceAtLeast(2)
            (button.layoutParams as? ViewGroup.MarginLayoutParams)?.setMargins(
                hMargin,
                vMargin,
                hMargin,
                vMargin,
            )
            (button.parent as? View)?.setDefaultFocusHighlightEnabled(false)
            button.setDefaultFocusHighlightEnabled(false)
        }

        fun decorate(
            dialog: AlertDialog,
            colors: Palette,
            type: Studio,
            scale: Float = 1f,
        ) {
            val window = dialog.window ?: return
            val s = scale.coerceAtLeast(0.55f)
            val panel = surface(colors.panel, Math.round(54 * s).coerceAtLeast(24))
            panel.setStroke(Math.round(3 * s).coerceAtLeast(2), colors.color(Color.WHITE, 0x34ffffff))
            val hPad = Math.round(28 * s).coerceAtLeast(12)
            val topPad = Math.round(20 * s).coerceAtLeast(10)
            val botPad = Math.round(22 * s).coerceAtLeast(10)
            panel.setPadding(hPad, topPad, hPad, botPad)
            window.setBackgroundDrawable(panel)
            window.setDimAmount(.38f)
            style(dialog.getButton(-1), colors.buttonPrimary, colors, type, s)
            style(dialog.getButton(-2), colors.buttonSecondary, colors, type, s)
            style(dialog.getButton(-3), colors.buttonSecondary, colors, type, s)
            val description = dialog.findViewById<TextView>(android.R.id.message)
            if (description != null) {
                description.setTextColor(colors.ink)
                description.setLineSpacing(3f * s, 1.07f)
                description.typeface = type.regular
                description.setTextSize(TypedValue.COMPLEX_UNIT_PX, 33f * s)
            }
        }

        fun badgeLabels(rows: String, colors: Palette): SpannableString {
            val labels = SpannableString(rows)
            var start = 0
            while (start < rows.length) {
                val end = rows.indexOf('\n', start)
                if (end < 0) break
                val ink = if (rows[start] == '✓') colors.accentInk else colors.ink
                labels.setSpan(ForegroundColorSpan(ink), start, end, 0)
                labels.setSpan(StyleSpan(Typeface.BOLD), start, end, 0)
                val next = rows.indexOf("\n\n", end)
                if (next < 0) break
                start = next + 2
            }
            return labels
        }
    }

    fun nowPlaying(initialSelection: Int = 0) {
        val sessions = home.nowPlaying.sessions()
        if (sessions.isEmpty()) {
            home.message("No suspended games right now.")
            return
        }
        val enhanced = ShizukuBridge.isReadyCached()
        val nowWall = System.currentTimeMillis()
        var selected = initialSelection.coerceIn(sessions.indices)
        lateinit var dialog: AlertDialog
        lateinit var adapter: ArrayAdapter<SuspendedGame>
        lateinit var listView: ListView

        lateinit var hint: TextView
        val preview = home.sessionPreviewHost?.let { SessionPreview(home, it, colors, type) }
        val icons = mutableMapOf<String, Bitmap>()
        fun updateSelection() {
            val current = sessions[selected]
            val action = if (current.isRom) "Resume" else "Return to app"
            val close = if (enhanced) "Close" else "Manage"
            hint.text = "${home.buttons.confirm}  $action     X  $close     ${home.buttons.cancel}  Back"
            preview?.show(current, icons[current.entryKey])
            adapter.notifyDataSetChanged()
        }

        fun close(index: Int) {
            dialog.dismiss()
            home.quickKill(sessions[index]) {
                if (!home.nowPlaying.isEmpty()) nowPlaying(index)
            }
        }

        fun options(index: Int) {
            selected = index
            updateSelection()
            nowPlayingItemOptions(sessions[index], dialog) { close(index) }
        }

        dialog =
            showDialog(onDismiss = {
                preview?.remove()
                if (switcher === dialog) {
                    switcher = null
                    refreshSwitcher = null
                }
            }) { b ->
                val ctx = b.context
                val scale = panelScale(ctx)
                val root = column(ctx)
                val header =
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(px(36, scale), px(24, scale), px(30, scale), px(12, scale))
                    }
                val heading =
                    text(
                        if (sessions.size == 1) "Now playing" else "Now playing  ·  ${sessions.size}",
                        panelText(ctx, 54, scale),
                        colors.ink,
                        type.heavy,
                        ctx,
                    )
                heading.isAccessibilityHeading = true
                header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
                val optionsButton = Button(ctx).apply {
                    text = "Y   Options"
                    contentDescription = "Session options"
                    isFocusable = false
                    style(this, colors.buttonSecondary, colors, type, scale)
                    minHeight = touchSize(ctx)
                    setOnClickListener { options(selected) }
                }
                header.addView(optionsButton)
                root.addView(header)

                val list = ListView(ctx)
                listView = list
                adapter =
                    object :
                        ArrayAdapter<SuspendedGame>(
                            ctx,
                            android.R.layout.simple_list_item_1,
                            sessions,
                        ) {
                        override fun getView(i: Int, convertView: View?, parent: ViewGroup): View {
                            val session = sessions[i]
                            val row =
                                LinearLayout(ctx).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = Gravity.CENTER_VERTICAL
                                    setPadding(px(28, scale), px(18, scale), px(22, scale), px(18, scale))
                                    background =
                                        if (i == selected) surface(colors.selection, px(30, scale))
                                        else null
                                }
                            val artBitmap = icons[session.entryKey]
                            val iconBox = px(122, scale)
                            row.isSelected = i == selected
                            row.isActivated = i == selected
                            if (artBitmap != null) {
                                val thumb =
                                    ImageView(ctx).apply {
                                        scaleType = ImageView.ScaleType.CENTER_CROP
                                        setImageBitmap(artBitmap)
                                        background = surface(colors.tile, px(18, scale))
                                        clipToOutline = true
                                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                    }
                                val lp = LinearLayout.LayoutParams(iconBox, iconBox)
                                lp.marginEnd = px(22, scale)
                                row.addView(thumb, lp)
                            } else {
                                val glyphView =
                                    ImageView(ctx).apply {
                                        setImageDrawable(
                                            type.glyphs.drawable(
                                                home,
                                                "game-controller",
                                                iconColor("game-controller"),
                                                px(44, scale),
                                            )
                                        )
                                        scaleType = ImageView.ScaleType.FIT_CENTER
                                        val pad = px(16, scale)
                                        setPadding(pad, pad, pad, pad)
                                        background = surface(colors.buttonSecondary, px(18, scale))
                                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                    }
                                val lp = LinearLayout.LayoutParams(iconBox, iconBox)
                                lp.marginEnd = px(22, scale)
                                row.addView(glyphView, lp)
                            }
                            val copy = column(ctx)
                            val titleView =
                                text(session.title, panelText(ctx, 43, scale), colors.ink, type.bold, ctx).apply {
                                    maxLines = 2
                                    ellipsize = TextUtils.TruncateAt.END
                                }
                            copy.addView(titleView)
                            val sub = NowPlaying.formatSessionSubtitle(session, nowWall)
                            if (sub.isNotEmpty()) {
                                copy.addView(
                                    text(sub, panelText(ctx, 33, scale), colors.muted, type.regular, ctx).apply {
                                        maxLines = 2
                                        ellipsize = TextUtils.TruncateAt.END
                                        setPadding(0, px(4, scale), 0, 0)
                                    }
                                )
                            }
                            row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
                            val closeBtn =
                                ImageView(ctx).apply {
                                    setImageDrawable(
                                        type.glyphs.drawable(
                                            home,
                                            "x-bold",
                                            iconColor("x-bold"),
                                            px(48, scale),
                                        )
                                    )
                                    scaleType = ImageView.ScaleType.FIT_CENTER
                                    val pad = px(28, scale)
                                    setPadding(pad, pad, pad, pad)
                                    background = surface(colors.buttonSecondary, 999)
                                    isFocusable = false
                                    isFocusableInTouchMode = false
                                    contentDescription =
                                        if (enhanced) "Close ${session.title}"
                                        else "Close or dismiss ${session.title}"
                                    setOnClickListener { close(i) }
                                }
                            val closeSize = maxOf(touchSize(ctx), px(106, scale))
                            val closeLp = LinearLayout.LayoutParams(closeSize, closeSize)
                            closeLp.marginStart = px(14, scale)
                            row.addView(closeBtn, closeLp)
                            row.contentDescription =
                                if (sub.isNotEmpty()) "${session.title}, $sub" else session.title
                            return row
                        }
                    }
                list.adapter = adapter
                list.setSelector(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
                list.divider = null
                list.isFocusable = true
                list.setSelection(selected)
                list.setPadding(px(10, scale), px(4, scale), px(10, scale), px(8, scale))
                list.setOnItemClickListener { _, _, position, _ ->
                    if (position in sessions.indices) {
                        dialog.dismiss()
                        home.resumeSuspended(sessions[position])
                    }
                }
                list.setOnItemLongClickListener { _, _, position, _ ->
                    if (position in sessions.indices) {
                        options(position)
                    }
                    true
                }
                root.addView(
                    list,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f,
                    ),
                )

                hint = text("", panelText(ctx, 34, scale), colors.muted, type.bold, ctx).apply {
                    gravity = Gravity.CENTER
                    setPadding(px(12, scale), px(26, scale), px(12, scale), px(22, scale))
                }
                root.addView(hint)
                b.setView(root)
            }
        val scale = panelScale(dialog.context)
        boundWindow(dialog, px(1220, scale))
        for (session in sessions) {
            val entry = if (home.browser.loaded()) home.browser.index[session.entryKey] else null
            val tile = entry?.let(home.art::tile)
            if (tile != null) {
                icons[session.entryKey] = tile
                continue
            }
            home.loader.execute {
                val image = entry?.let { Artwork.decode(home.art.coverFile(it), 384) }
                    ?: Artwork.appIcon(home, session.packageName)
                    ?: return@execute
                home.main.post {
                    if (dialog.isShowing) {
                        icons[session.entryKey] = image
                        updateSelection()
                    }
                }
            }
        }
        switcher = dialog
        refreshSwitcher = {
            val current = home.nowPlaying.sessions()
            if (dialog.isShowing && current != sessions) {
                val next = current.indexOfFirst { it.entryKey == sessions[selected].entryKey }
                dismiss()
                if (current.isNotEmpty()) nowPlaying(if (next >= 0) next else selected)
            }
        }
        updateSelection()
        listView.requestFocus()
        listView.setSelection(selected)
        dialog.setOnKeyListener { _, code, event ->
            when {
                code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val delta = if (code == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                        selected = Math.floorMod(selected + delta, sessions.size)
                        updateSelection()
                        if (ValueAnimator.areAnimatorsEnabled()) {
                            listView.smoothScrollToPosition(selected)
                        } else {
                            listView.setSelection(selected)
                        }
                    }
                    true
                }
                home.isConfirm(code) -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        val picked = sessions[selected]
                        dialog.dismiss()
                        home.main.post { home.resumeSuspended(picked) }
                    }
                    true
                }
                code == KeyEvent.KEYCODE_BUTTON_X -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        close(selected)
                    }
                    true
                }
                code == KeyEvent.KEYCODE_BUTTON_Y -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        options(selected)
                    }
                    true
                }
                else -> handle(dialog, code, event)
            }
        }
    }

    private fun nowPlayingItemOptions(session: SuspendedGame, parent: AlertDialog, close: () -> Unit) {
        val enhanced = ShizukuBridge.isReadyCached()
        val liveEntry = if (home.browser.loaded()) home.browser.index[session.entryKey] else null
        val options = buildList {
            add(Choice("game-controller", if (session.isRom) "Resume" else "Return to app", {
                parent.dismiss()
                home.resumeSuspended(session)
            }))
            if (liveEntry != null && session.isRom) {
                add(Choice("arrows-clockwise", "Launch again", {
                    parent.dismiss()
                    home.launchFresh(liveEntry)
                }))
            }
            if (enhanced) {
                add(Choice("x-bold", closeLabel(session), close))
            } else {
                add(Choice("sliders-horizontal", "App info (Force stop)", {
                    parent.dismiss()
                    home.openAppSettingsForPackage(session.packageName)
                }))
                add(Choice("minus-circle", "Dismiss from Now playing", {
                    parent.dismiss()
                    home.dismissSuspended(session.entryKey)
                }))
            }
            add(Choice("sparkle-duotone", "Enhanced access", {
                parent.dismiss()
                home.pages.enhancedAccess()
            }))
            val snapshot = home.nowPlaying.sessions()
            if (snapshot.size > 1) {
                val action = if (enhanced) "Close all" else "Clear all"
                add(Choice("trash", action, {
                    val warning = if (enhanced) "Unsaved progress may be lost." else "Apps will keep running."
                    val companions = if (enhanced && NowPlaying.closeCompanionOnQuit(home.prefs)) {
                        snapshot.flatMap { it.companionPackages }.distinct().size
                    } else 0
                    val extra = if (companions > 0) " Includes companion apps ($companions)." else ""
                    choices(
                        "$action ${snapshot.size} sessions?",
                        listOf(
                            Choice("arrow-left-bold", "Cancel", {}),
                            Choice("trash", action, {
                                parent.dismiss()
                                home.quickKillAll(snapshot, enhanced)
                            }),
                        ),
                        stackOnTop = true,
                        description = warning + extra,
                    )
                }))
            }
        }
        choices(session.title, options, stackOnTop = true)
    }

    fun closeGameFallback(session: SuspendedGame) {
        val options =
            listOf(
                Choice("sliders-horizontal", "App info (Force stop)", {
                    home.openAppSettingsForPackage(session.packageName)
                }),
                Choice("minus-circle", "Dismiss from Now Playing", {
                    home.dismissSuspended(session.entryKey)
                }),
                Choice("sparkle-duotone", "Set up Enhanced access", {
                    home.pages.enhancedAccess()
                }),
            )
        choices("Close ${session.title}", options)
    }

    fun aboutAccess() {
        showDialog { b ->
            b.setTitle("Enhanced access")
                .setMessage(
                    "Resume works without setup. Enhanced access also lets you close games and " +
                        "find emulators opened outside KiraKira.\n\n" +
                        "Compatible AYN and Retroid handhelds connect automatically. On other devices, " +
                        "install and start Shizuku, then grant KiraKira permission."
                )
                .setPositiveButton("Done", null)
        }
    }

    fun librarySetup(detected: List<LibraryRoots.DetectedRoot> = emptyList()) {
        val primary = LibraryRoots.readPrimary(home.prefs)
        val extras = LibraryRoots.readExtra(home.prefs)
        val options = mutableListOf<Choice>()
        val primaryLabel =
            if (primary != null) "Primary ROM folder: ${Screenshots.shortFolderLabel(primary)}"
            else "Primary ROM folder: Auto-detect"
        options.add(
            Choice("folder-open-fill", primaryLabel, { home.pickPrimaryRomFolder() }, active = true)
        )
        if (primary != null) {
            options.add(
                Choice("arrows-clockwise", "Reset primary to Auto-detect", {
                    home.setPrimaryRomFolder(null)
                    home.openLibrarySetup()
                })
            )
        }
        options.add(
            Choice("folder-simple-plus", "Add extra ROM folder (SD / internal)", {
                home.pickExtraRomFolder()
            })
        )
        for (extra in extras) {
            options.add(
                Choice("minus-circle", "Remove extra: ${Screenshots.shortFolderLabel(extra)}", {
                    home.removeExtraRomFolder(extra)
                    home.openLibrarySetup()
                })
            )
        }
        for (candidate in detected) {
            val path = candidate.dir.absolutePath
            val alreadyPrimary = primary != null && File(primary).absolutePath == path
            val alreadyExtra = extras.any { File(it).absolutePath == path }
            if (alreadyPrimary || alreadyExtra) continue
            options.add(
                Choice("folder-open", "Use detected: ${candidate.label}", {
                    if (primary == null) home.setPrimaryRomFolder(path)
                    else home.addExtraRomFolder(path)
                })
            )
        }
        options.add(
            Choice("arrows-clockwise", "Rescan library now", {
                if (android.os.Environment.isExternalStorageManager()) home.scan()
                else home.requestFileAccess()
            })
        )
        choices("ROM folders & setup", options)
    }
}
