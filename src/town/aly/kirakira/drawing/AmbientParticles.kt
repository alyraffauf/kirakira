package town.aly.kirakira

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lightweight, zero-asset procedural Canvas ambient particles matched to each KiraKira / Madoromi
 * seasonal theme. Zero per-frame allocations; pauses completely in-game, on background, during
 * video snaps, or when system animations are disabled.
 */
object AmbientParticles {
    const val PREF_ENABLED = "appearance.seasonalEffects"
    const val DEFAULT_COUNT = 18
    internal const val MAX_DT_SEC = 0.05f
    private const val HIGH_REFRESH_THRESHOLD_HZ = 65f
    private const val TARGET_FRAME_MS = 1000.0 / 60.0

    /**
     * Returns 0 on 60 Hz panels so [AmbientOverlay] tracks native VSync directly, or a frame delay
     * on >65 Hz panels to cap ambient animation cadence to ~60 Hz.
     */
    internal fun frameIntervalDelayMs(refreshHz: Float): Long {
        if (!refreshHz.isFinite() || refreshHz <= HIGH_REFRESH_THRESHOLD_HZ) return 0L
        val vsyncMs = 1000.0 / refreshHz.toDouble()
        return (TARGET_FRAME_MS - vsyncMs * 0.5).toLong().coerceAtLeast(8L)
    }

    enum class Kind {
        STARLIGHT,
        PETALS,
        FIREFLIES,
        LEAVES,
        SNOW,
    }

    fun isEnabled(prefs: SharedPreferences): Boolean =
        try {
            prefs.getBoolean(PREF_ENABLED, true)
        } catch (_: ClassCastException) {
            true
        }

    fun setEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_ENABLED, enabled).apply()
    }

    fun kindFor(theme: Palette.Theme): Kind =
        when (theme) {
            Palette.Theme.MADOROMI_HARU_DAY,
            Palette.Theme.MADOROMI_HARU_NIGHT -> Kind.PETALS
            Palette.Theme.MADOROMI_NATSU_DAY,
            Palette.Theme.MADOROMI_NATSU_NIGHT -> Kind.FIREFLIES
            Palette.Theme.MADOROMI_AKI_DAY,
            Palette.Theme.MADOROMI_AKI_NIGHT -> Kind.LEAVES
            Palette.Theme.MADOROMI_FUYU_DAY,
            Palette.Theme.MADOROMI_FUYU_NIGHT -> Kind.SNOW
            Palette.Theme.KIRAKIRA_LIGHT,
            Palette.Theme.KIRAKIRA_DARK -> Kind.STARLIGHT
        }
}

