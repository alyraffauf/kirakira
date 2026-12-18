package town.aly.kirakira

import android.app.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.*
import android.widget.*
import java.io.File
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import town.aly.kirakira.PanelStyle.surface

internal fun PanelWindow.screenshotViewer(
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
        if (shots.size <= 1) {
            host.soundBump()
            return
        }
        val prev = index
        index = Screenshots.stepIndex(index, delta, shots.size)
        if (index != prev) {
            host.soundPage(delta)
        } else {
            host.soundBump()
        }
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
            val scale = panelScale(ctx)
            val root =
                column(ctx).apply {
                    setPadding(px(28, scale), px(22, scale), px(28, scale), px(20, scale))
                    // AlertDialog measures custom content at wrap_content. Give the swipe
                    // surface the available height even for a small handheld screenshot.
                    minimumHeight = (hostMetrics(ctx).second * .94f).toInt()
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
                    type.drawable(host, "x-bold", viewerInk, closeGlyph),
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

            val gestures =
                GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
                    private var advanced = false
                    private val slop = ViewConfiguration.get(ctx).scaledPagingTouchSlop

                    override fun onDown(e: MotionEvent): Boolean {
                        advanced = false
                        return true
                    }

                    override fun onScroll(
                        first: MotionEvent?,
                        last: MotionEvent,
                        distanceX: Float,
                        distanceY: Float,
                    ): Boolean {
                        if (first == null || advanced || shots.size < 2) return false
                        val dx = last.x - first.x
                        if (abs(dx) <= maxOf(slop.toFloat(), abs(last.y - first.y))) return false
                        advanced = true
                        step(if (dx < 0f) 1 else -1)
                        return true
                    }

                    override fun onSingleTapUp(e: MotionEvent): Boolean {
                        dialog.dismiss()
                        return true
                    }

                    override fun onFling(
                        first: MotionEvent?,
                        last: MotionEvent,
                        velocityX: Float,
                        velocityY: Float,
                    ): Boolean {
                        if (advanced || shots.size < 2 || abs(velocityX) <= abs(velocityY)) return false
                        step(if (velocityX < 0f) 1 else -1)
                        return true
                    }
                })
            stage.setOnTouchListener { _, event -> gestures.onTouchEvent(event) }

            if (shots.size > 1) {
                val navSize = px(82, scale)
                val navGlyph = px(38, scale)
                val navMargin = px(12, scale)
                val prevBtn =
                    circleIconButton(
                        ctx,
                        type.drawable(host, "caret-left-bold", viewerInk, navGlyph),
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
                        type.drawable(host, "caret-right-bold", viewerInk, navGlyph),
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
            val cancelLabel = buttons.cancel.name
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

    val scale = panelScale(dialog.context)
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
        host.loader.execute {
            if (closed.get() || generation.get() != reqGen) return@execute
            val bmp = ImageFiles.decode(file, maxDecode, lowRam = false)
            if (closed.get() || generation.get() != reqGen) {
                bmp?.recycle()
                return@execute
            }
            host.main.post {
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
            buttons.isCancel(code) &&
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
