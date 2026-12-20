package town.aly.kirakira

import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.widget.*
import java.util.*
import town.aly.kirakira.PanelStyle.listSelector
import town.aly.kirakira.PanelStyle.style
import town.aly.kirakira.PanelStyle.surface

/** Shared console sheet layout, styling and input for both display contexts. */
abstract class PanelWindow(internal val host: CompanionHost) {
    internal abstract val buttons: ControllerButtons
    internal open val buttonStyle: ButtonStyle
        get() = ButtonStyle.read(host.prefs)
    internal abstract fun handle(sheet: ConsoleSheet, code: Int, event: KeyEvent): Boolean
    internal abstract fun chooseGameEmulator(item: Entry, onUpdated: (() -> Unit)? = null)
    internal abstract fun play(item: Entry, session: SuspendedGame?)
    internal abstract fun showSheet(
        style: SheetStyle = SheetStyle.SLIDE_OVER,
        onSecond: Boolean? = null,
        stackOnTop: Boolean = false,
        onDismiss: (() -> Unit)? = null,
        build: (Context, ConsoleSheet) -> View,
    ): ConsoleSheet

    internal val colors = host.palette
    internal val type = Studio(host)

    internal fun hostMetrics(context: Context): Pair<Int, Int> {
        val bounds =
            context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        return bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
    }

    internal fun uiScale(context: Context): Float {
        val (w, h) = hostMetrics(context)
        return minOf(1f, w / 1920f, h / 1080f).coerceAtLeast(0.55f)
    }

    // A nearly square lower screen has room for full-size text. Reflow the content
    // instead of fitting an entire 16:9 layout into the available width.
    internal fun panelScale(ctx: Context): Float {
        val (w, h) = hostMetrics(ctx)
        return minOf(1f, w / 1200f, h / 960f).coerceAtLeast(.55f)
    }

    internal fun touchSize(ctx: Context, scale: Float = panelScale(ctx)): Int {
        val rawDp = Math.round(48 * ctx.resources.displayMetrics.density)
        return rawDp.coerceIn(px(56, scale), px(86, scale))
    }

