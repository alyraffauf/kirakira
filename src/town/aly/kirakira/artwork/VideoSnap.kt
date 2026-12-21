package town.aly.kirakira

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import java.io.File
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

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

    internal fun audioTrackIndices(trackTypes: IntArray): IntArray {
        var count = 0
        for (type in trackTypes) {
            if (type == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) count++
        }
        if (count == 0) return IntArray(0)
        val result = IntArray(count)
        var out = 0
        for (i in trackTypes.indices) {
            if (trackTypes[i] == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                result[out++] = i
            }
        }
        return result
    }
}

/**
 * Host-testable lifecycle coordinator for [VideoSnapPlayer]. Keeps token gating, dwell timers,
 * view attachment, and off-UI-thread MediaPlayer/Surface serialization deterministic.
 */
internal class VideoSnapLifecycle<SurfaceHandle>(
    private val scheduleDwell: (Long, Runnable) -> Unit,
    private val cancelDwell: (Runnable) -> Unit,
    private val postMain: (Runnable) -> Unit,
    private val postWorker: (Runnable) -> Unit,
    private val isFileOnWorker: (File) -> Boolean,
    private val isHostAttached: () -> Boolean,
    private val attachSurfaceView: () -> SurfaceHandle?,
    private val detachSurfaceView: () -> Unit,
    private val startOnWorker: (File, SurfaceHandle, Long) -> Unit,
    private val releaseOnWorker: () -> Unit,
    private val releaseSurfaceOnWorker: (SurfaceHandle) -> Unit,
    private val onReveal: () -> Unit,
    private val onPlayingChanged: (Boolean) -> Unit,
) {
    private val token = AtomicLong(0L)
    private var pendingFile: File? = null
    private var activeFile: File? = null
    private var attached = false
    private var playing = false

    private val dwellTask = Runnable {
        val file = pendingFile ?: return@Runnable
        val expected = token.get()
        if (!isHostAttached()) return@Runnable
        postWorker {
            if (token.get() != expected) return@postWorker
            if (!isFileOnWorker(file)) return@postWorker
            postMain {
                if (token.get() != expected || !isHostAttached()) return@postMain
                activeFile = file
                attached = true
                val readySurface = attachSurfaceView()
                if (readySurface != null) {
                    dispatchStart(file, readySurface, expected)
                }
            }
        }
    }

    fun currentToken(): Long = token.get()

    fun isPlaying(): Boolean = playing

    fun isAttached(): Boolean = attached

    fun schedule(file: File?) {
        if (file != null && file == activeFile && (playing || attached)) return
        stop()
        if (file == null) return
        pendingFile = file
        scheduleDwell(VideoSnap.DWELL_MS, dwellTask)
    }

    fun stop() {
        token.incrementAndGet()
        cancelDwell(dwellTask)
        pendingFile = null
        activeFile = null
        if (attached) {
            attached = false
            detachSurfaceView()
        }
        postWorker { releaseOnWorker() }
        setPlaying(false)
    }

    fun onSurfaceAvailable(surface: SurfaceHandle) {
        val file = activeFile ?: return
        if (!attached) return
        dispatchStart(file, surface, token.get())
    }

    /**
     * Releases MediaPlayer + Surface before releasing the underlying [SurfaceHandle] on the
     * serialized worker thread so GPU buffers reclaim cleanly without UI-thread stalls.
     */
    fun onSurfaceDestroyed(surface: SurfaceHandle) {
        attached = false
        postWorker {
            releaseOnWorker()
            releaseSurfaceOnWorker(surface)
        }
        setPlaying(false)
    }

    fun onRenderingStart(expectedToken: Long) {
        if (token.get() != expectedToken || !attached) return
        setPlaying(true)
        onReveal()
    }

    fun onPlaybackError(expectedToken: Long) {
        if (token.get() == expectedToken) stop()
    }

    private fun dispatchStart(file: File, surface: SurfaceHandle, expected: Long) {
        postWorker {
            if (token.get() != expected) return@postWorker
            startOnWorker(file, surface, expected)
        }
    }

    private fun setPlaying(next: Boolean) {
        if (playing == next) return
        playing = next
        onPlayingChanged(next)
    }
}

