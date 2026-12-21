package town.aly.kirakira

import android.graphics.*
import android.graphics.Shader.TileMode.CLAMP
import android.util.LruCache
import kotlin.math.ceil
import kotlin.math.floor
import town.aly.kirakira.Palette.Companion.blend
import town.aly.kirakira.Palette.Companion.withAlpha

/**
 * A capsule with a clear highlight and the theme color concentrated at the lower rim.
 * All shaders are vertical, so each (Theme, height) is pre-baked once into a 3-slice ARGB_8888
 * bitmap and drawn in a single textured pass without per-frame Gaussian shadow blurs.
 */
internal class Bloom(private val colors: Palette, private val height: Float) {
    private val radius = height / 2f
    // Omit ANTI_ALIAS_FLAG on the quad blit so adjacent 3-slice quads stitch with zero seam;
    // the capsule's own curved silhouette is already anti-aliased inside the padded bitmap.
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private var baked: BakedCapsule? = null

    fun draw(c: Canvas, x: Float, y: Float, width: Float) {
        if (width <= 0f || height <= 0f) return
        val capsule = resolveBaked()
        val m = capsule.metrics
        val left = x - width / 2f
        val right = x + width / 2f
        val dstTop = y - radius - m.padTop
        val dstBottom = dstTop + m.bitmapHeight
        if (width >= 2f * m.cap) {
            val leftEdge = left + m.cap
            val rightEdge = right - m.cap
            dst.set(left - m.padX, dstTop, leftEdge, dstBottom)
            c.drawBitmap(capsule.bitmap, capsule.srcLeft, dst, bitmapPaint)
            if (rightEdge > leftEdge) {
                dst.set(leftEdge, dstTop, rightEdge, dstBottom)
                c.drawBitmap(capsule.bitmap, capsule.srcMid, dst, bitmapPaint)
            }
            dst.set(rightEdge, dstTop, right + m.padX, dstBottom)
            c.drawBitmap(capsule.bitmap, capsule.srcRight, dst, bitmapPaint)
        } else {
            val half = width / 2f
            val padScale = (half / m.cap).coerceAtLeast(0f)
            dst.set(left - m.padX * padScale, dstTop, x, dstBottom)
            c.drawBitmap(capsule.bitmap, capsule.srcLeft, dst, bitmapPaint)
            dst.set(x, dstTop, right + m.padX * padScale, dstBottom)
            c.drawBitmap(capsule.bitmap, capsule.srcRight, dst, bitmapPaint)
        }
    }

    private fun resolveBaked(): BakedCapsule {
        baked?.let { return it }
        val resolved = cached(colors, height)
        baked = resolved
        return resolved
    }

    internal data class SliceMetrics(
        val cap: Int,
        val centerPad: Int,
        val centerSlice: Int,
        val padX: Int,
        val padTop: Int,
        val padBottom: Int,
        val bitmapWidth: Int,
        val bitmapHeight: Int,
        val bakedCapsuleWidth: Float,
    )

    private data class CacheKey(val theme: Palette.Theme, val heightBits: Int)

    private class BakedCapsule(
        val bitmap: Bitmap,
        val metrics: SliceMetrics,
        val srcLeft: Rect,
        val srcMid: Rect,
        val srcRight: Rect,
    )

