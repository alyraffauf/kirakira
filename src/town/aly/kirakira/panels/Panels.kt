package town.aly.kirakira

import android.animation.ValueAnimator
import android.content.*
import android.database.ContentObserver
import android.graphics.*
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.widget.*
import java.io.File
import java.util.*
import town.aly.kirakira.PanelStyle.listSelector
import town.aly.kirakira.PanelStyle.style
import town.aly.kirakira.PanelStyle.surface

class Panels(private val home: Home) : PanelWindow(home) {
    override val buttons get() = home.buttons
    override val buttonStyle get() = home.buttonStyle

    override fun play(item: Entry, session: SuspendedGame?) {
        when {
            session != null -> home.games.resumeSuspended(session)
            item === home.browser.highlighted() -> home.launch()
            else -> home.message("Library refreshed. Choose the game again.")
        }
    }

    // WindowManager.LayoutParams.TYPE_PRESENTATION is hidden; sheets shown with the
    // Presentation's window context must use its matching window type.
    private val WINDOW_TYPE_PRESENTATION = 2037
    private val stack = SheetStack<ConsoleSheet>()
    private var switcher: ConsoleSheet? = null
    private var refreshSwitcher: (() -> Unit)? = null
    private var quickDialog: ConsoleSheet? = null
    private var quickCloseKeyDown = false
    private var refreshQuick: (() -> Unit)? = null

    fun sessionsChanged() {
        refreshSwitcher?.invoke()
    }

    fun hardwareChanged() {
        refreshQuick?.invoke()
    }

    fun connectionChanged() {
        refreshQuick?.invoke()
    }

    fun isQuickControlsOpen(): Boolean = quickDialog?.isShowing == true

    fun open(): Boolean = stack.all().any { it.isShowing }

    fun dismiss() {
        for (sheet in stack.clear()) {
            sheet.dismiss()
        }
    }

