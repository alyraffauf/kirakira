package town.aly.luma

import android.app.*
import android.content.*
import android.graphics.*
import android.os.*
import android.view.*
import android.widget.*
import java.lang.ref.WeakReference
import town.aly.luma.Companion as GameCompanion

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
    private var list: TextView? = null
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
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK))
        light = CompanionLight(this)
        root = FrameLayout(this)
        setContentView(root)
        Home.immersive(window)
        showArt()
    }

    private fun showArt() {
        view = CompanionView(this)
        root.addView(view)
        home.art.loadTile(item)
        for (entry in home.browser.tray) {
            home.art.loadTile(entry)
        }
        if (home.palette.dark) {
            view.field = home.art.field
            view.glass = home.art.glass
        }
        val needsField = view.field == null || view.glass == null
        if (item.hero != null || item.cover != null || needsField) {
            home.loader.execute({
                val material = Porcelain(view.colors)
                val field = if (needsField) material.backdrop(1280, 960, false) else null
                val glass = if (needsField) material.glass(false) else null
                val banner = Artwork.decode(item.hero, 1280)
                val cover = Artwork.decode(item.cover, 360)
                if (banner != null) {
                    banner.prepareToDraw()
                }
                if (cover != null) {
                    cover.prepareToDraw()
                }
                handler.post({
                    if (!isDestroyed() && !isFinishing()) {
                        if (needsField) {
                            view.field = field
                            view.glass = glass
                        }
                        view.banner = banner
                        view.cover = cover
                        refresh()
                    }
                })
            })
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

    override fun onStop() {
        visible = false
        if (favoritePrompt != null) {
            favoritePrompt?.dismiss()
        }
        if (::light.isInitialized) {
            light.stop()
        }
        handler.removeCallbacks(tick)
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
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

    private val tick: Runnable =
        object : Runnable {
            override fun run() {
                if (!visible || sleeping || isFinishing()) return
                val now = SystemClock.uptimeMillis()
                if (now >= nextCheck && !loading && home.achievements.score(item) != null) {
                    loading = true
                    home.achievements.list(
                        item,
                        { result ->
                            if (isDestroyed() || isFinishing()) return@list
                            val changed = result != badges
                            badges = result
                            nextCheck = SystemClock.uptimeMillis() + 60_000
                            loading = false
                            if (changed) {
                                controlsChanged()
                            }
                            if (changed) {
                                list?.setText(Panels.badgeLabels(result, view.colors))
                            }
                            refresh()
                        },
                    )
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
        // Non-focusable prompts let Android send outside touches to the window below.
        if (favoritePrompt != null) {
            if (action == MotionEvent.ACTION_UP) {
                favoritePrompt?.dismiss()
            }
            return true
        }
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

    fun toggleBadges() {
        if (list != null) {
            root.removeViewAt(1)
            list = null
        } else {
            val scroll = ScrollView(this)
            val list = TextView(this)
            this.list = list
            list.setTypeface(view.draw.regular)
            list.setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                34 * resources.getDisplayMetrics().widthPixels / 1280f,
            )
            list.setTextColor(view.colors.muted)
            list.setLineSpacing(4f, 1.12f)
            list.text =
                badges?.let { Panels.badgeLabels(it, view.colors) } ?: "Loading achievements…"
            scroll.addView(list)
            val lp = FrameLayout.LayoutParams(-1, -1)
            lp.setMargins(68, 155, 68, 46)
            root.addView(scroll, lp)
        }
        view.badgesOpen = list != null
        view.invalidate()
    }

    fun goHome(target: Entry?) {
        if (target != null) {
            if (target.folder()) {
                home.browser.open(target.key)
            } else {
                home.browser.open((if (target.app == null) "all" else "apps"))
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

    // The controller stays with the running game, including while this prompt is open.
    private var favoritePrompt: AlertDialog? = null

    fun promptOpen(): Boolean = favoritePrompt != null

    fun askFavorite(entry: Entry) {
        if (entry.folder()) return
        val prompt =
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(entry.title)
                .setIcon(
                    view.draw.glyphs.drawable(
                        this,
                        (if (entry.favorite) "heart-fill" else "heart"),
                        0xffff7694.toInt(),
                        51,
                    )
                )
                .setNegativeButton("Cancel", null)
                .setPositiveButton(
                    (if (entry.favorite) "Remove from favorites" else "Add to favorites"),
                    { d, which ->
                        home.star(entry)
                        refresh()
                    },
                )
                .create()
        favoritePrompt = prompt
        prompt.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        prompt.setOnDismissListener({ d ->
            favoritePrompt = null
            controlsChanged()
            if (visible) {
                light.touch(true)
            }
        })
        prompt.show()
        controlsChanged()
        Panels.decorate(prompt, view.colors, view.draw)
        prompt.window?.setLayout(minOf(view.width - 80, 940), -2)
    }

    private var openingApp = false

    fun shortcut(entry: Entry) {
        val target = if (entry.app == null) null else entry.app.packageName
        when (
            PlaySession.shortcut(
                intent.getStringExtra("running"),
                target,
                home.prefs.getBoolean("dual/" + entry.key, false),
            )
        ) {
            PlaySession.Destination.LIBRARY -> goHome(entry)
            PlaySession.Destination.ALREADY_RUNNING ->
                Toast.makeText(this, "Already on the top screen", Toast.LENGTH_SHORT).show()
            PlaySession.Destination.LOWER -> {
                try {
                    val intent =
                        Intent.makeMainActivity(entry.app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    openingApp = true
                    startActivity(intent, options(display.getDisplayId()))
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
            startActivity(
                Intent(this, ReturnFocus::class.java)
                    .addFlags((Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)),
                options(Display.DEFAULT_DISPLAY),
            )
        }
    }

    class ReturnFocus : Activity() {
        override fun onCreate(state: Bundle?) {
            super.onCreate(state)
            window.getDecorView().postDelayed(::finish, 300L)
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

        fun start(home: Home, item: Entry, running: String, lower: Display) {
            if (lower.displayId == Display.DEFAULT_DISPLAY || !lower.isValid()) return
            close(home)
            owner = WeakReference(home)
            val intent =
                Intent(home, GameCompanion::class.java)
                    .addFlags(
                        ((Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    )
                    .putExtra("session", ++serial)
                    .putExtra("key", item.key)
                    .putExtra("running", running)
                    .putExtra("started", SystemClock.uptimeMillis())
            try {
                home.startActivity(intent, options(lower.displayId))
            } catch (e: ActivityNotFoundException) {
                close(home)
            } catch (e: SecurityException) {
                close(home)
            } catch (e: IllegalArgumentException) {
                close(home)
            }
        }

        private fun options(display: Int): Bundle =
            ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle()

        fun close(home: Home) {
            if (owner.get() !== home) return
            owner.clear()
            if (home.companion != null) {
                home.companion?.finishAndRemoveTask()
                home.companion = null
            }
        }
    }
}
