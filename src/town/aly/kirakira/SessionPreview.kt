package town.aly.kirakira

import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.RenderEffect
import android.graphics.Shader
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
    private val home: Home,
    private val host: FrameLayout,
    colors: Palette,
    type: Studio,
) {
    private val scale = minOf(host.width / 1280f, host.height / 960f).coerceIn(.5f, 1.1f)
    private var selected: String? = null
    private val frame = FrameLayout(host.context).apply {
        setBackgroundColor(colors.canvas)
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private val backdrop = ImageView(host.context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        alpha = if (colors.dark) .32f else .22f
        setRenderEffect(RenderEffect.createBlurEffect(30f, 30f, Shader.TileMode.CLAMP))
    }
    private val content = LinearLayout(host.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }
    private val cover = ImageView(host.context)
    private val title = label(68, type.heavy, colors.ink)
    private val detail = label(40, type.bold, colors.muted)

    private fun label(size: Int, face: Typeface, tint: Int) = TextView(host.context).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        typeface = face
        setTextColor(tint)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale)
        val padding = (36 * scale).toInt()
        setPadding(padding, padding / 2, padding, 0)
    }

    init {
        val size = (390 * scale).toInt()
        content.addView(cover, size, size)
        content.addView(title)
        content.addView(detail)
        frame.addView(backdrop)
        frame.addView(content)
        host.addView(frame)
    }

    fun show(session: SuspendedGame, artwork: Bitmap?) {
        if (selected != session.entryKey) {
            selected = session.entryKey
            backdrop.setImageDrawable(null)
            val entry = if (home.browser.loaded()) home.browser.index[session.entryKey] else null
            if (session.isRom && entry != null) {
                home.loader.execute {
                    val image = Artwork.decode(home.art.heroFile(entry), 800) ?: return@execute
                    home.main.post {
                        if (selected == session.entryKey) backdrop.setImageBitmap(image)
                    }
                }
            }
        }
        if (!session.isRom) backdrop.setImageBitmap(artwork)
        cover.setImageBitmap(artwork)
        cover.visibility = if (artwork == null) View.GONE else View.VISIBLE
        title.text = session.title
        detail.text = NowPlaying.formatSessionSubtitle(session, System.currentTimeMillis())
    }

    fun remove() {
        selected = null
        host.removeView(frame)
    }
}
