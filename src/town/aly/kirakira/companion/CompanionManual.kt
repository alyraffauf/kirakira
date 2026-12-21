package town.aly.kirakira

import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.StringJoiner
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Companion game info formatting, manual page state, off-UI PDF rendering, and page viewport. */
object CompanionManual {
    const val MIN_ZOOM = 1f
    const val MAX_ZOOM = 2.5f
    const val TOGGLE_ZOOM = 2f
    const val MAX_RENDER_PIXELS = 4_194_304L

    enum class Tab {
        INFO,
        MANUAL,
    }

    data class GameInfo(
        val title: String,
        val subtitle: String,
        val metaLine: String,
        val description: String,
        val developer: String,
        val publisher: String,
    )

    fun isPdf(file: File?): Boolean = file != null && Library.hasPdfExtension(file.name)

    fun isImage(file: File?): Boolean = file != null && Library.hasImageExtension(file.name)

    fun hasManual(item: Entry): Boolean = item.manual != null

    fun defaultTab(item: Entry): Tab = if (hasManual(item)) Tab.MANUAL else Tab.INFO

    fun buttonLabel(item: Entry): String =
        when {
            item.manual != null && item.rom != null -> "Game info and manual"
            item.manual != null -> "Info and manual"
            item.rom != null -> "Game info"
            else -> "App info"
        }

    fun pageKey(item: Entry): String = "manualPage/" + item.key

    fun clampPage(page: Int, pageCount: Int): Int =
        if (pageCount <= 0) 0 else page.coerceIn(0, pageCount - 1)

    fun stepPage(current: Int, delta: Int, pageCount: Int): Int =
        clampPage(current + delta, pageCount)

    fun loadPage(item: Entry, prefs: SharedPreferences, pageCount: Int): Int {
        if (pageCount <= 0) return 0
        val saved =
            try {
                prefs.getInt(pageKey(item), 0)
            } catch (_: ClassCastException) {
                0
            }
        return clampPage(saved, pageCount)
    }

    fun savePage(item: Entry, prefs: SharedPreferences, page: Int, pageCount: Int) {
        if (pageCount <= 0) return
        prefs.edit().putInt(pageKey(item), clampPage(page, pageCount)).apply()
    }

    fun pageLabel(page: Int, pageCount: Int): String {
        if (pageCount <= 0) return ""
        return "Page ${clampPage(page, pageCount) + 1} / $pageCount"
    }

    fun nextZoom(current: Float): Float = if (current > 1.05f) MIN_ZOOM else TOGGLE_ZOOM

    fun renderSize(
        pageWidth: Int,
        pageHeight: Int,
        viewportWidth: Int,
        zoom: Float = 1.5f,
        maxPixels: Long = MAX_RENDER_PIXELS,
    ): Pair<Int, Int> {
        if (pageWidth <= 0 || pageHeight <= 0 || maxPixels <= 0L) return 0 to 0
        val safeZoom = if (zoom.isFinite()) zoom.coerceIn(1f, 3f) else 1f
        val targetW = (viewportWidth.coerceAtLeast(1) * safeZoom).roundToInt().coerceAtLeast(1)
        val aspect = pageHeight.toDouble() / pageWidth.toDouble()
        var w = targetW
        var h = (w * aspect).roundToInt().coerceAtLeast(1)
        val pixels = w.toLong() * h.toLong()
        if (pixels > maxPixels) {
            val factor = sqrt(maxPixels.toDouble() / pixels.toDouble())
            w = floor(w * factor).toInt().coerceAtLeast(1)
            h = floor(h * factor).toInt().coerceAtLeast(1)
            while (w.toLong() * h.toLong() > maxPixels) {
                if (w >= h && w > 1) w-- else if (h > 1) h-- else break
            }
        }
        return w to h
    }

    fun clampPan(pan: Float, scaledSize: Float, viewportSize: Float): Float {
        if (!pan.isFinite() || !scaledSize.isFinite() || !viewportSize.isFinite()) return 0f
        val maxPan = maxOf(0f, scaledSize - viewportSize)
        return pan.coerceIn(0f, maxPan)
    }

