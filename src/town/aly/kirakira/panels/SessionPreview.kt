package town.aly.kirakira

import android.graphics.Bitmap
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Temporary artwork on the opposite display. Never move the library cursor. */
internal class SessionPreview(
    private val loadBackdrop: (String, (Bitmap) -> Unit) -> Unit,
    private val host: FrameLayout,
    colors: Palette,
    type: Studio,
    panel: PanelLayout? = null,
) {
    private val scale = run {
        val metrics = host.resources.displayMetrics
        val w = if (host.width > 0) host.width else (panel?.widthPx ?: metrics.widthPixels)
        val h = if (host.height > 0) host.height else (panel?.heightPx ?: metrics.heightPixels)
        minOf(w / 1280f, h / 960f).coerceIn(.55f, 1.1f)
    }
    private var selected: String? = null
    private val frame = FrameLayout(host.context).apply {
        val cornerPx =
            if (panel != null) {
                Math.round((if (panel.wide) 64f else 50f) * panel.scale)
            } else {
                Math.round(50f * scale)
            }
        background =
            PanelStyle.surface(colors.canvas, cornerPx).apply {
                setStroke(Math.round(2f * scale).coerceAtLeast(1), colors.hairline)
            }
        clipToOutline = true
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private val backdrop = ImageView(host.context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        alpha = if (colors.dark) .32f else .22f
    }
    private val content = LinearLayout(host.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }
    private val cover = ImageView(host.context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        PanelStyle.applySquircleFrame(
            this,
            colors.tile,
            colors.hairline,
            Math.round(2f * scale).coerceAtLeast(1),
        )
    }
    private val title = label(64, type.heavy, colors.ink)
    private val detail = label(38, type.bold, colors.muted)

    private fun label(size: Int, face: Typeface, tint: Int) = TextView(host.context).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        typeface = face
        letterSpacing = PanelStyle.LETTER_SPACING
        setTextColor(tint)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale)
        val padding = (36 * scale).toInt()
        setPadding(padding, padding / 2, padding, 0)
    }

    init {
        val size = (360 * scale).toInt()
        content.addView(cover, size, size)
        content.addView(title)
        content.addView(detail)
        frame.addView(backdrop)
        frame.addView(content)
        val lp =
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        if (panel != null) {
            val sidePx = Math.round((if (panel.wide) 32f else 26f) * panel.scale)
            val topPx = Math.round((panel.statusHeight + 2f) * panel.scale)
            lp.setMargins(sidePx, topPx, sidePx, sidePx)
        }
        host.addView(frame, lp)
    }

    private var nonRomBlurredKey: String? = null
    private var nonRomBlurredBitmap: Bitmap? = null

    fun show(session: SuspendedGame, artwork: Bitmap?) {
        if (selected != session.entryKey) {
            selected = session.entryKey
            backdrop.setImageDrawable(null)
            if (session.isRom) {
                loadBackdrop(session.entryKey) { image ->
                    if (selected == session.entryKey) backdrop.setImageBitmap(image)
                }
            }
        }
        if (!session.isRom) {
            if (artwork != null && nonRomBlurredKey != session.entryKey) {
                val previous = nonRomBlurredBitmap
                val blurred = Artwork.Scene.blurBackdrop(artwork)
                nonRomBlurredKey = session.entryKey
                nonRomBlurredBitmap = blurred
                backdrop.setImageBitmap(blurred)
                if (previous != null && !previous.isRecycled) {
                    host.postDelayed({ if (!previous.isRecycled) previous.recycle() }, 96L)
                }
            } else if (artwork == null) {
                backdrop.setImageDrawable(null)
            } else {
                backdrop.setImageBitmap(nonRomBlurredBitmap)
            }
        }
        cover.setImageBitmap(artwork)
        cover.visibility = if (artwork == null) View.GONE else View.VISIBLE
        title.text = session.title
        detail.text = NowPlaying.formatSessionSubtitle(session, System.currentTimeMillis())
    }

    fun remove() {
        selected = null
        backdrop.setImageDrawable(null)
        cover.setImageDrawable(null)
        val stale = nonRomBlurredBitmap
        nonRomBlurredBitmap = null
        nonRomBlurredKey = null
        if (stale != null && !stale.isRecycled) {
            host.postDelayed({ if (!stale.isRecycled) stale.recycle() }, 96L)
        }
        host.removeView(frame)
    }
}