/** Deterministic, allocation-free particle state for host testing and Canvas drawing. */
internal class ParticleField(
    val kind: AmbientParticles.Kind,
    val width: Float,
    val height: Float,
    val count: Int = AmbientParticles.DEFAULT_COUNT,
    seed: Long = 0x51A7L,
) {
    private val x = FloatArray(count)
    private val y = FloatArray(count)
    private val vx = FloatArray(count)
    private val vy = FloatArray(count)
    private val size = FloatArray(count)
    private val phase = FloatArray(count)
    private val angle = FloatArray(count)
    private val spin = FloatArray(count)
    private val depth = FloatArray(count)
    var elapsedSec: Float = 0f
        private set

    init {
        reset(seed)
    }

    fun reset(seed: Long) {
        elapsedSec = 0f
        var state = seed xor (kind.ordinal.toLong() * 0x9E3779B97F4A7C15UL.toLong())
        fun nextFloat(): Float {
            state = state * 6364136223846793005L + 1442695040888963407L
            val bits = ((state ushr 40) and 0xFFFFFFL).toInt()
            return bits / 16777216f
        }
        val w = maxOf(1f, width)
        val h = maxOf(1f, height)
        for (i in 0 until count) {
            val d = 0.45f + 0.55f * nextFloat()
            depth[i] = d
            x[i] = nextFloat() * w
            y[i] = nextFloat() * h
            phase[i] = nextFloat() * (2f * PI.toFloat())
            angle[i] = nextFloat() * 360f
            when (kind) {
                AmbientParticles.Kind.PETALS -> {
                    vx[i] = (14f + 22f * nextFloat()) * d
                    vy[i] = (24f + 26f * nextFloat()) * d
                    size[i] = (9f + 7f * nextFloat()) * d
                    spin[i] = (25f + 35f * nextFloat()) * if (i % 2 == 0) 1f else -1f
                }
                AmbientParticles.Kind.FIREFLIES -> {
                    vx[i] = (-10f + 20f * nextFloat()) * d
                    vy[i] = -(12f + 18f * nextFloat()) * d
                    size[i] = (5f + 6f * nextFloat()) * d
                    spin[i] = 0f
                }
                AmbientParticles.Kind.LEAVES -> {
                    vx[i] = (18f + 26f * nextFloat()) * d
                    vy[i] = (28f + 30f * nextFloat()) * d
                    size[i] = (11f + 8f * nextFloat()) * d
                    spin[i] = (32f + 44f * nextFloat()) * if (i % 2 == 0) 1f else -1f
                }
                AmbientParticles.Kind.SNOW -> {
                    vx[i] = (-8f + 16f * nextFloat()) * d
                    vy[i] = (22f + 26f * nextFloat()) * d
                    size[i] = (4.5f + 5.5f * nextFloat()) * d
                    spin[i] = 0f
                }
                AmbientParticles.Kind.STARLIGHT -> {
                    vx[i] = (-4f + 8f * nextFloat()) * d
                    vy[i] = (-5f + 10f * nextFloat()) * d
                    size[i] = (7f + 8f * nextFloat()) * d
                    spin[i] = 10f * if (i % 2 == 0) 1f else -1f
                }
            }
        }
    }

    fun step(rawDtSec: Float) {
        if (!rawDtSec.isFinite() || rawDtSec <= 0f) return
        val dt = rawDtSec.coerceAtMost(AmbientParticles.MAX_DT_SEC)
        elapsedSec += dt
        val w = maxOf(1f, width)
        val h = maxOf(1f, height)
        val pad = 36f
        for (i in 0 until count) {
            val sway =
                when (kind) {
                    AmbientParticles.Kind.PETALS -> sin(elapsedSec * 1.6f + phase[i]) * 20f
                    AmbientParticles.Kind.LEAVES -> sin(elapsedSec * 1.9f + phase[i]) * 28f
                    AmbientParticles.Kind.FIREFLIES -> cos(elapsedSec * 1.2f + phase[i]) * 14f
                    AmbientParticles.Kind.SNOW -> sin(elapsedSec * 1.1f + phase[i]) * 10f
                    AmbientParticles.Kind.STARLIGHT -> 0f
                }
            var nx = x[i] + (vx[i] + sway) * dt
            var ny = y[i] + vy[i] * dt
            if (nx > w + pad) nx = -pad
            else if (nx < -pad) nx = w + pad
            if (ny > h + pad) ny = -pad
            else if (ny < -pad) ny = h + pad
            x[i] = nx
            y[i] = ny
            angle[i] = (angle[i] + spin[i] * dt) % 360f
        }
    }

    inline fun forEachParticle(draw: (Int, Float, Float, Float, Float, Float) -> Unit) {
        for (i in 0 until count) {
            draw(i, x[i], y[i], size[i], angle[i], alphaFactor(i))
        }
    }

    private fun alphaFactor(index: Int): Float {
        val base = 0.25f + 0.50f * depth[index]
        return when (kind) {
            AmbientParticles.Kind.FIREFLIES ->
                base * (0.35f + 0.65f * ((sin(elapsedSec * 2.2f + phase[index]) + 1f) * 0.5f))
            AmbientParticles.Kind.STARLIGHT ->
                base * (0.18f + 0.82f * ((sin(elapsedSec * 1.8f + phase[index]) + 1f) * 0.5f))
            else -> base
        }.coerceIn(0f, 1f)
    }
}

