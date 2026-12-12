package town.aly.kirakira

import android.app.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import android.text.InputType
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.*
import android.widget.*
import java.util.*

class Panels(private val home: Home) {
    private val colors = home.palette
    private val type = Studio(home)
    private var current: AlertDialog? = null

    fun open(): Boolean = current?.isShowing == true

    fun forward(event: KeyEvent): Boolean = current?.dispatchKeyEvent(event) == true

    private fun builder(): AlertDialog.Builder =
        AlertDialog.Builder(
            home,
            if (colors.dark) android.R.style.Theme_Material_Dialog_Alert
            else android.R.style.Theme_Material_Light_Dialog_Alert,
        )

    private fun show(builder: AlertDialog.Builder): AlertDialog {
        home.pad.stop()
        if (home.tool >= 0) {
            home.toolbar(-1)
        }
        val dialog = builder.create()
        current = dialog
        dialog.setOnDismissListener { d ->
            if (current === dialog) {
                home.pad.stop()
                current = null
                home.controlsChanged()
                home.main.post(home::refreshAppearance)
            }
        }
        dialog.show()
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
        decorate(dialog, colors, type)
        dialog.setOnKeyListener { d, code, event -> handle(dialog, code, event) }
        return dialog
    }

    private fun handle(dialog: AlertDialog, code: Int, event: KeyEvent): Boolean {
        if (code == KeyEvent.KEYCODE_BUTTON_A) {
            val mapped =
                KeyEvent(event.action, KeyEvent.KEYCODE_DPAD_CENTER).also {
                    it.source = InputDevice.SOURCE_DPAD
                }
            return dialog.dispatchKeyEvent(mapped)
        }
        if (code != KeyEvent.KEYCODE_BUTTON_B) return false
        if (event.action == KeyEvent.ACTION_UP) {
            dialog.dismiss()
        }
        return true
    }

