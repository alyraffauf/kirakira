package town.aly.kirakira

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import kotlin.math.roundToInt

/** Android owns row selection and scrolling. The selected item also drives the other display. */
internal class SettingsList(
    context: Context,
    private val pages: PageModel,
    private val panel: PanelLayout,
    val page: Page,
    private val painter: PagePainter,
) : LinearLayout(context) {
    private val colors = painter.colors
    private val list = ListView(context)
    private val caption = label(36, colors.muted)
    private val rowHeight = px(if (page.isPalette) 124 else 136)
    private var syncingSelection = false
    private val rows = object : BaseAdapter() {
        override fun getCount() = pages.items.size
        override fun getItem(position: Int) = pages.items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup) =
            row(position, getItem(position))
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        val y = px(PanelLayout.BAR_INSET.toInt() + PanelLayout.BAR_HEIGHT.toInt() / 2 + 20)
        layoutParams = FrameLayout.LayoutParams(px((panel.toolbarHalf * 2).toInt()), -1, Gravity.CENTER_HORIZONTAL).apply {
            setMargins(0, y, 0, y)
        }
        caption.gravity = Gravity.CENTER
        caption.setPadding(0, px(10), 0, px(10))
        if (page != Page.SYSTEM) addView(caption)
        list.divider = null
        list.isVerticalFadingEdgeEnabled = true
        list.setFadingEdgeLength(px(48))
        list.scrollBarStyle = SCROLLBARS_OUTSIDE_OVERLAY
        list.setPadding(0, 0, px(8), 0)
        list.clipToPadding = false
        list.selector = PanelStyle.surface(colors.selection, px(42)).apply {
            setStroke(px(2), Palette.withAlpha(painter.colors.accent, 150))
        }
        list.adapter = rows
        list.setOnItemClickListener { _, _, position, _ -> pages.activate(position) }
        list.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                if (!syncingSelection && isAttachedToWindow && pages.page == page && pages.index != position) {
                    pages.focus(position)
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
        addView(list, LayoutParams(-1, -2, if (page == Page.SYSTEM) 1f else 0f))
        if (page == Page.SYSTEM) addView(caption)
    }

    fun status(status: String?) {
        caption.text = status
        caption.visibility = if (status.isNullOrEmpty()) GONE else VISIBLE
    }

    fun refresh(message: String?) {
        status(message)
        val target = pages.index
        syncingSelection = true
        try {
            rows.notifyDataSetChanged()
            if (list.selectedItemPosition != target || !list.hasFocus()) {
                val offset = if (target < 3) target * rowHeight else 0
                list.setSelectionFromTop(target, offset)
                list.requestFocusFromTouch()
                list.setSelectionFromTop(target, offset)
            }
        } finally {
            syncingSelection = false
        }
    }

    fun move(code: Int) {
        // Home receives the controller even when this list lives on the secondary display.
        if (!list.hasFocus() || list.isInTouchMode) list.requestFocusFromTouch()
        list.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        list.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        val current = list.selectedItemPosition
        if (current >= 0 && current != pages.index) pages.focus(current)
    }

    private fun px(value: Int) = (value * panel.scale).roundToInt()

    private fun label(size: Int, tint: Int) = TextView(context).apply {
        typeface = painter.bold
        letterSpacing = PanelStyle.LETTER_SPACING
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * panel.scale)
        setTextColor(tint)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun paletteRadioIndicator(checked: Boolean): Drawable {
        val palette = colors
        val outer =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(
                    px(if (checked) 4 else 3),
                    if (checked) palette.accent else palette.muted,
                )
            }
        if (!checked) return outer
        val inner =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.accent)
            }
        val inset = px(11)
        return LayerDrawable(arrayOf(outer, inner)).apply {
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    private fun row(position: Int, item: PageItem): View {
        val icon = painter.drawable(context, item.icon, painter.tone(item.icon), px(56))
        if (item.toggle != null) {
            return Switch(context).apply {
                text = item.label
                typeface = painter.bold
                letterSpacing = PanelStyle.LETTER_SPACING
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 41 * panel.scale)
                setTextColor(colors.ink)
                setCompoundDrawables(icon, null, null, null)
                compoundDrawablePadding = px(24)
                minimumHeight = rowHeight
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(32), px(8), px(32), px(8))
                isFocusable = false
                isChecked = item.toggle
                switchPadding = px(18)
                switchMinWidth = px(140)
                thumbDrawable = android.graphics.drawable.InsetDrawable(GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.WHITE)
                    setSize(px(60), px(60))
                }, 0, px(6), 0, px(6))
                trackDrawable = PanelStyle.surface(colors.buttonSecondary, px(36)).apply {
                    setSize(px(140), px(72))
                    setPadding(px(6), px(6), px(6), px(6))
                }
                trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(colors.accent, Palette.withAlpha(colors.muted, 126)),
                )
                setOnCheckedChangeListener { _, value ->
                    if (value != item.toggle) {
                        if (list.selectedItemPosition != position) {
                            list.setSelection(position)
                        }
                        pages.activate(position)
                    }
                }
            }
        }
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = rowHeight
            setPadding(px(32), px(8), px(32), px(8))
        }
        val title = label(41, colors.ink)
        title.text = item.label
        title.setCompoundDrawables(icon, null, null, null)
        title.compoundDrawablePadding = px(24)
        row.addView(title, LayoutParams(0, -2, 1f))
        when {
            page == Page.APPEARANCE && position == 0 ->
                row.addView(choices("mode", listOf("System", "Light", "Dark"), pages.appearance.ordinal) {
                    pages.mode(Palette.Mode.entries[it])
                })
            page == Page.APPEARANCE && position == PageModel.GRID_SIZE_INDEX ->
                row.addView(choices("grid size", TileLayout.Density.entries.map { it.label }, pages.density.ordinal) {
                    pages.density(TileLayout.Density.entries[it])
                })
            else -> {
                val theme = item.theme
                if (theme != null) {
                    val sample = Palette(theme)
                    for (color in listOf(sample.tile, sample.accentSoft, sample.accent)) {
                        row.addView(View(context).apply {
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(color)
                                setStroke(px(3), painter.colors.muted)
                            }
                        }, LayoutParams(px(46), px(46)).apply { marginEnd = px(5) })
                    }
                }
                if (page.isPalette) {
                    val active = if (page == Page.DARK) pages.darkTheme else pages.lightTheme
                    val checked = theme == active
                    title.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    row.addView(
                        RadioButton(context).apply {
                            contentDescription = item.label
                            isFocusable = false
                            isChecked = checked
                            buttonDrawable = null
                            background = paletteRadioIndicator(checked)
                            setOnClickListener { pages.activate(position) }
                        },
                        LayoutParams(px(46), px(46)).apply { marginStart = px(10) },
                    )
                } else {
                    val value = item.detail ?: item.value ?: theme?.shortName
                    row.contentDescription = listOfNotNull(item.label, item.detail ?: item.value ?: theme?.label).joinToString(", ")
                    if (value != null || item.navigates) {
                        val end = label(38, colors.muted)
                        end.text = value
                        end.maxWidth = px(460)
                        end.setPadding(px(18), 0, 0, 0)
                        if (item.navigates) {
                            val arrow = painter.drawable(context, "caret-right-bold", colors.muted, px(32))
                            end.setCompoundDrawables(null, null, arrow, null)
                            end.compoundDrawablePadding = px(24)
                        }
                        row.addView(end)
                    }
                }
            }
        }
        return row
    }

    private fun choices(name: String, labels: List<String>, active: Int, select: (Int) -> Unit): RadioGroup =
        RadioGroup(context).apply {
            orientation = HORIZONTAL
            background = PanelStyle.surface(colors.buttonSecondary, px(48))
            labels.forEachIndexed { index, label ->
                val button = RadioButton(context).apply {
                    id = generateViewId()
                    text = label
                    contentDescription = "$label $name"
                    isFocusable = false
                    buttonDrawable = null
                    typeface = painter.bold
                    letterSpacing = PanelStyle.LETTER_SPACING
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, 33 * panel.scale)
                    setTextColor(if (index == active) colors.canvas else colors.ink)
                    if (index == active) background = PanelStyle.surface(colors.accentInk, px(44))
                    setOnClickListener { select(index) }
                }
                addView(button, RadioGroup.LayoutParams(px(192), px(88)))
                if (index == active) check(button.id)
            }
        }
}