/** Non-interactive translucent Canvas view for seasonal ambient particles. */
internal class AmbientOverlay(
    context: Context,
    private val colors: Palette,
    private val logicalWidth: Float,
    private val logicalHeight: Float,
    count: Int = AmbientParticles.DEFAULT_COUNT,
) : View(context) {
    private val kind = AmbientParticles.kindFor(colors.theme)
    private val field = ParticleField(kind, logicalWidth, logicalHeight, count)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var active = false
    private var lastFrameNs = 0L
    private var frameDelayMs = 0L
    private val nextFrame = Runnable {
        if (active && isAttachedToWindow) {
            invalidate()
        }
    }

    init {
        visibility = GONE
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setActive(enabled: Boolean) {
        val shouldRun = enabled && ValueAnimator.areAnimatorsEnabled()
        if (active == shouldRun) return
        active = shouldRun
        lastFrameNs = 0L
        removeCallbacks(nextFrame)
        visibility = if (active) VISIBLE else GONE
        if (active && isAttachedToWindow) {
            refreshCadence()
            postInvalidateOnAnimation()
        }
    }

    private fun refreshCadence() {
        val hz = display?.refreshRate ?: 60f
        frameDelayMs = AmbientParticles.frameIntervalDelayMs(hz)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshCadence()
        if (active) {
            lastFrameNs = 0L
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(nextFrame)
        lastFrameNs = 0L
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        if (!active || !isAttachedToWindow || width <= 0 || height <= 0) return
        val nowNs = System.nanoTime()
        if (lastFrameNs > 0L) {
            field.step((nowNs - lastFrameNs) / 1_000_000_000f)
        }
        lastFrameNs = nowNs
        val save = c.save()
        c.scale(width / logicalWidth, height / logicalHeight)
        drawParticles(c)
        c.restoreToCount(save)
        val delay = frameDelayMs
        if (delay > 0L) {
            postOnAnimationDelayed(nextFrame, delay)
        } else {
            postInvalidateOnAnimation()
        }
    }

    private fun drawParticles(c: Canvas) {
        val dark = colors.dark
        field.forEachParticle { i, px, py, r, angle, alpha ->
            val a = (alpha * if (dark) 175 else 150).toInt().coerceIn(0, 255)
            when (kind) {
                AmbientParticles.Kind.PETALS -> {
                    val base =
                        if (i % 3 == 0) (if (dark) 0xffd2e8 else 0xff8bb8)
                        else (if (dark) 0xffadda else 0xf26aa0)
                    paint.color = (a shl 24) or base
                    c.save()
                    c.translate(px, py)
                    c.rotate(angle)
                    c.drawOval(-r, -r * 0.56f, r, r * 0.56f, paint)
                    c.restore()
                }
                AmbientParticles.Kind.FIREFLIES -> {
                    val base =
                        if (i % 3 == 0) (if (dark) 0x5cd7f5 else 0x00a8d0)
                        else (if (dark) 0xffe47a else 0xf5b82e)
                    paint.color = ((a / 3) shl 24) or base
                    c.drawCircle(px, py, r * 2.1f, paint)
                    paint.color = (a shl 24) or base
                    c.drawCircle(px, py, r * 0.72f, paint)
                }
                AmbientParticles.Kind.LEAVES -> {
                    val base =
                        when (i % 3) {
                            0 -> if (dark) 0xffae1e else 0xe6841c
                            1 -> if (dark) 0xff7048 else 0xd84a32
                            else -> if (dark) 0xffd36e else 0xd9a028
                        }
                    paint.color = (a shl 24) or base
                    c.save()
                    c.translate(px, py)
                    c.rotate(angle)
                    c.scale(r, r)
                    c.drawPath(LEAF_PATH, paint)
                    c.restore()
                }
                AmbientParticles.Kind.SNOW -> {
                    val base = if (dark) 0xeef4ff else 0xffffff
                    paint.color = (a shl 24) or base
                    c.drawCircle(px, py, r, paint)
                }
                AmbientParticles.Kind.STARLIGHT -> {
                    if (r >= 0.8f) {
                        val base =
                            if (i % 2 == 0) (colors.accent and 0x00ffffff)
                            else (colors.starGold and 0x00ffffff)
                        val color = (a shl 24) or base
                        c.save()
                        c.translate(px, py)
                        if (angle != 0f) c.rotate(angle)
                        c.scale(r, r)
                        paint.color = color
                        c.drawPath(SPARKLE_PATH, paint)
                        val coreAlpha = (((color ushr 24) * 210) / 255).coerceIn(0, 255)
                        paint.color = (coreAlpha shl 24) or 0x00ffffff
                        c.drawCircle(0f, 0f, 0.22f, paint)
                        c.restore()
                    }
                }
            }
        }
    }

    companion object {
        // Immutable unit paths so Skia can reuse tessellated geometry across frames.
        private val LEAF_PATH =
            Path().apply {
                moveTo(0f, -1f)
                quadTo(0.75f, 0f, 0f, 1f)
                quadTo(-0.75f, 0f, 0f, -1f)
                close()
            }

        private val SPARKLE_PATH =
            Path().apply {
                val waist = 0.24f
                val ctrl = waist * 0.55f
                moveTo(0f, -1f)
                quadTo(ctrl, -ctrl, 1f, 0f)
                quadTo(ctrl, ctrl, 0f, 1f)
                quadTo(-ctrl, ctrl, -1f, 0f)
                quadTo(-ctrl, -ctrl, 0f, -1f)
                close()
            }
    }
}