    companion object {
        private const val CACHE_MAX_ENTRIES = 24
        private val cacheLock = Any()

        // Evicted capsules may still be referenced by in-flight HWUI RenderThread frames;
        // let GC collect them rather than calling recycle().
        @Volatile private var cacheInstance: LruCache<CacheKey, BakedCapsule>? = null

        private fun capsuleCache(): LruCache<CacheKey, BakedCapsule> =
            cacheInstance ?: synchronized(cacheLock) {
                cacheInstance ?: LruCache<CacheKey, BakedCapsule>(CACHE_MAX_ENTRIES).also {
                    cacheInstance = it
                }
            }

        internal fun sliceMetrics(height: Float): SliceMetrics {
            val safeHeight = height.coerceAtLeast(2f)
            val radius = safeHeight / 2f
            val cap = ceil(radius).toInt().coerceAtLeast(1)
            // Keep 1 px of flat middle on each side of the 2 px stretch strip so bilinear
            // filtering never samples curved cap pixels across the 3-slice seam.
            val centerPad = 1
            val centerSlice = 2
            val bakedCenter = centerPad * 2 + centerSlice
            val shadowRadius = safeHeight * 0.095f
            val shadowDy = safeHeight * 0.085f
            val blurMargin = ceil(shadowRadius * 2.5f).toInt()
            val padX = blurMargin + 3
            val padTop = maxOf(4, blurMargin - floor(5f + shadowDy).toInt() + 2)
            val padBottom = ceil(5f + shadowDy).toInt() + blurMargin + 2
            return SliceMetrics(
                cap = cap,
                centerPad = centerPad,
                centerSlice = centerSlice,
                padX = padX,
                padTop = padTop,
                padBottom = padBottom,
                bitmapWidth = padX + cap + bakedCenter + cap + padX,
                bitmapHeight = padTop + ceil(safeHeight).toInt() + padBottom,
                bakedCapsuleWidth = (2 * cap + bakedCenter).toFloat(),
            )
        }

        private fun cached(colors: Palette, height: Float): BakedCapsule {
            val store = capsuleCache()
            val key = CacheKey(colors.theme, height.toRawBits())
            store.get(key)?.let { return it }
            val built = bake(colors, height)
            val winner =
                synchronized(cacheLock) {
                    val existing = store.get(key)
                    if (existing != null) {
                        existing
                    } else {
                        store.put(key, built)
                        built
                    }
                }
            if (winner !== built) {
                built.bitmap.recycle()
            }
            return winner
        }

        private fun bake(colors: Palette, height: Float): BakedCapsule {
            val m = sliceMetrics(height)
            val radius = height / 2f
            val dark = colors.dark
            val accent = colors.accent
            val shade = blend(colors.color(0xff475778.toInt(), 0xff03010e.toInt()), accent, .26f)
            val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(shade, if (dark) 70 else 13)
                setShadowLayer(
                    height * .095f,
                    0f,
                    height * .085f,
                    withAlpha(shade, if (dark) 134 else 57),
                )
            }
            val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, 0f, height, colors.trayRamp, null, CLAMP)
            }
            val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader =
                    LinearGradient(
                        0f,
                        0f,
                        0f,
                        radius,
                        if (dark) intArrayOf(0x2affffff, 0x0cffffff, 0x00ffffff)
                        else intArrayOf(0x78ffffff, 0x23ffffff, 0x00ffffff),
                        null,
                        CLAMP,
                    )
            }
            val side = blend(colors.color(0xffced8eb.toInt(), 0xffb9bbcc.toInt()), accent, .62f)
            val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.65f
                shader =
                    LinearGradient(
                        0f,
                        0f,
                        0f,
                        height,
                        intArrayOf(
                            colors.color(0xfaffffff.toInt(), 0x74ffffff),
                            withAlpha(side, if (dark) 78 else 142),
                            withAlpha(blend(Color.WHITE, accent, .46f), if (dark) 115 else 240),
                            colors.color(0xf4ffffff.toInt(), 0x64ffffff),
                        ),
                        floatArrayOf(0f, .48f, .90f, 1f),
                        CLAMP,
                    )
            }
            val bmp = Bitmap.createBitmap(m.bitmapWidth, m.bitmapHeight, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.translate(m.padX.toFloat(), m.padTop.toFloat())
            val w = m.bakedCapsuleWidth
            c.drawRoundRect(-1f, 5f, w + 1f, height + 5f, radius, radius, shadow)
            c.drawRoundRect(0f, 0f, w, height, radius, radius, glass)
            c.drawRoundRect(1f, 1f, w - 1f, height - 1f, radius, radius, sheen)
            c.drawRoundRect(0f, 0f, w, height, radius, radius, rim)
            bmp.prepareToDraw()
            val bakedCenter = m.centerPad * 2 + m.centerSlice
            val midStart = m.padX + m.cap + m.centerPad
            return BakedCapsule(
                bitmap = bmp,
                metrics = m,
                srcLeft = Rect(0, 0, m.padX + m.cap, m.bitmapHeight),
                srcMid = Rect(midStart, 0, midStart + m.centerSlice, m.bitmapHeight),
                srcRight = Rect(m.padX + m.cap + bakedCenter, 0, m.bitmapWidth, m.bitmapHeight),
            )
        }

        fun trimCache() {
            cacheInstance?.evictAll()
        }
    }
}
