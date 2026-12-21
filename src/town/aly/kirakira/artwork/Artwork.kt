package town.aly.kirakira

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.os.*
import android.util.LruCache
import java.io.*
import java.util.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger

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
        val wash: Bitmap?
        val logo: Bitmap?
        private var poster: Paint?
        private val edge: Paint?
        private val bounds: RectF?
        private val clipPath: Path?
        private val disposeBackdrop: ((Bitmap) -> Unit)?
        private val refs = AtomicInteger(1)
        @Volatile var hardwareDrawn = false

        val usesTile: Boolean get() = backdrop == null && logo == null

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
                backdrop?.let { bmp ->
                    val dispose = disposeBackdrop
                    if (dispose != null) dispose(bmp) else bmp.recycle()
                }
                wash?.recycle()
                logo?.recycle()
            }
        }

        private fun hardwarePoster(image: Bitmap, frame: RectF): Paint {
            poster?.let { return it }
            val shader = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val shift = Matrix()
            val sx = frame.width() / image.width.coerceAtLeast(1)
            val sy = frame.height() / image.height.coerceAtLeast(1)
            if (sx != 1f || sy != 1f) {
                shift.setScale(sx, sy)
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
            heroFile: File? = item.hero,
            lowRam: Boolean = false,
        ) {
            val wide = panel.wide
            this.item = item
            if (item.folder()) {
                bounds = null
                poster = null
                edge = null
                clipPath = null
                disposeBackdrop = null
                logo = null
                val mainMax = if (wide) 560 else 450
                val mainBmp = decodeGallerySlot(item.hero, item.originalHero, mainMax)
                val washPrimary = item.ambient ?: item.hero
                wash =
                    if (mainBmp != null && washPrimary == item.hero) {
                        ambientWashFromBitmap(mainBmp, palette)
                    } else {
                        ambientWash(washPrimary, palette)
                            ?: ambientWash(item.originalAmbient ?: item.originalHero, palette)
                    }
                backdrop = gallery(item, wide, palette, mainBmp)
                return
            }
            wash = null
            val margin = (if (wide) 32 else 26).toFloat()
            // Leave the outer half of the poster rim inside the clipped artwork surface.
            val frame =
                RectF(margin, panel.statusHeight + 2, panel.width - margin, panel.height - margin)
            val effectiveScale = cappedPosterScale(frame.width(), frame.height(), panel.scale)
            val posterW = maxOf(1, Math.round(frame.width() * effectiveScale))
            val posterH = maxOf(1, Math.round(frame.height() * effectiveScale))
            val source =
                decodeEntryHero(item, posterW, posterH, false)
                    ?: heroFile
                        ?.takeIf { it != item.hero && it != item.originalHero }
                        ?.let { ImageFiles.decodeCover(it, posterW, posterH, false) }
            val mark = if (hideLogo) null else ImageFiles.decode(item.logo, if (wide) 760 else 645, false)
            if (source == null) {
                bounds = null
                poster = null
                edge = null
                clipPath = null
                disposeBackdrop = null
                logo = if (mark != null && palette.dark && dark(mark)) prepareStandaloneLogo(mark) else mark
                backdrop = null
                return
            }
            // Composite in full 8-bit color. On standard RAM, hand the mutable scratch buffer
            // directly to Scene.backdrop (zero copy). On low RAM, dither into RGB_565.
            val w = panel.width
            val h = panel.height
            val zoom = maxOf(frame.width() / w, frame.height() / h)
            val tx = frame.centerX() - w * zoom / 2
            val ty = frame.centerY() - h * zoom / 2
            val scratch =
                acquireScratch?.invoke(posterW, posterH)
                    ?: Bitmap.createBitmap(posterW, posterH, Bitmap.Config.ARGB_8888)
            var handOffScratch = false
            val image: Bitmap
            try {
                if (source.hasAlpha()) scratch.eraseColor(palette.canvas)
                val c = Canvas(scratch)
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val srcScale = maxOf(posterW.toFloat() / source.width, posterH.toFloat() / source.height)
                val srcDx = (posterW - source.width * srcScale) * .5f
                val srcDy = (posterH - source.height * srcScale) * .5f
                c.drawBitmap(source, null, RectF(srcDx, srcDy, posterW - srcDx, posterH - srcDy), p)
                source.recycle()
                c.save()
                c.scale(effectiveScale, effectiveScale)
                c.translate(tx - frame.left, ty - frame.top)
                c.scale(zoom, zoom)
                c.drawBitmap(if (wide) Masks.WIDE else Masks.SMALL, null, RectF(0f, 0f, w, h), p)
                if (mark != null) {
                    val left = panel.inset + if (wide) 98f else 65f
                    val max = (if (wide) 760 else 645).toFloat()
                    val markScale = minOf(max / mark.width, 420f / mark.height)
                    val x = left + (max - mark.width * markScale) * .5f
                    val y = panel.height * .26f + (420 - mark.height * markScale) * .5f
                    val area = RectF(x, y, x + mark.width * markScale, y + mark.height * markScale)
                    if (dark(mark)) {
                        // Pale halo behind dark lettering, computed once instead of a live blur.
                        val blur = Paint()
                        blur.setMaskFilter(BlurMaskFilter(9f, BlurMaskFilter.Blur.NORMAL))
                        val offset = IntArray(2)
                        val alpha = mark.extractAlpha(blur, offset)
                        p.color = 0xdcffffff.toInt()
                        val shadow =
                            RectF(
                                x + offset[0] * markScale,
                                y + offset[1] * markScale,
                                x + (alpha.width + offset[0]) * markScale,
                                y + (alpha.height + offset[1]) * markScale,
                            )
                        c.drawBitmap(alpha, null, shadow, p)
                        c.drawBitmap(alpha, null, shadow, p)
                        alpha.recycle()
                        p.color = Color.WHITE
                    }
                    c.drawBitmap(mark, null, area, p)
                    mark.recycle()
                }
                c.restore()
                scratch.setHasAlpha(false)
                if (lowRam) {
                    val rgb565 = Bitmap.createBitmap(posterW, posterH, Bitmap.Config.RGB_565)
                    Canvas(rgb565).drawBitmap(scratch, 0f, 0f, Paint(Paint.DITHER_FLAG))
                    rgb565.setHasAlpha(false)
                    image = rgb565
                } else {
                    handOffScratch = true
                    image = scratch
                }
            } finally {
                if (!handOffScratch) {
                    if (releaseScratch != null) {
                        releaseScratch(scratch)
                    } else {
                        scratch.recycle()
                    }
                }
            }
            backdrop = image
            disposeBackdrop = if (handOffScratch) releaseScratch else null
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

        fun size(): Int = bytes(backdrop) + bytes(wash) + bytes(logo) + 1

        companion object {
            internal const val MAX_POSTER_WIDTH = 1856
            internal const val MAX_POSTER_HEIGHT = 918
            private const val GALLERY_SHADOW_SCALE = 0.25f
            private const val GALLERY_SHADOW_MARGIN = 56f

            internal fun cappedPosterScale(frameW: Float, frameH: Float, panelScale: Float): Float {
                val safeW = frameW.coerceAtLeast(1f)
                val safeH = frameH.coerceAtLeast(1f)
                return minOf(panelScale, MAX_POSTER_WIDTH / safeW, MAX_POSTER_HEIGHT / safeH)
            }

            internal fun cappedPosterSize(frameW: Float, frameH: Float, panelScale: Float): Pair<Int, Int> {
                val scale = cappedPosterScale(frameW, frameH, panelScale)
                return maxOf(1, Math.round(frameW * scale)) to maxOf(1, Math.round(frameH * scale))
            }

            private fun decodeGallerySlot(primary: File?, fallback: File?, maxDecode: Int): Bitmap? =
                ImageFiles.decode(primary, maxDecode, false)
                    ?: fallback
                        ?.takeIf { it != primary }
                        ?.let { ImageFiles.decode(it, maxDecode, false) }

            // Fast pre-blurred soft backdrop for SessionPreview (replaces full-screen GPU RenderEffect).
            internal fun blurBackdrop(source: Bitmap): Bitmap {
                val maxSide = 200
                val scale = minOf(1f, maxSide.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1))
                val w = maxOf(1, Math.round(source.width * scale))
                val h = maxOf(1, Math.round(source.height * scale))
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val softSource =
                    if (source.config == Bitmap.Config.HARDWARE) {
                        source.copy(Bitmap.Config.ARGB_8888, false)
                    } else {
                        null
                    }
                try {
                    val drawSource = softSource ?: source
                    c.drawBitmap(drawSource, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), p)
                } finally {
                    softSource?.recycle()
                }
                val pixels = IntArray(w * h)
                val tmp = IntArray(w * h)
                out.getPixels(pixels, 0, w, 0, 0, w, h)
                val hasAlpha = source.hasAlpha()
                if (hasAlpha) {
                    boxBlurArgb(pixels, tmp, w, h, 6)
                    boxBlurArgb(pixels, tmp, w, h, 6)
                } else {
                    boxBlur(pixels, tmp, w, h, 6)
                    boxBlur(pixels, tmp, w, h, 6)
                }
                out.setPixels(pixels, 0, w, 0, 0, w, h)
                out.setHasAlpha(hasAlpha)
                out.prepareToDraw()
                return out
            }

            // Fast 32 KB pre-blurred ambient wash that feathers cleanly to transparent at the
            // top overlay boundary so the status bar surface never needs a redraw.
            private fun ambientWash(file: File?, palette: Palette): Bitmap? {
                val src = ImageFiles.decodeCover(file, 120, 68, false) ?: return null
                return try {
                    ambientWashFromBitmap(src, palette)
                } finally {
                    src.recycle()
                }
            }

            private fun ambientWashFromBitmap(src: Bitmap, palette: Palette): Bitmap {
                val w = 120
                val h = 68
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val scale = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
                val bw = src.width * scale
                val bh = src.height * scale
                c.drawBitmap(
                    src,
                    null,
                    RectF((w - bw) / 2f, (h - bh) / 2f, (w + bw) / 2f, (h + bh) / 2f),
                    p,
                )
                val pixels = IntArray(w * h)
                val tmp = IntArray(w * h)
                out.getPixels(pixels, 0, w, 0, 0, w, h)
                boxBlur(pixels, tmp, w, h, 6)
                boxBlur(pixels, tmp, w, h, 6)
                val peak = if (palette.dark) 0.44f else 0.28f
                val cx = (w - 1) * 0.5f
                val cy = (h - 1) * 0.46f
                for (y in 0 until h) {
                    val ny = y.toFloat() / (h - 1)
                    // Smoothstep from 0 at the status-bar split (~12%) up to full wash by ~24%.
                    val topFade = smoothstep(0.11f, 0.25f, ny)
                    val botFade = 1f - smoothstep(0.76f, 0.99f, ny)
                    val dy = (y - cy) / (h * 0.58f)
                    val rowOff = y * w
                    for (x in 0 until w) {
                        val dx = (x - cx) / (w * 0.62f)
                        val radial = 1f - smoothstep(0.28f, 1.18f, kotlin.math.sqrt(dx * dx + dy * dy))
                        val alpha = (255f * peak * topFade * botFade * (0.28f + 0.72f * radial))
                            .toInt()
                            .coerceIn(0, 255)
                        val px = pixels[rowOff + x]
                        pixels[rowOff + x] = (alpha shl 24) or (px and 0x00ffffff)
                    }
                }
                out.setPixels(pixels, 0, w, 0, 0, w, h)
                return out
            }

            private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
                val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
                return t * t * (3f - 2f * t)
            }

            private fun boxBlur(pixels: IntArray, tmp: IntArray, w: Int, h: Int, r: Int) {
                val span = r * 2 + 1
                // Horizontal pass.
                for (y in 0 until h) {
                    val row = y * w
                    var sr = 0
                    var sg = 0
                    var sb = 0
                    for (k in -r..r) {
                        val c = pixels[row + k.coerceIn(0, w - 1)]
                        sr += (c ushr 16) and 0xff
                        sg += (c ushr 8) and 0xff
                        sb += c and 0xff
                    }
                    for (x in 0 until w) {
                        tmp[row + x] =
                            (0xff shl 24) or ((sr / span) shl 16) or ((sg / span) shl 8) or (sb / span)
                        val outC = pixels[row + (x - r).coerceIn(0, w - 1)]
                        val inC = pixels[row + (x + r + 1).coerceIn(0, w - 1)]
                        sr += ((inC ushr 16) and 0xff) - ((outC ushr 16) and 0xff)
                        sg += ((inC ushr 8) and 0xff) - ((outC ushr 8) and 0xff)
                        sb += (inC and 0xff) - (outC and 0xff)
                    }
                }
                // Vertical pass.
                for (x in 0 until w) {
                    var sr = 0
                    var sg = 0
                    var sb = 0
                    for (k in -r..r) {
                        val c = tmp[k.coerceIn(0, h - 1) * w + x]
                        sr += (c ushr 16) and 0xff
                        sg += (c ushr 8) and 0xff
                        sb += c and 0xff
                    }
                    for (y in 0 until h) {
                        pixels[y * w + x] =
                            (0xff shl 24) or ((sr / span) shl 16) or ((sg / span) shl 8) or (sb / span)
                        val outC = tmp[(y - r).coerceIn(0, h - 1) * w + x]
                        val inC = tmp[(y + r + 1).coerceIn(0, h - 1) * w + x]
                        sr += ((inC ushr 16) and 0xff) - ((outC ushr 16) and 0xff)
                        sg += ((inC ushr 8) and 0xff) - ((outC ushr 8) and 0xff)
                        sb += (inC and 0xff) - (outC and 0xff)
                    }
                }
            }

            private fun boxBlurArgb(pixels: IntArray, tmp: IntArray, w: Int, h: Int, r: Int) {
                val span = r * 2 + 1
                // Horizontal pass with alpha-weighted RGB so transparent edges do not darken.
                for (y in 0 until h) {
                    val row = y * w
                    var sa = 0
                    var sr = 0
                    var sg = 0
                    var sb = 0
                    for (k in -r..r) {
                        val c = pixels[row + k.coerceIn(0, w - 1)]
                        val a = (c ushr 24) and 0xff
                        sa += a
                        sr += ((c ushr 16) and 0xff) * a
                        sg += ((c ushr 8) and 0xff) * a
                        sb += (c and 0xff) * a
                    }
                    for (x in 0 until w) {
                        val avgA = sa / span
                        tmp[row + x] =
                            if (sa == 0) 0
                            else (avgA shl 24) or ((sr / sa) shl 16) or ((sg / sa) shl 8) or (sb / sa)
                        val outC = pixels[row + (x - r).coerceIn(0, w - 1)]
                        val outA = (outC ushr 24) and 0xff
                        val inC = pixels[row + (x + r + 1).coerceIn(0, w - 1)]
                        val inA = (inC ushr 24) and 0xff
                        sa += inA - outA
                        sr += ((inC ushr 16) and 0xff) * inA - ((outC ushr 16) and 0xff) * outA
                        sg += ((inC ushr 8) and 0xff) * inA - ((outC ushr 8) and 0xff) * outA
                        sb += (inC and 0xff) * inA - (outC and 0xff) * outA
                    }
                }
                // Vertical pass.
                for (x in 0 until w) {
                    var sa = 0
                    var sr = 0
                    var sg = 0
                    var sb = 0
                    for (k in -r..r) {
                        val c = tmp[k.coerceIn(0, h - 1) * w + x]
                        val a = (c ushr 24) and 0xff
                        sa += a
                        sr += ((c ushr 16) and 0xff) * a
                        sg += ((c ushr 8) and 0xff) * a
                        sb += (c and 0xff) * a
                    }
                    for (y in 0 until h) {
                        val avgA = sa / span
                        pixels[y * w + x] =
                            if (sa == 0) 0
                            else (avgA shl 24) or ((sr / sa) shl 16) or ((sg / sa) shl 8) or (sb / sa)
                        val outC = tmp[(y - r).coerceIn(0, h - 1) * w + x]
                        val outA = (outC ushr 24) and 0xff
                        val inC = tmp[(y + r + 1).coerceIn(0, h - 1) * w + x]
                        val inA = (inC ushr 24) and 0xff
                        sa += inA - outA
                        sr += ((inC ushr 16) and 0xff) * inA - ((outC ushr 16) and 0xff) * outA
                        sg += ((inC ushr 8) and 0xff) * inA - ((outC ushr 8) and 0xff) * outA
                        sb += (inC and 0xff) * inA - (outC and 0xff) * outA
                    }
                }
            }

            internal const val MIN_GALLERY_ASPECT = 0.68f
            internal const val MAX_GALLERY_ASPECT = 1.44f

            internal fun galleryCardSize(
                bitmapW: Int,
                bitmapH: Int,
                baseSize: Float,
                maxH: Float,
            ): Pair<Float, Float> {
                val rawAspect =
                    if (bitmapW > 0 && bitmapH > 0) bitmapW.toFloat() / bitmapH.toFloat() else 1f
                val aspect = rawAspect.coerceIn(MIN_GALLERY_ASPECT, MAX_GALLERY_ASPECT)
                val opticalScale = Math.pow(aspect.toDouble(), 0.28).toFloat()
                val cardH = minOf(maxH, baseSize / opticalScale)
                val cardW = cardH * aspect
                return cardW to cardH
            }

            internal fun galleryCardCenters(
                galleryW: Int,
                mainW: Float,
                flankWidths: FloatArray,
                wide: Boolean,
            ): FloatArray {
                val centerX = galleryW * 0.5f
                val result = FloatArray(flankWidths.size + 1)
                result[0] = centerX
                val overlap1 = if (wide) 0.28f else 0.34f
                val overlap2 = if (wide) 0.31f else 0.38f
                val safeMargin = if (wide) 48f else 30f
                if (flankWidths.isNotEmpty()) {
                    val w0 = flankWidths[0]
                    val off0 = mainW * 0.5f + w0 * (0.5f - overlap1)
                    result[1] = maxOf(safeMargin + w0 * 0.5f, centerX - off0)
                    if (flankWidths.size > 2) {
                        val w2 = flankWidths[2]
                        val prevLeft = result[1] - w0 * 0.5f
                        val x2 = prevLeft - w2 * (0.5f - overlap2)
                        result[3] = maxOf(safeMargin + w2 * 0.5f, x2)
                    }
                }
                if (flankWidths.size > 1) {
                    val w1 = flankWidths[1]
                    val off1 = mainW * 0.5f + w1 * (0.5f - overlap1)
                    result[2] = minOf(galleryW - safeMargin - w1 * 0.5f, centerX + off1)
                    if (flankWidths.size > 3) {
                        val w3 = flankWidths[3]
                        val prevRight = result[2] + w1 * 0.5f
                        val x3 = prevRight + w3 * (0.5f - overlap2)
                        result[4] = minOf(galleryW - safeMargin - w3 * 0.5f, x3)
                    }
                }
                return result
            }

            private fun prepareStandaloneLogo(mark: Bitmap): Bitmap {
                val pad = 22
                val out =
                    Bitmap.createBitmap(
                        mark.width + pad * 2,
                        mark.height + pad * 2,
                        Bitmap.Config.ARGB_8888,
                    )
                val c = Canvas(out)
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val blur = Paint().apply {
                    maskFilter = BlurMaskFilter(9f, BlurMaskFilter.Blur.NORMAL)
                }
                val offset = IntArray(2)
                val alpha = mark.extractAlpha(blur, offset)
                p.color = 0xdcffffff.toInt()
                val hx = (pad + offset[0]).toFloat()
                val hy = (pad + offset[1]).toFloat()
                c.drawBitmap(alpha, hx, hy, p)
                c.drawBitmap(alpha, hx, hy, p)
                alpha.recycle()
                p.color = Color.WHITE
                c.drawBitmap(mark, pad.toFloat(), pad.toFloat(), p)
                mark.recycle()
                out.prepareToDraw()
                return out
            }

            // A single transparent strip fans up to 5 box covers in their physical aspect ratios
            // while keeping the lead cover locked to the horizontal center axis.
            private fun gallery(
                folder: Entry,
                wide: Boolean,
                palette: Palette,
                initialMain: Bitmap?,
            ): Bitmap? {
                val w = if (wide) 1920 else 1280
                val h = if (wide) 510 else 430
                val count = minOf(4, folder.previews.size)
                val rank1Decode = if (wide) 420 else 340
                val rank2Decode = if (wide) 320 else 260

                var mainBmp = initialMain
                val flankBmps = Array<Bitmap?>(count) { idx ->
                    val maxDecode = if (idx < 2) rank1Decode else rank2Decode
                    decodeGallerySlot(folder.previewAt(idx), folder.fallbackAt(idx), maxDecode)
                }
                if (mainBmp == null && flankBmps.all { it == null }) return null

                val centerBase =
                    (if (count == 0) (if (wide) 428 else 354) else if (wide) 412 else 338).toFloat()
                val r1Base = (if (wide) 318 else 258).toFloat()
                val r2Base = (if (wide) 236 else 184).toFloat()
                val maxMainH = (if (wide) 434 else 362).toFloat()
                val maxR1H = (if (wide) 340 else 280).toFloat()
                val maxR2H = (if (wide) 254 else 204).toFloat()

                val (mainW, mainH) =
                    if (mainBmp != null) {
                        galleryCardSize(mainBmp.width, mainBmp.height, centerBase, maxMainH)
                    } else {
                        centerBase to centerBase
                    }
                val flankW = FloatArray(count)
                val flankH = FloatArray(count)
                for (idx in 0 until count) {
                    val bmp = flankBmps[idx]
                    val rank = 1 + idx / 2
                    val base = if (rank == 1) r1Base else r2Base
                    val capH = if (rank == 1) maxR1H else maxR2H
                    if (bmp != null) {
                        val (cw, ch) = galleryCardSize(bmp.width, bmp.height, base, capH)
                        flankW[idx] = cw
                        flankH[idx] = ch
                    } else {
                        flankW[idx] = base
                        flankH[idx] = base
                    }
                }
                val centers = galleryCardCenters(w, mainW, flankW, wide)

                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val cardClip = Path()
                val dest = RectF()
                val rect = RectF()
                val shadowRect = RectF()
                var maxCardW = mainW
                var maxCardH = mainH
                for (idx in 0 until count) {
                    maxCardW = maxOf(maxCardW, flankW[idx])
                    maxCardH = maxOf(maxCardH, flankH[idx])
                }
                // Render card shadows at 0.25x and upscale with bilinear filtering (16x fewer blur
                // pixels than blurring directly on the full 1920x510 canvas).
                val shadowBmpW =
                    maxOf(1, kotlin.math.ceil(((maxCardW + GALLERY_SHADOW_MARGIN * 2f) * GALLERY_SHADOW_SCALE).toDouble()).toInt())
                val shadowBmpH =
                    maxOf(1, kotlin.math.ceil(((maxCardH + GALLERY_SHADOW_MARGIN * 2f) * GALLERY_SHADOW_SCALE).toDouble()).toInt())
                val shadowBmp = Bitmap.createBitmap(shadowBmpW, shadowBmpH, Bitmap.Config.ARGB_8888)
                val shadowCanvas = Canvas(shadowBmp)
                val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
                val shadowSrc = Rect()
                try {
                    for (i in count - 1 downTo -1) {
                        val main = i == -1
                        val b = if (main) mainBmp else flankBmps[i]
                        if (b == null) continue
                        val rank = if (main) 0 else 1 + i / 2
                        val width = if (main) mainW else flankW[i]
                        val height = if (main) mainH else flankH[i]
                        val x = if (main) centers[0] else centers[i + 1]
                        rect.set(x - width / 2, (h - height) / 2, x + width / 2, (h + height) / 2)
                        val corner = minOf(width, height) * .125f
                        // Gentle fanned storybook arch on the neighboring box-cover cards.
                        val tilt =
                            if (main) 0f
                            else (if (i % 2 == 0) -1f else 1f) * (if (rank == 1) 2.8f else 5.0f)
                        val dropY =
                            if (main) 0f
                            else if (wide) (if (rank == 1) 11f else 24f)
                            else (if (rank == 1) 8f else 17f)
                        c.save()
                        if (tilt != 0f || dropY != 0f) {
                            c.translate(0f, dropY)
                            c.rotate(tilt, x, h / 2f)
                        }
                        val localW =
                            maxOf(
                                1,
                                kotlin.math.ceil(((width + GALLERY_SHADOW_MARGIN * 2f) * GALLERY_SHADOW_SCALE).toDouble()).toInt(),
                            ).coerceAtMost(shadowBmpW)
                        val localH =
                            maxOf(
                                1,
                                kotlin.math.ceil(((height + GALLERY_SHADOW_MARGIN * 2f) * GALLERY_SHADOW_SCALE).toDouble()).toInt(),
                            ).coerceAtMost(shadowBmpH)
                        shadowBmp.eraseColor(Color.TRANSPARENT)
                        shadowCanvas.save()
                        shadowCanvas.scale(GALLERY_SHADOW_SCALE, GALLERY_SHADOW_SCALE)
                        shadowRect.set(
                            GALLERY_SHADOW_MARGIN,
                            GALLERY_SHADOW_MARGIN,
                            GALLERY_SHADOW_MARGIN + width,
                            GALLERY_SHADOW_MARGIN + height,
                        )
                        if (main) {
                            // Soft themed halo behind the lead cover card.
                            shadowPaint.color =
                                Palette.withAlpha(palette.accent, if (palette.dark) 0x36 else 0x22)
                            shadowPaint.setShadowLayer(
                                34f * GALLERY_SHADOW_SCALE,
                                0f,
                                10f * GALLERY_SHADOW_SCALE,
                                Palette.withAlpha(palette.accent, if (palette.dark) 0x52 else 0x30),
                            )
                            shadowCanvas.drawRoundRect(shadowRect, corner, corner, shadowPaint)
                            shadowPaint.clearShadowLayer()
                        }
                        shadowPaint.color = Color.WHITE
                        shadowPaint.setShadowLayer(
                            (if (main) 24f else 16f) * GALLERY_SHADOW_SCALE,
                            0f,
                            (if (main) 15f else 10f) * GALLERY_SHADOW_SCALE,
                            palette.color(0x46445874, 0x8e000000.toInt()),
                        )
                        shadowCanvas.drawRoundRect(shadowRect, corner, corner, shadowPaint)
                        shadowPaint.clearShadowLayer()
                        shadowCanvas.restore()
                        shadowSrc.set(0, 0, localW, localH)
                        dest.set(
                            rect.left - GALLERY_SHADOW_MARGIN,
                            rect.top - GALLERY_SHADOW_MARGIN,
                            rect.left - GALLERY_SHADOW_MARGIN + localW / GALLERY_SHADOW_SCALE,
                            rect.top - GALLERY_SHADOW_MARGIN + localH / GALLERY_SHADOW_SCALE,
                        )
                        p.alpha = 255
                        c.drawBitmap(shadowBmp, shadowSrc, dest, p)
                        val scale = maxOf(width / b.width, height / b.height)
                        val bw = b.width * scale
                        val bh = b.height * scale
                        dest.set(x - bw / 2, h / 2f - bh / 2, x + bw / 2, h / 2f + bh / 2)
                        cardClip.rewind()
                        cardClip.addRoundRect(rect, corner, corner, Path.Direction.CW)
                        p.alpha = if (main) 255 else if (rank == 1) 244 else 204
                        c.save()
                        c.clipPath(cardClip)
                        c.drawBitmap(b, null, dest, p)
                        if (main) {
                            mainBmp = null
                        } else {
                            flankBmps[i] = null
                        }
                        b.recycle()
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
                                    intArrayOf(
                                        Palette.withAlpha(
                                            Palette.blend(0xffffffff.toInt(), palette.accent, .45f),
                                            if (palette.dark) 0xcc else 0xf2,
                                        ),
                                        Palette.withAlpha(
                                            palette.accent,
                                            if (palette.dark) 0x88 else 0xaa,
                                        ),
                                        Palette.withAlpha(
                                            Palette.blend(0xffffffff.toInt(), palette.accent, .35f),
                                            if (palette.dark) 0x99 else 0xd8,
                                        ),
                                    ),
                                    floatArrayOf(0f, .52f, 1f),
                                    Shader.TileMode.CLAMP,
                                )
                        } else {
                            p.setColor(palette.color(0xd8ffffff.toInt(), 0x48ffffff))
                        }
                        p.style = Paint.Style.STROKE
                        p.strokeWidth = if (main) 4.2f else 3.0f
                        c.drawRoundRect(rect, corner, corner, p)
                        p.shader = null
                        p.style = Paint.Style.FILL
                        if (main) {
                            // Balanced twin KiraKira starlight accents framing the center cover.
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
                                palette.starGold,
                            )
                            drawCornerStar(
                                rect.left + 8f,
                                rect.bottom - 8f,
                                if (wide) 13f else 10.5f,
                                palette.accent,
                            )
                        }
                        c.restore()
                    }
                } finally {
                    shadowBmp.recycle()
                    mainBmp?.recycle()
                    for (bmp in flankBmps) bmp?.recycle()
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
    private val prefs: SharedPreferences =
        this.context.getSharedPreferences("kirakira", Context.MODE_PRIVATE)
    private val customArtDir: File = CustomArt.dir(this.context)
    private val embedded = EmbeddedArt(File(this.context.cacheDir, "embedded-art"))
    private val lowRam = isLowRam(this.context)
    private val main = Handler(Looper.getMainLooper())
    private val tiles =
        Executors.newFixedThreadPool(
            TileCache.defaultMaxInFlight(lowRam),
            workerThreads("KiraKira-Tiles"),
        )
    private val embeddedTiles =
        Executors.newSingleThreadExecutor(workerThreads("KiraKira-EmbeddedArt"))
    private val scenes =
        ThreadPoolExecutor(
            2,
            2,
            0L,
            TimeUnit.MILLISECONDS,
            PriorityBlockingQueue(),
            workerThreads("KiraKira-Scenes"),
        )
    private var sequence = 0L
    private val cache: LruCache<Entry, Scene> =
        object : LruCache<Entry, Scene>((if (lowRam) 14 else 22) * 1024 * 1024) {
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
    private class CachedIcon(
        val square: Bitmap?,
        val gameBox: Studio.GameBox? = null,
        val maxInner: Int = 0,
    ) {
        fun recycle() {
            square?.recycle()
            gameBox?.recycle()
        }
    }

    private var currentDensity = TileLayout.Density.MEDIUM
    private var targetMaxInner = Studio.gameBoxMaxInner(currentDensity, wideGrid = false, lowRam = lowRam)
    private val squareWaiters = IdentityHashMap<Entry, IdentityHashMap<Any, (Bitmap) -> Unit>>()
    private val icons =
        TileCache<CachedIcon>(
            lowRam = lowRam,
            needsDecode = ::needsIconDecode,
            isSlow = ::needsSlowEmbeddedCover,
            decode = ::decodeTile,
        )
    private val scratchPool = ArrayDeque<Bitmap>(1)
    private val trimScratch = Runnable { clearScratchPool() }
    private val workerStudio =
        object : ThreadLocal<Pair<Studio, SystemTile>>() {
            override fun initialValue(): Pair<Studio, SystemTile> {
                val localStudio = Studio(context)
                return localStudio to SystemTile(localStudio)
            }
        }
    private var wanted: Entry? = null
    private var predicted: Entry? = null
    private var neighbor: Entry? = null
    @Volatile private var closed = false
    @Volatile private var wallpaperHardwareDrawn = false
    var wallpaper: Bitmap? = null
    var field: Bitmap? = null
    var fieldSlot: CustomArt.WallpaperSlot? = null
    var glass: Bitmap? = null
    var litGlass: Bitmap? = null
    var halo: Bitmap? = null
    private var current: Scene? = null

    fun retainScene(): Scene? = current?.takeIf { it.retain() }

    fun hasBackdrop(item: Entry?) = current?.let { it.item === item && it.backdrop != null } == true

    fun launchPoster(item: Entry): Bitmap? {
        val scene = current ?: return null
        if (scene.item !== item || scene.backdrop == null) return null
        scene.hardwareDrawn = true
        return scene.backdrop
    }

    fun wallpaperForDraw(hardware: Boolean): Bitmap? {
        if (hardware && wallpaper != null) wallpaperHardwareDrawn = true
        return wallpaper
    }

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
        if (!bmp.isMutable || bmp.config != Bitmap.Config.ARGB_8888) {
            bmp.recycle()
            return
        }
        synchronized(scratchPool) {
            if (!closed && arrangement != null && scratchPool.isEmpty()) {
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
    @Volatile private var backgroundGeneration = 0
    @Volatile private var arrangement: Triple<PanelLayout, PanelLayout?, Boolean>? = null

    internal fun reloadWallpapers() {
        val currentArrangement = arrangement ?: return
        prepare(
            currentArrangement.first,
            currentArrangement.second,
            swapped = currentArrangement.third,
            force = true,
        )
    }

    internal fun prepare(
        gridLayout: PanelLayout,
        heroLayout: PanelLayout?,
        swapped: Boolean = false,
        force: Boolean = false,
    ) {
        val screens = Triple(gridLayout, heroLayout, swapped)
        if (closed || (!force && arrangement == screens)) return
        if (heroLayout == null) {
            releaseScenes()
            panel = null
            recyclePaper(wallpaper)
            wallpaper = null
        }
        arrangement = screens
        targetMaxInner = Studio.gameBoxMaxInner(currentDensity, gridLayout.wide, lowRam)
        val generation = ++backgroundGeneration
        val glassSize = if (gridLayout.wide) 384 else 320
        val needMaterials =
            glass == null || litGlass == null || halo == null || glass?.width != glassSize
        val gridSlot =
            if (heroLayout != null && swapped) CustomArt.WallpaperSlot.UPPER
            else CustomArt.WallpaperSlot.LOWER
        val heroSlot =
            if (swapped) CustomArt.WallpaperSlot.LOWER else CustomArt.WallpaperSlot.UPPER
        scenes.execute(
            PriorityJob(
                0,
                ++sequence,
                {
                    if (closed || generation != backgroundGeneration) return@PriorityJob
                    val background = Porcelain(palette)
                    val tile = if (needMaterials) background.glass(false, glassSize) else null
                    val lit = if (needMaterials) background.glass(true, glassSize) else null
                    val pool = if (needMaterials) background.halo() else null
                    val gridFile = CustomArt.resolveWallpaper(gridSlot, prefs, customArtDir)
                    val grid =
                        CustomArt.renderWallpaper(
                            gridFile,
                            gridLayout.widthPx,
                            gridLayout.heightPx,
                            false,
                            palette,
                        ) ?: background.backdrop(gridLayout.widthPx, gridLayout.heightPx, false)
                    val art =
                        heroLayout?.let {
                            val heroFile = CustomArt.resolveWallpaper(heroSlot, prefs, customArtDir)
                            CustomArt.renderWallpaper(
                                heroFile,
                                it.widthPx,
                                it.heightPx,
                                true,
                                palette,
                            ) ?: background.backdrop(it.widthPx, it.heightPx, true)
                        }
                    main.post {
                        if (closed || generation != backgroundGeneration) {
                            art?.recycle()
                            grid.recycle()
                            tile?.recycle()
                            lit?.recycle()
                            pool?.recycle()
                            return@post
                        }
                        if (tile != null) glass = tile
                        if (lit != null) litGlass = lit
                        if (pool != null) halo = pool
                        field = grid
                        fieldSlot = gridSlot
                        recyclePaper(wallpaper)
                        wallpaperHardwareDrawn = false
                        wallpaper = art
                        changed()
                    }
                },
            )
        )
    }

    fun trimVisible() {
        clearScratchPool()
        predicted = null
        cancelUnusedScenes()
        val activeItem = current?.item
        for (key in cache.snapshot().keys) {
            if (!shouldKeepOnTrim(key, wanted, neighbor, activeItem)) {
                cache.remove(key)
            }
        }
        val evictedTiles = icons.trimToVisible()
        squareWaiters.keys.retainAll { icons.isVisible(it) }
        if (evictedTiles.isNotEmpty()) {
            // Wait past in-flight HWUI RenderThread frames before recycling evicted tile bitmaps.
            main.postDelayed({ for (icon in evictedTiles) icon.recycle() }, 96L)
        }
    }

    fun stopHome(keepCompanion: Boolean = false) {
        ++backgroundGeneration
        arrangement = null
        clearScratchPool()
        recyclePaper(wallpaper)
        wallpaper = null
        val staleBitmaps = ArrayList<Bitmap>(4)
        litGlass?.let(staleBitmaps::add)
        halo?.let(staleBitmaps::add)
        litGlass = null
        halo = null
        if (!keepCompanion || !palette.dark) {
            field?.let(staleBitmaps::add)
            glass?.let(staleBitmaps::add)
            field = null
            fieldSlot = null
            glass = null
        }
        releaseScenes()
        squareWaiters.clear()
        val clearedIcons = if (!keepCompanion) icons.clear() else emptyList()
        if (staleBitmaps.isNotEmpty() || clearedIcons.isNotEmpty()) {
            // Wait past in-flight HWUI RenderThread frames before recycling cleared bitmaps.
            main.postDelayed(
                {
                    for (bmp in staleBitmaps) {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                    for (icon in clearedIcons) icon.recycle()
                },
                96L,
            )
        }
    }

    private fun changed() {
        if (!closed) {
            repaint()
        }
    }

    fun tile(item: Entry): Bitmap? {
        val cached = icons[item]
        if (cached?.square != null) return cached.square
        if (item.rom != null) icons.requestSquare(item)?.let(squareWaiters::remove)
        return null
    }

    /**
     * Return a cached square icon immediately if available, or trigger a lazy square decode and
     * invoke [onReady] on the UI thread when it finishes. Keyed by [consumer] so repeated bindings
     * deduplicate without separate caller tracking and dropped transient requests can resubscribe.
     */
    fun loadTile(item: Entry, consumer: Any, onReady: (Bitmap) -> Unit): Bitmap? {
        val cached = icons[item]
        if (cached?.square != null) return cached.square
        if (item.rom != null) {
            squareWaiters.getOrPut(item) { IdentityHashMap(1) }[consumer] = onReady
            icons.requestSquare(item)?.let(squareWaiters::remove)
        }
        return null
    }

    internal fun gameBox(item: Entry): Studio.GameBox? = icons[item]?.gameBox

    internal fun gameBoxAspect(item: Entry): Float =
        icons[item]?.gameBox?.outerAspect
            ?: TileLayout.clampBoxAspect(item.system?.boxAspect ?: 1f)

    private fun updateDensity(density: TileLayout.Density) {
        currentDensity = density
        targetMaxInner = Studio.gameBoxMaxInner(density, arrangement?.first?.wide == true, lowRam)
    }

    fun loadPage(browser: Browser, stride: Int) {
        updateDensity(browser.layout.density)
        icons.loadPage(browser, stride)
    }

    fun warmFolder(games: List<Entry>, start: Int, size: Int) = icons.warmFolder(games, start, size)

    fun previewPage(browser: Browser, anchor: Int, neighbor: Int) {
        updateDensity(browser.layout.density)
        icons.previewPage(browser, anchor, neighbor)
    }

    fun finishPreview() = icons.finishPreview(TileCache.Preview.GRID)

    fun finishHeroPreview() {
        if (neighbor == null) return
        neighbor = null
        cancelUnusedScenes()
        icons.finishPreview(TileCache.Preview.HERO)
    }

    fun loadCompanion(item: Entry, tray: List<Entry>) = icons.loadCompanion(item, tray)

    fun loadApps(apps: List<Entry>, pages: AppPages) = icons.loadApps(apps, pages)

    internal fun mayHaveEmbeddedArt(item: Entry): Boolean = embedded.mayHaveAny(item)

    internal fun mayHaveEmbeddedHero(item: Entry): Boolean = embedded.mayHaveHero(item)

    internal fun coverFile(item: Entry): File? = embedded.coverFor(item)

    internal fun heroFile(item: Entry): File? = embedded.heroFor(item)

    private fun needsIconDecode(item: Entry, existing: CachedIcon): Boolean =
        if (item.rom != null) {
            val needBox =
                icons.isRequested(item) &&
                    (existing.gameBox == null || existing.maxInner != targetMaxInner)
            val needSquare = icons.needsSquare(item) && existing.square == null
            needBox || needSquare
        } else {
            existing.square == null
        }

    private fun needsSlowEmbeddedCover(item: Entry): Boolean =
        item.rom != null &&
            item.cover == null &&
            item.coverFallback() == null &&
            embedded.mayHaveCover(item)

    private fun decodeTile(item: Entry) {
        if (closed) return
        val wideGrid = arrangement?.first?.wide == true
        val boxTarget = targetMaxInner
        val existing = icons[item]
        val inWorkingSet = icons.isRequested(item)
        val buildSquare = existing?.square == null && (item.rom == null || icons.needsSquare(item))
        val buildBox =
            item.rom != null &&
                inWorkingSet &&
                (existing?.gameBox == null || existing.maxInner != boxTarget)
        val coverTarget =
            if (item.rom != null) {
                if (buildSquare) maxOf(boxTarget + 16, 244) else boxTarget + 16
            } else {
                244
            }
        val executor = if (needsSlowEmbeddedCover(item)) embeddedTiles else tiles
        executor.execute {
            val (localStudio, localTilePainter) = checkNotNull(workerStudio.get())
            var cover: Bitmap? =
                if (item.folder()) {
                    ImageFiles.decodeCover(item.cover, 178, 167, lowRam)
                        ?: item.coverFallback()
                            ?.let { ImageFiles.decodeCover(it, 178, 167, lowRam) }
                } else {
                    decodeEntryCover(item, coverTarget, lowRam)
                        ?: embedded.resolveCover(item)?.let { ImageFiles.decode(it, coverTarget, lowRam) }
                }
            if (item.app != null && cover == null) {
                cover =
                    loadHighResAppIcon(context, item.app.component, item.app.packageName, coverTarget)
            }
            var newSquare: Bitmap? = null
            var newBox: Studio.GameBox? = null
            try {
                if (item.folder()) {
                    newSquare =
                        localTilePainter.system(item, cover, palette, if (wideGrid) 304 else 264)
                } else if (item.rom != null) {
                    if (buildSquare) newSquare = localStudio.tile(item, cover, palette)
                    if (buildBox) newBox = localStudio.gameBox(item, cover, palette, boxTarget)
                } else {
                    newSquare = localStudio.tile(item, cover, palette)
                }
            } catch (t: Throwable) {
                newSquare?.recycle()
                newBox?.recycle()
                throw t
            } finally {
                cover?.recycle()
            }
            main.post {
                val live = icons[item]
                val keptBox = newBox ?: live?.gameBox?.takeIf { live.maxInner == boxTarget }
                val merged =
                    CachedIcon(
                        square = newSquare ?: live?.square,
                        gameBox = keptBox,
                        maxInner = if (newBox != null) boxTarget else live?.maxInner ?: 0,
                    )
                if (closed || !icons.complete(item, merged)) {
                    if (closed || !icons.needsSquare(item)) {
                        squareWaiters.remove(item)
                    }
                    newSquare?.recycle()
                    newBox?.recycle()
                } else {
                    val readySquare = merged.square
                    if (readySquare != null) {
                        squareWaiters.remove(item)?.values?.forEach { it(readySquare) }
                    }
                    if (item === wanted && current?.usesTile != false) {
                        changed()
                    } else if (icons.isVisible(item)) {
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

    fun preview(entry: Entry): Scene? {
        if (entry === wanted) return current?.also { it.hardwareDrawn = true }
        if (entry !== neighbor) {
            neighbor = entry
            cancelUnusedScenes()
            icons.previewItem(entry)
            preload(entry, 1)
        }
        return cache.get(entry)?.also { it.hardwareDrawn = true }
    }

    fun forget(item: Entry, includeTile: Boolean = true) {
        cache.remove(item)
        if (current?.item === item) {
            setCurrent(null)
        }
        val job = loading.remove(item)
        if (job != null) {
            scenes.remove(job)
        }
        if (includeTile) {
            squareWaiters.remove(item)
            icons.invalidate(item)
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
        cancelUnusedScenes()
        setCurrent(if (item == null) null else cache.get(item))
        if (item != null && item.rom != null && !expectsScene(item)) {
            icons.requestSquare(item)
        }
        preload(item, 0)
        preload(next, 2)
    }

    private fun isStillNeeded(item: Entry): Boolean =
        item === wanted || item === predicted || item === neighbor

    // Only cancel jobs that are still queued. If the user comes back to an in-flight
    // decode, the main-thread completion will see the renewed selection.
    private fun cancelUnusedScenes() {
        loading.entries.removeIf { !isStillNeeded(it.key) && scenes.remove(it.value) }
    }

    fun expectsScene(item: Entry): Boolean =
        item.hero != null || item.logo != null || embedded.mayHaveHero(item)

    private fun preload(item: Entry?, priority: Int) {
        if (
            closed ||
                item == null ||
                item.hero == null && item.logo == null && !embedded.mayHaveHero(item) ||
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
                ++sequence,
                {
                    val heroFile = if (item.folder()) item.hero else embedded.heroFor(item)
                    val ready =
                        Scene(
                            item,
                            layout,
                            hideLogo,
                            palette,
                            ::acquireScratch,
                            ::releaseScratch,
                            heroFile,
                            lowRam,
                        )
                    main.post {
                        if (!loading.remove(item, job) || !isStillNeeded(item)) {
                            ready.release()
                            return@post
                        }
                        if (item === wanted) setCurrent(ready)
                        cache.put(item, ready)
                        if (item === wanted) sceneReady()
                        else if (item === neighbor && !ready.usesTile) pageChanged()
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
    }

    fun close() {
        closed = true
        ++backgroundGeneration
        scenes.shutdownNow()
        tiles.shutdownNow()
        embeddedTiles.shutdownNow()
        stopHome(false)
    }

    companion object {
        internal fun shouldKeepOnTrim(
            key: Entry,
            wanted: Entry?,
            neighbor: Entry?,
            currentItem: Entry?,
        ): Boolean = key === wanted || key === neighbor || key === currentItem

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

        internal fun loadHighResAppIcon(
            context: Context,
            component: android.content.ComponentName?,
            packageName: String,
            sizePx: Int = 320,
        ): Bitmap? {
            val pm = context.packageManager
            val density = android.util.DisplayMetrics.DENSITY_XXXHIGH
            val drawable =
                try {
                    val res = pm.getResourcesForApplication(packageName)
                    val iconId =
                        if (component != null) {
                            val actInfo = pm.getActivityInfo(component, 0)
                            if (actInfo.icon != 0) actInfo.icon else actInfo.applicationInfo.icon
                        } else {
                            pm.getApplicationInfo(packageName, 0).icon
                        }
                    if (iconId != 0) res.getDrawableForDensity(iconId, density, null) else null
                } catch (_: Exception) {
                    null
                }
                    ?: try {
                        if (component != null) pm.getActivityIcon(component)
                        else pm.getApplicationIcon(packageName)
                    } catch (_: Exception) {
                        null
                    }
                    ?: return null
            return try {
                val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                drawable.setBounds(0, 0, sizePx, sizePx)
                drawable.draw(Canvas(bitmap))
                bitmap
            } catch (_: Exception) {
                null
            }
        }

        internal fun appIcon(context: Context, packageName: String, sizePx: Int = 320): Bitmap? =
            loadHighResAppIcon(context, null, packageName, sizePx)

        fun decodeEntryCover(item: Entry, max: Int, lowRam: Boolean = false): Bitmap? =
            ImageFiles.decode(item.cover, max, lowRam)
                ?: item.coverFallback()
                    ?.let { ImageFiles.decode(it, max, lowRam) }

        fun decodeEntryHero(
            item: Entry,
            targetW: Int,
            targetH: Int,
            lowRam: Boolean = false,
        ): Bitmap? =
            ImageFiles.decodeCover(item.hero, targetW, targetH, lowRam)
                ?: item.heroFallback()
                    ?.let { ImageFiles.decodeCover(it, targetW, targetH, lowRam) }
    }
}
