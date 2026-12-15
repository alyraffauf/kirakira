package town.aly.kirakira

import android.view.KeyEvent.*
import org.quicktheories.QuickTheory.qt
import org.quicktheories.generators.SourceDSL.*

object InputProperties {
    private data class Sample(val hatX: Int, val hatY: Int, val x: Float, val y: Float)

    private data class TriggerSample(val left: Float, val right: Float)

    fun run(seed: Long, cases: Int) {
        // Hit both sides of the press and release thresholds. Keep the stick active under the hat.
        val stick =
            arbitrary()
                .pick(0f, .43f, .44f, .45f, .65f, .66f, .67f, 1f)
                .zip(booleans().all(), { magnitude, neg -> (if (neg) -magnitude else magnitude) })
        val hat = arbitrary().pick(0, 0, 0, 0, 1, -1)
        val sample = hat.zip(hat, stick, stick, ::Sample)
        qt()
            .withFixedSeed(seed)
            .withExamples(cases)
            .forAll(lists().of(sample).ofSizeBetween(1, 48))
            .checkAssert(InputProperties::check)

        val axis = arbitrary().pick(-0.1f, 0f, .24f, .25f, .26f, .40f, .54f, .55f, .56f, 1f)
        val triggers = axis.zip(axis, ::TriggerSample)
        qt()
            .withFixedSeed(seed + 1L)
            .withExamples(cases)
            .forAll(lists().of(triggers).ofSizeBetween(1, 48))
            .checkAssert(InputProperties::checkTriggers)
    }

    private fun checkTriggers(samples: List<TriggerSample>) {
        var active = 0
        for (s in samples) {
            val next = Pad.triggerDirection(s.left, s.right, active)
            val l = if (s.left > 0f) s.left else 0f
            val r = if (s.right > 0f) s.right else 0f
            val expected =
                when (active) {
                    -1 ->
                        when {
                            l >= Pad.TRIGGER_RELEASE -> -1
                            r >= Pad.TRIGGER_PRESS -> 1
                            else -> 0
                        }
                    1 ->
                        when {
                            r >= Pad.TRIGGER_RELEASE -> 1
                            l >= Pad.TRIGGER_PRESS -> -1
                            else -> 0
                        }
                    else ->
                        when {
                            l >= Pad.TRIGGER_PRESS && r >= Pad.TRIGGER_PRESS ->
                                when {
                                    l > r -> -1
                                    r > l -> 1
                                    else -> 0
                                }
                            l >= Pad.TRIGGER_PRESS -> -1
                            r >= Pad.TRIGGER_PRESS -> 1
                            else -> 0
                        }
                }
            if (next != expected) {
                throw AssertionError(
                    "active $active sample $s expected $expected actual $next"
                )
            }
            active = next
        }
        if (Pad.triggerDirection(0f, 0f, active) != 0) {
            throw AssertionError("trigger release")
        }
    }

    private fun check(samples: List<InputProperties.Sample>) {
        var held = 0
        for (s in samples) {
            val next = Pad.direction(s.hatX.toFloat(), s.hatY.toFloat(), s.x, s.y, held)
            var expected: Int
            if (s.hatY != 0) {
                expected = (if (s.hatY < 0) KEYCODE_DPAD_UP else KEYCODE_DPAD_DOWN)
            } else if (s.hatX != 0) {
                expected = (if (s.hatX < 0) KEYCODE_DPAD_LEFT else KEYCODE_DPAD_RIGHT)
            } else {
                // Pick the largest projection onto a cardinal direction, with vertical priority.
                val keys: IntArray =
                    intArrayOf(
                        KEYCODE_DPAD_UP,
                        KEYCODE_DPAD_DOWN,
                        KEYCODE_DPAD_LEFT,
                        KEYCODE_DPAD_RIGHT,
                    )
                val projections: FloatArray = floatArrayOf(-s.y, s.y, -s.x, s.x)
                var best = 0
                for (i in 1 until keys.size) {
                    if (projections[i] > projections[best]) {
                        best = i
                    }
                }
                expected =
                    (if (projections[best] >= ((if (held == 0) .66f else .44f))) keys[best] else 0)
            }
            if (next != expected) {
                throw AssertionError(
                    "held " + held + " sample " + s + " expected " + expected + " actual " + next
                )
            }
            held = next
        }
        if (Pad.direction(0f, 0f, 0f, 0f, held) != 0) {
            throw AssertionError("stick release")
        }
    }
}
