package town.aly.luma

import android.app.ActivityManager
import android.content.Context
import android.graphics.*
import android.os.*
import android.util.LruCache
import java.io.*
import java.util.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class Artwork(
    context: Context,
    private val palette: Palette,
    private val repaint: () -> Unit,
    private val pageChanged: () -> Unit,
    private val sceneReady: () -> Unit,
    private val disposePaper: (Bitmap) -> Unit = { it.recycle() },
) {
    class Scene {
        val item: Entry
        val backdrop: Bitmap?
        val logo: Bitmap?
        private var poster: Paint?
        private val edge: Paint?
        private val bounds: RectF?
        private val posterScale: Float
        private val clipPath: Path?
        private val refs = AtomicInteger(1)
        @Volatile var hardwareDrawn = false

        fun posterBounds(): RectF? = bounds

        fun retain(): Boolean {
            while (true) {
                val count = refs.get()
                if (count <= 0) return false
                if (refs.compareAndSet(count, count + 1)) return true
            }
        }

        fun release() {
            if (refs.decrementAndGet() == 0 && !hardwareDrawn) {
                backdrop?.recycle()
                logo?.recycle()
            }
        }

        fun dispose() {
            refs.set(0)
            backdrop?.recycle()
            logo?.recycle()
        }

        private fun hardwarePoster(image: Bitmap, frame: RectF): Paint {
            poster?.let { return it }
            val shader = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val shift = Matrix()
            if (posterScale != 1f) {
                shift.setScale(1f / posterScale, 1f / posterScale)
            }
            shift.postTranslate(frame.left, frame.top)
            shader.setLocalMatrix(shift)
            return Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                .apply { this.shader = shader }
                .also { poster = it }
        }

        fun drawPoster(c: Canvas, draw: Studio, colors: Palette, wide: Boolean) {
            val bounds = bounds ?: return
            val image = backdrop ?: return
            val radius = if (wide) 64f else 50f
            // Soft studio elevation shadow beneath the framed poster.
            draw.box(
                c,
                bounds.left + 4f,
                bounds.top + 8f,
                bounds.right - 4f,
                bounds.bottom + 12f,
                radius,
                colors.color(0x1c283c58, 0x4402050c),
            )
            if (c.isHardwareAccelerated) {
                // Lazy BitmapShader avoids full-size GPU clip masks on drag frames without pinning
                // native pixel refs during normal software Hero rendering.
                c.drawRoundRect(bounds, radius, radius, hardwarePoster(image, bounds))
            } else {
                val paint = draw.fill(Color.WHITE)
                val clip = clipPath
                if (clip != null) {
                    c.save()
                    c.clipPath(clip)
                    c.drawBitmap(image, null, bounds, paint)
                    c.restore()
                } else {
                    c.drawBitmap(image, null, bounds, paint)
                }
            }
            val rim = edge
            if (rim != null) {
                c.drawRoundRect(bounds, radius, radius, rim)
            } else {
                draw.edge(
                    c,
                    bounds.left,
                    bounds.top,
                    bounds.right,
                    bounds.bottom,
                    radius,
                    colors.color(0xddffffff.toInt(), 0x36ffffff),
                    3f,
                )
            }
        }

        internal constructor(
            item: Entry,
            panel: PanelLayout,
            hideLogo: Boolean,
            palette: Palette,
            acquireScratch: ((Int, Int) -> Bitmap)? = null,
            releaseScratch: ((Bitmap) -> Unit)? = null,
        ) {
            val wide = panel.wide
            this.item = item
            posterScale = panel.scale
            if (item.folder()) {
                bounds = null
                poster = null
                edge = null
                clipPath = null
                logo = null
                backdrop = gallery(item, wide, palette)
                return
            }
            val margin = (if (wide) 32 else 26).toFloat()
            val frame =
                RectF(margin, if (wide) 128f else 114f, panel.width - margin, panel.height - margin)
            val posterW = maxOf(1, Math.round(frame.width() * panel.scale))
            val posterH = maxOf(1, Math.round(frame.height() * panel.scale))
            val source = decodeCover(item.hero, posterW, posterH, false)
            val mark = if (hideLogo) null else decode(item.logo, if (wide) 760 else 645, false)
            if (source == null) {
                bounds = null
                poster = null
                edge = null
                clipPath = null
                logo = mark
                backdrop = null
                return
            }
            // Composite in full 8-bit color using a pooled scratch buffer to avoid kernel page
            // faults, then convert once to RGB_565 matching Hero's surface at ~41% of the RAM.
            val w = panel.widthPx
            val h = panel.heightPx
            val zoom = maxOf(frame.width() / w, frame.height() / h)
            val tx = frame.centerX() - w * zoom / 2
            val ty = frame.centerY() - h * zoom / 2
            val scratch =
                acquireScratch?.invoke(posterW, posterH)
                    ?: Bitmap.createBitmap(posterW, posterH, Bitmap.Config.ARGB_8888)
            val image: Bitmap
            try {
                val c = Canvas(scratch)
                c.scale(panel.scale, panel.scale)
                c.translate(tx - frame.left, ty - frame.top)
                c.scale(zoom, zoom)
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                var scale = maxOf(w.toFloat() / source.width, h.toFloat() / source.height)
                val dx = (w - source.width * scale) / 2
                val dy = (h - source.height * scale) / 2
                c.drawBitmap(source, null, RectF(dx, dy, w - dx, h - dy), p)
                source.recycle()
                c.drawBitmap(if (wide) Masks.WIDE else Masks.SMALL, null, Rect(0, 0, w, h), p)
                if (mark != null) {
                    c.scale(panel.scale, panel.scale)
                    val left = panel.inset + if (wide) 98f else 65f
                    val max = (if (wide) 760 else 645).toFloat()
                    scale = minOf(max / mark.width, 420f / mark.height)
                    val x = left + (max - mark.width * scale) * .5f
                    val y = panel.height * .26f + (420 - mark.height * scale) * .5f
                    val area = RectF(x, y, x + mark.width * scale, y + mark.height * scale)
                    if (dark(mark)) {
                        // Pale halo behind dark lettering, computed once instead of a live blur.
                        val blur = Paint()
                        blur.setMaskFilter(BlurMaskFilter(9f, BlurMaskFilter.Blur.NORMAL))
                        val offset = IntArray(2)
                        val alpha = mark.extractAlpha(blur, offset)
                        p.color = 0xdcffffff.toInt()
                        val shadow =
                            RectF(
                                x + offset[0] * scale,
                                y + offset[1] * scale,
                                x + (alpha.width + offset[0]) * scale,
                                y + (alpha.height + offset[1]) * scale,
                            )
                        c.drawBitmap(alpha, null, shadow, p)
                        c.drawBitmap(alpha, null, shadow, p)
                        alpha.recycle()
                        p.color = Color.WHITE
                    }
                    c.drawBitmap(mark, null, area, p)
                    mark.recycle()
                }
                scratch.setHasAlpha(false)
                image =
                    scratch.copy(Bitmap.Config.RGB_565, false)?.also { it.setHasAlpha(false) }
                        ?: Bitmap.createBitmap(scratch)
            } finally {
                if (releaseScratch != null) {
                    releaseScratch(scratch)
                } else {
                    scratch.recycle()
                }
            }
            backdrop = image
            logo = null
            bounds = frame
            poster = null
            val radius = if (wide) 64f else 50f
            clipPath = Path().apply { addRoundRect(frame, radius, radius, Path.Direction.CW) }
            // Luminous top-to-bottom specular bevel around the framed poster.
            edge =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 3.2f
                    this.shader =
                        LinearGradient(
                            frame.left,
                            frame.top,
                            frame.left,
                            frame.bottom,
                            if (palette.dark)
                                intArrayOf(0x5affffff, 0x20d8dce4, 0x34ffffff)
                            else
                                intArrayOf(
                                    0xf4ffffff.toInt(),
                                    0xb8dde8f6.toInt(),
                                    0xe8ffffff.toInt(),
                                ),
                            floatArrayOf(0f, .52f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                }
        }

        // Immutable and identical for every scene on a given display; allocate lazily per panel.
        private object Masks {
            val WIDE: Bitmap by lazy { makeShade(1920, 1080) }
            val SMALL: Bitmap by lazy { makeShade(1280, 960) }
        }

        fun size(): Int = bytes(backdrop) + bytes(logo) + 1

        companion object {
            // A single transparent strip keeps the four neighbors and the selected banner together.
            private fun gallery(folder: Entry, wide: Boolean, palette: Palette): Bitmap {
                val w = if (wide) 1920 else 1280
                val h = if (wide) 510 else 430
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val cardClip = Path()
                val dest = RectF()
                val rect = RectF()
                val count = folder.previews.size
                var centerWidth = (if (wide) 696 else 518).toFloat()
                val centerHeight = (if (wide) 408 else 345).toFloat()
                if (count == 0) {
                    centerWidth *= 1.12f
                }
                for (i in count - 1 downTo -1) {
                    val main = i == -1
                    val rank = if (main) 0 else 1 + i / 2
                    val size =
                        (if (wide) (if (rank == 1) 298 else 211) else if (rank == 1) 202 else 126)
                            .toFloat()
                    val gap = (if (wide) 34 else 22).toFloat()
                    val off =
                        if (main) 0f
                        else
                            centerWidth / 2 +
                                gap +
                                size / 2 +
                                if (rank == 2) gap + (if (wide) 298 else 202) else 0f
                    val offset =
                        (if (count == 1) (if (wide) 166 else 112)
                            else if (count == 3) (if (wide) 122 else 74) else 0)
                            .toFloat()
                    val x = w / 2f + offset + if (i % 2 == 0) -off else off
                    val width = if (main) centerWidth else size
                    val height = if (main) centerHeight else size
                    val file = if (main) folder.hero else folder.previews[i]
                    val b =
                        decodeCover(
                            file,
                            Math.ceil(width.toDouble()).toInt(),
                            Math.ceil(height.toDouble()).toInt(),
                            false,
                        )
                    if (b == null) continue
                    rect.set(x - width / 2, (h - height) / 2, x + width / 2, (h + height) / 2)
                    val corner = height * .156f
                    // Gentle fanned storybook arch on the neighboring preview cards.
                    val tilt =
                        if (main) 0f
                        else (if (i % 2 == 0) -1f else 1f) * (if (rank == 1) 2.5f else 4.6f)
                    val dropY =
                        if (main) 0f
                        else if (wide) (if (rank == 1) 9f else 22f)
                        else (if (rank == 1) 7f else 16f)
                    c.save()
                    if (tilt != 0f || dropY != 0f) {
                        c.translate(0f, dropY)
                        c.rotate(tilt, x, h / 2f)
                    }
                    p.color = Color.WHITE
                    p.setShadowLayer(
                        if (main) 22f else 16f,
                        0f,
                        if (main) 14f else 10f,
                        palette.color(0x46445874, 0x88000000.toInt()),
                    )
                    c.drawRoundRect(rect, corner, corner, p)
                    p.clearShadowLayer()
                    val scale = maxOf(width / b.width, height / b.height)
                    val bw = b.width * scale
                    val bh = b.height * scale
                    dest.set(x - bw / 2, h / 2f - bh / 2, x + bw / 2, h / 2f + bh / 2)
                    cardClip.rewind()
                    cardClip.addRoundRect(rect, corner, corner, Path.Direction.CW)
                    p.alpha = if (main) 255 else if (rank == 1) 242 else 192
                    c.save()
                    c.clipPath(cardClip)
                    c.drawBitmap(b, null, dest, p)
                    // Subtle glossy porcelain sheen across the upper-left corner of each card.
                    p.alpha = 255
                    p.shader =
                        LinearGradient(
                            rect.left,
                            rect.top,
                            rect.left + width * .55f,
                            rect.top + height * .55f,
                            if (main) intArrayOf(0x28ffffff, 0x08ffffff, 0x00ffffff)
                            else intArrayOf(0x20ffffff, 0x06ffffff, 0x00ffffff),
                            floatArrayOf(0f, .45f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                    c.drawRect(rect, p)
                    p.shader = null
                    c.restore()
                    if (main) {
                        p.shader =
                            LinearGradient(
                                rect.left,
                                rect.top,
                                rect.left,
                                rect.bottom,
                                if (palette.dark) intArrayOf(0x6cffffff, 0x26d8dce4, 0x3effffff)
                                else
                                    intArrayOf(
                                        0xf8ffffff.toInt(),
                                        0xb8d8e4f4.toInt(),
                                        0xeaffffff.toInt(),
                                    ),
                                floatArrayOf(0f, .52f, 1f),
                                Shader.TileMode.CLAMP,
                            )
                    } else {
                        p.setColor(palette.color(0xd8ffffff.toInt(), 0x48ffffff))
                    }
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = if (main) 3.6f else 3.0f
                    c.drawRoundRect(rect, corner, corner, p)
                    p.shader = null
                    p.style = Paint.Style.FILL
                    if (main) {
                        // Balanced twin Luma starlight accents framing the center banner.
                        fun drawCornerStar(sx: Float, sy: Float, sr: Float, tint: Int) {
                            val waist = sr * .24f
                            cardClip.rewind()
                            cardClip.moveTo(sx, sy - sr)
                            cardClip.quadTo(sx + waist * .55f, sy - waist * .55f, sx + sr, sy)
                            cardClip.quadTo(sx + waist * .55f, sy + waist * .55f, sx, sy + sr)
                            cardClip.quadTo(sx - waist * .55f, sy + waist * .55f, sx - sr, sy)
                            cardClip.quadTo(sx - waist * .55f, sy - waist * .55f, sx, sy - sr)
                            cardClip.close()
                            p.color = tint
                            c.drawPath(cardClip, p)
                            p.color = Color.WHITE
                            c.drawCircle(sx, sy, sr * .22f, p)
                        }
                        drawCornerStar(
                            rect.right - 6f,
                            rect.top + 6f,
                            if (wide) 19f else 15f,
                            palette.color(0xffffcf44.toInt(), 0xffffea88.toInt()),
                        )
                        drawCornerStar(
                            rect.left + 8f,
                            rect.bottom - 8f,
                            if (wide) 13f else 10.5f,
                            palette.color(0xff1cdcb8.toInt(), 0xff78ffe8.toInt()),
                        )
                    }
                    c.restore()
                    b.recycle()
                }
                return out
            }

            private fun dark(logo: Bitmap): Boolean {
                val width = logo.width
                val height = logo.height
                if (width <= 1 || height <= 1) return false
                val row = IntArray(width)
                var count = 0
                var dark = 0
                for (y in 1 until height step 9) {
                    logo.getPixels(row, 0, width, 0, y, width, 1)
                    for (x in 1 until width step 9) {
                        val color = row[x]
                        if (color ushr 24 < 160) continue
                        count++
                        if (
                            ((color shr 16) and 0xff) +
                                ((color shr 8) and 0xff) +
                                (color and 0xff) < 240
                        ) {
                            dark++
                        }
                    }
                }
                return dark > count * .60
            }

            private fun makeShade(w: Int, h: Int): Bitmap {
                val shade = Bitmap.createBitmap(w / 5, h / 5, Bitmap.Config.ARGB_8888)
                val mask = Canvas(shade)
                mask.scale(.2f, .2f)
                val paint = Paint()
                paint.setShader(
                    LinearGradient(
                        0f,
                        0f,
                        w * .8f,
                        0f,
                        intArrayOf(0x4a071020, 0x15071020, 0x00071020),
                        null,
                        Shader.TileMode.CLAMP,
                    )
                )
                mask.drawPaint(paint)
                paint.setShader(
                    LinearGradient(
                        0f,
                        0f,
                        0f,
                        h.toFloat(),
                        intArrayOf(0x28030a17, 0x00030a17, 0x00030a17, 0x10070c1f, 0x24090d1b),
                        floatArrayOf(0f, .19f, .53f, .91f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                )
                mask.drawPaint(paint)
                return shade
            }
        }
    }

    private class PriorityJob(
        private val priority: Int,
        private val order: Long,
        private val task: Runnable,
    ) : Runnable, Comparable<PriorityJob> {
        override fun run() = task.run()

        override fun compareTo(other: PriorityJob): Int {
            val byPriority = priority.compareTo(other.priority)
            return if (byPriority != 0) byPriority else other.order.compareTo(order)
        }
    }

    private val context = context.applicationContext
    private val lowRam = isLowRam(this.context)
    private val main = Handler(Looper.getMainLooper())
    private val tiles =
        ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            LinkedBlockingQueue(),
            workerThreads("Luma-Tiles"),
        )
    private var tileGeneration = 0
    private val scenes =
        ThreadPoolExecutor(
            2,
            2,
            0L,
            TimeUnit.MILLISECONDS,
            PriorityBlockingQueue(),
            workerThreads("Luma-Scenes"),
        )
    private val sequence = AtomicLong(0)
    private val cache: LruCache<Entry, Scene> =
        object : LruCache<Entry, Scene>((if (lowRam) 14 else 18) * 1024 * 1024) {
            override fun sizeOf(e: Entry, scene: Scene): Int = scene.size()

            override fun entryRemoved(
                evicted: Boolean,
                key: Entry,
                oldValue: Scene,
                newValue: Scene?,
            ) {
                if (oldValue !== newValue) {
                    oldValue.release()
                }
            }
        }
    private val icons: LruCache<Entry, Bitmap> = LruCache(if (lowRam) 36 else 48)
    private val scratchPool = ArrayDeque<Bitmap>(2)
    private val trimScratch = Runnable { clearScratchPool() }
    private val pending: MutableSet<Entry> = HashSet()
    private val visibleTiles: MutableSet<Entry> = HashSet()
    private val studio = Studio(this.context)
    private val material = Porcelain(palette)
    @Volatile private var wanted: Entry? = null
    @Volatile private var predicted: Entry? = null
    @Volatile private var neighbor: Entry? = null
    @Volatile private var closed = false
    @Volatile var wallpaperHardwareDrawn = false
    var wallpaper: Bitmap? = null
    var field: Bitmap? = null
    var glass: Bitmap? = null
    var litGlass: Bitmap? = null
    var halo: Bitmap? = null
    var current: Scene? = null
        private set

    private fun acquireScratch(w: Int, h: Int): Bitmap {
        synchronized(scratchPool) {
            while (scratchPool.isNotEmpty()) {
                val bmp = scratchPool.removeLast()
                if (!bmp.isRecycled && bmp.width == w && bmp.height == h) return bmp
                bmp.recycle()
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    }

    private fun releaseScratch(bmp: Bitmap) {
        if (bmp.isRecycled) return
        synchronized(scratchPool) {
            if (!closed && arrangement != null && scratchPool.size < 2) {
                scratchPool.addLast(bmp)
                main.removeCallbacks(trimScratch)
                main.postDelayed(trimScratch, 1500L)
                return
            }
        }
        bmp.recycle()
    }

    private fun clearScratchPool() {
        main.removeCallbacks(trimScratch)
        synchronized(scratchPool) {
            while (scratchPool.isNotEmpty()) {
                scratchPool.removeFirst().recycle()
            }
        }
    }

    private fun setCurrent(scene: Scene?) {
        if (current === scene) return
        val next = scene?.takeIf { it.retain() }
        val previous = current
        current = next
        previous?.release()
    }

    private fun recyclePaper(paper: Bitmap?) {
        if (paper != null && !wallpaperHardwareDrawn) {
            disposePaper(paper)
        }
    }

    // Only allocate backdrops for the current arrangement. Returning from a game
    // recreates them off the UI thread. A late result cannot refill a stopped Home.
    private var backgroundGeneration = 0
    private var arrangement: Pair<PanelLayout, PanelLayout?>? = null

    internal fun prepare(gridLayout: PanelLayout, heroLayout: PanelLayout?) {
        val screens = gridLayout to heroLayout
        if (closed || arrangement == screens) return
        icons.resize(if (lowRam) 44 else 64)
        if (heroLayout == null) {
            releaseScenes()
            panel = null
            recyclePaper(wallpaper)
            wallpaper = null
        }
        arrangement = screens
        val generation = ++backgroundGeneration
        val glassSize = if (gridLayout.wide) 384 else 320
        val needMaterials =
            glass == null || litGlass == null || halo == null || glass?.width != glassSize
        scenes.execute(
            PriorityJob(
                0,
                sequence.incrementAndGet(),
                {
                    if (closed || generation != backgroundGeneration) return@PriorityJob
                    val background = Porcelain(palette)
                    val tile = if (needMaterials) background.glass(false, glassSize) else null
                    val lit = if (needMaterials) background.glass(true, glassSize) else null
                    val pool = if (needMaterials) background.halo() else null
                    val grid = background.backdrop(gridLayout.widthPx, gridLayout.heightPx, false)
                    val art =
                        heroLayout?.let { background.backdrop(it.widthPx, it.heightPx, true) }
                    main.post {
                        if (closed || generation != backgroundGeneration) {
                            art?.recycle()
                            return@post
                        }
                        if (tile != null) glass = tile
                        if (lit != null) litGlass = lit
                        if (pool != null) halo = pool
                        field = grid
                        recyclePaper(wallpaper)
                        wallpaperHardwareDrawn = false
                        wallpaper = art
                        changed()
                    }
                },
            )
        )
    }

    fun closeDrawer() {
        if (arrangement != null) return
        ++tileGeneration
        tiles.queue.clear()
        pending.clear()
        visibleTiles.clear()
        icons.resize(Shelf.TRAY_SIZE + 2)
    }

    fun stopHome(keepCompanion: Boolean = false) {
        ++backgroundGeneration
        arrangement = null
        clearScratchPool()
        recyclePaper(wallpaper)
        wallpaper = null
        litGlass = null
        halo = null
        if (!keepCompanion || !palette.dark) {
            field = null
            glass = null
        }
        releaseScenes()
        closeDrawer()
    }

    fun trimMemory(keepCompanion: Boolean) {
        stopHome(keepCompanion)
        if (!keepCompanion) {
            icons.evictAll()
        }
    }

    private fun changed() {
        if (!closed) {
            repaint()
        }
    }

    fun tile(item: Entry): Bitmap? = icons.get(item)

    fun loadPage(browser: Browser, stride: Int) {
        val targetCache = (browser.capacity() * 2 + 12).coerceIn(32, if (lowRam) 44 else 64)
        if (icons.maxSize() != targetCache) {
            icons.resize(targetCache)
        }
        visibleTiles.clear()
        for (shortcut in browser.tray) {
            visibleTiles.add(shortcut)
            loadTile(shortcut)
        }
        val count = browser.items.size
        val start = browser.start()
        val size = browser.capacity()
        for (i in start until minOf(count, start + size)) {
            val game = browser.items[i]
            visibleTiles.add(game)
            loadTile(game)
        }
        // Spread texture uploads over several moves before crossing a page boundary.
        if (count <= size) return
        val step = if (stride < 0) -1 else 1
        for (i in 1..size) {
            val index = Math.floorMod(browser.cursor + step * i, count)
            val game = browser.items[index]
            if (!visibleTiles.contains(game)) {
                loadTile(game)
            }
        }
    }

    fun previewPage(browser: Browser, page: Int) {
        val start = page * browser.capacity()
        val end = minOf(browser.items.size, start + browser.capacity())
        for (i in start until end) {
            val entry = browser.items[i]
            visibleTiles.add(entry)
            loadTile(entry)
        }
    }

    // Decode the current page first, then both neighbors before a finger can expose them.
    fun loadApps(apps: List<Entry>, pages: AppPages) {
        icons.resize(3 * AppPages.SIZE + Shelf.TRAY_SIZE + 1)
        visibleTiles.clear()
        for (n in 0 until minOf(3, pages.pages)) {
            val start = pages.relative(if (n == 2) -1 else n) * AppPages.SIZE
            val end = minOf(apps.size, start + AppPages.SIZE)
            for (i in start until end) {
                val app = apps[i]
                visibleTiles.add(app)
                loadTile(app)
            }
        }
    }

    fun loadTile(item: Entry) {
        if (closed || icons.get(item) != null || !pending.add(item)) return
        val generation = tileGeneration
        val wideGrid = arrangement?.first?.wide == true
        tiles.execute {
            if (closed || generation != tileGeneration) return@execute
            var cover: Bitmap? =
                if (item.app != null) null
                else if (item.folder()) decodeCover(item.cover, 178, 167, false)
                else decode(item.cover, 244, false)
            if (item.app != null) {
                try {
                    val drawable = context.packageManager.getActivityIcon(item.app)
                    val appBitmap = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
                    drawable.setBounds(0, 0, 224, 224)
                    drawable.draw(Canvas(appBitmap))
                    cover = appBitmap
                } catch (_: Exception) {
                    cover = null
                }
            }
            val icon =
                try {
                    if (item.folder()) material.system(studio, item, cover, if (wideGrid) 304 else 264)
                    else studio.tile(item, cover, palette)
                } finally {
                    cover?.recycle()
                }
            main.post {
                if (closed || generation != tileGeneration) {
                    icon.recycle()
                    return@post
                }
                pending.remove(item)
                icons.put(item, icon)
                if (wanted != null && item === wanted && current == null) {
                    changed()
                } else if (
                    arrangement == null || item === neighbor || visibleTiles.contains(item)
                ) {
                    pageChanged()
                }
            }
        }
    }

    private var panel: PanelLayout? = null

    // All queue bookkeeping belongs to the UI thread. Keep the visible selection and one
    // predicted neighbor. An in-flight neighbor becomes the main request without decoding twice.
    private val loading = hashMapOf<Entry, Runnable>()

    fun preview(entry: Entry): Scene? {
        val active = current
        if (entry === wanted && active != null) {
            active.hardwareDrawn = true
            return active
        }
        if (entry !== neighbor) {
            neighbor = entry
            loadTile(entry)
            preload(entry, 1)
        }
        return cache.get(entry)?.also { it.hardwareDrawn = true }
    }

    fun forget(item: Entry) {
        cache.remove(item)
        if (current?.item === item) {
            setCurrent(null)
        }
        val job = loading.remove(item)
        if (job != null) {
            scenes.remove(job)
        }
    }

    internal fun select(item: Entry?, next: Entry?, layout: PanelLayout) {
        if (panel != layout) {
            releaseScenes()
            panel = layout
        }
        wanted = item
        neighbor = null
        predicted = next
        loading.entries.removeIf { pair ->
            pair.key !== item && pair.key !== next && scenes.remove(pair.value)
        }
        setCurrent(if (item == null) null else cache.get(item))
        preload(item, 0)
        preload(next, 2)
    }

    private fun isStillNeeded(item: Entry): Boolean =
        !closed && (item === wanted || item === predicted || item === neighbor)

    private fun preload(item: Entry?, priority: Int) {
        if (
            closed ||
                item == null ||
                item.hero == null && item.logo == null ||
                loading.containsKey(item) ||
                cache.get(item) != null
        )
            return
        val hideLogo = item.hideLogo
        val layout = panel ?: return
        lateinit var job: Runnable
        job =
            PriorityJob(
                priority,
                sequence.incrementAndGet(),
                {
                    if (!isStillNeeded(item)) {
                        main.post { loading.remove(item, job) }
                        return@PriorityJob
                    }
                    val ready =
                        Scene(item, layout, hideLogo, palette, ::acquireScratch, ::releaseScratch)
                    if (!isStillNeeded(item)) {
                        ready.dispose()
                        main.post { loading.remove(item, job) }
                        return@PriorityJob
                    }
                    main.post {
                        if (!loading.remove(item, job) || !isStillNeeded(item)) {
                            ready.dispose()
                            return@post
                        }
                        cache.put(item, ready)
                        if (item === wanted) {
                            setCurrent(ready)
                            sceneReady()
                        } else if (item === neighbor) {
                            pageChanged()
                        }
                    }
                },
            )
        loading.put(item, job)
        scenes.execute(job)
    }

    private fun releaseScenes() {
        for (job in loading.values) scenes.remove(job)
        loading.clear()
        setCurrent(null)
        cache.evictAll()
        wanted = null
        neighbor = null
        predicted = null
        visibleTiles.clear()
    }

    fun close() {
        closed = true
        ++backgroundGeneration
        scenes.shutdownNow()
        tiles.shutdownNow()
        stopHome(false)
        icons.evictAll()
    }

    companion object {
        private fun bytes(b: Bitmap?): Int = if (b == null) 0 else b.allocationByteCount

        private fun isLowRam(context: Context): Boolean {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return false
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            return info.totalMem <= 4_800_000_000L
        }

        private fun workerThreads(name: String): ThreadFactory = ThreadFactory { runnable ->
            Thread(
                {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE)
                    runnable.run()
                },
                name,
            )
        }

        fun decode(file: File?, max: Int, lowRam: Boolean = false): Bitmap? {
            if (file == null) return null
            try {
                return ImageDecoder.decodeBitmap(
                    ImageDecoder.createSource(file),
                    { decoder, info, _ ->
                        val w = info.size.width
                        val h = info.size.height
                        if (maxOf(w, h) > max) {
                            val scale = max.toFloat() / maxOf(w, h)
                            decoder.setTargetSize(
                                maxOf(1, Math.round(w * scale)),
                                maxOf(1, Math.round(h * scale)),
                            )
                        }
                        if (lowRam) {
                            decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM)
                        }
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
                    },
                )
            } catch (_: IOException) {
                return null
            } catch (_: RuntimeException) {
                return null
            }
        }

        /** Decode at the minimum size needed to center-crop into targetW x targetH without upscaling. */
        fun decodeCover(file: File?, targetW: Int, targetH: Int, lowRam: Boolean = false): Bitmap? {
            if (file == null) return null
            try {
                return ImageDecoder.decodeBitmap(
                    ImageDecoder.createSource(file),
                    { decoder, info, _ ->
                        val w = info.size.width
                        val h = info.size.height
                        if (w > 0 && h > 0) {
                            val scale = maxOf(targetW.toFloat() / w, targetH.toFloat() / h)
                            if (scale < 1f) {
                                decoder.setTargetSize(
                                    maxOf(1, Math.round(w * scale)),
                                    maxOf(1, Math.round(h * scale)),
                                )
                            }
                        }
                        if (lowRam) {
                            decoder.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM)
                        }
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
                    },
                )
            } catch (_: IOException) {
                return null
            } catch (_: RuntimeException) {
                return null
            }
        }
    }
}