    fun forward(event: KeyEvent): Boolean {
        val dialog = stack.top() ?: return false
        val code = event.keyCode
        val directional =
            event.action == KeyEvent.ACTION_DOWN &&
                (code == KeyEvent.KEYCODE_DPAD_UP ||
                    code == KeyEvent.KEYCODE_DPAD_DOWN ||
                    code == KeyEvent.KEYCODE_DPAD_LEFT ||
                    code == KeyEvent.KEYCODE_DPAD_RIGHT)
        if (!directional) return dialog.dispatchKeyEvent(event)
        val list = findListView(dialog.window?.decorView)
        val beforeItem = list?.selectedItemPosition ?: -1
        val beforeFocus = dialog.currentFocus
        val scroller =
            findScrollView(beforeFocus)
                ?: findAnyScrollView(dialog.window?.decorView)
        val beforeScroll = scroller?.scrollY ?: 0
        val verticalDir =
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> -1
                KeyEvent.KEYCODE_DPAD_DOWN -> 1
                else -> 0
            }
        val couldScrollVertically =
            verticalDir != 0 && scroller?.canScrollVertically(verticalDir) == true
        val handled = dialog.dispatchKeyEvent(event)
        val afterItem = list?.selectedItemPosition ?: -1
        val afterFocus = dialog.currentFocus
        val afterScroll = scroller?.scrollY ?: 0
        if (
            afterItem != beforeItem ||
                afterFocus !== beforeFocus ||
                afterScroll != beforeScroll ||
                (handled && couldScrollVertically)
        ) {
            val dir =
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP) -1
                else 1
            home.soundFocus(dir)
        } else if (list != null || beforeFocus is Button) {
            home.soundBump()
        }
        return handled
    }

    override fun showSheet(
        style: SheetStyle,
        onSecond: Boolean?,
        stackOnTop: Boolean,
        onDismiss: (() -> Unit)?,
        build: (Context, ConsoleSheet) -> View,
    ): ConsoleSheet {
        home.bumpUiInteraction()
        home.pad.stop()
        if (home.tool >= 0 && !home.statusFocused) {
            home.toolbar(-1)
        }
        val secondary = onSecond ?: (home.hasSecondDisplay() && !home.isSwapped)
        val ctx = if (secondary) home.secondContext() ?: home else home
        val scale = panelScale(ctx)
        val sheet =
            ConsoleSheet(
                context = ctx,
                style = style,
                colors = colors,
                scale = scale,
                presentationType = if (ctx !== home) WINDOW_TYPE_PRESENTATION else 0,
            )
        val content = build(ctx, sheet)
        sheet.setSheetContent(content)
        val toDismiss = stack.push(sheet, stackOnTop)
        for (old in toDismiss) {
            old.dismiss()
        }
        sheet.setOnDismissListener {
            val removed = stack.remove(sheet)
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
            sheet.show()
        } catch (e: WindowManager.BadTokenException) {
            stack.remove(sheet)
            if (ctx === home) throw e
            return showSheet(
                style = style,
                onSecond = false,
                stackOnTop = stackOnTop,
                onDismiss = onDismiss,
                build = build,
            )
        } catch (e: IllegalArgumentException) {
            stack.remove(sheet)
            if (ctx === home) throw e
            return showSheet(
                style = style,
                onSecond = false,
                stackOnTop = stackOnTop,
                onDismiss = onDismiss,
                build = build,
            )
        }
        // Intercept joystick and hat-axis motion at the window level before ListView consumes it.
        sheet.window?.let { window ->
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
        sheet.setOnKeyListener { _, code, event -> handle(sheet, code, event) }
        return sheet
    }

    override fun handle(sheet: ConsoleSheet, code: Int, event: KeyEvent): Boolean {
        if (
            sheet === quickDialog &&
                (code == KeyEvent.KEYCODE_VOLUME_UP ||
                    code == KeyEvent.KEYCODE_VOLUME_DOWN ||
                    code == KeyEvent.KEYCODE_VOLUME_MUTE)
        ) {
            return home.hardware.handleVolumeKey(code, event.action)
        }
        if (
            sheet === quickDialog &&
                (code == KeyEvent.KEYCODE_SETTINGS || code == KeyEvent.KEYCODE_GUIDE)
        ) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) quickCloseKeyDown = true
                KeyEvent.ACTION_UP -> {
                    val shouldDismiss = quickCloseKeyDown
                    quickCloseKeyDown = false
                    if (shouldDismiss) sheet.dismiss()
                }
            }
            return true
        }
        if (
            home.isConfirm(code) &&
                code != KeyEvent.KEYCODE_DPAD_CENTER &&
                code != KeyEvent.KEYCODE_ENTER
        ) {
            val mapped =
                KeyEvent(event.action, KeyEvent.KEYCODE_DPAD_CENTER).also {
                    it.source = InputDevice.SOURCE_DPAD
                }
            return sheet.dispatchKeyEvent(mapped)
        }
        if (
            home.isCancel(code) &&
                code != KeyEvent.KEYCODE_BACK &&
                code != KeyEvent.KEYCODE_ESCAPE
        ) {
            if (event.action == KeyEvent.ACTION_UP) {
                home.soundBack()
                sheet.dismiss()
            }
            return true
        }
        return false
    }

    private fun formSheet(
        title: String,
        positiveLabel: String,
        secure: Boolean = false,
        scrollable: Boolean = false,
        buildFields: (Context, Float, LinearLayout) -> Pair<EditText, EditText>,
        onSubmit: (ConsoleSheet) -> Unit,
    ): ConsoleSheet {
        lateinit var firstFocus: EditText
        lateinit var lastField: EditText
        lateinit var okButton: Button
        val sheet =
            showSheet(style = SheetStyle.MODAL_SHEET) { ctx, dialog ->
                val scale = panelScale(ctx)
                val root = column(ctx).apply { accessibilityPaneTitle = title }
                val header =
                    text(title, panelText(ctx, 48, scale), colors.ink, type.heavy, ctx).apply {
                        isAccessibilityHeading = true
                        setPadding(px(38, scale), px(28, scale), px(38, scale), px(18, scale))
                    }
                root.addView(header)
                root.addView(sheetDivider(ctx, scale))

                val fields =
                    column(ctx).apply {
                        setPadding(px(38, scale), px(20, scale), px(38, scale), px(18, scale))
                    }
                val (focusTarget, submitField) = buildFields(ctx, scale, fields)
                firstFocus = focusTarget
                lastField = submitField
                if (scrollable) {
                    val scroll =
                        ScrollView(ctx).apply {
                            addView(fields)
                            isFocusable = false
                            setDefaultFocusHighlightEnabled(false)
                        }
                    root.addView(
                        scroll,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    )
                } else {
                    root.addView(fields)
                }
                root.addView(sheetDivider(ctx, scale))

                val bar =
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.END or Gravity.CENTER_VERTICAL
                        setPadding(px(28, scale), px(16, scale), px(28, scale), px(10, scale))
                    }
                bar.addView(
                    sheetButton(ctx, "Cancel", colors.buttonSecondary, scale) {
                        home.soundBack()
                        dialog.dismiss()
                    }
                )
                okButton =
                    sheetButton(ctx, positiveLabel, colors.buttonPrimary, scale) {
                        if (dialog.isShowing) {
                            home.soundConfirm()
                            onSubmit(dialog)
                        }
                    }
                bar.addView(okButton)
                root.addView(bar)
                root
            }
        if (secure) {
            sheet.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        lastField.setOnEditorActionListener { _, _, _ ->
            okButton.performClick()
            true
        }
        firstFocus.requestFocus()
        sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        return sheet
    }

    fun permission() {
        confirmSheet(
            title = "Open your library",
            message =
                "Allow file access to read your games and ES-DE artwork. KiraKira" +
                    " keeps your favorites and play history separately.",
            positiveLabel = "Allow file access",
            negativeLabel = "Later",
        ) {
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
        val order = home.browser.pinnedKeys()
        val pinned = order.contains(item.key)
        return Choice(
            if (pinned) "push-pin-slash" else "push-pin",
            if (pinned) "Unpin from tray" else "Pin to tray",
            {
                if (pinned) {
                    home.browser.unpin(item.key)
                } else if (!home.browser.pin(item.key)) {
                    val slots = mutableListOf<Choice>()
                    for (key in order) {
                        val shortcut = home.browser.find(key)
                        slots.add(
                            Choice(
                                "swap",
                                shortcut?.title ?: "Unavailable shortcut",
                                {
                                    home.browser.replacePin(key, item.key)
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

    fun organize() {
        val b = home.browser
        if (b.moving() || home.tool >= 0) return
        val item = b.highlighted()
        if (item == null) {
            home.pages.menu()
            return
        }
        home.soundConfirm()
        val shelf = b.shelf
        val actions = mutableListOf<Choice>()
        val suspended = if (!item.folder()) home.nowPlaying.findByKey(item.key) else null
        if (suspended != null) {
            val resume = if (suspended.isRom) "Resume" else "Return to app"
            actions.add(Choice("game-controller", resume, { home.games.resumeSuspended(suspended) }, active = true))
            if (suspended.isRom) {
                actions.add(Choice("arrows-clockwise", "Launch again", { home.games.launchFresh(item) }))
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
            item.playableSystem()?.let { system ->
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
            if (item.rom != null && item.playableSystem() != null) {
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
                        "download-simple-bold",
                        if (hasScraped) "Refresh artwork" else "Download artwork",
                        { home.scrapeGame(item) },
                    )
                )
            }
            if (item.rom != null && b.isFolder() && (item.hero != null || item.cover != null)) {
                actions.add(Choice("squares-four", "Folder artwork", { artwork(item) }))
            }
            actions.add(Choice("image-square-bold", "Custom artwork", { customArtwork(item) }))
        }
        shelfChoices(item.title, actions)
    }

    fun confirmResetWallpapers() {
        confirmSheet(
            title = "Reset wallpapers?",
            message = "This removes custom wallpapers from both screens and restores the defaults.",
            positiveLabel = "Reset",
            negativeLabel = "Cancel",
            focusNegative = true,
            onPositive = home.docs::resetWallpapers,
        )
    }

    fun wallpaperOptions(slot: CustomArt.WallpaperSlot, title: String) {
        choices(
            title,
            listOf(
                Choice("folder-open", "Choose image", action = { home.docs.pickWallpaper(slot) }),
                Choice("trash", "Clear wallpaper", action = { home.docs.clearWallpaper(slot) }),
            ),
        )
    }

    fun bgmTrackOptions() {
        val current = AmbientBgm.customLabel(home.prefs)
        val title = if (current != null) "Music track  ·  $current" else "Music track"
        choices(
            title,
            listOf(
                Choice("folder-open", "Choose audio file", action = home.docs::pickCustomBgm),
                Choice("music-notes-duotone", "Use theme music", action = home.docs::clearCustomBgm),
            ),
        )
    }

    private fun customArtwork(item: Entry) {
        val options =
            mutableListOf(
                Choice("squares-four", "Set custom cover", action = {
                    home.docs.pickCustomArtwork(item, CustomArt.Kind.COVER)
                }),
                Choice("monitor-play-duotone", "Set game background", action = {
                    home.docs.pickCustomArtwork(item, CustomArt.Kind.HERO)
                }),
            )
        if (home.docs.hasCustomArtwork(item)) {
            options.add(
                Choice("arrows-clockwise", "Restore original artwork", action = {
                    home.docs.restoreCustomArtwork(item)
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

    override fun chooseGameEmulator(item: Entry, onUpdated: (() -> Unit)?) {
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
                        b.chooseFolderArt(game.key)
                        home.updateShelf(b.tab, game.key)
                        home.back()
                    },
                ),
                Choice(
                    "game-controller",
                    "Use as folder banner",
                    {
                        b.chooseFolderArt(game.key, banner = true)
                        home.updateShelf(b.tab, game.key)
                        home.back()
                    },
                ),
                Choice(
                    "arrows-clockwise",
                    "Restore original artwork",
                    {
                        b.chooseFolderArt(null)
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
                    b.contains(f.key, item)
            )
                continue
            options.add(
                Choice(
                    "folder-open",
                    f.title,
                    {
                        b.addToFolder(f.key, item)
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
        formSheet(
            title = if (folder == null) "New folder" else "Rename folder",
            positiveLabel = if (folder == null) "Create" else "Save",
            buildFields = { ctx, _, container ->
                field = input("Folder name", ctx)
                field.filters = arrayOf(android.text.InputFilter.LengthFilter(30))
                if (folder != null) {
                    field.setText(folder.title)
                }
                field.selectAll()
                container.addView(field)
                field to field
            },
            onSubmit = { dialog ->
                val value = field.text.toString().trim()
                if (value.isEmpty()) {
                    field.error = "Enter a name"
                    return@formSheet
                }
                dialog.dismiss()
                val shelf = home.browser.shelf
                val id = if (folder == null) shelf.create(value) else folder.key
                shelf.names[id] = value
                if (first != null) {
                    shelf.add(id, first.key)
                    home.updateShelf(home.browser.tab, first.key)
                    home.message("Added to $value")
                } else {
                    home.updateShelf(Shelf.HOME, id)
                }
            },
        )
    }

    private fun confirmDelete(folder: Entry) {
        confirmSheet(
            title = "Delete ${folder.title}?",
            message =
                "Only the folder and its shortcuts will be removed. Games," +
                    " apps and saves stay where they are.",
            positiveLabel = "Delete folder",
            negativeLabel = "Cancel",
            focusNegative = true,
        ) {
            home.browser.deleteFolder(folder)
            home.updateShelf(Shelf.HOME, "")
        }
    }

    private fun input(hint: String, ctx: Context): EditText {
        val scale = panelScale(ctx)
        val field = EditText(ctx)
        field.hint = hint
        field.setHintTextColor(colors.muted)
        field.setSingleLine()
        field.background = PanelStyle.inputBackground(colors, px(22, scale), scale)
        field.setPadding(px(26, scale), px(20, scale), px(26, scale), px(20, scale))
        field.setTextColor(colors.ink)
        field.setTextSize(TypedValue.COMPLEX_UNIT_PX, panelText(ctx, 34, scale).toFloat())
        field.typeface = type.bold
        field.letterSpacing = PanelStyle.LETTER_SPACING
        field.layoutParams =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = px(14, scale)
            }
        return field
    }

    fun search() {
        searchSheet(home::changed)
    }

    fun screenshotFolder() {
        val currentPath = home.docs.screenshotFolder()
        val defaultDir = home.docs.defaultScreenshotFolder()
        val title =
            if (currentPath.isEmpty()) "Screenshots folder"
            else "Screenshots: " + Screenshots.shortFolderLabel(currentPath)
        val options = mutableListOf<Choice>()
        options.add(Choice("folder-open", "Choose folder…", home.docs::pickScreenshotFolder))
        options.add(Choice("pencil-simple", "Enter folder path…", ::enterScreenshotFolder))
        if (!currentPath.equals(defaultDir.absolutePath, ignoreCase = true)) {
            options.add(
                Choice("squares-four", "Use Pictures/Screenshots", action = {
                    home.docs.setScreenshotFolder(defaultDir.absolutePath)
                })
            )
        }
        if (currentPath.isNotEmpty()) {
            options.add(
                Choice("trash", "Clear screenshots folder", action = {
                    home.docs.setScreenshotFolder(null)
                })
            )
        }
        choices(title, options)
    }

    private fun enterScreenshotFolder() {
        lateinit var field: EditText
        formSheet(
            title = "Screenshots folder path",
            positiveLabel = "Save",
            buildFields = { ctx, _, container ->
                field = input("/storage/emulated/0/Pictures/Screenshots", ctx)
                val initial =
                    home.docs.screenshotFolder().ifEmpty { home.docs.defaultScreenshotFolder().absolutePath }
                field.setText(initial)
                field.selectAll()
                container.addView(field)
                field to field
            },
            onSubmit = { dialog ->
                val value = field.text.toString().trim()
                if (value.isNotEmpty() && !File(value).isDirectory) {
                    field.error = "Folder does not exist"
                    return@formSheet
                }
                dialog.dismiss()
                home.docs.setScreenshotFolder(value.ifEmpty { null })
            },
        )
    }

    fun updateAvailable(current: UpdateCheck.SemVer, release: UpdateCheck.Release) {
        lateinit var scroll: ScrollView
        val actions = ArrayList<Button>(3)
        var initialButton: Button? = null
        val sheet =
            showSheet(style = SheetStyle.FULL_SHEET) { ctx, dialog ->
                val scale = panelScale(ctx)
                val root = column(ctx).apply { accessibilityPaneTitle = "Update available" }
                val top = column(ctx).apply {
                    setPadding(px(42, scale), px(30, scale), px(42, scale), px(16, scale))
                }
                val heading = text("Update available", panelText(ctx, 48, scale), colors.ink, type.heavy, ctx)
                heading.isAccessibilityHeading = true
                top.addView(heading)

                val versions =
                    text(
                        "KiraKira $current  →  ${release.version}",
                        panelText(ctx, 34, scale),
                        colors.accentInk,
                        type.bold,
                        ctx,
                    )
                versions.contentDescription =
                    "Current version $current, new version ${release.version}"
                versions.setPadding(0, px(8, scale), 0, px(8, scale))
                top.addView(versions)
                root.addView(top)
                root.addView(sheetDivider(ctx, scale))

                val notesColumn = column(ctx)
                notesColumn.setPadding(px(42, scale), px(18, scale), px(42, scale), px(18, scale))
                if (release.apkUrl == null) {
                    val fallback =
                        text(
                            "Direct APK download wasn’t found on this release. Open the release page to download.",
                            panelText(ctx, 30, scale),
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
                        panelText(ctx, 32, scale),
                        colors.ink,
                        type.regular,
                        ctx,
                    )
                notes.isScreenReaderFocusable = true
                notesColumn.addView(notes)

                scroll = ScrollView(ctx)
                scroll.addView(notesColumn)
                scroll.isVerticalFadingEdgeEnabled = true
                scroll.setFadingEdgeLength(px(38, scale))
                scroll.setDefaultFocusHighlightEnabled(false)
                scroll.isFocusable = false
                scroll.isVerticalScrollBarEnabled = true
                root.addView(
                    scroll,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
                )
                root.addView(sheetDivider(ctx, scale))

                val bar =
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.END or Gravity.CENTER_VERTICAL
                        setPadding(px(28, scale), px(16, scale), px(28, scale), px(8, scale))
                    }
                actions.clear()
                if (release.apkUrl != null) {
                    val pageBtn =
                        sheetButton(ctx, "Release page", colors.buttonSecondary, scale) {
                            dialog.dismiss()
                            openReleaseUrl(release.htmlUrl, release.tagName, allowDownloadHost = false)
                        }
                    bar.addView(pageBtn)
                    actions.add(pageBtn)
                }
                val laterBtn = sheetButton(ctx, "Later", colors.buttonSecondary, scale) { dialog.dismiss() }
                bar.addView(laterBtn)
                actions.add(laterBtn)

                val primaryBtn =
                    if (release.apkUrl != null) {
                        sheetButton(ctx, "Download APK", colors.buttonPrimary, scale) {
                            dialog.dismiss()
                            openReleaseUrl(release.apkUrl, release.tagName, allowDownloadHost = true)
                        }
                    } else {
                        sheetButton(ctx, "Release page", colors.buttonPrimary, scale) {
                            dialog.dismiss()
                            openReleaseUrl(release.htmlUrl, release.tagName, allowDownloadHost = false)
                        }
                    }
                bar.addView(primaryBtn)
                actions.add(primaryBtn)
                initialButton = primaryBtn
                root.addView(bar)
                root
            }
        val scale = panelScale(sheet.context)
        initialButton?.post { if (sheet.isShowing) initialButton?.requestFocusFromTouch() }
        val scrollStep = px(180, scale)
        sheet.setOnKeyListener { _, code, event ->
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
                else -> handle(sheet, code, event)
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
        confirmSheet(
            title = "Disconnect RetroAchievements?",
            message = "Remove the account from KiraKira on this device.",
            positiveLabel = "Disconnect",
            negativeLabel = "Cancel",
            focusNegative = true,
            onPositive = home.achievements::disconnect,
        )
    }

    fun signin() {
        lateinit var user: EditText
        lateinit var key: EditText
        formSheet(
            title = "RetroAchievements",
            positiveLabel = "Connect",
            secure = true,
            buildFields = { ctx, _, container ->
                user = input("Username", ctx)
                key = input("Web API key", ctx)
                key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                user.setText(home.achievements.username())
                container.addView(user)
                container.addView(key)
                (if (user.text.isNullOrBlank()) user else key) to key
            },
            onSubmit = { dialog ->
                val username = user.text.toString().trim()
                val apiKey = key.text.toString().trim()
                user.error = null
                key.error = null
                if (username.isEmpty()) {
                    user.error = "Enter a username"
                    user.requestFocus()
                    return@formSheet
                }
                if (apiKey.isEmpty()) {
                    key.error = "Enter a Web API key"
                    key.requestFocus()
                    return@formSheet
                }
                dialog.dismiss()
                home.achievements.connect(username, apiKey)
            },
        )
    }

    fun steamGridDbSignin() {
        lateinit var key: EditText
        formSheet(
            title = "SteamGridDB",
            positiveLabel = "Connect",
            secure = true,
            buildFields = { ctx, _, container ->
                key = input("SteamGridDB API key", ctx)
                key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                container.addView(key)
                key to key
            },
            onSubmit = { dialog ->
                val apiKey = key.text.toString().trim()
                key.error = null
                if (apiKey.isEmpty()) {
                    key.error = "Enter an API key"
                    key.requestFocus()
                    return@formSheet
                }
                dialog.dismiss()
                home.scraper.connectSteamGridDb(apiKey)
            },
        )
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
                        confirmSheet(
                            title = "Disconnect SteamGridDB?",
                            message = "Remove the SteamGridDB API key from this device.",
                            positiveLabel = "Disconnect",
                            negativeLabel = "Cancel",
                            focusNegative = true,
                            onPositive = home.scraper::disconnectSteamGridDb,
                        )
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
        formSheet(
            title = "ScreenScraper",
            positiveLabel = "Connect",
            secure = true,
            scrollable = true,
            buildFields = { ctx, _, container ->
                user = input("Username", ctx)
                pass = input("Password", ctx)
                pass.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                devId = input("Developer ID", ctx)
                devPass = input("Developer password", ctx)
                devPass.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                user.setText(home.scraper.screenScraperUsername())
                devId.setText(home.scraper.screenScraperDevId())
                container.addView(user)
                container.addView(pass)
                container.addView(devId)
                container.addView(devPass)
                (if (user.text.isNullOrBlank()) user else pass) to devPass
            },
            onSubmit = { dialog ->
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
                    return@formSheet
                }
                if (password.isEmpty()) {
                    pass.error = "Enter a password"
                    pass.requestFocus()
                    return@formSheet
                }
                if (dev.isEmpty()) {
                    devId.error = "Enter a developer ID"
                    devId.requestFocus()
                    return@formSheet
                }
                if (devPassword.isEmpty()) {
                    devPass.error = "Enter a developer password"
                    devPass.requestFocus()
                    return@formSheet
                }
                dialog.dismiss()
                home.scraper.connectScreenScraper(username, password, dev, devPassword)
            },
        )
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
                        confirmSheet(
                            title = "Disconnect ScreenScraper?",
                            message = "Remove the ScreenScraper account from this device.",
                            positiveLabel = "Disconnect",
                            negativeLabel = "Cancel",
                            focusNegative = true,
                            onPositive = home.scraper::disconnectScreenScraper,
                        )
                    },
                ),
            ),
        )
    }

    private fun loadBlurredBackdrop(key: String, ready: (Bitmap) -> Unit) {
        if (!home.browser.loaded()) return
        val entry = home.browser.find(key) ?: return
        home.loader.execute {
            val raw = ImageFiles.decode(home.art.heroFile(entry), 240, allowHardware = false) ?: return@execute
            val blurred =
                try {
                    Artwork.Scene.blurBackdrop(raw)
                } finally {
                    raw.recycle()
                }
            home.main.post { ready(blurred) }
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
        lateinit var dialog: ConsoleSheet
        lateinit var adapter: ArrayAdapter<SuspendedGame>
        lateinit var listView: ListView

        val backdropCache = mutableMapOf<String, Bitmap>()
        val ownedIcons = mutableListOf<Bitmap>()
        var closed = false
        val preview =
            home.sessionPreviewHost?.let {
                SessionPreview(
                    { key, deliver ->
                        backdropCache[key]?.let { cached ->
                            deliver(cached)
                            return@SessionPreview
                        }
                        loadBlurredBackdrop(key) { image ->
                            if (closed || !dialog.isShowing) {
                                image.recycle()
                                return@loadBlurredBackdrop
                            }
                            val previous = backdropCache.put(key, image)
                            if (previous != null && previous !== image && !previous.isRecycled) {
                                home.main.postDelayed({ if (!previous.isRecycled) previous.recycle() }, 96L)
                            }
                            deliver(image)
                        }
                    },
                    it,
                    colors,
                    type,
                    home.sessionPreviewPanel,
                )
            }
        val icons = mutableMapOf<String, Bitmap>()
        fun updateSelection() {
            val current = sessions[selected]
            preview?.show(current, icons[current.entryKey])
        }

        fun close(index: Int) {
            dialog.dismiss()
            home.quickKill(sessions[index]) {
                if (!home.nowPlaying.isEmpty()) nowPlaying(index)
            }
        }

        fun options(index: Int) {
            selected = index
            if (listView.selectedItemPosition != index) listView.setSelection(index)
            updateSelection()
            nowPlayingItemOptions(sessions[index], dialog) { close(index) }
        }

        dialog =
            showSheet(
                style = SheetStyle.SLIDE_OVER,
                onDismiss = {
                    closed = true
                    preview?.remove()
                    val toRecycle = ArrayList<Bitmap>(backdropCache.size + ownedIcons.size)
                    toRecycle.addAll(backdropCache.values)
                    toRecycle.addAll(ownedIcons)
                    backdropCache.clear()
                    ownedIcons.clear()
                    icons.clear()
                    if (toRecycle.isNotEmpty()) {
                        home.main.postDelayed(
                            {
                                for (bmp in toRecycle) {
                                    if (!bmp.isRecycled) bmp.recycle()
                                }
                            },
                            96L,
                        )
                    }
                    if (switcher === dialog) {
                        switcher = null
                        refreshSwitcher = null
                    }
                },
            ) { ctx, sheet ->
                val scale = panelScale(ctx)
                val root = column(ctx).apply { accessibilityPaneTitle = "Now playing" }
                val header =
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(px(36, scale), px(24, scale), px(28, scale), px(16, scale))
                    }
                val heading =
                    text(
                        if (sessions.size == 1) "Now playing" else "Now playing  ·  ${sessions.size}",
                        panelText(ctx, 52, scale),
                        colors.ink,
                        type.heavy,
                        ctx,
                    )
                heading.isAccessibilityHeading = true
                header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
                val optionsButton =
                    Button(ctx).apply {
                        text = "Options"
                        contentDescription = "Session options"
                        isFocusable = false
                        style(this, colors.buttonSecondary, colors, type, scale)
                        minHeight = touchSize(ctx)
                        setOnClickListener { options(selected) }
                    }
                header.addView(optionsButton)
                root.addView(header)
                root.addView(sheetDivider(ctx, scale))

                val list = ListView(ctx)
                listView = list
                val iconBox = px(122, scale)
                val closeSize = maxOf(touchSize(ctx), px(106, scale))
                val fallbackGlyph =
                    type.drawable(home, "game-controller", iconColor("game-controller"), px(44, scale))
                val closeGlyph = type.drawable(home, "x-bold", iconColor("x-bold"), px(48, scale))
                class RowHolder(
                    val thumb: ImageView,
                    val glyph: ImageView,
                    val title: TextView,
                    val subtitle: TextView,
                    val closeBtn: ImageView,
                )
                adapter =
                    object :
                        ArrayAdapter<SuspendedGame>(
                            ctx,
                            android.R.layout.simple_list_item_1,
                            sessions,
                        ) {
                        override fun getView(i: Int, convertView: View?, parent: ViewGroup): View {
                            val session = sessions[i]
                            val row: LinearLayout
                            val holder: RowHolder
                            if (convertView is LinearLayout && convertView.tag is RowHolder) {
                                row = convertView
                                holder = convertView.tag as RowHolder
                            } else {
                                row =
                                    LinearLayout(ctx).apply {
                                        orientation = LinearLayout.HORIZONTAL
                                        gravity = Gravity.CENTER_VERTICAL
                                        setPadding(
                                            px(28, scale),
                                            px(18, scale),
                                            px(22, scale),
                                            px(18, scale),
                                        )
                                    }
                                val thumb =
                                    ImageView(ctx).apply {
                                        scaleType = ImageView.ScaleType.CENTER_CROP
                                        PanelStyle.applySquircleFrame(
                                            this,
                                            this@Panels.colors.tile,
                                            this@Panels.colors.hairline,
                                            px(2, scale),
                                        )
                                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                    }
                                val thumbLp = LinearLayout.LayoutParams(iconBox, iconBox)
                                thumbLp.marginEnd = px(22, scale)
                                row.addView(thumb, thumbLp)

                                val glyph =
                                    ImageView(ctx).apply {
                                        setImageDrawable(fallbackGlyph)
                                        scaleType = ImageView.ScaleType.FIT_CENTER
                                        val pad = px(16, scale)
                                        setPadding(pad, pad, pad, pad)
                                        PanelStyle.applySquircleFrame(
                                            this,
                                            this@Panels.colors.buttonSecondary,
                                            this@Panels.colors.hairline,
                                            px(2, scale),
                                        )
                                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                    }
                                val glyphLp = LinearLayout.LayoutParams(iconBox, iconBox)
                                glyphLp.marginEnd = px(22, scale)
                                row.addView(glyph, glyphLp)

                                val copy = column(ctx)
                                val titleView =
                                    text("", panelText(ctx, 43, scale), colors.ink, type.bold, ctx).apply {
                                        maxLines = 2
                                        ellipsize = TextUtils.TruncateAt.END
                                    }
                                copy.addView(titleView)
                                val subtitleView =
                                    text("", panelText(ctx, 33, scale), colors.muted, type.regular, ctx)
                                        .apply {
                                            maxLines = 2
                                            ellipsize = TextUtils.TruncateAt.END
                                            setPadding(0, px(4, scale), 0, 0)
                                        }
                                copy.addView(subtitleView)
                                row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))

                                val closeBtn =
                                    ImageView(ctx).apply {
                                        setImageDrawable(closeGlyph)
                                        scaleType = ImageView.ScaleType.FIT_CENTER
                                        val pad = px(28, scale)
                                        setPadding(pad, pad, pad, pad)
                                        background = surface(colors.buttonSecondary, 999)
                                        isFocusable = false
                                        isFocusableInTouchMode = false
                                    }
                                val closeLp = LinearLayout.LayoutParams(closeSize, closeSize)
                                closeLp.marginStart = px(14, scale)
                                row.addView(closeBtn, closeLp)

                                holder = RowHolder(thumb, glyph, titleView, subtitleView, closeBtn)
                                row.tag = holder
                            }

                            val artBitmap = icons[session.entryKey]
                            if (artBitmap != null) {
                                holder.thumb.setImageBitmap(artBitmap)
                                holder.thumb.visibility = View.VISIBLE
                                holder.glyph.visibility = View.GONE
                            } else {
                                holder.thumb.setImageDrawable(null)
                                holder.thumb.visibility = View.GONE
                                holder.glyph.visibility = View.VISIBLE
                            }
                            holder.title.text = session.title
                            val sub = NowPlaying.formatSessionSubtitle(session, nowWall)
                            if (sub.isNotEmpty()) {
                                holder.subtitle.text = sub
                                holder.subtitle.visibility = View.VISIBLE
                            } else {
                                holder.subtitle.visibility = View.GONE
                            }
                            holder.closeBtn.contentDescription =
                                if (enhanced) "Close ${session.title}"
                                else "Close or dismiss ${session.title}"
                            holder.closeBtn.setOnClickListener { close(i) }
                            row.contentDescription =
                                if (sub.isNotEmpty()) "${session.title}, $sub" else session.title
                            return row
                        }
                    }
                list.adapter = adapter
                list.selector = listSelector(colors, px(30, scale), px(2, scale))
                list.divider = null
                list.isVerticalFadingEdgeEnabled = true
                list.setFadingEdgeLength(px(44, scale))
                list.setPadding(px(12, scale), px(8, scale), px(12, scale), px(8, scale))
                list.clipToPadding = false
                list.setOnItemClickListener { _, _, position, _ ->
                    if (position in sessions.indices) {
                        sheet.dismiss()
                        home.games.resumeSuspended(sessions[position])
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
                root.addView(sheetDivider(ctx, scale))
                root.addView(
                    sheetPromptBar(
                        ctx,
                        scale,
                        PromptButton.CONFIRM to "Resume",
                        PromptButton.X to "Close",
                        PromptButton.Y to "Options",
                        PromptButton.CANCEL to "Back",
                    ).apply {
                        setPadding(px(36, scale), px(10, scale), px(28, scale), px(14, scale))
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                root
            }
        for (session in sessions) {
            val entry = if (home.browser.loaded()) home.browser.find(session.entryKey) else null
            val tile = entry?.let(home.art::tile)
            if (tile != null) {
                icons[session.entryKey] = tile
                continue
            }
            home.loader.execute {
                val iconTarget = if (preview != null) 320 else 192
                val image =
                    entry?.let {
                        ImageFiles.decode(
                            home.art.coverFile(it),
                            iconTarget,
                            allowHardware = session.isRom,
                        )
                    }
                        ?: Artwork.appIcon(home, session.packageName, iconTarget)
                        ?: return@execute
                home.main.post {
                    if (!closed && dialog.isShowing) {
                        ownedIcons.add(image)
                        icons[session.entryKey] = image
                        adapter.notifyDataSetChanged()
                        updateSelection()
                    } else {
                        image.recycle()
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
        listView.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>, row: View?, position: Int, id: Long) {
                    if (position in sessions.indices && position != selected) {
                        selected = position
                        updateSelection()
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>) = Unit
            }
        listView.requestFocusFromTouch()
        listView.setSelection(selected)
        listView.post {
            if (dialog.isShowing) {
                listView.requestFocusFromTouch()
                listView.setSelection(selected)
            }
        }
        dialog.setOnKeyListener { _, code, event ->
            when (code) {
                KeyEvent.KEYCODE_BUTTON_X,
                KeyEvent.KEYCODE_BUTTON_Y -> {
                    val position = listView.selectedItemPosition
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && position in sessions.indices) {
                        if (code == KeyEvent.KEYCODE_BUTTON_X) close(position) else options(position)
                    }
                    true
                }
                else -> handle(dialog, code, event)
            }
        }
    }

    private fun nowPlayingItemOptions(session: SuspendedGame, parent: ConsoleSheet, close: () -> Unit) {
        val enhanced = ShizukuBridge.isReadyCached()
        val liveEntry = if (home.browser.loaded()) home.browser.find(session.entryKey) else null
        val options = buildList {
            add(
                Choice("game-controller", if (session.isRom) "Resume" else "Return to app", {
                    parent.dismiss()
                    home.games.resumeSuspended(session)
                })
            )
            if (liveEntry != null && session.isRom) {
                add(
                    Choice("arrows-clockwise", "Launch again", {
                        parent.dismiss()
                        home.games.launchFresh(liveEntry)
                    })
                )
            }
            if (enhanced) {
                add(Choice("x-bold", closeLabel(session), close))
            } else {
                add(
                    Choice("sliders-horizontal", "App info (Force stop)", {
                        parent.dismiss()
                        home.openAppSettingsForPackage(session.packageName)
                    })
                )
                add(
                    Choice("minus-circle", "Dismiss from Now playing", {
                        parent.dismiss()
                        home.games.dismissSuspended(session.entryKey)
                    })
                )
            }
            add(
                Choice("key-bold", Page.ACCESS.title, {
                    parent.dismiss()
                    home.pages.enhancedAccess()
                })
            )
            val snapshot = home.nowPlaying.sessions()
            if (snapshot.size > 1) {
                val action = if (enhanced) "Close all" else "Clear all"
                add(
                    Choice("trash", action, {
                        val warning = if (enhanced) "Unsaved progress may be lost." else "Apps will keep running."
                        val companions =
                            if (enhanced && NowPlaying.closeCompanionOnQuit(home.prefs)) {
                                snapshot.flatMap { it.companionPackages }.distinct().size
                            } else 0
                        val extra = if (companions > 0) " Includes companion apps ($companions)." else ""
                        choices(
                            "$action ${snapshot.size} sessions?",
                            listOf(
                                Choice("arrow-left-bold", "Cancel", {}),
                                Choice("trash", action, {
                                    parent.dismiss()
                                    home.games.quickKillAll(snapshot, enhanced)
                                }),
                            ),
                            stackOnTop = true,
                            description = warning + extra,
                        )
                    })
                )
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
                    home.games.dismissSuspended(session.entryKey)
                }),
                Choice("key-bold", "Set up game management", {
                    home.pages.enhancedAccess()
                }),
            )
        choices("Close ${session.title}", options)
    }

    fun aboutAccess() {
        confirmSheet(
            title = Page.ACCESS.title,
            message =
                "Resume works without setup. Game management also lets you close games and " +
                    "find emulators opened outside KiraKira.\n\n" +
                    "Compatible AYN and Retroid handhelds connect automatically. On other devices, " +
                    "install and start Shizuku, then grant KiraKira permission.",
            positiveLabel = "Done",
        )
    }

    fun librarySetup(detected: List<LibraryRoots.DetectedRoot> = emptyList()) {
        val primary = LibraryRoots.readPrimary(home.prefs)
        val extras = LibraryRoots.readExtra(home.prefs)
        val options = mutableListOf<Choice>()
        val primaryLabel =
            if (primary != null) "Primary ROM folder: ${Screenshots.shortFolderLabel(primary)}"
            else "Primary ROM folder: Auto-detect"
        options.add(
            Choice("folder-open-fill", primaryLabel, { home.docs.pickPrimaryRomFolder() }, active = true)
        )
        if (primary != null) {
            options.add(
                Choice("arrows-clockwise", "Reset primary to Auto-detect", {
                    home.docs.setPrimaryRomFolder(null)
                    home.docs.openLibrarySetup()
                })
            )
        }
        options.add(
            Choice("folder-simple-plus", "Add extra ROM folder (SD / internal)", {
                home.docs.pickExtraRomFolder()
            })
        )
        for (extra in extras) {
            options.add(
                Choice("minus-circle", "Remove extra: ${Screenshots.shortFolderLabel(extra)}", {
                    home.docs.removeExtraRomFolder(extra)
                    home.docs.openLibrarySetup()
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
                    if (primary == null) home.docs.setPrimaryRomFolder(path)
                    else home.docs.addExtraRomFolder(path)
                })
            )
        }
        options.add(
            Choice("arrows-clockwise", "Rescan library", home::rescanLibrary)
        )
        choices("ROM folders", options)
    }

    fun quickControls() {
        if (isQuickControlsOpen()) {
            quickDialog?.dismiss()
            return
        }
        home.hardware.dismissHud()
        home.hardware.refresh()
        quickCloseKeyDown = false
        var brightnessPercent = home.hardware.currentBrightnessPercent()
        var queuedBrightness = -1
        lateinit var sheet: QuickControlsSheet
        lateinit var dialog: ConsoleSheet

        fun snapshot(): QuickControls.State =
            QuickControls.State(
                hardware = home.hardwareStatus,
                network = home.networkStatus,
                brightnessPercent = brightnessPercent,
                linkedBrightness = CompanionLight.linked(home),
                canWriteBrightness = Settings.System.canWrite(home),
                hasSecondDisplay = home.hasSecondDisplay(),
                hasPhysicalSecondDisplay = home.hasPhysicalSecondDisplay(),
                singleScreen = home.singleScreen,
                swapped = home.isSwapped,
                enhancedAccess = ShizukuBridge.isReadyCached(),
                inCompanion = false,
            )

        val brightnessObserver =
            object : ContentObserver(home.main) {
                override fun onChange(selfChange: Boolean) {
                    if (quickDialog !== dialog || !dialog.isShowing) return
                    if (queuedBrightness < 0) {
                        brightnessPercent = home.hardware.currentBrightnessPercent()
                    }
                    sheet.update(snapshot())
                }
            }

        val pendingBrightness = Runnable {
            val target = queuedBrightness
            queuedBrightness = -1
            if (target >= 0) {
                home.hardware.applyBrightnessPercent(target)
            }
        }

        dialog =
            showSheet(
                style = SheetStyle.SLIDE_OVER,
                onDismiss = {
                    queuedBrightness = -1
                    home.main.removeCallbacks(pendingBrightness)
                    try {
                        home.contentResolver.unregisterContentObserver(brightnessObserver)
                    } catch (_: RuntimeException) {}
                    if (quickDialog === dialog) {
                        quickDialog = null
                        quickCloseKeyDown = false
                        refreshQuick = null
                    }
                },
            ) { ctx, hostSheet ->
                val scale = panelScale(ctx)
                sheet =
                    QuickControlsSheet(
                        ctx = ctx,
                        hostContext = home,
                        colors = colors,
                        type = type,
                        scale = scale,
                        focusableForController = true,
                        buttons = home.buttons,
                        callbacks =
                            object : QuickControlsSheet.Callbacks {
                                override fun onVolumePercent(percent: Int) {
                                    home.hardware.setVolumePercent(percent)
                                    sheet.update(snapshot())
                                }

                                override fun onVolumeStep(delta: Int) {
                                    home.hardware.stepVolume(delta)
                                    sheet.update(snapshot())
                                }

                                override fun onToggleMute() {
                                    home.hardware.toggleMute()
                                    sheet.update(snapshot())
                                }

                                override fun onBrightnessPercent(percent: Int, finished: Boolean) {
                                    val clamped = percent.coerceIn(ScreenLevels.MIN_PERCENT, 100)
                                    brightnessPercent = clamped
                                    home.main.removeCallbacks(pendingBrightness)
                                    if (finished) {
                                        queuedBrightness = -1
                                        home.hardware.applyBrightnessPercent(clamped)
                                    } else {
                                        queuedBrightness = clamped
                                        home.main.postDelayed(pendingBrightness, 50L)
                                    }
                                    sheet.update(snapshot())
                                }

                                override fun onBrightnessStep(deltaSteps: Int) {
                                    val next = QuickControls.stepBrightness(brightnessPercent, deltaSteps)
                                    brightnessPercent = next
                                    queuedBrightness = -1
                                    home.main.removeCallbacks(pendingBrightness)
                                    home.hardware.applyBrightnessPercent(next)
                                    sheet.update(snapshot())
                                }

                                override fun onToggleBrightnessLink() {
                                    CompanionLight.toggle(home)
                                    if (queuedBrightness < 0) {
                                        brightnessPercent = home.hardware.currentBrightnessPercent()
                                    }
                                    sheet.update(snapshot())
                                }

                                override fun onAction(action: QuickControls.Action) {
                                    when (action) {
                                        QuickControls.Action.WIFI -> {
                                            hostSheet.dismiss()
                                            QuickControls.openWifiPanel(home, home::message)
                                        }
                                        QuickControls.Action.BLUETOOTH -> {
                                            hostSheet.dismiss()
                                            QuickControls.openBluetoothSettings(home, home::message)
                                        }
                                        QuickControls.Action.SWAP_SCREENS -> {
                                            hostSheet.dismiss()
                                            home.swap()
                                            home.main.post(::quickControls)
                                        }
                                        QuickControls.Action.DUAL_SCREEN -> {
                                            hostSheet.dismiss()
                                            home.setSingleScreen(!home.singleScreen)
                                            home.main.post(::quickControls)
                                        }
                                        QuickControls.Action.SCREENSHOT,
                                        QuickControls.Action.SLEEP -> {
                                            hostSheet.dismiss()
                                            home.hardware.runPrivilegedAction(action)
                                        }
                                        QuickControls.Action.BLANK_LOWER -> Unit
                                    }
                                }
                            },
                    )
                val root = column(ctx).apply { accessibilityPaneTitle = "Quick controls" }
                root.addView(
                    sheet.build(snapshot()),
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f,
                    ),
                )
                root.addView(sheetDivider(ctx, scale))
                root.addView(
                    sheetPromptBar(
                        ctx,
                        scale,
                        PromptButton.CONFIRM to "Toggle",
                        PromptButton.CANCEL to "Close",
                    ).apply {
                        setPadding(px(36, scale), px(10, scale), px(36, scale), px(14, scale))
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                root
            }

        quickDialog = dialog
        refreshQuick = {
            if (dialog.isShowing) {
                if (queuedBrightness < 0) {
                    brightnessPercent = home.hardware.currentBrightnessPercent()
                }
                sheet.update(snapshot())
            }
        }
        try {
            home.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
                false,
                brightnessObserver,
            )
        } catch (_: RuntimeException) {}
        dialog.setOnKeyListener { _, code, event ->
            sheet.handleControllerKey(code, event) || handle(dialog, code, event)
        }
        sheet.initialFocusView.post {
            if (dialog.isShowing) sheet.focusInitial()
        }
    }
}
