package town.aly.kirakira

import android.app.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.widget.*
import java.util.*
import town.aly.kirakira.PanelStyle.surface

/** Shared dialog layout, styling and input for both display contexts. */
abstract class PanelWindow(internal val host: CompanionHost) {
    internal abstract val buttons: ControllerButtons
    internal abstract fun handle(dialog: AlertDialog, code: Int, event: KeyEvent): Boolean
    internal abstract fun chooseGameEmulator(item: Entry, onUpdated: (() -> Unit)? = null)
    internal abstract fun play(item: Entry, session: SuspendedGame?)
    internal abstract fun showDialog(
        onSecond: Boolean? = null,
        stackOnTop: Boolean = false,
        onDismiss: (() -> Unit)? = null,
        build: (AlertDialog.Builder) -> Unit,
    ): AlertDialog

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

    internal fun touchSize(ctx: Context) = Math.round(48 * ctx.resources.displayMetrics.density)

    internal fun panelText(ctx: Context, size: Int, scale: Float): Int =
        Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            size * scale / ctx.resources.displayMetrics.density,
            ctx.resources.displayMetrics,
        ))

    internal fun px(base: Int, scale: Float): Int = Math.round(base * scale).coerceAtLeast(1)

    internal fun px(base: Float, scale: Float): Float = base * scale

    internal fun boundWindow(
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

    internal data class Choice(
        val icon: String,
        val name: String,
        val action: () -> Unit,
        val active: Boolean = false,
        val muted: Boolean = false,
    )

    internal fun choices(
        title: String,
        options: List<Choice>,
        initialSelection: Int = 0,
        stackOnTop: Boolean = false,
        description: String? = null,
    ): AlertDialog {
        val dialog =
            showDialog(stackOnTop = stackOnTop) { b ->
                val ctx = b.context
                val scale = panelScale(ctx)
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
                        host.soundConfirm()
                        host.main.post { options[i].action() }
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
        list.selector = surface(colors.selection, px(32, scale))
        list.divider = null
        list.scrollBarFadeDuration = 350
        list.requestFocusFromTouch()
        if (options.isNotEmpty()) list.setSelection(initialSelection.coerceIn(options.indices))
        return dialog
    }

    internal fun iconColor(name: String): Int {
        return when (name) {
            "heart",
            "heart-fill",
            "trash",
            "minus-circle",
            "link-break-bold",
            "x-bold" -> colors.color(0xffe23557.toInt(), 0xffff7694.toInt())
            "trophy",
            "speaker-high-duotone",
            "clock-counter-clockwise" -> colors.color(0xffc6730b.toInt(), 0xffffbe58.toInt())
            "key-bold",
            "music-notes-duotone",
            "timer-duotone" -> colors.accentInk
            "folder-open",
            "folder-simple-plus",
            "music-note-bold",
            "push-pin",
            "download-simple-bold",
            "arrows-clockwise",
            "magnifying-glass" -> colors.color(0xff147fda.toInt(), 0xff7ac1ff.toInt())
            "squares-four",
            "monitor-play-duotone",
            "vibrate-duotone",
            "image-square-bold",
            "swap" -> colors.color(0xff8053db.toInt(), 0xffbc9df9.toInt())
            "game-controller",
            "check-fat-duotone",
            "arrows-out-cardinal" -> colors.color(0xff009878.toInt(), 0xff57ebbc.toInt())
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
        line.setTextColor(color)
        line.setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        line.setText(value)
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
}
