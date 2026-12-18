package town.aly.kirakira

import android.content.Context
import android.content.SharedPreferences
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View

enum class HapticCue(val priority: Int) {
    STEP(0),
    PAGE(1),
    TOGGLE(2),
    BACK(2),
    CONFIRM(2),
    BUMP(2),
    LAUNCH(3),
    LONG_PRESS(3),
}

/**
 * Subtle tactile micro-haptics tuned for handheld linear resonant actuators, with graceful
 * fallbacks for ERM / non-primitive motors and full host-testable policy & composition specs.
 */
object Haptics {
    const val PREF_ENABLED = "appearance.haptics"
    const val STEP_COOLDOWN_MS = 26L
    const val ACTION_COOLDOWN_MS = 18L

    fun isEnabled(prefs: SharedPreferences): Boolean =
        try {
            prefs.getBoolean(PREF_ENABLED, true)
        } catch (_: ClassCastException) {
            true
        }

    fun setEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_ENABLED, enabled).apply()
    }

    @Suppress("DEPRECATION")
    fun isSystemHapticsEnabled(context: Context): Boolean =
        try {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1,
            ) != 0
        } catch (_: RuntimeException) {
            true
        }

    internal data class PrimitiveCapabilities(
        val lowTick: Boolean = false,
        val tick: Boolean = false,
        val click: Boolean = false,
        val thud: Boolean = false,
        val quickRise: Boolean = false,
        val amplitudeControl: Boolean = false,
    )

    internal data class PrimitiveStep(val primitiveId: Int, val scale: Float, val delayMs: Int = 0)

    internal sealed class HapticPlan {
        data class Composition(val steps: List<PrimitiveStep>) : HapticPlan()
        data class OneShot(val durationMs: Long, val amplitude: Int) : HapticPlan()
        data class Predefined(val effectId: Int) : HapticPlan()
    }

    internal fun planFor(cue: HapticCue, caps: PrimitiveCapabilities): HapticPlan =
        when (cue) {
            HapticCue.STEP ->
                when {
                    caps.lowTick ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(
                                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                                    0.38f,
                                )
                            )
                        )
                    caps.tick ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_TICK, 0.30f)
                            )
                        )
                    caps.amplitudeControl -> HapticPlan.OneShot(7L, 38)
                    else -> HapticPlan.Predefined(VibrationEffect.EFFECT_TICK)
                }
            HapticCue.PAGE ->
                when {
                    caps.tick ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_TICK, 0.60f)
                            )
                        )
                    caps.click ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.38f)
                            )
                        )
                    caps.amplitudeControl -> HapticPlan.OneShot(10L, 66)
                    else -> HapticPlan.Predefined(VibrationEffect.EFFECT_TICK)
                }
            HapticCue.TOGGLE ->
                when {
                    caps.click ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.52f)
                            )
                        )
                    caps.tick ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_TICK, 0.72f)
                            )
                        )
                    caps.amplitudeControl -> HapticPlan.OneShot(11L, 84)
                    else -> HapticPlan.Predefined(VibrationEffect.EFFECT_CLICK)
                }
            HapticCue.CONFIRM ->
                when {
                    caps.click ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.66f)
                            )
                        )
                    caps.amplitudeControl -> HapticPlan.OneShot(12L, 98)
                    else -> HapticPlan.Predefined(VibrationEffect.EFFECT_CLICK)
                }
            HapticCue.BACK ->
                when {
                    caps.tick ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_TICK, 0.48f)
                            )
                        )
                    caps.lowTick ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(
                                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                                    0.58f,
                                )
                            )
                        )
                    caps.amplitudeControl -> HapticPlan.OneShot(9L, 58)
                    else -> HapticPlan.Predefined(VibrationEffect.EFFECT_TICK)
                }
            HapticCue.BUMP ->
                when {
                    caps.thud ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_THUD, 0.60f)
                            )
                        )
                    caps.click ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.82f)
                            )
                        )
                    caps.amplitudeControl -> HapticPlan.OneShot(16L, 128)
                    else -> HapticPlan.Predefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                }
            HapticCue.LAUNCH ->
                when {
                    caps.tick && caps.click ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_TICK, 0.44f, 0),
                                PrimitiveStep(
                                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                                    0.78f,
                                    24,
                                ),
                            )
                        )
                    caps.quickRise ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(
                                    VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
                                    0.64f,
                                )
                            )
                        )
                    caps.amplitudeControl -> HapticPlan.OneShot(18L, 136)
                    else -> HapticPlan.Predefined(VibrationEffect.EFFECT_DOUBLE_CLICK)
                }
            HapticCue.LONG_PRESS ->
                when {
                    caps.click ->
                        HapticPlan.Composition(
                            listOf(
                                PrimitiveStep(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f)
                            )
                        )
                    caps.amplitudeControl -> HapticPlan.OneShot(20L, 148)
                    else -> HapticPlan.Predefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                }
        }
}