    fun swipeDirection(
        dx: Float,
        dy: Float,
        velocityX: Float,
        viewportWidth: Float,
        zoom: Float,
        touchSlop: Float,
    ): Int {
        if (zoom > 1.05f || viewportWidth <= 0f) return 0
        val absDx = abs(dx)
        val absDy = abs(dy)
        if (absDx <= touchSlop || absDx <= absDy * 1.25f) return 0
        val threshold = maxOf(touchSlop * 2f, viewportWidth * 0.16f)
        val triggered = absDx >= threshold || (abs(velocityX) >= 900f && absDx > touchSlop * 1.5f)
        if (!triggered) return 0
        return if (dx < 0f) 1 else -1
    }

    fun buildGameInfo(item: Entry, emulatorName: String, totalPlaytimeMs: Long): GameInfo {
        val systemTitle = item.system?.title ?: "Android App"
        val subtitle =
            if (item.rom != null && emulatorName.isNotBlank()) "$systemTitle  ·  $emulatorName"
            else systemTitle
        val meta = StringJoiner("  ·  ")
        val year = item.year()
        if (year.isNotEmpty()) meta.add(year)
        val genre = item.field("genre")
        if (genre.isNotEmpty()) meta.add(genre)
        val players = item.field("players")
        if (players.isNotEmpty()) {
            meta.add(players + if (players == "1") " player" else " players")
        }
        val rating = item.field("rating").toFloatOrNull()
        if (rating != null && rating.isFinite() && rating > 0f && rating <= 1f) {
            meta.add("★ " + (rating * 100f).roundToInt() + "%")
        }
        if (totalPlaytimeMs > 0L) {
            meta.add("Played " + PlaySession.formatPlaytime(totalPlaytimeMs))
        }
        val developer = item.field("developer")
        val rawPublisher = item.field("publisher")
        val publisher = if (rawPublisher.isNotEmpty() && rawPublisher != developer) rawPublisher else ""
        return GameInfo(
            title = item.title,
            subtitle = subtitle,
            metaLine = meta.toString(),
            description = item.field("desc"),
            developer = developer,
            publisher = publisher,
        )
    }
}

/**
 * Serialized off-UI-thread PDF/image manual loader. All PdfRenderer and ParcelFileDescriptor
 * operations run strictly on one background worker so pages and descriptors close cleanly.
 */
