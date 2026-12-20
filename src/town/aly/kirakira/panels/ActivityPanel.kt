package town.aly.kirakira

import android.animation.ValueAnimator
import android.text.TextUtils
import android.view.*
import android.widget.*
import town.aly.kirakira.PanelStyle.surface

internal fun PanelWindow.activityLog() {
    val summary = ActivityLog.summarize(host.prefs, host.browser.index)
    val nowMs = System.currentTimeMillis()
    lateinit var scroll: ScrollView
    lateinit var closeButton: Button
    val sheet =
        showSheet(style = SheetStyle.FULL_SHEET) { ctx, dialog ->
            val scale = panelScale(ctx)
            val root = column(ctx).apply { accessibilityPaneTitle = "Activity log" }

            val heading = text("Activity log", panelText(ctx, 46, scale), colors.ink, type.heavy, ctx)
            heading.isAccessibilityHeading = true
            heading.setPadding(px(36, scale), px(24, scale), px(36, scale), px(18, scale))
            heading.setCompoundDrawablesRelative(
                type.drawable(host, "timer-duotone", colors.accentInk, px(48, scale)),
                null,
                null,
                null,
            )
            heading.compoundDrawablePadding = px(20, scale)
            root.addView(heading)
            root.addView(sheetDivider(ctx, scale))

            val body = column(ctx)
            body.setPadding(px(32, scale), px(16, scale), px(32, scale), px(20, scale))

            // Summary totals strip: Total time · Games played · Sessions
            val statsRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            fun statCard(value: String, caption: String, accentValue: Boolean, gapStart: Boolean) {
                val card =
                    column(ctx).apply {
                        gravity = Gravity.CENTER
                        background =
                            surface(colors.tile, px(24, scale)).apply {
                                setStroke(px(2, scale), this@activityLog.colors.hairline)
                            }
                        setPadding(px(20, scale), px(22, scale), px(20, scale), px(20, scale))
                        isScreenReaderFocusable = true
                        contentDescription = "$caption: $value"
                    }
                val v =
                    text(
                        value,
                        panelText(ctx, 42, scale),
                        if (accentValue) colors.accentInk else colors.ink,
                        type.heavy,
                        ctx,
                    )
                v.gravity = Gravity.CENTER
                v.maxLines = 1
                v.ellipsize = TextUtils.TruncateAt.END
                val c = text(caption, panelText(ctx, 26, scale), colors.muted, type.bold, ctx)
                c.gravity = Gravity.CENTER
                c.maxLines = 1
                c.ellipsize = TextUtils.TruncateAt.END
                c.setPadding(0, px(6, scale), 0, 0)
                card.addView(v)
                card.addView(c)
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                if (gapStart) lp.marginStart = px(16, scale)
                statsRow.addView(card, lp)
            }

            val totalTimeText =
                if (summary.totalPlaytimeMs > 0L) {
                    PlaySession.formatPlaytime(summary.totalPlaytimeMs)
                } else {
                    "0m"
                }
            statCard(totalTimeText, "Total time", accentValue = true, gapStart = false)
            statCard(
                summary.gamesPlayed.toString(),
                if (summary.gamesPlayed == 1) "Game played" else "Games played",
                accentValue = false,
                gapStart = true,
            )
            statCard(
                summary.totalSessions.toString(),
                if (summary.totalSessions == 1) "Session" else "Sessions",
                accentValue = false,
                gapStart = true,
            )
            body.addView(
                statsRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )

            fun addSectionTitle(label: String) {
                val header = text(label, panelText(ctx, 34, scale), colors.ink, type.heavy, ctx)
                header.isAccessibilityHeading = true
                header.setPadding(px(6, scale), px(30, scale), px(6, scale), px(12, scale))
                body.addView(header)
            }

            fun addEntryRow(
                primary: String,
                secondary: String,
                rightPrimary: String,
                rightSecondary: String,
                accentRight: Boolean,
                description: String,
            ) {
                val row =
                    LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background =
                            surface(colors.tile, px(22, scale)).apply {
                                setStroke(px(2, scale), this@activityLog.colors.hairline)
                            }
                        setPadding(px(26, scale), px(18, scale), px(26, scale), px(18, scale))
                        isScreenReaderFocusable = true
                        contentDescription = description
                    }
                val leftCol = column(ctx)
                val titleView = text(primary, panelText(ctx, 31, scale), colors.ink, type.bold, ctx)
                titleView.maxLines = 1
                titleView.ellipsize = TextUtils.TruncateAt.END
                leftCol.addView(titleView)
                if (secondary.isNotEmpty()) {
                    val subView = text(secondary, panelText(ctx, 25, scale), colors.muted, type.regular, ctx)
                    subView.maxLines = 1
                    subView.ellipsize = TextUtils.TruncateAt.END
                    subView.setPadding(0, px(4, scale), 0, 0)
                    leftCol.addView(subView)
                }
                val leftLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                leftLp.marginEnd = px(20, scale)
                row.addView(leftCol, leftLp)

                val rightCol = column(ctx).apply { gravity = Gravity.END }
                val rpView =
                    text(
                        rightPrimary,
                        panelText(ctx, 31, scale),
                        if (accentRight) colors.accentInk else colors.ink,
                        type.heavy,
                        ctx,
                    )
                rpView.gravity = Gravity.END
                rpView.maxLines = 1
                rightCol.addView(rpView)
                if (rightSecondary.isNotEmpty()) {
                    val rsView =
                        text(rightSecondary, panelText(ctx, 24, scale), colors.muted, type.regular, ctx)
                    rsView.gravity = Gravity.END
                    rsView.maxLines = 1
                    rsView.setPadding(0, px(4, scale), 0, 0)
                    rightCol.addView(rsView)
                }
                row.addView(
                    rightCol,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                val rowLp =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                rowLp.bottomMargin = px(12, scale)
                body.addView(row, rowLp)
            }

            if (summary.mostPlayed.isEmpty() && summary.recentSessions.isEmpty()) {
                val empty =
                    text(
                        "No play sessions recorded yet. Launch any game or app to start" +
                            " tracking your playtime.",
                        panelText(ctx, 32, scale),
                        colors.muted,
                        type.regular,
                        ctx,
                    )
                empty.gravity = Gravity.CENTER
                empty.setPadding(px(28, scale), px(54, scale), px(28, scale), px(42, scale))
                body.addView(empty)
            } else {
                if (summary.mostPlayed.isNotEmpty()) {
                    addSectionTitle("Most played")
                    val topLimit = 15
                    for ((i, stat) in summary.mostPlayed.take(topLimit).withIndex()) {
                        val timeLabel =
                            if (stat.playtimeMs > 0L) PlaySession.formatPlaytime(stat.playtimeMs)
                            else "<1m"
                        val countLabel =
                            when (stat.playCount) {
                                0 -> ""
                                1 -> "1 session"
                                else -> "${stat.playCount} sessions"
                            }
                        val desc =
                            buildString {
                                append("${i + 1}. ${stat.title}")
                                if (stat.system.isNotEmpty()) append(", ${stat.system}")
                                append(", $timeLabel")
                                if (countLabel.isNotEmpty()) append(", $countLabel")
                            }
                        addEntryRow(
                            primary = stat.title,
                            secondary = stat.system,
                            rightPrimary = timeLabel,
                            rightSecondary = countLabel,
                            accentRight = true,
                            description = desc,
                        )
                    }
                    if (summary.mostPlayed.size > topLimit) {
                        val extra = summary.mostPlayed.size - topLimit
                        val more =
                            text(
                                "+ $extra more ${if (extra == 1) "title" else "titles"}",
                                panelText(ctx, 26, scale),
                                colors.muted,
                                type.bold,
                                ctx,
                            )
                        more.setPadding(px(8, scale), px(4, scale), px(8, scale), px(8, scale))
                        body.addView(more)
                    }
                }

                if (summary.recentSessions.isNotEmpty()) {
                    addSectionTitle("Recent sessions")
                    val recentLimit = 50
                    for (session in summary.recentSessions.take(recentLimit)) {
                        val whenText = ActivityLog.formatSessionTime(session.startedAt, nowMs)
                        val sub =
                            listOf(whenText, session.system)
                                .filter { it.isNotEmpty() }
                                .joinToString("  ·  ")
                        val dur = PlaySession.formatPlaytime(session.durationMs)
                        val desc =
                            buildString {
                                append(session.title)
                                if (sub.isNotEmpty()) append(", $sub")
                                append(", $dur")
                            }
                        addEntryRow(
                            primary = session.title,
                            secondary = sub,
                            rightPrimary = dur,
                            rightSecondary = "",
                            accentRight = false,
                            description = desc,
                        )
                    }
                }
            }

            scroll = ScrollView(ctx)
            scroll.addView(body)
            scroll.isVerticalFadingEdgeEnabled = true
            scroll.setFadingEdgeLength(px(44, scale))
            scroll.setDefaultFocusHighlightEnabled(false)
            scroll.isFocusable = false
            scroll.isVerticalScrollBarEnabled = true
            root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            root.addView(sheetDivider(ctx, scale))

            val bar =
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(26, scale), px(14, scale), px(26, scale), px(6, scale))
                }
            val promptBar =
                sheetPromptBar(
                    ctx,
                    scale,
                    PromptButton.L to "Page up",
                    PromptButton.R to "Page down",
                    PromptButton.CANCEL to "Close",
                )
            bar.addView(promptBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            closeButton = sheetButton(ctx, "Close", colors.buttonPrimary, scale) { dialog.dismiss() }
            bar.addView(closeButton)
            root.addView(bar)
            root
        }

    val scale = panelScale(sheet.context)
    closeButton.post { if (sheet.isShowing) closeButton.requestFocusFromTouch() }
    val scrollStep = px(180, scale)
    val pageStep = px(480, scale)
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
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_L2,
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val up =
                        code == KeyEvent.KEYCODE_BUTTON_L1 ||
                            code == KeyEvent.KEYCODE_BUTTON_L2 ||
                            code == KeyEvent.KEYCODE_PAGE_UP
                    val dy = if (up) -pageStep else pageStep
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
