package town.aly.kirakira

import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.ImageView

/** Use render-thread transforms so starting the two activities doesn't stall the reveal. */
internal class GameTransition {
    /** Pixel offsets from the center of the grid display, and the tile's relative size. */
    data class Origin(val dx: Float, val dy: Float, val scale: Float)

    private var reset: Runnable? = null
    private var key: String? = null
    private var poster: Bitmap? = null

    fun cancel() {
        reset?.run()
    }

    fun posterFor(item: Entry): Bitmap? = if (key == item.key) poster else null

    fun launch(home: Home, grid: Grid, hero: Hero?, item: Entry?) {
        cancel()
        if (item?.rom == null || !ValueAnimator.areAnimatorsEnabled()) return
        val origin = grid.launchOrigin(item) ?: return
        val scene = home.art.current?.takeIf { it.item === item && it.backdrop != null }
        val image = scene?.backdrop ?: home.art.tile(item) ?: return
        // HWUI may retain a recorded bitmap beyond the last frame and Home.onStop().
        scene?.hardwareDrawn = true
        key = item.key
        poster = scene?.backdrop
        play(grid, hero, image, origin, returning = false)
    }

    fun returnHome(grid: Grid, hero: Hero?, item: Entry, banner: Bitmap?) {
        if (item.rom == null || !ValueAnimator.areAnimatorsEnabled()) return
        val origin = grid.launchOrigin(item) ?: return
        if (banner != null) play(grid, hero, banner, origin, returning = true)
    }

    private fun play(grid: Grid, hero: Hero?, image: Bitmap, origin: Origin, returning: Boolean) {
        val art = overlay(grid, image, grid.panel)
        // Cover the SurfaceView while Android recreates it on return.
        val curtain = hero?.let {
            val fadeToBlack = !returning && it.context.display.displayId == Display.DEFAULT_DISPLAY
            overlay(it.frame, if (fadeToBlack) null else image, it.panel).apply {
                setBackgroundColor(Color.BLACK)
                alpha = if (returning) 1f else 0f
            }
        }
        val frame = hero?.frame
        val zoom = 1.12f
        val duration = if (returning) 620L else 560L
        if (returning) {
            frame?.scaleX = zoom
            frame?.scaleY = zoom
        } else {
            grid.pressLaunchTile(true)
            art.apply {
                scaleX = origin.scale
                scaleY = origin.scale
                translationX = origin.dx
                translationY = origin.dy
                alpha = 0f
            }
        }
        val start = Runnable {
            val target = if (returning) 1f else zoom
            frame?.animate()?.scaleX(target)?.scaleY(target)?.setDuration(duration)
                ?.setInterpolator(curve)
            curtain?.animate()?.alpha(if (returning) 0f else 1f)
                ?.setDuration(if (returning) duration else 360L)
            art.animate().apply {
                val size = if (returning) origin.scale else 1f
                scaleX(size).scaleY(size)
                translationX(if (returning) origin.dx else 0f)
                translationY(if (returning) origin.dy else 0f)
                alpha(if (returning) 0f else 1f)
                setDuration(duration)
                setInterpolator(curve)
            }
        }
        val finish = Runnable {
            grid.removeCallbacks(start)
            grid.pressLaunchTile(false)
            art.animate().cancel()
            grid.overlay.remove(art)
            if (frame != null && curtain != null) {
                curtain.animate().cancel()
                frame.overlay.remove(curtain)
                frame.animate().cancel()
                frame.scaleX = 1f
                frame.scaleY = 1f
            }
            reset?.let { grid.removeCallbacks(it) }
            reset = null
            key = null
            poster = null
        }
        reset = finish
        if (returning) grid.postOnAnimation(start) else start.run()
        // Hold the final launch frame until onStop, with a fallback for translucent players.
        val grace = if (returning) 100L else 800L
        grid.postDelayed(finish, (duration * ValueAnimator.getDurationScale()).toLong() + grace)
    }

    companion object {
        private val curve = PathInterpolator(.28f, 0f, .15f, 1f)

        fun options(context: Context, game: Boolean, displayId: Int): ActivityOptions {
            val options =
                if (game && displayId == Display.DEFAULT_DISPLAY && ValueAnimator.areAnimatorsEnabled()) {
                    ActivityOptions.makeCustomAnimation(context, android.R.anim.fade_in, android.R.anim.fade_out)
                } else ActivityOptions.makeBasic()
            return options.setLaunchDisplayId(displayId)
        }

        fun overlay(host: ViewGroup, image: Bitmap?, panel: PanelLayout): ImageView =
            ImageView(host.context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(image)
                layout(0, 0, panel.widthPx, panel.heightPx)
                host.overlay.add(this)
            }
    }
}