class ManualSession(
    private val file: File,
    private val prefs: SharedPreferences,
    private val item: Entry,
    private val onPageRendered: (page: Int, pageCount: Int, bitmap: Bitmap) -> Unit,
    private val onError: (message: String, page: Int, pageCount: Int, recoverable: Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker =
        Executors.newSingleThreadExecutor { task -> Thread(task, "KiraKira-Manual") }
    private var descriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var workerPageCount = 0
    @Volatile private var closed = false
    @Volatile private var generation = 0
    var currentPage = 0
        private set
    var pageCount = 0
        private set

    fun open(viewportWidthPx: Int) {
        if (closed) return
        val gen = ++generation
        submit {
            if (closed || gen != generation) return@submit
            if (!file.isFile) {
                postTerminalError(gen, "Manual file could not be found.")
                return@submit
            }
            if (!CompanionManual.isPdf(file)) {
                openImage(viewportWidthPx, gen)
                return@submit
            }
            openPdf(viewportWidthPx, gen)
        }
    }

    fun goTo(page: Int, viewportWidthPx: Int): Int {
        if (closed) return currentPage
        val gen = ++generation
        val knownCount = pageCount
        val clamped =
            if (knownCount > 0) {
                CompanionManual.clampPage(page, knownCount).also { currentPage = it }
            } else {
                page.coerceAtLeast(0)
            }
        submit {
            if (closed || gen != generation) return@submit
            if (renderer == null) return@submit
            renderPdfPageLocked(clamped, viewportWidthPx, gen)
        }
        return clamped
    }

    fun step(delta: Int, viewportWidthPx: Int): Int {
        if (pageCount <= 1) return currentPage
        val target = CompanionManual.stepPage(currentPage, delta, pageCount)
        if (target == currentPage) return currentPage
        return goTo(target, viewportWidthPx)
    }

    fun close() {
        if (closed) return
        closed = true
        ++generation
        try {
            worker.execute {
                safeClose(renderer, descriptor)
                renderer = null
                descriptor = null
                workerPageCount = 0
            }
        } catch (_: RejectedExecutionException) {}
        worker.shutdown()
    }

    private fun submit(task: () -> Unit) {
        try {
            worker.execute(task)
        } catch (_: RejectedExecutionException) {}
    }

    private fun openImage(viewportWidthPx: Int, gen: Int) {
        val bitmap =
            try {
                ImageFiles.decode(file, maxOf(viewportWidthPx, 1280))
            } catch (_: OutOfMemoryError) {
                postTerminalError(gen, "This manual image is too large to display.")
                return
            }
        if (bitmap == null) {
            postTerminalError(gen, "Could not open this manual image.")
            return
        }
        workerPageCount = 1
        postBitmap(gen, 0, 1, bitmap)
    }

    private fun openPdf(viewportWidthPx: Int, gen: Int) {
        var pfd: ParcelFileDescriptor? = null
        var pdf: PdfRenderer? = null
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pdf = PdfRenderer(pfd)
            val count = pdf.pageCount
            if (count <= 0) {
                safeClose(pdf, pfd)
                postTerminalError(gen, "This PDF manual has no pages.")
                return
            }
            descriptor = pfd
            renderer = pdf
            workerPageCount = count
            val initial = CompanionManual.loadPage(item, prefs, count)
            renderPdfPageLocked(initial, viewportWidthPx, gen)
        } catch (_: SecurityException) {
            safeClose(pdf, pfd)
            postTerminalError(gen, "This manual is password-protected and cannot be opened.")
        } catch (_: FileNotFoundException) {
            safeClose(pdf, pfd)
            postTerminalError(gen, "Manual file could not be found.")
        } catch (_: IOException) {
            safeClose(pdf, pfd)
            postTerminalError(gen, "Could not open this manual. The file may be unsupported or damaged.")
        } catch (_: RuntimeException) {
            safeClose(pdf, pfd)
            postTerminalError(gen, "Could not open this manual. The file may be unsupported or damaged.")
        } catch (_: OutOfMemoryError) {
            safeClose(pdf, pfd)
            postTerminalError(gen, "This manual is too large to open.")
        }
    }

    private fun renderPdfPageLocked(requestedPage: Int, viewportWidthPx: Int, gen: Int) {
        val pdf = renderer ?: return
        val count = workerPageCount
        if (count <= 0) return
        val index = CompanionManual.clampPage(requestedPage, count)
        var bitmap: Bitmap? = null
        try {
            val page = pdf.openPage(index)
            try {
                val (w, h) =
                    CompanionManual.renderSize(
                        page.width,
                        page.height,
                        maxOf(viewportWidthPx, 1024),
                        zoom = 1.5f,
                    )
                if (w <= 0 || h <= 0) {
                    postPageError(gen, index, count, "This manual page has invalid dimensions.")
                    return
                }
                val rendered = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    rendered.eraseColor(Color.WHITE)
                    page.render(rendered, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    // PdfRenderer requires ARGB_8888; store the opaque white-backed page in
                    // dithered RGB_565 to cut resident manual bitmap RAM in half (max 8 MiB).
                    val compact = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
                    Canvas(compact).drawBitmap(rendered, 0f, 0f, Paint(Paint.DITHER_FLAG))
                    compact.setHasAlpha(false)
                    compact.prepareToDraw()
                    bitmap = compact
                } finally {
                    rendered.recycle()
                }
            } finally {
                page.close()
            }
            if (closed || gen != generation) {
                bitmap?.recycle()
                return
            }
            val ready = bitmap ?: return
            bitmap = null
            CompanionManual.savePage(item, prefs, index, count)
            postBitmap(gen, index, count, ready)
        } catch (_: OutOfMemoryError) {
            bitmap?.recycle()
            postPageError(gen, index, count, "This manual page is too large to render.")
        } catch (_: RuntimeException) {
            bitmap?.recycle()
            postPageError(gen, index, count, "Could not render page ${index + 1} of this manual.")
        }
    }

    private fun postBitmap(gen: Int, page: Int, count: Int, bitmap: Bitmap) {
        main.post {
            if (closed || gen != generation) {
                bitmap.recycle()
                return@post
            }
            currentPage = page
            pageCount = count
            onPageRendered(page, count, bitmap)
        }
    }

    private fun postPageError(gen: Int, page: Int, count: Int, message: String) {
        main.post {
            if (closed || gen != generation) return@post
            currentPage = page
            pageCount = count
            onError(message, page, count, true)
        }
    }

    private fun postTerminalError(gen: Int, message: String) {
        safeClose(renderer, descriptor)
        renderer = null
        descriptor = null
        workerPageCount = 0
        main.post {
            if (closed || gen != generation) return@post
            currentPage = 0
            pageCount = 0
            onError(message, 0, 0, false)
        }
    }

    private fun safeClose(pdf: PdfRenderer?, pfd: ParcelFileDescriptor?) {
        try {
            pdf?.close()
        } catch (_: Exception) {}
        try {
            pfd?.close()
        } catch (_: Exception) {}
    }
}

