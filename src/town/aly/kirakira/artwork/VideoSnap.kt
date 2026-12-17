package town.aly.kirakira

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import java.io.File
import java.util.Locale

/**
 * Optional, disabled-by-default muted ES-DE video snap previews on the upper Hero display.
 * Starts after a short idle dwell and releases immediately on input, navigation, or game launch.
 */
object VideoSnap {
    const val PREF_ENABLED = "appearance.videoSnaps"
    const val DWELL_MS = 1500L
    const val FADE_MS = 220L

    private val SUPPORTED_EXTENSIONS = setOf("mp4", "webm", "mkv", "m4v")

    fun isEnabled(prefs: SharedPreferences): Boolean =
        try {
            prefs.getBoolean(PREF_ENABLED, false)
        } catch (_: ClassCastException) {
            false
        }

    fun setEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_ENABLED, enabled).apply()
    }

    fun isSupportedVideo(fileName: String): Boolean {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.lastIndex) return false
        return fileName.substring(dot + 1).lowercase(Locale.ROOT) in SUPPORTED_EXTENSIONS
    }

    fun isEligible(
        enabled: Boolean,
        hasVideo: Boolean,
        isFolder: Boolean,
        pagesShowing: Boolean,
        panelsOpen: Boolean,
        moving: Boolean,
        touchActive: Boolean,
        windowFocused: Boolean,
    ): Boolean =
        enabled &&
            hasVideo &&
            !isFolder &&
            !pagesShowing &&
            !panelsOpen &&
            !moving &&
            !touchActive &&
            windowFocused

    /**
     * Compute scaleX, scaleY, pivotX, pivotY for center-cropping [videoW]×[videoH] into
     * [viewW]×[viewH] on a TextureView (whose default stretches the video to fill the view).
     */
    internal fun centerCropTransform(
        viewW: Float,
        viewH: Float,
        videoW: Int,
        videoH: Int,
    ): FloatArray {
        if (viewW <= 0f || viewH <= 0f || videoW <= 0 || videoH <= 0) {
            return floatArrayOf(1f, 1f, 0f, 0f)
        }
        val viewAspect = viewW / viewH
        val videoAspect = videoW.toFloat() / videoH.toFloat()
        val scaleX: Float
        val scaleY: Float
        if (videoAspect > viewAspect) {
            scaleX = videoAspect / viewAspect
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewAspect / videoAspect
        }
        return floatArrayOf(scaleX, scaleY, viewW * 0.5f, viewH * 0.5f)
    }
}

internal class VideoSnapPlayer(
    context: Context,
    private val cornerRadiusPx: Float,
    private val onPlayingChanged: (Boolean) -> Unit,
) : TextureView.SurfaceTextureListener {
    private val main = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var surface: Surface? = null
    private var token: Long = 0L
    private var pendingFile: File? = null
    private var activeFile: File? = null
    private var playing: Boolean = false

    val view: TextureView =
        TextureView(context).apply {
            visibility = View.GONE
            alpha = 0f
            isFocusable = false
            isFocusableInTouchMode = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            surfaceTextureListener = this@VideoSnapPlayer
            clipToOutline = true
            outlineProvider =
                object : ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: Outline) {
                        outline.setRoundRect(0, 0, v.width, v.height, cornerRadiusPx)
                    }
                }
        }

    private val startDwell = Runnable {
        val file = pendingFile ?: return@Runnable
        beginPlayback(file, token)
    }

    fun isPlaying(): Boolean = playing

    fun schedule(file: File?) {
        if (file != null && file == activeFile && (playing || mediaPlayer != null)) return
        stop()
        if (file == null || !file.isFile) return
        pendingFile = file
        main.postDelayed(startDwell, VideoSnap.DWELL_MS)
    }

    fun stop() {
        token++
        main.removeCallbacks(startDwell)
        pendingFile = null
        activeFile = null
        view.animate().cancel()
        releasePlayer()
        if (view.visibility != View.GONE) {
            view.alpha = 0f
            view.visibility = View.GONE
        }
        setPlaying(false)
    }

    private fun setPlaying(next: Boolean) {
        if (playing == next) return
        playing = next
        onPlayingChanged(next)
    }

    private fun beginPlayback(file: File, expectedToken: Long) {
        if (expectedToken != token || !view.isAttachedToWindow) return
        activeFile = file
        if (view.visibility != View.VISIBLE) {
            view.alpha = 0f
            view.visibility = View.VISIBLE
        }
        val st = view.surfaceTexture
        if (st != null && view.isAvailable) {
            prepareMediaPlayer(file, st, expectedToken)
        }
    }

    private fun prepareMediaPlayer(file: File, st: SurfaceTexture, expectedToken: Long) {
        if (expectedToken != token) return
        releasePlayer()
        val s = Surface(st)
        surface = s
        val mp = MediaPlayer()
        mediaPlayer = mp
        try {
            mp.setSurface(s)
            mp.setDataSource(file.absolutePath)
            mp.setVolume(0f, 0f)
            mp.isLooping = true
            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (expectedToken == token) applyTransform(w, h)
            }
            mp.setOnInfoListener { _, what, _ ->
                if (expectedToken == token && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    revealVideo()
                    true
                } else {
                    false
                }
            }
            mp.setOnPreparedListener { prepared ->
                if (expectedToken != token) {
                    safeRelease(prepared)
                    return@setOnPreparedListener
                }
                applyTransform(prepared.videoWidth, prepared.videoHeight)
                try {
                    prepared.start()
                } catch (_: Throwable) {
                    stop()
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                if (expectedToken == token) stop()
                true
            }
            mp.prepareAsync()
        } catch (_: Throwable) {
            stop()
        }
    }

    private fun revealVideo() {
        if (view.visibility != View.VISIBLE) {
            view.visibility = View.VISIBLE
        }
        setPlaying(true)
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            view.animate().cancel()
            view.animate().alpha(1f).setDuration(VideoSnap.FADE_MS).start()
        } else {
            view.alpha = 1f
        }
    }

    private fun applyTransform(videoW: Int, videoH: Int) {
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return
        val t = VideoSnap.centerCropTransform(vw, vh, videoW, videoH)
        val matrix = Matrix()
        matrix.setScale(t[0], t[1], t[2], t[3])
        view.setTransform(matrix)
    }

    private fun safeRelease(mp: MediaPlayer?) {
        if (mp == null) return
        try {
            mp.setOnPreparedListener(null)
            mp.setOnErrorListener(null)
            mp.setOnInfoListener(null)
            mp.setOnVideoSizeChangedListener(null)
            mp.reset()
        } catch (_: Throwable) {}
        try {
            mp.release()
        } catch (_: Throwable) {}
    }

    private fun releasePlayer() {
        val mp = mediaPlayer
        mediaPlayer = null
        safeRelease(mp)
        val s = surface
        surface = null
        try {
            s?.release()
        } catch (_: Throwable) {}
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        val file = activeFile ?: return
        prepareMediaPlayer(file, st, token)
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        val mp = mediaPlayer ?: return
        try {
            applyTransform(mp.videoWidth, mp.videoHeight)
        } catch (_: Throwable) {}
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        releasePlayer()
        setPlaying(false)
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
}
