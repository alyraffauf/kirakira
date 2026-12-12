package town.aly.luma

import android.content.Context
import android.graphics.*
import android.os.*
import android.util.LruCache
import java.io.*
import java.util.*
import java.util.concurrent.*

class Artwork(
    context: Context,
    private val palette: Palette,
    private val repaint: () -> Unit,
    private val pageChanged: () -> Unit,
    private val sceneReady: () -> Unit,
) {
    class Scene {
        val item: Entry
        val backdrop: Bitmap?
        val logo: Bitmap?
        private val poster: Paint?
        private val bounds: RectF?

        fun drawPoster(c: Canvas, draw: Studio, colors: Palette, wide: Boolean) {
            val bounds = bounds ?: return
            val poster = poster ?: return
            val radius = if (wide) 59f else 46f
            c.drawRoundRect(bounds, radius, radius, poster)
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

        internal constructor(item: Entry, panel: PanelLayout, hideLogo: Boolean, palette: Palette) {
            val wide = panel.wide
            this.item = item
            if (item.folder()) {
                bounds = null
                poster = null
                logo = null
                backdrop = gallery(item, wide, palette)
                return
            }
            val source = decode(item.hero, maxOf(panel.widthPx, panel.heightPx))
            val mark = if (hideLogo) null else decode(item.logo, 900)
            if (source == null) {
                bounds = null
                poster = null
                logo = mark
                backdrop = null
                return
            }
            // Prepare a native-size texture off the render thread, including the legibility mask.
            val w = panel.widthPx
            val h = panel.heightPx
            val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(image)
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
                    val offset: IntArray = IntArray(2)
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
            image.setHasAlpha(false)
            backdrop = image
            logo = null
            // Reuse one rounded bitmap fill on both canvases. Building a new path clip on
            // each drag frame forces the Duo's GPU to rasterize a full-size mask repeatedly.
            val margin = (if (wide) 32 else 26).toFloat()
            bounds =
                RectF(margin, if (wide) 128f else 114f, panel.width - margin, panel.height - margin)
            val shader = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val crop = Matrix()
            val zoom = maxOf(bounds.width() / w, bounds.height() / h)
            crop.setScale(zoom, zoom)
            crop.postTranslate(bounds.centerX() - w * zoom / 2, bounds.centerY() - h * zoom / 2)
            shader.setLocalMatrix(crop)
            poster = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            poster.shader = shader
        }

        // Immutable and identical for every scene on a given display.
        private class Masks {
            companion object {
                val WIDE: Bitmap = makeShade(1920, 1080)
                val SMALL: Bitmap = makeShade(1280, 960)
            }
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
                    val b = decode(file, width.toInt() * 2)
                    if (b == null) continue
                    val rect =
                        RectF(x - width / 2, (h - height) / 2, x + width / 2, (h + height) / 2)
                    val corner = height * .138f
                    p.color = Color.WHITE
                    p.setShadowLayer(17f, 0f, 12f, palette.color(0x40445874, 0x78000000))
                    c.drawRoundRect(rect, corner, corner, p)
                    p.clearShadowLayer()
                    val scale = maxOf(width / b.width, height / b.height)
                    val matrix = Matrix()
                    matrix.setScale(scale, scale)
                    matrix.postTranslate(x - b.width * scale / 2, h / 2f - b.height * scale / 2)
                    val shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    shader.setLocalMatrix(matrix)
                    p.shader = shader
                    p.alpha = if (main) 255 else if (rank == 1) 238 else 179
                    c.drawRoundRect(rect, corner, corner, p)
                    p.shader = null
                    p.setColor(palette.color(0xbfffffff.toInt(), 0x40ffffff))
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 3f
                    c.drawRoundRect(rect, corner, corner, p)
                    p.style = Paint.Style.FILL
                    b.recycle()
                }
                return out
            }

            private fun dark(logo: Bitmap): Boolean {
                var count = 0
                var dark = 0
                for (x in 1 until logo.width step 9) {
                    for (y in 1 until logo.height step 9) {
                        val color = logo.getPixel(x, y)
                        if (Color.alpha(color) < 160) continue
                        count++
                        if (Color.red(color) + Color.green(color) + Color.blue(color) < 240) {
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

    private val main = Handler(Looper.getMainLooper())
    private val tiles = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
    private var tileGeneration = 0
    private val scenes = ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
    private val cache: LruCache<Entry, Scene> =
        object : LruCache<Entry, Scene>(36 * 1024 * 1024) {
            override fun sizeOf(e: Entry, scene: Scene): Int = scene.size()
        }
    private val icons: LruCache<Entry, Bitmap> = LruCache(HOME_ICONS)
    private val pending: MutableSet<Entry> = HashSet()
    private val visibleTiles: MutableSet<Entry> = HashSet()
    private val context = context.applicationContext
    private val studio = Studio(context)
    private val material = Porcelain(palette)
    private var wanted: Entry? = null
    private var closed = false
    var wallpaper: Bitmap? = null
    var field: Bitmap? = null
    var glass: Bitmap? = null
    var litGlass: Bitmap? = null
    var halo: Bitmap? = null
    var current: Scene? = null
        private set

    // Only allocate backdrops for the current arrangement. Returning from a game
    // recreates them off the UI thread. A late result cannot refill a stopped Home.
    private var backgroundGeneration = 0
    private var arrangement: Pair<PanelLayout, PanelLayout?>? = null

    internal fun prepare(gridLayout: PanelLayout, heroLayout: PanelLayout?) {
        val screens = gridLayout to heroLayout
        if (closed || arrangement == screens) return
        icons.resize(HOME_ICONS)
        if (heroLayout == null) {
            releaseScenes()
            panel = null
            wallpaper = null
        }
        arrangement = screens
        val generation = ++backgroundGeneration
        val needMaterials = glass == null
        scenes.execute {
            val background = Porcelain(palette)
            val tile = if (needMaterials) background.glass(false) else null
            val lit = if (needMaterials) background.glass(true) else null
            val pool = if (needMaterials) background.halo() else null
            val grid = background.backdrop(gridLayout.widthPx, gridLayout.heightPx, false)
            val art = heroLayout?.let { background.backdrop(it.widthPx, it.heightPx, true) }
            main.post {
                if (closed || generation != backgroundGeneration) return@post
                if (needMaterials) {
                    glass = tile
                    litGlass = lit
                    halo = pool
                }
                field = grid
                wallpaper = art
                changed()
            }
        }
    }

    fun closeDrawer() {
        if (arrangement != null) return
        ++tileGeneration
        tiles.queue.clear()
        pending.clear()
        visibleTiles.clear()
        icons.resize(Shelf.TRAY_SIZE + 2)
    }

    fun stopHome() {
        ++backgroundGeneration
        arrangement = null
        field = null
        wallpaper = null
        releaseScenes()
        closeDrawer()
    }

    private fun changed() {
        if (!closed) {
            repaint()
        }
    }

    fun tile(item: Entry): Bitmap? = icons.get(item)

    fun loadPage(browser: Browser, stride: Int) {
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
        tiles.execute {
            var cover: Bitmap? = decode(item.cover, if (item.folder()) 680 else 350)
            if (item.app != null) {
                try {
                    val drawable = context.packageManager.getActivityIcon(item.app)
                    cover = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
                    drawable.setBounds(0, 0, 224, 224)
                    drawable.draw(Canvas(cover))
                } catch (_: Exception) {
                    cover = null
                }
            }
            val icon =
                if (item.folder()) material.system(studio, item, cover)
                else studio.tile(item, cover, palette)
            main.post {
                if (closed || generation != tileGeneration) return@post
                pending.remove(item)
                icons.put(item, icon)
                if (!closed) {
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
    }

    private var panel: PanelLayout? = null

    // All queue bookkeeping belongs to the UI thread. Keep the visible selection and one
    // predicted neighbor. An in-flight neighbor becomes the main request without decoding twice.
    private val loading = hashMapOf<Entry, Runnable>()
    private var predicted: Entry? = null
    private var neighbor: Entry? = null

    fun preview(entry: Entry): Scene? {
        if (entry === wanted && current != null) return current
        if (entry !== neighbor) {
            neighbor = entry
            loadTile(entry)
            preload(entry)
        }
        return cache.get(entry)
    }

    fun forget(item: Entry) {
        cache.remove(item)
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
        current = if (item == null) null else cache.get(item)
        preload(item)
        preload(next)
    }

    private fun preload(item: Entry?) {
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
        val job =
            object : Runnable {
                override fun run() {
                    val ready = Scene(item, layout, hideLogo, palette)
                    main.post {
                        if (
                            !loading.remove(item, this) ||
                                closed ||
                                item !== wanted && item !== predicted && item !== neighbor
                        )
                            return@post
                        cache.put(item, ready)
                        if (item === wanted) {
                            current = ready
                            sceneReady()
                        } else if (item === neighbor) {
                            pageChanged()
                        }
                    }
                }
            }
        loading.put(item, job)
        scenes.execute(job)
    }

    private fun releaseScenes() {
        for (job in loading.values) scenes.remove(job)
        loading.clear()
        cache.evictAll()
        current = null
        wanted = null
        neighbor = null
        predicted = null
        visibleTiles.clear()
    }

    fun close() {
        closed = true
        scenes.shutdownNow()
        tiles.shutdownNow()
        releaseScenes()
    }

    companion object {
        private const val HOME_ICONS = 84

        private fun bytes(b: Bitmap?): Int = if (b == null) 0 else b.allocationByteCount

        fun decode(file: File?, max: Int): Bitmap? {
            if (file == null) return null
            try {
                return ImageDecoder.decodeBitmap(
                    ImageDecoder.createSource(file),
                    { decoder, info, source ->
                        val w = info.size.getWidth()
                        val h = info.size.getHeight()
                        if (maxOf(w, h) > max) {
                            val scale = max.toFloat() / maxOf(w, h)
                            decoder.setTargetSize(
                                maxOf(1, Math.round(w * scale)),
                                maxOf(1, Math.round(h * scale)),
                            )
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