/**
 * Interactive manual page canvas supporting fit-width vertical scrolling, pinch-to-zoom,
 * double-tap zoom toggle, 2D panning when zoomed, and horizontal swipe page turns.
 */
class ManualPageView(
    context: Context,
    private val onFlipPage: (Int) -> Unit,
    private val onZoomChanged: (Float) -> Unit,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x38000000
            style = Paint.Style.FILL
        }
    private val dest = RectF()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var bitmap: Bitmap? = null
    private var zoom = CompanionManual.MIN_ZOOM
    private var panX = 0f
    private var panY = 0f
    private var swipeOffset = 0f
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var swipingHorizontal = false
    private var scaledDuringGesture = false
    private var velocity: VelocityTracker? = null

    private val scaleDetector =
        ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    scaledDuringGesture = true
                    swipingHorizontal = false
                    swipeOffset = 0f
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val bmp = bitmap ?: return false
                    if (width <= 0 || height <= 0) return false
                    val oldZoom = zoom
                    val newZoom =
                        (oldZoom * detector.scaleFactor).coerceIn(
                            CompanionManual.MIN_ZOOM,
                            CompanionManual.MAX_ZOOM,
                        )
                    if (newZoom == oldZoom) return true
                    val base = baseScale(bmp)
                    val oldW = bmp.width * base * oldZoom
                    val oldH = bmp.height * base * oldZoom
                    val oldLeft = if (oldW <= width) (width - oldW) * 0.5f else -panX
                    val oldTop = if (oldH <= height) (height - oldH) * 0.5f else -panY
                    val contentX = (detector.focusX - oldLeft) / oldZoom
                    val contentY = (detector.focusY - oldTop) / oldZoom
                    zoom = newZoom
                    val newW = bmp.width * base * newZoom
                    val newH = bmp.height * base * newZoom
                    panX =
                        CompanionManual.clampPan(
                            contentX * newZoom - detector.focusX,
                            newW,
                            width.toFloat(),
                        )
                    panY =
                        CompanionManual.clampPan(
                            contentY * newZoom - detector.focusY,
                            newH,
                            height.toFloat(),
                        )
                    onZoomChanged(zoom)
                    invalidate()
                    return true
                }
            },
        )

    private val gestureDetector =
        GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    val bmp = bitmap ?: return false
                    if (width <= 0 || height <= 0) return false
                    val next = CompanionManual.nextZoom(zoom)
                    setZoomAt(next, e.x, e.y)
                    return true
                }
            },
        )

    init {
        isFocusable = false
        isFocusableInTouchMode = false
    }

    fun currentZoom(): Float = zoom

    fun setPageBitmap(next: Bitmap?) {
        val previous = bitmap
        bitmap = next
        if (previous != null && previous !== next && !previous.isRecycled) {
            postDelayed({ if (!previous.isRecycled) previous.recycle() }, 96L)
        }
        zoom = CompanionManual.MIN_ZOOM
        panX = 0f
        panY = 0f
        swipeOffset = 0f
        onZoomChanged(zoom)
        invalidate()
    }

    fun toggleZoom() {
        if (bitmap == null || width <= 0 || height <= 0) return
        setZoomAt(CompanionManual.nextZoom(zoom), width * 0.5f, height * 0.5f)
    }

    private fun setZoomAt(targetZoom: Float, focusX: Float, focusY: Float) {
        val bmp = bitmap ?: return
        val clamped = targetZoom.coerceIn(CompanionManual.MIN_ZOOM, CompanionManual.MAX_ZOOM)
        val oldZoom = zoom
        val base = baseScale(bmp)
        val oldW = bmp.width * base * oldZoom
        val oldH = bmp.height * base * oldZoom
        val oldLeft = if (oldW <= width) (width - oldW) * 0.5f else -panX
        val oldTop = if (oldH <= height) (height - oldH) * 0.5f else -panY
        val contentX = (focusX - oldLeft) / oldZoom
        val contentY = (focusY - oldTop) / oldZoom
        zoom = clamped
        val newW = bmp.width * base * clamped
        val newH = bmp.height * base * clamped
        panX =
            if (clamped <= 1.05f) 0f
            else CompanionManual.clampPan(contentX * clamped - focusX, newW, width.toFloat())
        panY = CompanionManual.clampPan(contentY * clamped - focusY, newH, height.toFloat())
        swipeOffset = 0f
        onZoomChanged(zoom)
        invalidate()
    }

    private fun baseScale(bmp: Bitmap): Float {
        val pad = paddingLeft + paddingRight
        val availW = maxOf(1f, (width - pad).toFloat())
        return availW / bmp.width.coerceAtLeast(1)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val bmp = bitmap ?: return
        if (w <= 0 || h <= 0) return
        val base = baseScale(bmp)
        panX = CompanionManual.clampPan(panX, bmp.width * base * zoom, w.toFloat())
        panY = CompanionManual.clampPan(panY, bmp.height * base * zoom, h.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return
        if (bmp.isRecycled || width <= 0 || height <= 0) return
        val base = baseScale(bmp)
        val scaledW = bmp.width * base * zoom
        val scaledH = bmp.height * base * zoom
        panX = CompanionManual.clampPan(panX, scaledW, width.toFloat())
        panY = CompanionManual.clampPan(panY, scaledH, height.toFloat())
        val left = (if (scaledW <= width) (width - scaledW) * 0.5f else -panX) + swipeOffset
        val top = if (scaledH <= height) (height - scaledH) * 0.5f else -panY
        dest.set(left, top, left + scaledW, top + scaledH)
        canvas.drawRoundRect(
            dest.left + 4f,
            dest.top + 8f,
            dest.right + 4f,
            dest.bottom + 8f,
            12f,
            12f,
            shadowPaint,
        )
        canvas.drawBitmap(bmp, null, dest, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        val bmp = bitmap ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(event) }
                startX = event.x
                startY = event.y
                lastX = event.x
                lastY = event.y
                swipingHorizontal = false
                scaledDuringGesture = false
                swipeOffset = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(event)
                if (scaleDetector.isInProgress || event.pointerCount > 1) {
                    lastX = event.x
                    lastY = event.y
                    return true
                }
                val dx = event.x - startX
                val dy = event.y - startY
                val stepX = event.x - lastX
                val stepY = event.y - lastY
                lastX = event.x
                lastY = event.y
                if (
                    !scaledDuringGesture &&
                        zoom <= 1.05f &&
                        !swipingHorizontal &&
                        abs(dx) > touchSlop &&
                        abs(dx) > abs(dy) * 1.25f
                ) {
                    swipingHorizontal = true
                }
                if (swipingHorizontal) {
                    swipeOffset = dx * 0.45f
                } else if (!scaledDuringGesture) {
                    val base = baseScale(bmp)
                    val scaledW = bmp.width * base * zoom
                    val scaledH = bmp.height * base * zoom
                    panX = CompanionManual.clampPan(panX - stepX, scaledW, width.toFloat())
                    panY = CompanionManual.clampPan(panY - stepY, scaledH, height.toFloat())
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val vx =
                    velocity?.let {
                        it.addMovement(event)
                        it.computeCurrentVelocity(1000)
                        it.xVelocity
                    } ?: 0f
                velocity?.recycle()
                velocity = null
                val dx = event.x - startX
                val dy = event.y - startY
                val wasSwiping = swipingHorizontal
                swipingHorizontal = false
                swipeOffset = 0f
                if (!scaledDuringGesture && wasSwiping) {
                    val dir =
                        CompanionManual.swipeDirection(
                            dx,
                            dy,
                            vx,
                            width.toFloat(),
                            zoom,
                            touchSlop,
                        )
                    if (dir != 0) {
                        onFlipPage(dir)
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                velocity?.recycle()
                velocity = null
                swipingHorizontal = false
                scaledDuringGesture = false
                swipeOffset = 0f
                invalidate()
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        velocity?.recycle()
        velocity = null
        val stale = bitmap
        bitmap = null
        if (stale != null && !stale.isRecycled) {
            postDelayed({ if (!stale.isRecycled) stale.recycle() }, 96L)
        }
        super.onDetachedFromWindow()
    }
}
