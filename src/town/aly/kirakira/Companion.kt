package town.aly.kirakira

import android.app.*
import android.content.*
import android.graphics.*
import android.os.*
import android.view.*
import android.widget.*
import java.lang.ref.WeakReference
import kotlin.math.roundToInt
import town.aly.kirakira.Companion as GameCompanion

/** Independent task on the second display. The game keeps the primary display and controller. */
class Companion : Activity() {
    lateinit var home: Home
    lateinit var item: Entry
    var started = 0L
    private lateinit var root: FrameLayout
    private lateinit var view: CompanionView
    lateinit var light: CompanionLight
    private var visible = false
    private var sleeping = false
    private var loading = false
    private var nextCheck = 0L
    private var badges: String? = null
    private var badgeError: String? = null
    private var list: TextView? = null
    private var trackerId = 0L
    private var suppressFinishOnDestroy = false
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val launcher = owner.get()
        val entry = launcher?.browser?.index?.get(intent.getStringExtra("key"))
        if (
            launcher == null ||
                launcher.isDestroyed ||
                display.displayId == Display.DEFAULT_DISPLAY ||
                serial != intent.getLongExtra("session", 0L) ||
                entry == null
        ) {
            finishAndRemoveTask()
            return
        }
        home = launcher
        item = entry
        home.companion = this
        started = intent.getLongExtra("started", SystemClock.uptimeMillis())
        trackerId = intent.getLongExtra("trackerId", 0L)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        window.setBackgroundDrawable(null)
        light = CompanionLight(this)
        root = FrameLayout(this)
        setContentView(root)
        Home.immersive(window)
        showArt()
    }

    private fun showArt() {
        view = CompanionView(this)
        root.addView(view)
        home.art.loadCompanion(item, home.browser.tray)
        if (home.palette.dark) {
            view.field = home.art.field
            view.glass = home.art.glass
        }
        val needsField = view.field == null || view.glass == null
        if (item.hero != null || item.cover != null || needsField) {
            home.loader.execute {
                val material = Porcelain(view.colors)
                val field =
                    if (needsField)
                        material.backdrop(view.panel.widthPx, view.panel.heightPx, false)
                    else null
                val glass = if (needsField) material.glass(false) else null
                val banner = Artwork.decodeCover(item.hero, 1280, 774, true)
                val cover = Artwork.decode(item.cover, 280, true)
                if (banner != null) {
                    banner.prepareToDraw()
                }
                if (cover != null) {
                    cover.prepareToDraw()
                }
                handler.post {
                    if (!isDestroyed() && !isFinishing()) {
                        if (needsField) {
                            view.field = field
                            view.glass = glass
                        }
                        view.banner = banner
                        view.cover = cover
                        refresh()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::view.isInitialized) return
        visible = true
        light.start()
        controlsChanged()
        Home.immersive(window)
        tick.run()
    }

    private fun flushPlaytime() {
        if (!::home.isInitialized || !::item.isInitialized || trackerId <= 0L) return
        home.sessionTracker.flush(
            trackerId,
            home.prefs,
            SystemClock.uptimeMillis(),
            System.currentTimeMillis(),
            item,
        )
    }

    internal fun finishSession() {
        if (!::home.isInitialized || !::item.isInitialized || trackerId <= 0L) return
        val recorded =
            home.sessionTracker.finish(
                id = trackerId,
                prefs = home.prefs,
                nowUptimeMs = SystemClock.uptimeMillis(),
                nowWallMs = System.currentTimeMillis(),
                requirePaused = false,
            ) { key ->
                if (home.browser.loaded()) home.browser.index[key] else null
            }
        if (recorded != null) {
            home.onSessionRecorded(recorded)
        }
    }

    override fun onStop() {
        visible = false
        if (isFinishing() && !isChangingConfigurations() && !suppressFinishOnDestroy) {
            finishSession()
        } else if (!suppressFinishOnDestroy) {
            flushPlaytime()
        }
        dismissFavorite()
        if (::light.isInitialized) {
            light.stop()
        }
        handler.removeCallbacks(tick)
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing() && !isChangingConfigurations() && !suppressFinishOnDestroy) {
            finishSession()
        } else if (!suppressFinishOnDestroy) {
            flushPlaytime()
        }
        loading = false
        handler.removeCallbacksAndMessages(null)
        if (::view.isInitialized) {
            view.banner = null
            view.cover = null
            view.field = null
            view.glass = null
        }
        if (::home.isInitialized && home.companion === this) {
            home.companion = null
        }
        super.onDestroy()
    }

    fun controlsChanged() {
        if (::view.isInitialized) {
            view.controlsChanged()
        }
    }

    fun refresh() {
        if (visible && !sleeping && ::view.isInitialized) {
            view.invalidate()
        }
    }

    fun refreshLibrary() {
        if (!::view.isInitialized || isDestroyed() || isFinishing()) return
        home.art.loadCompanion(item, home.browser.tray)
        view.drawer?.refreshApps()
        controlsChanged()
    }

    private val tick: Runnable =
        object : Runnable {
            override fun run() {
                if (!visible || sleeping || isFinishing()) return
                val now = SystemClock.uptimeMillis()
                if (now >= nextCheck && !loading && home.achievements.score(item) != null) {
                    loading = true
                    home.achievements.listChecked(item) { ok, text ->
                        loading = false
                        if (isDestroyed() || isFinishing()) return@listChecked
                        nextCheck = SystemClock.uptimeMillis() + 60_000
                        if (ok) {
                            val changed = text != badges || badgeError != null
                            badges = text
                            badgeError = null
                            if (changed) {
                                controlsChanged()
                                list?.setText(Panels.badgeLabels(text, view.colors))
                            }
                            refresh()
                        } else if (badges.isNullOrEmpty() && text.isNotEmpty()) {
                            val changed = text != badgeError
                            badgeError = text
                            if (changed) {
                                list?.setText(Panels.badgeLabels(text, view.colors))
                            }
                            refresh()
                        }
                    }
                }
                if (!reading()) {
                    refresh()
                }
                handler.postDelayed(this, (1000 - Math.floorMod(now - started, 1000)).toLong())
            }
        }

    fun toggleBlack() {
        sleeping = !sleeping
        light.apply()
        handler.removeCallbacks(tick)
        if (!sleeping) {
            tick.run()
        }
        view.invalidate()
    }

    fun sleeping(): Boolean = sleeping

    fun reading(): Boolean = list != null || view.drawer != null || favoritePrompt != null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (::light.isInitialized && action == MotionEvent.ACTION_DOWN) {
            light.touch(false)
        }
        val consumed = super.dispatchTouchEvent(event)
        if (
            ::light.isInitialized &&
                (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
        ) {
            light.touch(true)
        }
        return consumed
    }

    private fun px(units: Int) = (units * view.panel.scale).roundToInt()

    fun toggleBadges() {
        if (list != null) {
            root.removeViewAt(1)
            list = null
        } else {
            val scroll = ScrollView(this)
            val list = TextView(this)
            this.list = list
            list.typeface = view.draw.regular
            list.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 34 * view.panel.scale)
            list.setTextColor(view.colors.muted)
            list.setLineSpacing(4 * view.panel.scale, 1.12f)
            val displayed =
                when {
                    !badges.isNullOrEmpty() -> badges
                    !badgeError.isNullOrEmpty() -> badgeError
                    else -> badges
                }
            list.text =
                displayed?.let { Panels.badgeLabels(it, view.colors) } ?: "Loading achievements…"
            scroll.addView(list)
            val margins = FrameLayout.LayoutParams(-1, -1)
            val side = ((view.panel.inset + 68) * view.panel.scale).roundToInt()
            margins.setMargins(side, px(155), side, px(46))
            root.addView(scroll, margins)
        }
        view.badgesOpen = list != null
        view.invalidate()
    }

    fun goHome(target: Entry?) {
        if (target != null) {
            if (target.folder()) {
                home.browser.open(target.key)
            } else {
                home.browser.open(if (target.app == null) Browser.ALL else Browser.APPS)
                home.browser.focus(target.key)
            }
        }
        val intent =
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setClass(this, Home::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent, options(Display.DEFAULT_DISPLAY))
    }

    // Keep the prompt inside the companion window. Some Android 13 builds omit
    // a second non-focusable dialog from the accessibility tree on this display.
    private var favoritePrompt: View? = null

    fun promptOpen() = favoritePrompt != null

    private fun dismissFavorite() {
        val prompt = favoritePrompt ?: return
        root.removeView(prompt)
        favoritePrompt = null
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        controlsChanged()
        if (visible) light.touch(true)
    }

    fun askFavorite(entry: Entry) {
        if (entry.folder() || promptOpen() || !visible) return
        val scale = view.panel.scale
        val colors = view.colors
        val type = view.draw
        val overlay =
            FrameLayout(this).apply {
                setBackgroundColor(0x50000000)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setOnClickListener { dismissFavorite() }
            }
        val card =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background =
                    Panels.surface(colors.panel, px(45)).apply { setStroke(px(3), colors.hairline) }
                setPadding(px(44), px(38), px(44), px(38))
            }
        card.addView(
            TextView(this).apply {
                text = entry.title
                typeface = type.bold
                setTextColor(colors.ink)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 46f * scale)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                isAccessibilityHeading = true
                setCompoundDrawablesRelative(
                    type.glyphs.drawable(
                        this@Companion,
                        if (entry.favorite) "heart-fill" else "heart",
                        0xffff7694.toInt(),
                        px(51),
                    ),
                    null,
                    null,
                    null,
                )
                compoundDrawablePadding = px(22)
                setPadding(0, 0, 0, px(26))
            }
        )
        val actions = LinearLayout(this).apply { gravity = Gravity.END }
        fun button(label: String, tint: Int, action: () -> Unit) {
            val button = Button(this)
            actions.addView(button)
            Panels.style(button, tint, colors, type)
            button.text = label
            button.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 33f * scale)
            button.setPadding(px(36), px(18), px(36), px(18))
            button.minimumWidth = px(172)
            button.setOnClickListener {
                if (favoritePrompt === overlay) {
                    dismissFavorite()
                    action()
                }
            }
        }
        button("Cancel", 0xff313949.toInt()) {}
        button(
            if (entry.favorite) "Remove from favorites" else "Add to favorites",
            0xff37485f.toInt(),
        ) {
            home.star(entry)
            refresh()
        }
        card.addView(actions)
        overlay.addView(card, FrameLayout.LayoutParams(px(940), -2, Gravity.CENTER))
        favoritePrompt = overlay
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        root.addView(overlay)
        overlay.accessibilityPaneTitle = entry.title
        controlsChanged()
    }

    private var openingApp = false

    fun shortcut(entry: Entry) {
        when (
            PlaySession.shortcut(
                intent.getStringExtra("running"),
                entry.app?.packageName,
                PlaySession.usesBothScreens(entry, home.prefs),
            )
        ) {
            PlaySession.Destination.LIBRARY -> goHome(entry)
            PlaySession.Destination.ALREADY_RUNNING ->
                Toast.makeText(this, "Already on the top screen", Toast.LENGTH_SHORT).show()
            PlaySession.Destination.LOWER -> {
                try {
                    val intent =
                        Intent.makeMainActivity(requireNotNull(entry.app).component)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    openingApp = true
                    startActivity(intent, options(display.displayId))
                } catch (e: ActivityNotFoundException) {
                    openingApp = false
                    Toast.makeText(this, "Could not open this shortcut here", Toast.LENGTH_SHORT)
                        .show()
                } catch (e: SecurityException) {
                    openingApp = false
                    Toast.makeText(this, "Could not open this shortcut here", Toast.LENGTH_SHORT)
                        .show()
                } catch (e: IllegalArgumentException) {
                    openingApp = false
                    Toast.makeText(this, "Could not open this shortcut here", Toast.LENGTH_SHORT)
                        .show()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!openingApp || isFinishing()) return
        openingApp = false
        // After Back from an app, Android can leave the controller on a display with no
        // focusable window. Return focus without restarting the emulator or sending it a key.
        if (::home.isInitialized && home.companion === this) {
            try {
                startActivity(
                    Intent(this, ReturnFocus::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    options(Display.DEFAULT_DISPLAY),
                )
            } catch (_: ActivityNotFoundException) {
                openingApp = false
            } catch (_: SecurityException) {
                openingApp = false
            } catch (_: IllegalArgumentException) {
                openingApp = false
            }
        }
    }

    class ReturnFocus : Activity() {
        override fun onCreate(state: Bundle?) {
            super.onCreate(state)
            window.decorView.postDelayed(::finish, 300L)
        }

        override fun onWindowFocusChanged(focused: Boolean) {
            super.onWindowFocusChanged(focused)
            if (focused) {
                finish()
            }
        }
    }

    companion object {
        // The activity is private and only makes sense while its launching Home still exists.
        // An intent restored after process death must never resurrect a previous game.
        private var owner: WeakReference<Home> = WeakReference(null)
        private var serial = 0L

        fun start(
            home: Home,
            item: Entry,
            running: String,
            lower: Display,
            startedUptime: Long = SystemClock.uptimeMillis(),
            trackerId: Long = 0L,
        ): Boolean {
            if (lower.displayId == Display.DEFAULT_DISPLAY || !lower.isValid()) return false
            close(home)
            owner = WeakReference(home)
            val intent =
                Intent(home, GameCompanion::class.java)
                    .addFlags(
                        (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                    .putExtra("session", ++serial)
                    .putExtra("key", item.key)
                    .putExtra("running", running)
                    .putExtra("started", startedUptime)
                    .putExtra("trackerId", trackerId)
            return try {
                home.startActivity(intent, options(lower.displayId))
                true
            } catch (e: ActivityNotFoundException) {
                close(home)
                false
            } catch (e: SecurityException) {
                close(home)
                false
            } catch (e: IllegalArgumentException) {
                close(home)
                false
            }
        }

        private fun options(display: Int): Bundle =
            ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle()

        fun close(home: Home) {
            if (owner.get() !== home) return
            owner.clear()
            val activeCompanion = home.companion
            if (activeCompanion != null) {
                activeCompanion.finishSession()
                activeCompanion.finishAndRemoveTask()
                home.companion = null
            }
        }

        fun detachForRecreation(home: Home) {
            if (owner.get() !== home) return
            owner.clear()
            val activeCompanion = home.companion
            if (activeCompanion != null) {
                activeCompanion.suppressFinishOnDestroy = true
                activeCompanion.flushPlaytime()
                home.sessionTracker.cancel()
                activeCompanion.finishAndRemoveTask()
                home.companion = null
            }
        }
    }
}
