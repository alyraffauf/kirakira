package town.aly.kirakira

import android.animation.ValueAnimator
import android.content.*
import android.graphics.*
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.widget.*
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import town.aly.kirakira.PanelStyle.badgeLabels
import town.aly.kirakira.PanelStyle.style
import town.aly.kirakira.PanelStyle.surface

private const val MAX_STRIP_THUMBS = 24

internal fun PanelWindow.details(item: Entry) {
    val system = requireNotNull(item.system)
    val progress = host.achievements.progress(item)
    val shots = item.screenshotSnapshot()
    val dismissed = AtomicBoolean(false)
    lateinit var scroll: ScrollView
    lateinit var dialog: ConsoleSheet
    val session = host.nowPlaying.findByKey(item.key)
    lateinit var primaryButton: Button
    val thumbViews = ArrayList<ImageView>(minOf(shots.size, MAX_STRIP_THUMBS))
    var resolvedOnSecond = false

    fun openViewer(startIndex: Int) {
        if (shots.isEmpty() || !dialog.isShowing) return
        val previous = dialog.currentFocus ?: primaryButton
        screenshotViewer(item, shots, startIndex, resolvedOnSecond) {
            if (dialog.isShowing) {
                dialog.window?.decorView?.post {
                    if (dialog.isShowing) previous.requestFocusFromTouch()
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
        btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, panelText(ctx, 38, scale).toFloat())
        btn.minHeight = maxOf(touchSize(ctx, scale), px(106, scale))
        btn.setPadding(px(16, scale), 0, px(16, scale), 0)
        btn.setOnClickListener { onClick() }
        return btn
    }

    val hasRichContent =
        shots.isNotEmpty() ||
            item.year().isNotEmpty() ||
            item.field("genre").isNotEmpty() ||
            item.field("players").isNotEmpty() ||
            item.field("rating").isNotEmpty() ||
            item.field("desc").isNotEmpty() ||
            item.field("developer").isNotEmpty() ||
            item.field("publisher").isNotEmpty()
    val sheetStyle = if (hasRichContent) SheetStyle.FULL_SHEET else SheetStyle.MODAL_SHEET

    dialog =
        showSheet(style = sheetStyle, onDismiss = { dismissed.set(true) }) { ctx, sheet ->
            resolvedOnSecond = ctx.display?.displayId != host.display.displayId
            thumbViews.clear()
            val scale = panelScale(ctx)
            val root = column(ctx).apply { accessibilityPaneTitle = item.title }
            val copy = column(ctx)
            val inset = px(38, scale)
            copy.setPadding(inset, px(28, scale), inset, px(22, scale))

            val card = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
            val coverSize = px(244, scale)
            val image = ImageView(ctx)
            image.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            image.scaleType = ImageView.ScaleType.CENTER_CROP
            PanelStyle.applySquircleFrame(image, colors.tile, colors.hairline, px(2, scale))
            var coverLoaded = false
            val initialTile =
                host.art.loadTile(item, sheet) { square ->
                    if (!dismissed.get() && !coverLoaded && image.isAttachedToWindow) {
                        image.setImageBitmap(square)
                    }
                }
            image.setImageBitmap(initialTile)
            card.addView(image, coverSize, coverSize)
            host.loader.execute {
                if (dismissed.get()) return@execute
                val cover = ImageFiles.decode(host.art.coverFile(item), 640, allowHardware = true) ?: return@execute
                if (dismissed.get()) {
                    cover.recycle()
                    return@execute
                }
                val aspect =
                    (cover.width.toFloat() / cover.height.coerceAtLeast(1).toFloat()).coerceIn(0.66f, 1.48f)
                val base = 244f * scale
                val (targetW, targetH) =
                    if (aspect >= 1f) {
                        val w =
                            (base * Math.pow(aspect.toDouble(), 0.34).toFloat()).coerceAtMost(292f * scale)
                        Math.round(w) to Math.round(w / aspect)
                    } else {
                        val h =
                            (base * Math.pow((1f / aspect).toDouble(), 0.30).toFloat())
                                .coerceAtMost(276f * scale)
                        Math.round(h * aspect) to Math.round(h)
                    }
                host.main.post {
                    if (!dismissed.get() && image.isAttachedToWindow) {
                        coverLoaded = true
                        image.outlineProvider = ViewOutlineProvider.BACKGROUND
                        image.background =
                            surface(colors.tile, px(24, scale)).apply {
                                setStroke(px(2, scale), this@details.colors.hairline)
                            }
                        image.clipToOutline = true
                        image.scaleType = ImageView.ScaleType.CENTER_CROP
                        image.layoutParams =
                            LinearLayout.LayoutParams(
                                targetW.coerceAtLeast(1),
                                targetH.coerceAtLeast(1),
                            )
                        image.setImageBitmap(cover)
                    } else {
                        cover.recycle()
                    }
                }
            }
            val heading = column(ctx)
            heading.setPadding(inset, 0, 0, 0)

            val badgeRow =
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
            val pillColors = type.systemPillColors(system.folder, colors.dark)
            val systemPill =
                text(system.title, panelText(ctx, 29, scale), pillColors[2], type.heavy, ctx).apply {
                    background =
                        surface(pillColors[0], px(999, scale)).apply {
                            setStroke(px(2, scale), pillColors[1])
                        }
                    setPadding(px(20, scale), px(6, scale), px(20, scale), px(6, scale))
                }
            badgeRow.addView(systemPill)
            if (session != null) {
                val livePill =
                    text("●  Suspended", panelText(ctx, 29, scale), iconColor("game-controller"), type.heavy, ctx).apply {
                        background =
                            surface(colors.buttonSecondary, px(999, scale)).apply {
                                setStroke(px(2, scale), Palette.withAlpha(iconColor("game-controller"), 140))
                            }
                        setPadding(px(18, scale), px(6, scale), px(18, scale), px(6, scale))
                    }
                badgeRow.addView(
                    livePill,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = px(12, scale) },
                )
            }
            heading.addView(badgeRow)
            heading.addView(
                text(item.title, panelText(ctx, 54, scale), colors.ink, type.heavy, ctx).apply {
                    isAccessibilityHeading = true
                    setPadding(0, px(10, scale), 0, px(8, scale))
                }
            )
            val playerLabel =
                session?.playerName?.takeIf { it.isNotBlank() }
                    ?: Players.playerName(host, item, host.prefs)
            heading.addView(text(playerLabel, panelText(ctx, 34, scale), colors.muted, type.bold, ctx))
            val playtimeMs = PlaySession.playtime(item, host.prefs)
            val playCount = PlaySession.playCount(item, host.prefs)
            val playSummary = PlaySession.formatPlayStats(playtimeMs, playCount)
            if (playSummary.isNotEmpty()) {
                heading.addView(text(playSummary, panelText(ctx, 31, scale), colors.muted, type.regular, ctx))
            }
            card.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
            copy.addView(card)
            if (!hasRichContent) {
                val hintCopy =
                    if (system.hasPlayers()) {
                        "No game metadata found yet. Open Options to switch emulators, or download artwork from the shelf menu."
                    } else {
                        "No game metadata found yet."
                    }
                copy.addView(
                    text(hintCopy, panelText(ctx, 32, scale), colors.muted, type.regular, ctx).apply {
                        setPadding(0, px(22, scale), 0, px(4, scale))
                    }
                )
            }

            val data = StringJoiner("    ·    ")
            if (item.year().isNotEmpty()) data.add(item.year())
            if (item.field("genre").isNotEmpty()) data.add(item.field("genre"))
            if (item.field("players").isNotEmpty()) {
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
                copy.addView(
                    text(data.toString(), panelText(ctx, 32, scale), colors.muted, type.bold, ctx).apply {
                        setPadding(0, px(24, scale), 0, px(18, scale))
                    }
                )
            }
            if (item.field("desc").isNotEmpty()) {
                val body = text(item.field("desc"), panelText(ctx, 37, scale), colors.ink, type.regular, ctx)
                body.setPadding(0, px(10, scale), 0, px(22, scale))
                copy.addView(body)
            }
            val developer = item.field("developer")
            val publisher = item.field("publisher")
            if (developer.isNotEmpty()) {
                copy.addView(
                    text("Developed by $developer", panelText(ctx, 31, scale), colors.muted, type.bold, ctx)
                )
            }
            if (publisher.isNotEmpty() && publisher != developer) {
                copy.addView(
                    text("Published by $publisher", panelText(ctx, 31, scale), colors.muted, type.bold, ctx)
                )
            }
            if (shots.isNotEmpty()) {
                val headerText =
                    if (shots.size == 1) "Screenshot" else "Screenshots  ·  ${shots.size}"
                val stripHeader =
                    text(headerText, panelText(ctx, 33, scale), colors.muted, type.bold, ctx).apply {
                        setPadding(0, px(24, scale), 0, px(12, scale))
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
            scroll.isFocusable = false
            scroll.isVerticalScrollBarEnabled = true
            val scrollHeight =
                if (hasRichContent) 0 else ViewGroup.LayoutParams.WRAP_CONTENT
            root.addView(scroll, LinearLayout.LayoutParams(-1, scrollHeight, 1f))
            root.addView(sheetDivider(ctx, scale))

            val bar =
                LinearLayout(ctx).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(20, scale), px(16, scale), px(20, scale), px(6, scale))
                }
            val primary = if (session != null) "Resume" else "Play"
            primaryButton =
                actionButton(ctx, primary, colors.buttonPrimary, scale, weight = 1.15f) {
                    sheet.dismiss()
                    play(item, session)
                }
            bar.addView(primaryButton)
            if (shots.isNotEmpty()) {
                val label = if (shots.size == 1) "Screenshot" else "Screenshots"
                bar.addView(
                    actionButton(
                        ctx,
                        label,
                        colors.buttonSecondary,
                        scale,
                        description = "Screenshots, ${shots.size} available",
                        weight = 1.05f,
                    ) {
                        openViewer(0)
                    }
                )
            }
            val extras = buildList {
                if (progress.isNotEmpty()) {
                    add(PanelWindow.Choice("trophy", "Achievements  $progress", { badges(item, progress) }))
                }
                if (system.hasPlayers()) {
                    add(
                        PanelWindow.Choice("game-controller", "Change emulator", {
                            chooseGameEmulator(item) { details(item) }
                        })
                    )
                }
                if (session != null) {
                    if (isEmpty()) add(PanelWindow.Choice("arrow-left-bold", "Back", {}))
                    add(
                        PanelWindow.Choice("x-bold", closeLabel(session), {
                            sheet.dismiss()
                            host.quickKill(session)
                        })
                    )
                }
            }
            if (extras.isNotEmpty()) {
                bar.addView(
                    actionButton(ctx, "Options", colors.buttonSecondary, scale, weight = 0.95f) {
                        choices(item.title, extras, stackOnTop = true)
                    }
                )
            }
            bar.addView(actionButton(ctx, "Back", colors.buttonSecondary, scale, weight = 0.85f) { sheet.dismiss() })
            root.addView(
                bar,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            val footerPrompts = buildList {
                add(PromptButton.CONFIRM to primary)
                if (system.hasPlayers()) add(PromptButton.Y to "Emulator")
                add(PromptButton.CANCEL to "Back")
            }
            root.addView(
                sheetPromptBar(ctx, scale, *footerPrompts.toTypedArray()).apply {
                    setPadding(inset, px(2, scale), inset, px(12, scale))
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            root
        }

    val scale = panelScale(dialog.context)
    if (thumbViews.isNotEmpty()) {
        val thumbMax = px(320, scale).coerceIn(192, 360)
        host.loader.execute {
            for (i in thumbViews.indices) {
                if (dismissed.get()) break
                val bmp = ImageFiles.decode(shots[i], thumbMax, lowRam = true, allowHardware = true) ?: continue
                if (dismissed.get()) {
                    bmp.recycle()
                    break
                }
                val target = thumbViews[i]
                host.main.post {
                    if (!dismissed.get() && target.isAttachedToWindow) {
                        target.setImageBitmap(bmp)
                    } else {
                        bmp.recycle()
                    }
                }
            }
        }
    }
    primaryButton.post { if (dialog.isShowing) primaryButton.requestFocusFromTouch() }
    dialog.setOnKeyListener { _, code, event ->
        when {
            code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                // Forwarded stick events skip ViewRoot's directional focus search.
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val direction = if (code == KeyEvent.KEYCODE_DPAD_LEFT) View.FOCUS_LEFT else View.FOCUS_RIGHT
                    val current = dialog.currentFocus ?: primaryButton
                    current.focusSearch(direction)?.requestFocusFromTouch()
                }
                true
            }
            code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    scroll.isSmoothScrollingEnabled = ValueAnimator.areAnimatorsEnabled()
                    scroll.arrowScroll(if (code == KeyEvent.KEYCODE_DPAD_UP) View.FOCUS_UP else View.FOCUS_DOWN)
                }
                true
            }
            code == KeyEvent.KEYCODE_BUTTON_Y -> {
                if (system.hasPlayers()) {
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

private fun PanelWindow.badges(game: Entry, progress: String) {
    lateinit var messageView: TextView
    lateinit var scroll: ScrollView
    lateinit var doneButton: Button
    val sheet =
        showSheet(style = SheetStyle.FULL_SHEET, stackOnTop = true) { ctx, dialog ->
            val scale = panelScale(ctx)
            val root = column(ctx).apply { accessibilityPaneTitle = "${game.title} achievements" }
            val header =
                text("${game.title}    $progress", panelText(ctx, 46, scale), colors.ink, type.heavy, ctx).apply {
                    isAccessibilityHeading = true
                    setPadding(px(36, scale), px(26, scale), px(36, scale), px(18, scale))
                }
            root.addView(header)
            root.addView(sheetDivider(ctx, scale))

            messageView =
                text("Getting achievements…", panelText(ctx, 35, scale), colors.ink, type.regular, ctx).apply {
                    setPadding(px(36, scale), px(22, scale), px(36, scale), px(22, scale))
                }
            scroll =
                ScrollView(ctx).apply {
                    addView(messageView)
                    isVerticalFadingEdgeEnabled = true
                    setFadingEdgeLength(px(38, scale))
                    isFocusable = false
                    setDefaultFocusHighlightEnabled(false)
                    isVerticalScrollBarEnabled = true
                }
            root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            root.addView(sheetDivider(ctx, scale))

            val bar =
                LinearLayout(ctx).apply {
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    setPadding(px(26, scale), px(16, scale), px(26, scale), px(8, scale))
                }
            doneButton = sheetButton(ctx, "Done", colors.buttonPrimary, scale) { dialog.dismiss() }
            bar.addView(doneButton)
            root.addView(bar)
            root
        }
    val scale = panelScale(sheet.context)
    val scrollStep = px(180, scale)
    doneButton.post { if (sheet.isShowing) doneButton.requestFocusFromTouch() }
    sheet.setOnKeyListener { _, code, event ->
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
            else -> handle(sheet, code, event)
        }
    }
    host.achievements.list(
        game,
        { rows ->
            if (!sheet.isShowing) return@list
            messageView.text = badgeLabels(rows, colors, type.bold)
        },
    )
}
