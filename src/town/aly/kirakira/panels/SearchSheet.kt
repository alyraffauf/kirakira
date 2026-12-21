package town.aly.kirakira

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import town.aly.kirakira.PanelStyle.focusablePill
import town.aly.kirakira.PanelStyle.listSelector
import town.aly.kirakira.PanelStyle.surface

/**
 * Controller-first Search & Filter console sheet with filter chips, fast off-UI-thread
 * accent-insensitive filtering, and a collapsible controller-navigable on-screen keyboard.
 */
internal fun PanelWindow.searchSheet(onApplied: () -> Unit) {
    val browser = host.browser
    if (!browser.loaded() || browser.moving()) return

    val library = browser.library
    val shelf = browser.shelf
    val indexSnapshot = HashMap(browser.index)
    val systems = LibraryFilter.extractSystems(library.systems)
    val systemTitles = systems.toMap()
    val genres = LibraryFilter.extractGenres(library.games)

    var filter = browser.searchFilter
    var keyboardVisible = true
    var activeSection = 1 // 0 = chips, 1 = keyboard, 2 = results
    var chipIndex = 0
    var keyRow = 1
    var keyCol = 0

    val dismissed = AtomicBoolean(false)
    val filterGeneration = AtomicInteger(0)
    val preparedIndex = AtomicReference<LibraryFilter.SearchIndex?>(null)
    val matchedRaKeys = AtomicReference<Set<String>>(emptySet())

    val results = ArrayList<Entry>()
    val thumbCache = HashMap<String, Bitmap>()
    val pendingThumbs = HashSet<String>()
    var suppressQueryWatcher = false

    lateinit var sheet: ConsoleSheet
    lateinit var queryField: EditText
    lateinit var countBadge: TextView
    lateinit var emptyHint: TextView
    lateinit var resultsList: ListView
    lateinit var adapter: ArrayAdapter<Entry>
    lateinit var keyboardContainer: LinearLayout
    lateinit var chipsScroll: HorizontalScrollView
    var activeResultsSelector: Drawable? = null
    var resultsReady = false
    val idleResultsSelector: Drawable = ColorDrawable(Color.TRANSPARENT)
    val chipButtons = ArrayList<Button>(8)
    val keyButtons = ArrayList<List<Button>>(ControllerKeyboard.ROWS.size)

    fun syncResultsSelector() {
        val sel = activeResultsSelector ?: return
        if (!resultsReady) return
        resultsList.selector = if (activeSection == 2) sel else idleResultsSelector
    }

    fun applyToGrid(focusKey: String? = null) {
        val snapshotRa = matchedRaKeys.get()
        browser.applySearch(filter) { entry -> entry.key in snapshotRa }
        if (focusKey != null) browser.focus(focusKey)
        sheet.dismiss()
        onApplied()
    }

    fun updateChipLabels(scale: Float) {
        if (chipButtons.size < 8) return
        val systemName = filter.system?.let { systemTitles[it] ?: it }
        val chipSpecs =
            listOf(
                Triple(
                    if (systemName != null) "System: $systemName" else "System: All",
                    filter.system != null,
                    if (systemName != null) "System filter, $systemName" else "System filter, all systems",
                ),
                Triple(
                    if (filter.genre != null) "Genre: ${filter.genre}" else "Genre: All",
                    filter.genre != null,
                    if (filter.genre != null) "Genre filter, ${filter.genre}" else "Genre filter, all genres",
                ),
                Triple(
                    "Favorites",
                    filter.favoritesOnly,
                    "Favorites filter, " + if (filter.favoritesOnly) "on" else "off",
                ),
                Triple(
                    "Unplayed",
                    filter.unplayedOnly,
                    "Unplayed filter, " + if (filter.unplayedOnly) "on" else "off",
                ),
                Triple(
                    "Multiplayer",
                    filter.multiplayerOnly,
                    "Multiplayer filter, " + if (filter.multiplayerOnly) "on" else "off",
                ),
                Triple(
                    "RetroAchievements",
                    filter.achievementsOnly,
                    "RetroAchievements filter, " + if (filter.achievementsOnly) "on" else "off",
                ),
                Triple(
                    if (keyboardVisible) "Hide keys" else "Keyboard",
                    false,
                    if (keyboardVisible) "Hide on-screen keyboard" else "Show on-screen keyboard",
                ),
                Triple(
                    "View in grid",
                    false,
                    "View search results in grid",
                ),
            )
        for (i in chipSpecs.indices) {
            val (label, active, desc) = chipSpecs[i]
            val btn = chipButtons[i]
            btn.text = if (active) "✓  $label" else label
            btn.contentDescription = desc
            btn.setTextColor(if (active) colors.accentInk else colors.ink)
            btn.background = focusablePill(colors.buttonSecondary, colors, px(999, scale), scale, active)
        }
    }

    fun runLiveFilter() {
        val reqGen = filterGeneration.incrementAndGet()
        val activeFilter = filter
        host.loader.execute {
            if (dismissed.get() || filterGeneration.get() != reqGen) return@execute
            val searchIdx =
                preparedIndex.get()
                    ?: LibraryFilter.SearchIndex.build(library, shelf, indexSnapshot).also {
                        preparedIndex.set(it)
                    }
            val currentRa = matchedRaKeys.get()
            val raKeys =
                if (activeFilter.achievementsOnly && currentRa.isEmpty()) {
                    host.achievements.matchedKeySnapshot().also { matchedRaKeys.set(it) }
                } else {
                    currentRa
                }
            val matches = searchIdx.filter(activeFilter) { it.key in raKeys }
            if (dismissed.get() || filterGeneration.get() != reqGen) return@execute
            host.main.post {
                if (dismissed.get() || filterGeneration.get() != reqGen || !sheet.isShowing) return@post
                results.clear()
                results.addAll(matches)
                adapter.notifyDataSetChanged()
                val n = results.size
                countBadge.text = if (n == 1) "1 match" else "$n matches"
                if (n == 0) {
                    emptyHint.text =
                        when {
                            activeFilter.achievementsOnly && raKeys.isEmpty() ->
                                "No matched RetroAchievements sets yet. Sync in Settings → Achievements."
                            activeFilter.isActive -> "No matching titles"
                            else -> "Type or pick a filter to search your library"
                        }
                    emptyHint.visibility = View.VISIBLE
                    resultsList.visibility = View.GONE
                } else {
                    emptyHint.visibility = View.GONE
                    resultsList.visibility = View.VISIBLE
                    if (resultsList.selectedItemPosition !in results.indices) {
                        resultsList.setSelection(0)
                    }
                }
            }
        }
    }

    fun syncQueryField(newQuery: String) {
        if (queryField.text.toString() == newQuery) return
        suppressQueryWatcher = true
        queryField.setText(newQuery)
        queryField.setSelection(newQuery.length)
        suppressQueryWatcher = false
    }

    fun updateFilter(next: SearchFilter, scale: Float) {
        filter = next
        syncQueryField(next.query)
        updateChipLabels(scale)
        runLiveFilter()
    }

    fun focusSection(section: Int) {
        activeSection =
            when {
                section == 1 && !keyboardVisible -> if (results.isNotEmpty()) 2 else 0
                section == 2 && results.isEmpty() -> if (keyboardVisible) 1 else 0
                else -> section.coerceIn(0, 2)
            }
        syncResultsSelector()
        when (activeSection) {
            0 -> {
                val target = chipButtons.getOrNull(chipIndex.coerceIn(chipButtons.indices)) ?: return
                target.requestFocusFromTouch()
                chipsScroll.post {
                    val scrollX = (target.left - chipsScroll.width / 3).coerceAtLeast(0)
                    chipsScroll.smoothScrollTo(scrollX, 0)
                }
            }
            1 -> {
                val row = keyButtons.getOrNull(keyRow.coerceIn(keyButtons.indices)) ?: return
                val btn = row.getOrNull(keyCol.coerceIn(row.indices)) ?: return
                btn.requestFocusFromTouch()
            }
            2 -> {
                if (results.isNotEmpty()) {
                    resultsList.requestFocusFromTouch()
                    if (resultsList.selectedItemPosition !in results.indices) {
                        resultsList.setSelection(0)
                    }
                }
            }
        }
    }

    fun toggleKeyboard(scale: Float) {
        keyboardVisible = !keyboardVisible
        keyboardContainer.visibility = if (keyboardVisible) View.VISIBLE else View.GONE
        updateChipLabels(scale)
        if (!keyboardVisible && activeSection == 1) {
            focusSection(if (results.isNotEmpty()) 2 else 0)
        } else if (keyboardVisible) {
            focusSection(1)
        }
    }

    fun pickSystem(scale: Float) {
        val options = buildList {
            add(
                PanelWindow.Choice(
                    if (filter.system == null) "check-fat-duotone" else "squares-four",
                    "All systems",
                    action = {
                        updateFilter(filter.copy(system = null), scale)
                        focusSection(0)
                    },
                    active = filter.system == null,
                )
            )
            for ((folder, title) in systems) {
                val active = filter.system == folder
                add(
                    PanelWindow.Choice(
                        if (active) "check-fat-duotone" else "game-controller",
                        title,
                        action = {
                            updateFilter(filter.copy(system = folder), scale)
                            focusSection(0)
                        },
                        active = active,
                    )
                )
            }
        }
        val initial = options.indexOfFirst { it.active }.coerceAtLeast(0)
        choices("Filter by system", options, initial, stackOnTop = true)
    }

    fun pickGenre(scale: Float) {
        val options = buildList {
            add(
                PanelWindow.Choice(
                    if (filter.genre == null) "check-fat-duotone" else "squares-four",
                    "All genres",
                    action = {
                        updateFilter(filter.copy(genre = null), scale)
                        focusSection(0)
                    },
                    active = filter.genre == null,
                )
            )
            for (genre in genres) {
                val active = filter.genre.equals(genre, ignoreCase = true)
                add(
                    PanelWindow.Choice(
                        if (active) "check-fat-duotone" else "sparkle-duotone",
                        genre,
                        action = {
                            updateFilter(filter.copy(genre = genre), scale)
                            focusSection(0)
                        },
                        active = active,
                    )
                )
            }
        }
        val initial = options.indexOfFirst { it.active }.coerceAtLeast(0)
        choices("Filter by genre", options, initial, stackOnTop = true)
    }

    var sheetScale = 1f
    sheet =
        showSheet(
            style = SheetStyle.FULL_SHEET,
            onDismiss = { dismissed.set(true) },
        ) { ctx, dialog ->
            val scale = panelScale(ctx)
            sheetScale = scale
            val (metricsW, metricsH) = hostMetrics(ctx)
            val wideSheet = metricsW.toFloat() / metricsH.toFloat() >= 1.5f
            val hPad = px(30, scale)
            val root =
                column(ctx).apply {
                    accessibilityPaneTitle = "Search and filter"
                }

            // Header: search input + result count badge
            val header =
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(hPad, px(22, scale), hPad, px(14, scale))
                }
            val searchIcon =
                ImageView(ctx).apply {
                    setImageDrawable(type.drawable(host, "magnifying-glass-bold", colors.accentInk, px(40, scale)))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
            header.addView(
                searchIcon,
                LinearLayout.LayoutParams(px(44, scale), px(44, scale)).apply {
                    marginEnd = px(16, scale)
                },
            )
            queryField =
                EditText(ctx).apply {
                    hint = "Search games, apps & folders…"
                    setHintTextColor(colors.muted)
                    setTextColor(colors.ink)
                    typeface = type.bold
                    letterSpacing = PanelStyle.LETTER_SPACING
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, panelText(ctx, 38, scale).toFloat())
                    isSingleLine = true
                    imeOptions = EditorInfo.IME_ACTION_SEARCH
                    background = PanelStyle.inputBackground(this@searchSheet.colors, px(24, scale), scale)
                    setPadding(px(24, scale), px(14, scale), px(24, scale), px(14, scale))
                    setText(filter.query)
                    setSelection(filter.query.length)
                    contentDescription = "Search query"
                    setOnClickListener {
                        requestFocus()
                        val imm = ctx.getSystemService(InputMethodManager::class.java)
                        imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                    }
                    setOnEditorActionListener { _, _, _ ->
                        applyToGrid()
                        true
                    }
                    addTextChangedListener(
                        object : TextWatcher {
                            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                            override fun afterTextChanged(s: Editable?) {
                                if (suppressQueryWatcher) return
                                filter = filter.copy(query = s?.toString().orEmpty())
                                runLiveFilter()
                            }
                        }
                    )
                }
            header.addView(queryField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            countBadge =
                text("", panelText(ctx, 30, scale), colors.accentInk, type.heavy, ctx).apply {
                    background = surface(colors.selection, px(999, scale))
                    setPadding(px(22, scale), px(10, scale), px(22, scale), px(10, scale))
                }
            header.addView(
                countBadge,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = px(16, scale) },
            )
            root.addView(header)

            // Filter chips row
            val chipsRow =
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(hPad, px(4, scale), hPad, px(12, scale))
                }
            chipButtons.clear()
            fun addChip(idx: Int, onClick: () -> Unit) {
                val chip =
                    Button(ctx).apply {
                        typeface = type.bold
                        letterSpacing = PanelStyle.LETTER_SPACING
                        isAllCaps = false
                        isSingleLine = true
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, panelText(ctx, 29, scale).toFloat())
                        setPadding(px(24, scale), px(8, scale), px(24, scale), px(8, scale))
                        val chipH = px(62, scale)
                        minHeight = chipH
                        minimumHeight = chipH
                        minWidth = px(92, scale)
                        minimumWidth = px(92, scale)
                        setDefaultFocusHighlightEnabled(false)
                        setOnFocusChangeListener { _, hasFocus ->
                            if (hasFocus) {
                                activeSection = 0
                                chipIndex = idx
                                syncResultsSelector()
                            }
                        }
                        setOnClickListener {
                            chipIndex = idx
                            onClick()
                        }
                    }
                val lp =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (idx > 0) marginStart = px(12, scale)
                    }
                chipsRow.addView(chip, lp)
                chipButtons.add(chip)
            }
            addChip(0) { pickSystem(scale) }
            addChip(1) { pickGenre(scale) }
            addChip(2) { updateFilter(filter.copy(favoritesOnly = !filter.favoritesOnly), scale) }
            addChip(3) { updateFilter(filter.copy(unplayedOnly = !filter.unplayedOnly), scale) }
            addChip(4) { updateFilter(filter.copy(multiplayerOnly = !filter.multiplayerOnly), scale) }
            addChip(5) { updateFilter(filter.copy(achievementsOnly = !filter.achievementsOnly), scale) }
            addChip(6) { toggleKeyboard(scale) }
            addChip(7) { applyToGrid() }
            updateChipLabels(scale)

            chipsScroll =
                HorizontalScrollView(ctx).apply {
                    isHorizontalScrollBarEnabled = false
                    isHorizontalFadingEdgeEnabled = true
                    setFadingEdgeLength(px(44, scale))
                    isFocusable = false
                    setDefaultFocusHighlightEnabled(false)
                    addView(chipsRow)
                }
            root.addView(
                chipsScroll,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            root.addView(sheetDivider(ctx, scale))

            // Main body: side-by-side on 16:9 wide displays, stacked on 4:3 panels
            val body =
                LinearLayout(ctx).apply {
                    orientation = if (wideSheet) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                }

            // Controller-navigable On-Screen Keyboard
            keyboardContainer =
                column(ctx).apply {
                    setPadding(
                        hPad,
                        px(12, scale),
                        if (wideSheet) px(16, scale) else hPad,
                        px(10, scale),
                    )
                }
            keyButtons.clear()
            val keyH = if (wideSheet) px(74, scale) else px(54, scale)
            val keyGap = px(6, scale)
            for ((rIdx, keys) in ControllerKeyboard.ROWS.withIndex()) {
                val rowLayout =
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                val rowBtns = ArrayList<Button>(keys.size)
                for ((cIdx, key) in keys.withIndex()) {
                    val isAccent = key.action == ControllerKeyboard.KeyAction.DONE
                    val keyTint = if (isAccent) colors.buttonPrimary else colors.tile
                    val keyBtn =
                        Button(ctx).apply {
                            text = key.label
                            contentDescription = key.spoken
                            typeface = if (isAccent) type.heavy else type.bold
                            letterSpacing = PanelStyle.LETTER_SPACING
                            isAllCaps = false
                            isSingleLine = true
                            setTextColor(if (isAccent) colors.accentInk else colors.ink)
                            setTextSize(
                                TypedValue.COMPLEX_UNIT_PX,
                                panelText(ctx, if (key.label.length > 2) 23 else 29, scale).toFloat(),
                            )
                            background = focusablePill(keyTint, colors, px(16, scale), scale, active = false)
                            setPadding(px(4, scale), 0, px(4, scale), 0)
                            minWidth = 0
                            minimumWidth = 0
                            minHeight = keyH
                            setDefaultFocusHighlightEnabled(false)
                            setOnFocusChangeListener { _, hasFocus ->
                                if (hasFocus) {
                                    activeSection = 1
                                    keyRow = rIdx
                                    keyCol = cIdx
                                    syncResultsSelector()
                                }
                            }
                            setOnClickListener {
                                keyRow = rIdx
                                keyCol = cIdx
                                if (key.action == ControllerKeyboard.KeyAction.DONE) {
                                    applyToGrid()
                                } else {
                                    val updated = ControllerKeyboard.applyKey(filter.query, key)
                                    updateFilter(filter.copy(query = updated), scale)
                                }
                            }
                        }
                    val lp =
                        LinearLayout.LayoutParams(0, keyH, 1f).apply {
                            if (cIdx > 0) marginStart = keyGap
                        }
                    rowLayout.addView(keyBtn, lp)
                    rowBtns.add(keyBtn)
                }
                val rowLp =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        if (rIdx > 0) topMargin = keyGap
                    }
                keyboardContainer.addView(rowLayout, rowLp)
                keyButtons.add(rowBtns)
            }

            // Results pane
            val resultsPane =
                column(ctx).apply {
                    setPadding(
                        if (wideSheet) px(16, scale) else hPad,
                        px(10, scale),
                        hPad,
                        px(8, scale),
                    )
                }
            emptyHint =
                text("", panelText(ctx, 33, scale), colors.muted, type.bold, ctx).apply {
                    gravity = Gravity.CENTER
                    setPadding(px(20, scale), px(36, scale), px(20, scale), px(36, scale))
                    visibility = View.GONE
                }
            resultsPane.addView(emptyHint)

            adapter =
                object : ArrayAdapter<Entry>(ctx, android.R.layout.simple_list_item_1, results) {
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                        val item = results[position]
                        val row =
                            LinearLayout(ctx).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(px(20, scale), px(12, scale), px(20, scale), px(12, scale))
                                minimumHeight = maxOf(touchSize(ctx), px(94, scale))
                            }
                        val thumbSize = px(72, scale)
                        val cachedThumb = thumbCache[item.key]
                        val tileBitmap =
                            cachedThumb
                                ?: if (pendingThumbs.add(item.key)) {
                                    host.art.loadTile(item) { square ->
                                        pendingThumbs.remove(item.key)
                                        if (!dismissed.get() && sheet.isShowing) {
                                            thumbCache[item.key] = square
                                            adapter.notifyDataSetChanged()
                                        }
                                    }?.also { pendingThumbs.remove(item.key) }
                                } else {
                                    host.art.tile(item)
                                }
                        if (tileBitmap != null) {
                            thumbCache[item.key] = tileBitmap
                            val iv =
                                ImageView(ctx).apply {
                                    scaleType = ImageView.ScaleType.CENTER_CROP
                                    setImageBitmap(tileBitmap)
                                    PanelStyle.applySquircleFrame(
                                        this,
                                        this@searchSheet.colors.tile,
                                        this@searchSheet.colors.hairline,
                                        px(2, scale),
                                    )
                                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                }
                            row.addView(
                                iv,
                                LinearLayout.LayoutParams(thumbSize, thumbSize).apply {
                                    marginEnd = px(18, scale)
                                },
                            )
                        } else {
                            val iconName =
                                when {
                                    item.folder() -> "folder-open"
                                    item.rom != null -> "game-controller"
                                    else -> "squares-four"
                                }
                            val glyph =
                                ImageView(ctx).apply {
                                    setImageDrawable(type.drawable(host, iconName, iconColor(iconName), px(34, scale)))
                                    scaleType = ImageView.ScaleType.FIT_CENTER
                                    val p = px(16, scale)
                                    setPadding(p, p, p, p)
                                    PanelStyle.applySquircleFrame(
                                        this,
                                        this@searchSheet.colors.buttonSecondary,
                                        this@searchSheet.colors.hairline,
                                        px(1, scale),
                                    )
                                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                }
                            row.addView(
                                glyph,
                                LinearLayout.LayoutParams(thumbSize, thumbSize).apply {
                                    marginEnd = px(18, scale)
                                },
                            )
                        }
                        val col = column(ctx)
                        val titleView =
                            text(item.title, panelText(ctx, 35, scale), colors.ink, type.bold, ctx).apply {
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            }
                        col.addView(titleView)
                        val subParts = buildList {
                            item.system?.let { add(it.title) }
                                ?: add(if (item.folder()) "Folder" else "App")
                            val genre = item.field("genre")
                            if (genre.isNotEmpty()) add(genre)
                            if (item.favorite) add("♥ Favorite")
                        }
                        val subtitle = subParts.joinToString("  ·  ")
                        if (subtitle.isNotEmpty()) {
                            col.addView(
                                text(subtitle, panelText(ctx, 26, scale), colors.muted, type.regular, ctx).apply {
                                    maxLines = 1
                                    ellipsize = TextUtils.TruncateAt.END
                                    setPadding(0, px(2, scale), 0, 0)
                                }
                            )
                        }
                        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        row.contentDescription = "${item.title}, $subtitle"
                        return row
                    }
                }
            activeResultsSelector = listSelector(colors, px(22, scale), px(2, scale))
            resultsList =
                ListView(ctx).apply {
                    this.adapter = adapter
                    selector = idleResultsSelector
                    divider = null
                    isVerticalFadingEdgeEnabled = true
                    setFadingEdgeLength(px(40, scale))
                    setOnFocusChangeListener { _, hasFocus ->
                        if (hasFocus) activeSection = 2
                        syncResultsSelector()
                    }
                    setOnItemClickListener { _, _, position, _ ->
                        val picked = results.getOrNull(position) ?: return@setOnItemClickListener
                        applyToGrid(focusKey = picked.key)
                    }
                }
            resultsReady = true
            resultsPane.addView(
                resultsList,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f,
                ),
            )

            if (wideSheet) {
                body.addView(
                    keyboardContainer,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.08f),
                )
                body.addView(
                    View(ctx).apply {
                        setBackgroundColor(colors.hairline)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(px(2, scale), ViewGroup.LayoutParams.MATCH_PARENT),
                )
                body.addView(
                    resultsPane,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f),
                )
            } else {
                body.addView(
                    keyboardContainer,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                body.addView(
                    resultsPane,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        0,
                        1f,
                    ),
                )
            }
            root.addView(
                body,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
            )
            root.addView(sheetDivider(ctx, scale))
            root.addView(
                sheetPromptBar(
                    ctx,
                    scale,
                    PromptButton.L to "Prev area",
                    PromptButton.R to "Next area",
                    PromptButton.X to "Reset",
                    PromptButton.Y to "Keyboard",
                    PromptButton.CANCEL to "Close",
                ).apply {
                    setPadding(hPad, px(8, scale), hPad, px(10, scale))
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            root
        }

    // Populate initial results asynchronously off the main thread.
    runLiveFilter()
    keyButtons.getOrNull(keyRow)?.getOrNull(keyCol)?.post {
        if (sheet.isShowing) focusSection(1)
    }

    sheet.setOnKeyListener { _, code, event ->
        if (queryField.hasFocus() && code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_ESCAPE) {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.action == KeyEvent.ACTION_DOWN) focusSection(0)
                return@setOnKeyListener true
            }
            return@setOnKeyListener false
        }
        when (code) {
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_L2 -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val prev = if (activeSection == 0) 2 else activeSection - 1
                    focusSection(prev)
                }
                true
            }
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_R2 -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val next = (activeSection + 1) % 3
                    focusSection(next)
                }
                true
            }
            KeyEvent.KEYCODE_BUTTON_Y -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    toggleKeyboard(sheetScale)
                }
                true
            }
            KeyEvent.KEYCODE_BUTTON_X -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    updateFilter(SearchFilter(), sheetScale)
                }
                true
            }
            KeyEvent.KEYCODE_DEL -> {
                if (event.action == KeyEvent.ACTION_DOWN && filter.query.isNotEmpty()) {
                    updateFilter(filter.copy(query = filter.query.dropLast(1)), sheetScale)
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val delta = if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                when (activeSection) {
                    0 -> {
                        if (event.action == KeyEvent.ACTION_DOWN && chipButtons.isNotEmpty()) {
                            chipIndex = Math.floorMod(chipIndex + delta, chipButtons.size)
                            focusSection(0)
                        }
                        true
                    }
                    1 -> {
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            val (r, c) = ControllerKeyboard.stepHorizontal(keyRow, keyCol, delta)
                            keyRow = r
                            keyCol = c
                            focusSection(1)
                        }
                        true
                    }
                    2 -> {
                        if (event.action == KeyEvent.ACTION_DOWN && keyboardVisible) {
                            focusSection(1)
                        }
                        true
                    }
                    else -> false
                }
            }
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val delta = if (code == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                when (activeSection) {
                    0 -> {
                        if (event.action == KeyEvent.ACTION_DOWN && delta > 0) {
                            focusSection(if (keyboardVisible) 1 else 2)
                        }
                        true
                    }
                    1 -> {
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            val next = ControllerKeyboard.stepVertical(keyRow, keyCol, delta)
                            if (next != null) {
                                keyRow = next.first
                                keyCol = next.second
                                focusSection(1)
                            } else if (delta < 0) {
                                focusSection(0)
                            } else if (results.isNotEmpty()) {
                                focusSection(2)
                            }
                        }
                        true
                    }
                    2 -> {
                        if (delta < 0 && resultsList.selectedItemPosition <= 0) {
                            if (event.action == KeyEvent.ACTION_DOWN) {
                                focusSection(if (keyboardVisible) 1 else 0)
                            }
                            true
                        } else {
                            false
                        }
                    }
                    else -> false
                }
            }
            else -> handle(sheet, code, event)
        }
    }
}