internal class VideoSnapPlayer(
    private val context: Context,
    private val host: FrameLayout,
    private val insertBefore: View,
    private val layoutParams: FrameLayout.LayoutParams,
    private val cornerRadiusPx: Float,
    private val onPlayingChanged: (Boolean) -> Unit,
) : TextureView.SurfaceTextureListener {
    private val main = Handler(Looper.getMainLooper())
    private var textureView: TextureView? = null
    private var workerPlayer: MediaPlayer? = null
    private var workerSurface: Surface? = null
    private var lastVideoW = 0
    private var lastVideoH = 0

    private val lifecycle =
        VideoSnapLifecycle<SurfaceTexture>(
            scheduleDwell = { delayMs, task -> main.postDelayed(task, delayMs) },
            cancelDwell = { task -> main.removeCallbacks(task) },
            postMain = { task -> main.post(task) },
            postWorker = { task -> worker.execute(task) },
            isFileOnWorker = { file -> file.isFile },
            isHostAttached = { host.isAttachedToWindow },
            attachSurfaceView = ::attachView,
            detachSurfaceView = ::detachView,
            startOnWorker = ::prepareOnWorker,
            releaseOnWorker = ::releaseOnWorker,
            releaseSurfaceOnWorker = ::releaseSurfaceTexture,
            onReveal = ::revealVideo,
            onPlayingChanged = { playing -> onPlayingChanged(playing) },
        )

    fun isPlaying(): Boolean = lifecycle.isPlaying()

    fun schedule(file: File?) = lifecycle.schedule(file)

    fun stop() {
        lastVideoW = 0
        lastVideoH = 0
        lifecycle.stop()
    }

    private fun attachView(): SurfaceTexture? {
        val tv =
            textureView
                ?: TextureView(context).apply {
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
                }.also { textureView = it }
        tv.animate().cancel()
        tv.alpha = 0f
        tv.visibility = View.VISIBLE
        if (tv.parent == null) {
            val anchorIndex = host.indexOfChild(insertBefore)
            if (anchorIndex >= 0) {
                host.addView(tv, anchorIndex, layoutParams)
            } else {
                host.addView(tv, layoutParams)
            }
        }
        return if (tv.isAvailable) tv.surfaceTexture else null
    }

    private fun detachView() {
        val tv = textureView ?: return
        tv.animate().cancel()
        tv.alpha = 0f
        (tv.parent as? ViewGroup)?.removeView(tv)
    }

    private fun prepareOnWorker(file: File, st: SurfaceTexture, expectedToken: Long) {
        if (lifecycle.currentToken() != expectedToken) return
        releaseOnWorker()
        val s = Surface(st)
        workerSurface = s
        val mp = MediaPlayer()
        workerPlayer = mp
        try {
            mp.setSurface(s)
            mp.setDataSource(file.absolutePath)
            mp.setVolume(0f, 0f)
            mp.isLooping = true
            mp.setOnVideoSizeChangedListener { _, w, h ->
                main.post {
                    if (lifecycle.currentToken() == expectedToken) {
                        lastVideoW = w
                        lastVideoH = h
                        applyTransform(w, h)
                    }
                }
            }
            mp.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    main.post { lifecycle.onRenderingStart(expectedToken) }
                    true
                } else {
                    false
                }
            }
            mp.setOnPreparedListener { prepared ->
                worker.execute {
                    if (lifecycle.currentToken() != expectedToken || prepared !== workerPlayer) {
                        safeRelease(prepared)
                        return@execute
                    }
                    deselectAudioTracks(prepared)
                    val vw =
                        try {
                            prepared.videoWidth
                        } catch (_: Throwable) {
                            0
                        }
                    val vh =
                        try {
                            prepared.videoHeight
                        } catch (_: Throwable) {
                            0
                        }
                    main.post {
                        if (lifecycle.currentToken() == expectedToken) {
                            lastVideoW = vw
                            lastVideoH = vh
                            applyTransform(vw, vh)
                        }
                    }
                    try {
                        prepared.start()
                    } catch (_: Throwable) {
                        releaseOnWorker()
                        main.post { lifecycle.onPlaybackError(expectedToken) }
                    }
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                worker.execute { releaseOnWorker() }
                main.post { lifecycle.onPlaybackError(expectedToken) }
                true
            }
            mp.prepareAsync()
        } catch (_: Throwable) {
            releaseOnWorker()
            main.post { lifecycle.onPlaybackError(expectedToken) }
        }
    }

    private fun deselectAudioTracks(player: MediaPlayer) {
        try {
            val tracks = player.trackInfo
            val types = IntArray(tracks.size) { tracks[it].trackType }
            for (idx in VideoSnap.audioTrackIndices(types)) {
                player.deselectTrack(idx)
            }
        } catch (_: Throwable) {}
    }

    private fun revealVideo() {
        val tv = textureView ?: return
        if (tv.parent == null) return
        if (tv.visibility != View.VISIBLE) {
            tv.visibility = View.VISIBLE
        }
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            tv.animate().cancel()
            tv.animate().alpha(1f).setDuration(VideoSnap.FADE_MS).start()
        } else {
            tv.alpha = 1f
        }
    }

    private fun applyTransform(videoW: Int, videoH: Int) {
        val tv = textureView ?: return
        val vw = tv.width.toFloat()
        val vh = tv.height.toFloat()
        if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return
        val t = VideoSnap.centerCropTransform(vw, vh, videoW, videoH)
        val matrix = Matrix()
        matrix.setScale(t[0], t[1], t[2], t[3])
        tv.setTransform(matrix)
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

    private fun releaseOnWorker() {
        val mp = workerPlayer
        workerPlayer = null
        safeRelease(mp)
        val s = workerSurface
        workerSurface = null
        try {
            s?.release()
        } catch (_: Throwable) {}
    }

    private fun releaseSurfaceTexture(st: SurfaceTexture) {
        try {
            st.release()
        } catch (_: Throwable) {}
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        lifecycle.onSurfaceAvailable(st)
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        if (lastVideoW > 0 && lastVideoH > 0) {
            applyTransform(lastVideoW, lastVideoH)
        }
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        lifecycle.onSurfaceDestroyed(st)
        // Return false so the worker releases the SurfaceTexture strictly after MediaPlayer + Surface.
        return false
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    companion object {
        private val worker =
            ThreadPoolExecutor(
                1,
                1,
                15L,
                TimeUnit.SECONDS,
                LinkedBlockingQueue(),
                ThreadFactory { runnable ->
                    Thread(
                        {
                            Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE)
                            runnable.run()
                        },
                        "KiraKira-VideoSnap",
                    ).apply { isDaemon = true }
                },
            ).apply { allowCoreThreadTimeOut(true) }
    }
}