    fun permission() {
        show(
            builder()
                .setTitle("Open your library")
                .setMessage(
                    "Allow file access to read your games and ES-DE artwork. KiraKira" +
                        " keeps your favorites and play history separately."
                )
                .setPositiveButton(
                    "File access",
                    { d, button ->
                        home.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + home.packageName),
                            )
                        )
                    },
                )
                .setNegativeButton("Later", null)
        )
    }

    private data class Choice(
        val icon: String,
        val name: String,
        val action: () -> Unit,
        val checked: Boolean = false,
        val tint: Int? = null,
    )

    private fun choices(title: String, options: List<Choice>) {
        var selected = 0
        val adapter: ArrayAdapter<Choice> =
            object :
                ArrayAdapter<Choice>(
                    builder().getContext(),
                    android.R.layout.simple_list_item_1,
                    options,
                ) {
                override fun getView(i: Int, view: View?, parent: ViewGroup): View {
                    val row = super.getView(i, view, parent) as TextView
                    val option = options[i]
                    row.setText(option.name)
                    row.setContentDescription(
                        if (option.checked) option.name + ", selected" else option.name
                    )
                    row.typeface = type.bold
                    row.setTextSize(TypedValue.COMPLEX_UNIT_PX, 34f)
                    row.setSingleLine(true)
                    row.ellipsize = android.text.TextUtils.TruncateAt.END
                    row.setTextColor(colors.ink)
                    row.setHeight(98)
                    row.setPadding(36, 0, 33, 0)
                    row.background =
                        if (i == selected) surface(colors.selection, 32) else null
                    val tint = option.tint ?: iconColor(option.icon)
                    val bubbleTint =
                        (tint and 0x00ffffff) or (if (colors.dark) 0x2c000000 else 0x22000000)
                    val bubble =
                        GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(bubbleTint)
                        }
                    val glyph = type.glyphs.drawable(home, option.icon, tint, 44)
                    val icon =
                        LayerDrawable(arrayOf(bubble, glyph)).apply {
                            setLayerInset(1, 12, 12, 12, 12)
                            setBounds(0, 0, 68, 68)
                        }
                    row.setCompoundDrawables(
                        icon,
                        null,
                        if (option.checked)
                            type.glyphs.drawable(
                                home,
                                "check-fat-duotone",
                                colors.accentInk,
                                40,
                            )
                        else null,
                        null,
                    )
                    row.compoundDrawablePadding = 24
                    return row
                }
            }
        val name = text(title, 43, colors.ink, type.heavy)
        name.maxLines = 2
        name.ellipsize = android.text.TextUtils.TruncateAt.END
        name.setPadding(36, 22, 30, 23)
        val dialog =
            show(
                builder().setCustomTitle(name).setAdapter(adapter) { _, i ->
                    if (i in options.indices) {
                        home.main.post { options[i].action() }
                    }
                }
            )
        dialog.window?.setLayout(1020, -2)
        val list = dialog.listView
        list.setSelector(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        list.setDivider(null)
        list.setScrollBarFadeDuration(350)
        list.isFocusable = true
        list.requestFocus()
        if (options.isNotEmpty()) {
            list.setSelection(0)
        }
        dialog.setOnKeyListener { _, code, event ->
            if (options.isEmpty()) return@setOnKeyListener handle(dialog, code, event)
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val delta = if (code == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                        selected = Math.floorMod(selected + delta, options.size)
                        adapter.notifyDataSetChanged()
                        list.smoothScrollToPosition(selected)
                    }
                    true
                }
                KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER -> {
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
    }

    private fun iconColor(name: String): Int {
        return when (name) {
            "heart",
            "heart-fill",
            "trash" -> colors.color(0xffe23557.toInt(), 0xffff7694.toInt())
            "trophy",
            "clock-counter-clockwise" -> colors.color(0xffc6730b.toInt(), 0xffffbe58.toInt())
            "folder-open",
            "folder-simple-plus",
            "push-pin",
            "magnifying-glass" -> colors.color(0xff147fda.toInt(), 0xff7ac1ff.toInt())
            "squares-four",
            "swap" -> colors.color(0xff8053db.toInt(), 0xffbc9df9.toInt())
            "game-controller",
            "arrows-out-cardinal" -> colors.color(0xff009878.toInt(), 0xff57ebbc.toInt())
            else -> colors.muted
        }
    }

    fun menu() {
        if (home.browser.moving()) return
        choices(
            "Menu",
            mutableListOf(
                Choice("game-controller", "All games", { home.tab("all") }),
                Choice("heart", "Favorites", { home.tab("favorite") }),
                Choice("clock-counter-clockwise", "Recently played", { home.tab("recent") }),
                Choice("magnifying-glass", "Search games", ::search),
                Choice("squares-four", "Apps", { home.tab("apps") }),
                Choice("folder-simple-plus", "New folder", { nameFolder(null, null) }),
                Choice("gear-six", "Settings", ::settings),
            ),
        )
    }

    fun settings() {
        choices(
            "Settings",
            mutableListOf(
                Choice("circle-half-duotone", "Appearance", ::appearance),
                Choice("swap", "Swap screens", home::swap),
                Choice("monitor-play-duotone", "Companion", ::companion),
                Choice("trophy", "RetroAchievements", ::retro),
                Choice(
                    "arrows-clockwise",
                    "Rescan library",
                    {
                        if (Environment.isExternalStorageManager()) {
                            home.scan()
                        } else {
                            permission()
                        }
                    },
                ),
                Choice(
                    "sliders-horizontal",
                    "Android settings",
                    { home.startActivity(Intent(Settings.ACTION_SETTINGS)) },
                ),
                Choice(
                    "house-simple",
                    "Choose Home app",
                    { home.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) },
                ),
                Choice("question", "Controls", ::controls),
            ),
        )
    }

    private fun companion() {
        val enabled = home.prefs.getBoolean("companion", true)
        val dim = home.prefs.getBoolean(CompanionLight.DIM, true)
        choices(
            "Companion",
            mutableListOf(
                Choice(
                    "monitor-play-duotone",
                    "Show for single-screen games and apps",
                    { home.prefs.edit().putBoolean("companion", true).apply() },
                    enabled,
                ),
                Choice(
                    "minus-circle",
                    "Off",
                    { home.prefs.edit().putBoolean("companion", false).apply() },
                    !enabled,
                ),
                Choice(
                    "moon-stars-duotone",
                    "Dim when idle",
                    { home.prefs.edit().putBoolean(CompanionLight.DIM, !dim).apply() },
                    dim,
                ),
                Choice(
                    "link-bold",
                    "Link screen brightness",
                    { CompanionLight.toggle(home) },
                    CompanionLight.linked(home),
                ),
            ),
        )
    }

    private fun appearance() {
        choices(
            "Appearance",
            mutableListOf(
                appearanceChoice("circle-half-duotone", "System", Palette.Mode.SYSTEM),
                appearanceChoice("sun-duotone", "Light", Palette.Mode.LIGHT),
                appearanceChoice("moon-stars-duotone", "Dark", Palette.Mode.DARK),
                Choice(
                    "sparkle-duotone",
                    "Light theme · " + home.lightTheme.label,
                    ::lightThemes,
                    tint = home.lightTheme.swatch,
                ),
                Choice(
                    "moon-stars-duotone",
                    "Dark theme · " + home.darkTheme.label,
                    ::darkThemes,
                    tint = home.darkTheme.swatch,
                ),
                Choice("sparkle-duotone", "Glow focus", { home.focusStyle(true) }, home.glow),
                Choice(
                    "corners-out-duotone",
                    "Corner focus",
                    { home.focusStyle(false) },
                    !home.glow,
                ),
            ),
        )
    }

    private fun lightThemes() {
        choices(
            "Light theme",
            Palette.Theme.lightThemes().map { theme ->
                Choice(
                    "sparkle-duotone",
                    theme.label,
                    { home.lightTheme(theme) },
                    home.lightTheme == theme,
                    theme.swatch,
                )
            },
        )
    }

    private fun darkThemes() {
        choices(
            "Dark theme",
            Palette.Theme.darkThemes().map { theme ->
                Choice(
                    "moon-stars-duotone",
                    theme.label,
                    { home.darkTheme(theme) },
                    home.darkTheme == theme,
                    theme.swatch,
                )
            },
        )
    }

    private fun appearanceChoice(icon: String, label: String, mode: Palette.Mode): Choice {
        return Choice(icon, label, { home.appearance(mode) }, home.appearance === mode)
    }

    fun controls() {
        show(
            builder()
                .setTitle("Controls")
                .setMessage(
                    "A    Open a folder, play or place a tile\n" +
                        "B    Back to Home or cancel a move\n" +
                        "X    Game details or Android app info\n" +
                        "Y    Favorites, pins, folders and moves\n" +
                        "L / R    Turn a page\n" +
                        "L3    Apps           R3    Search\n" +
                        "Select    Swap screens\n" +
                        "Start    Menu\n\n" +
                        "Up for tools, Down for the tray. Tap a tile to select it," +
                        " then tap again to open. Tray shortcuts open with one tap." +
                        " Hold a game or app for Favorites. Drag to move tiles on" +
                        " Home or in personal folders."
                )
                .setPositiveButton("Done", null)
        )
    }

    // A rescan can replace the selection, close a system folder or clear tray focus.
    private fun shelfChoices(title: String, options: List<Choice>) {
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
        choices(title, guarded)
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

    fun organize() {
        val b = home.browser
        if (b.moving() || home.tool >= 0) return
        val item = b.highlighted()
        if (item == null) {
            menu()
            return
        }
        val shelf = b.shelf
        val actions = mutableListOf<Choice>()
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
            if (item.app != null && PlaySession.supported(null, item.app.packageName)) {
                val key = "dual/" + item.key
                val dual = home.prefs.getBoolean(key, false)
                actions.add(
                    Choice(
                        "monitor-play-duotone",
                        if (dual) "Show companion for this app"
                        else "Let this app use both screens",
                        { home.prefs.edit().putBoolean(key, !dual).apply() },
                    )
                )
            }
            if (item.rom != null && b.isFolder() && (item.hero != null || item.cover != null)) {
                actions.add(Choice("squares-four", "Folder artwork", { artwork(item) }))
            }
        }
        shelfChoices(item.title, actions)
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
        val field = input("Folder name")
        field.setFilters(arrayOf(android.text.InputFilter.LengthFilter(30)))
        if (folder != null) {
            field.setText(folder.title)
        }
        field.selectAll()
        val dialog =
            show(
                builder()
                    .setTitle(if (folder == null) "New folder" else "Rename folder")
                    .setView(field)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton(if (folder == null) "Create" else "Save", null)
            )
        val ok = dialog.getButton(-1)
        ok.setOnClickListener { v ->
            val value = field.text.toString().trim()
            if (!dialog.isShowing()) return@setOnClickListener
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
            }
            home.updateShelf(Shelf.HOME, id)
        }
        field.setOnEditorActionListener { v, a, e ->
            ok.performClick()
            return@setOnEditorActionListener true
        }
        field.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    private fun confirmDelete(folder: Entry) {
        val dialog =
            show(
                builder()
                    .setTitle("Delete " + folder.title + "?")
                    .setMessage(
                        "Only the folder and its shortcuts will be removed. Games," +
                            " apps and saves stay where they are."
                    )
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton(
                        "Delete folder",
                        { d, b ->
                            home.browser.shelf.delete(folder.key)
                            home.updateShelf(Shelf.HOME, "")
                        },
                    )
            )
        dialog.getButton(-2).requestFocus()
    }

    private fun input(hint: String): EditText {
        val field = EditText(builder().getContext())
        field.setHint(hint)
        field.setHintTextColor(colors.muted)
        field.setSingleLine()
        field.setPadding(54, 26, 54, 26)
        field.setTextColor(colors.ink)
        field.typeface = type.bold
        return field
    }

    fun search() {
        val query = input("Game title")
        query.setText(home.browser.query)
        query.selectAll()
        val dialog =
            show(
                builder()
                    .setTitle("Search all systems")
                    .setView(query)
                    .setPositiveButton(
                        "Search",
                        { d, b ->
                            home.browser.search(query.text.toString())
                            home.changed()
                        },
                    )
                    .setNegativeButton("Cancel", null)
            )
        query.setOnEditorActionListener { v, a, e ->
            dialog.getButton(-1).performClick()
            return@setOnEditorActionListener true
        }
        query.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    private fun text(value: String, size: Int, color: Int, face: Typeface): TextView {
        val line = TextView(home)
        line.typeface = face
        line.setTextColor(color)
        line.setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        line.setText(value)
        line.setLineSpacing(3f, 1.09f)
        return line
    }

    private fun column(): LinearLayout {
        val layout = LinearLayout(home)
        layout.orientation = LinearLayout.VERTICAL
        return layout
    }

    fun details(item: Entry) {
        val system = requireNotNull(item.system)
        val progress = home.achievements.progress(item)
        val card = LinearLayout(home)
        card.setPadding(34, 37, 38, 17)
        val left = column()
        val image = ImageView(home)
        image.setAdjustViewBounds(true)
        image.setMaxHeight(510)
        image.setBackground(surface(colors.tile, 24))
        image.setClipToOutline(true)
        image.setImageBitmap(home.art.tile(item))
        left.addView(image, 398, -2)
        home.loader.execute {
            val cover = Artwork.decode(item.cover, 640)
            if (cover != null) {
                home.main.post {
                    if (image.isAttachedToWindow()) {
                        image.setImageBitmap(cover)
                    }
                }
            }
        }
        val console = text(system.title, 32, colors.muted, type.bold)
        console.gravity = Gravity.CENTER
        console.setPadding(0, 21, 0, 1)
        left.addView(console)
        val emulator = text(system.playerName(item), 27, colors.muted, type.regular)
        emulator.gravity = Gravity.CENTER
        left.addView(emulator)
        card.addView(left, 398, -2)
        val copy = column()
        copy.setPadding(48, 0, 15, 0)
        copy.addView(text(item.title, 51, colors.ink, type.heavy))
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
        if (data.length() > 0) {
            copy.addView(text(data.toString(), 30, colors.muted, type.bold))
        }
        if (!item.field("desc").isEmpty()) {
            val body = text(item.field("desc"), 32, colors.ink, type.regular)
            body.setPadding(0, 24, 0, 24)
            copy.addView(body)
        }
        val developer = item.field("developer")
        val publisher = item.field("publisher")
        if (developer.isNotEmpty()) {
            copy.addView(text("Developed by " + developer, 29, colors.muted, type.bold))
        }
        if (publisher.isNotEmpty() && publisher != developer) {
            copy.addView(text("Published by " + publisher, 29, colors.muted, type.bold))
        }
        val scroll = ScrollView(builder().getContext())
        scroll.addView(copy)
        scroll.setDefaultFocusHighlightEnabled(false)
        scroll.setFocusable(false)
        scroll.setVerticalScrollBarEnabled(true)
        card.addView(scroll, LinearLayout.LayoutParams(0, -2, 1f))
        val panel =
            builder()
                .setView(card)
                .setNegativeButton("Back", null)
                .setPositiveButton(
                    "Play",
                    { d, b ->
                        if (item === home.browser.highlighted()) {
                            home.launch()
                        } else {
                            home.message("Library refreshed. Choose the game again.")
                        }
                    },
                )
        if (progress.isNotEmpty()) {
            panel.setNeutralButton(
                "Achievements    " + progress,
                { d, b -> badges(item, progress) },
            )
        }
        val dialog = show(panel)
        dialog.window?.setLayout(1570, -2)
        val first = dialog.getButton(if (progress.isEmpty()) -2 else -3)
        first.post(first::requestFocus)
        dialog.setOnKeyListener { d, code, event ->
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    scroll.smoothScrollBy(0, if (code == KeyEvent.KEYCODE_DPAD_UP) -180 else 180)
                }
                return@setOnKeyListener true
            }
            return@setOnKeyListener handle(dialog, code, event)
        }
    }

    private fun badges(game: Entry, progress: String) {
        val list =
            show(
                builder()
                    .setTitle(game.title + "    " + progress)
                    .setMessage("Getting achievements…")
                    .setPositiveButton("Done", null)
            )
        list.window?.setLayout(1440, 932)
        home.achievements.list(
            game,
            { rows ->
                if (!list.isShowing()) return@list
                list.setMessage(badgeLabels(rows, colors))
            },
        )
    }

    private fun retro() {
        val ra = home.achievements
        if (ra.account.username().isEmpty()) {
            signin()
            return
        }
        show(
            builder()
                .setTitle("RetroAchievements")
                .setMessage(
                    ra.account.username() +
                        "\n" +
                        ra.status +
                        "\n\n" +
                        "Open game details with X to view a matched achievement" +
                        " set."
                )
                .setPositiveButton("Sync", { d, i -> ra.refresh(true) })
                .setNegativeButton("Disconnect", { d, i -> ra.disconnect() })
                .setNeutralButton("Change account", { d, i -> signin() })
        )
    }

    private fun signin() {
        val fields = LinearLayout(home)
        fields.orientation = LinearLayout.VERTICAL
        val user = input("Username")
        val key = input("Web API key")
        key.setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        user.setText(home.achievements.account.username())
        fields.addView(user)
        fields.addView(key)
        val dialog =
            show(
                builder()
                    .setTitle("RetroAchievements")
                    .setView(fields)
                    .setPositiveButton(
                        "Connect",
                        { d, i ->
                            home.achievements.connect(
                                user.text.toString().trim(),
                                key.text.toString().trim(),
                            )
                        },
                    )
                    .setNegativeButton("Cancel", null)
            )
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    companion object {
        internal fun surface(tint: Int, radius: Int): GradientDrawable {
            val shape = GradientDrawable()
            shape.setColor(tint)
            shape.setCornerRadius(radius.toFloat())
            return shape
        }

        internal fun style(button: Button?, tint: Int, colors: Palette, type: Studio) {
            if (button == null) return
            button.typeface = type.bold
            button.setTextColor(colors.ink)
            button.setAllCaps(false)
            button.setTextSize(TypedValue.COMPLEX_UNIT_PX, 33f)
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
            button.setPadding(44, 16, 44, 16)
            button.minimumWidth = 176
            (button.layoutParams as? ViewGroup.MarginLayoutParams)?.setMargins(10, 4, 10, 4)
            (button.parent as? View)?.setDefaultFocusHighlightEnabled(false)
            button.setDefaultFocusHighlightEnabled(false)
        }

        fun decorate(dialog: AlertDialog, colors: Palette, type: Studio) {
            val window = dialog.window ?: return
            val panel = surface(colors.panel, 54)
            panel.setStroke(3, colors.color(Color.WHITE, 0x34ffffff))
            panel.setPadding(28, 20, 28, 22)
            window.setBackgroundDrawable(panel)
            window.setDimAmount(.38f)
            style(dialog.getButton(-1), colors.buttonPrimary, colors, type)
            style(dialog.getButton(-2), colors.buttonSecondary, colors, type)
            style(dialog.getButton(-3), colors.buttonSecondary, colors, type)
            val description = dialog.findViewById<TextView>(android.R.id.message)
            if (description != null) {
                description.setTextColor(colors.ink)
                description.setLineSpacing(3f, 1.07f)
                description.typeface = type.regular
                description.setTextSize(TypedValue.COMPLEX_UNIT_PX, 33f)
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
}