    internal fun panelText(ctx: Context, size: Int, scale: Float): Int =
        Math.round(
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                size * scale / ctx.resources.displayMetrics.density,
                ctx.resources.displayMetrics,
            )
        )

    internal fun px(base: Int, scale: Float): Int = Math.round(base * scale).coerceAtLeast(1)

    internal fun px(base: Float, scale: Float): Float = base * scale

    internal data class Choice(
        val icon: String,
        val name: String,
        val action: () -> Unit,
        val active: Boolean = false,
        val muted: Boolean = false,
    )

    internal fun sheetDivider(ctx: Context, scale: Float): View =
        View(ctx).apply {
            setBackgroundColor(colors.hairline)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams =
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(2, scale))
        }

    internal fun sheetPromptBar(
        ctx: Context,
        scale: Float,
        vararg prompts: Pair<PromptButton, String>,
    ): View =
        object : View(ctx) {
            private val capRadius = 15.5f * scale
            private val fontSize = 25f * scale
            private val capToText = 10f * scale
            private val itemGap = 24f * scale

            init {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                isFocusable = false
                isClickable = false
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val style = buttonStyle
                val btns = buttons
                var totalW = 0f
                for ((idx, pair) in prompts.withIndex()) {
                    val token = style.token(pair.first, btns)
                    val capW = PromptBarRenderer.measureCapWidth(type, token, capRadius)
                    val labelW = type.measure(pair.second, fontSize, type.bold)
                    if (idx > 0) totalW += itemGap
                    totalW += capW + capToText + labelW
                }
                val desiredW = Math.ceil(totalW.toDouble()).toInt() + paddingLeft + paddingRight
                val desiredH = px(48, scale) + paddingTop + paddingBottom
                setMeasuredDimension(
                    resolveSize(desiredW, widthMeasureSpec),
                    resolveSize(desiredH, heightMeasureSpec),
                )
            }

            override fun onDraw(canvas: Canvas) {
                val style = buttonStyle
                val btns = buttons
                val cy = height * 0.5f
                var cursorX = paddingLeft.toFloat()
                val maxRight = (width - paddingRight).toFloat()
                for ((idx, pair) in prompts.withIndex()) {
                    val token = style.token(pair.first, btns)
                    val capW = PromptBarRenderer.measureCapWidth(type, token, capRadius)
                    val labelW = type.measure(pair.second, fontSize, type.bold)
                    val groupW = capW + capToText + labelW
                    val startX = if (idx == 0) cursorX else cursorX + itemGap
                    if (startX + groupW > maxRight && idx > 0) break
                    PromptBarRenderer.drawCap(
                        canvas,
                        type,
                        colors,
                        token,
                        startX + capW * 0.5f,
                        cy,
                        capRadius,
                        style,
                    )
                    type.label(
                        canvas,
                        pair.second,
                        startX + capW + capToText,
                        cy + fontSize * 0.35f,
                        fontSize,
                        colors.muted,
                        type.bold,
                        Paint.Align.LEFT,
                    )
                    cursorX = startX + groupW
                }
            }
        }

    internal fun sheetButton(
        ctx: Context,
        label: String,
        tint: Int,
        scale: Float,
        description: String? = null,
        weight: Float = 0f,
        onClick: () -> Unit,
    ): Button {
        val btn = Button(ctx)
        btn.text = label
        if (description != null) btn.contentDescription = description
        btn.isSingleLine = true
        btn.ellipsize = TextUtils.TruncateAt.END
        btn.layoutParams =
            if (weight > 0f) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
            else LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        style(btn, tint, colors, type, scale)
        btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, panelText(ctx, 36, scale).toFloat())
        btn.minHeight = maxOf(touchSize(ctx), px(104, scale))
        btn.setOnClickListener { onClick() }
        return btn
    }

    internal fun confirmSheet(
        title: String,
        message: String,
        positiveLabel: String,
        negativeLabel: String? = null,
        focusNegative: Boolean = false,
        stackOnTop: Boolean = false,
        onPositive: () -> Unit = {},
    ): ConsoleSheet {
        val actionButtons = ArrayList<Button>(2)
        var initialFocus: Button? = null
        val sheet =
            showSheet(style = SheetStyle.MODAL_SHEET, stackOnTop = stackOnTop) { ctx, dialog ->
                val scale = panelScale(ctx)
                val root = column(ctx)
                val body = column(ctx).apply {
                    setPadding(px(42, scale), px(34, scale), px(42, scale), px(28, scale))
                }
                val heading = text(title, panelText(ctx, 50, scale), colors.ink, type.heavy, ctx).apply {
                    isAccessibilityHeading = true
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                body.addView(heading)
                val copy = text(message, panelText(ctx, 35, scale), colors.muted, type.regular, ctx).apply {
                    setPadding(0, px(16, scale), 0, 0)
                }
                body.addView(copy)
                root.addView(body)
                root.addView(sheetDivider(ctx, scale))

                val bar =
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(px(28, scale), px(18, scale), px(28, scale), px(14, scale))
                    }
                val promptHints =
                    if (negativeLabel != null) {
                        sheetPromptBar(
                            ctx,
                            scale,
                            PromptButton.CONFIRM to positiveLabel,
                            PromptButton.CANCEL to negativeLabel,
                        )
                    } else {
                        sheetPromptBar(ctx, scale, PromptButton.CONFIRM to positiveLabel)
                    }
                bar.addView(
                    promptHints,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
                actionButtons.clear()
                if (negativeLabel != null) {
                    val neg =
                        sheetButton(ctx, negativeLabel, colors.buttonSecondary, scale) {
                            host.soundBack()
                            dialog.dismiss()
                        }
                    bar.addView(neg)
                    actionButtons.add(neg)
                    if (focusNegative) initialFocus = neg
                }
                val pos =
                    sheetButton(ctx, positiveLabel, colors.buttonPrimary, scale) {
                        host.soundConfirm()
                        dialog.dismiss()
                        onPositive()
                    }
                bar.addView(pos)
                actionButtons.add(pos)
                if (initialFocus == null) initialFocus = pos
                root.addView(bar)
                root
            }
        initialFocus?.post { if (sheet.isShowing) initialFocus?.requestFocusFromTouch() }
        sheet.setOnKeyListener { _, code, event ->
            if (
                (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) &&
                    actionButtons.size > 1
            ) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val current = actionButtons.indexOfFirst { it.hasFocus() }.coerceAtLeast(0)
                    val step = if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                    val next = (current + step).coerceIn(actionButtons.indices)
                    if (next != current) {
                        actionButtons[next].requestFocusFromTouch()
                        host.soundFocus(step)
                    } else {
                        host.soundBump()
                    }
                }
                true
            } else {
                handle(sheet, code, event)
            }
        }
        return sheet
    }

    internal fun choices(
        title: String,
        options: List<Choice>,
        initialSelection: Int = 0,
        stackOnTop: Boolean = false,
        description: String? = null,
    ): ConsoleSheet {
        lateinit var listView: ListView
        val sheet =
            showSheet(style = SheetStyle.SLIDE_OVER, stackOnTop = stackOnTop) { ctx, dialog ->
                val scale = panelScale(ctx)
                val root = column(ctx)
                val header =
                    column(ctx).apply {
                        setPadding(px(36, scale), px(26, scale), px(32, scale), px(18, scale))
                    }
                val name = text(title, panelText(ctx, 50, scale), colors.ink, type.heavy, ctx).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    isAccessibilityHeading = true
                }
                header.addView(name)
                if (description != null) {
                    val detail =
                        text(description, panelText(ctx, 34, scale), colors.muted, type.regular, ctx).apply {
                            setPadding(0, px(10, scale), 0, 0)
                        }
                    header.addView(detail)
                }
                root.addView(header)
                root.addView(sheetDivider(ctx, scale))

                val adapter =
                    object :
                        ArrayAdapter<Choice>(
                            ctx,
                            android.R.layout.simple_list_item_1,
                            options,
                        ) {
                        override fun getView(i: Int, view: View?, parent: ViewGroup): View {
                            val row = super.getView(i, view, parent) as TextView
                            val option = options[i]
                            row.text = option.name
                            row.contentDescription =
                                if (option.active) "${option.name}, selected" else option.name
                            row.typeface = type.bold
                            row.letterSpacing = PanelStyle.LETTER_SPACING
                            row.setTextSize(TypedValue.COMPLEX_UNIT_PX, panelText(ctx, 40, scale).toFloat())
                            row.setSingleLine(false)
                            row.maxLines = 2
                            row.ellipsize = TextUtils.TruncateAt.END
                            row.setTextColor(
                                when {
                                    option.active -> colors.accentInk
                                    option.muted -> colors.muted
                                    else -> colors.ink
                                }
                            )
                            row.minHeight = maxOf(touchSize(ctx, scale), px(124, scale))
                            row.setPadding(px(34, scale), 0, px(30, scale), 0)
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
                                type.drawable(host, option.icon, tint, px(44, scale))
                            val inset = px(12, scale)
                            val box = px(68, scale)
                            val icon =
                                LayerDrawable(arrayOf(bubble, glyph)).apply {
                                    setLayerInset(1, inset, inset, inset, inset)
                                    setBounds(0, 0, box, box)
                                }
                            val activeCheck =
                                if (option.active && option.icon != "check-fat-duotone") {
                                    type.drawable(host, "check-fat-duotone", colors.accentInk, px(36, scale))
                                } else {
                                    null
                                }
                            row.setCompoundDrawables(icon, null, activeCheck, null)
                            row.compoundDrawablePadding = px(24, scale)
                            return row
                        }
                    }
                val list = ListView(ctx)
                listView = list
                list.adapter = adapter
                list.selector = listSelector(colors, px(30, scale), px(2, scale))
                list.divider = null
                list.isVerticalFadingEdgeEnabled = true
                list.setFadingEdgeLength(px(52, scale))
                list.scrollBarFadeDuration = 450
                list.setPadding(px(14, scale), 0, px(14, scale), 0)
                list.setOnItemClickListener { _, _, i, _ ->
                    if (i in options.indices) {
                        host.soundConfirm()
                        dialog.dismiss()
                        host.main.post { options[i].action() }
                    }
                }
                root.addView(
                    list,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f,
                    ),
                )
                root
            }
        val scale = panelScale(sheet.context)
        val rowHeight = maxOf(touchSize(sheet.context), px(124, scale))
        val (_, metricsH) = hostMetrics(sheet.context)
        val estimatedListH = rowHeight * options.size + px(146, scale)
        if (estimatedListH > (metricsH * 0.80f).toInt()) {
            sheet.configureSize(heightPx = (metricsH * 0.84f).toInt())
        }
        listView.requestFocusFromTouch()
        if (options.isNotEmpty()) {
            val target = initialSelection.coerceIn(options.indices)
            listView.setSelection(target)
            listView.post {
                if (sheet.isShowing) {
                    listView.requestFocusFromTouch()
                    listView.setSelection(target)
                }
            }
        }
        sheet.setOnKeyListener { _, code, event ->
            // Stick steps and keys forwarded from the other display bypass Android's
            // normal transition out of touch mode. Let ListView own selection and scrolling.
            val vertical = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
            if (event.action == KeyEvent.ACTION_DOWN && (vertical || buttons.isConfirm(code))) {
                if (listView.isInTouchMode || !listView.hasFocus()) listView.requestFocusFromTouch()
            }
            if (vertical) {
                listView.dispatchKeyEvent(event)
                true
            } else {
                handle(sheet, code, event)
            }
        }
        return sheet
    }

    internal fun iconColor(name: String): Int {
        return when (name) {
            "heart",
            "heart-fill",
            "trash",
            "minus-circle",
            "link-break-bold",
            "x-bold" -> colors.toolbar[1]
            "trophy",
            "trophy-fill",
            "sun-duotone",
            "speaker-high-duotone",
            "clock-counter-clockwise",
            "clock-counter-clockwise-bold" -> colors.toolbar[2]
            "key-bold",
            "sparkle-duotone",
            "sliders-horizontal",
            "pencil-simple",
            "music-notes-duotone",
            "timer-duotone" -> colors.accentInk
            "folder-open",
            "folder-open-fill",
            "folder-simple-plus",
            "music-note-bold",
            "push-pin",
            "push-pin-slash",
            "download-simple-bold",
            "arrows-clockwise",
            "magnifying-glass",
            "magnifying-glass-bold" -> colors.toolbar[4]
            "squares-four",
            "squares-four-fill",
            "monitor-play-duotone",
            "moon-stars-duotone",
            "vibrate-duotone",
            "image-square-bold",
            "swap" -> colors.toolbar[5]
            "game-controller",
            "game-controller-fill",
            "check-fat-duotone",
            "arrows-out-cardinal",
            "arrows-out-simple-bold" -> colors.toolbar[3]
            else -> colors.muted
        }
    }

    internal fun closeLabel(session: SuspendedGame): String {
        if (!ShizukuBridge.isReadyCached()) return "Close or dismiss"
        val label = if (session.isRom) "Close game" else "Close app"
        val count = session.companionPackages.size
        if (count == 0 || !NowPlaying.closeCompanionOnQuit(host.prefs)) return label
        return "$label + $count companion " + if (count == 1) "app" else "apps"
    }

    internal fun text(
        value: String,
        size: Int,
        color: Int,
        face: Typeface,
        ctx: Context = host,
    ): TextView {
        val line = TextView(ctx)
        line.typeface = face
        line.letterSpacing = PanelStyle.LETTER_SPACING
        line.setTextColor(color)
        line.setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        line.text = value
        line.setLineSpacing(3f, 1.09f)
        return line
    }

    internal fun column(ctx: Context): LinearLayout {
        val layout = LinearLayout(ctx)
        layout.orientation = LinearLayout.VERTICAL
        return layout
    }

    internal fun findScrollView(view: View?): ScrollView? {
        var current: ViewParent? = view?.parent
        while (current != null) {
            if (current is ScrollView) return current
            current = current.parent
        }
        return null
    }

    internal fun findAnyScrollView(view: View?): ScrollView? {
        if (view is ScrollView && view.isShown) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findAnyScrollView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    internal fun findListView(view: View?): ListView? {
        if (view is ListView && view.isShown) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findListView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