internal class HapticGate {
    private var lastUptimeMs: Long = Long.MIN_VALUE
    private var lastPriority: Int = -1

    fun reset() {
        lastUptimeMs = Long.MIN_VALUE
        lastPriority = -1
    }

    fun shouldFire(
        cue: HapticCue,
        prefEnabled: Boolean,
        systemEnabled: Boolean,
        hasVibrator: Boolean,
        nowUptimeMs: Long,
    ): Boolean {
        if (!prefEnabled || !systemEnabled || !hasVibrator) return false
        if (lastUptimeMs != Long.MIN_VALUE && nowUptimeMs >= lastUptimeMs) {
            val elapsed = nowUptimeMs - lastUptimeMs
            val cooldown =
                if (cue == HapticCue.STEP) Haptics.STEP_COOLDOWN_MS else Haptics.ACTION_COOLDOWN_MS
            // Higher-priority cues supersede a focus tick, except a fallback bump in the same frame.
            if (cue == HapticCue.BUMP && elapsed <= 4L) return false
            if (elapsed < cooldown && cue.priority <= lastPriority) return false
        }
        lastUptimeMs = nowUptimeMs
        lastPriority = cue.priority
        return true
    }
}

internal class HapticEngine(context: Context, private val prefs: SharedPreferences) {
    private val appContext = context.applicationContext
    private val gate = HapticGate()
    private val vibrator: Vibrator? =
        try {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } catch (_: RuntimeException) {
            null
        }
    private val hasHardware: Boolean =
        try {
            vibrator?.hasVibrator() == true
        } catch (_: RuntimeException) {
            false
        }
    private val touchAttributes: VibrationAttributes by lazy {
        VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
    }
    private val effects: Array<VibrationEffect?> by lazy { buildEffects() }

    private fun buildEffects(): Array<VibrationEffect?> {
        val v = vibrator ?: return arrayOfNulls(HapticCue.entries.size)
        val caps =
            try {
                Haptics.PrimitiveCapabilities(
                    lowTick =
                        v.areAllPrimitivesSupported(
                            VibrationEffect.Composition.PRIMITIVE_LOW_TICK
                        ),
                    tick = v.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK),
                    click =
                        v.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK),
                    thud = v.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_THUD),
                    quickRise =
                        v.areAllPrimitivesSupported(
                            VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
                        ),
                    amplitudeControl = v.hasAmplitudeControl(),
                )
            } catch (_: RuntimeException) {
                Haptics.PrimitiveCapabilities()
            }
        return Array(HapticCue.entries.size) { ordinal ->
            val cue = HapticCue.entries[ordinal]
            try {
                when (val plan = Haptics.planFor(cue, caps)) {
                    is Haptics.HapticPlan.Composition -> {
                        val comp = VibrationEffect.startComposition()
                        for (step in plan.steps) {
                            comp.addPrimitive(step.primitiveId, step.scale, step.delayMs)
                        }
                        comp.compose()
                    }
                    is Haptics.HapticPlan.OneShot ->
                        VibrationEffect.createOneShot(plan.durationMs, plan.amplitude)
                    is Haptics.HapticPlan.Predefined ->
                        VibrationEffect.createPredefined(plan.effectId)
                }
            } catch (_: RuntimeException) {
                null
            }
        }
    }

    fun perform(cue: HapticCue, nowUptimeMs: Long, view: View? = null) {
        val prefEnabled = Haptics.isEnabled(prefs)
        val systemEnabled = Haptics.isSystemHapticsEnabled(appContext)
        if (!gate.shouldFire(cue, prefEnabled, systemEnabled, hasHardware, nowUptimeMs)) {
            return
        }
        val v = vibrator
        val effect = effects[cue.ordinal]
        if (v != null && effect != null) {
            try {
                v.vibrate(effect, touchAttributes)
                return
            } catch (_: RuntimeException) {
                // Fall back to view haptics if direct Vibrator access is restricted.
            }
        }
        view?.performHapticFeedback(fallbackConstant(cue))
    }

    private fun fallbackConstant(cue: HapticCue): Int =
        when (cue) {
            HapticCue.STEP,
            HapticCue.PAGE -> HapticFeedbackConstants.CLOCK_TICK
            HapticCue.TOGGLE,
            HapticCue.BACK -> HapticFeedbackConstants.CONTEXT_CLICK
            HapticCue.CONFIRM,
            HapticCue.LAUNCH -> HapticFeedbackConstants.CONFIRM
            HapticCue.BUMP -> HapticFeedbackConstants.REJECT
            HapticCue.LONG_PRESS -> HapticFeedbackConstants.LONG_PRESS
        }
}
