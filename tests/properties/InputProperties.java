package town.aly.luma;

import static android.view.KeyEvent.*;

import static org.quicktheories.QuickTheory.qt;
import static org.quicktheories.generators.SourceDSL.*;

import java.util.List;

final class InputProperties {
    private record Sample(int hatX, int hatY, float x, float y) {}

    static void run(long seed, int cases) {
        // Hit both sides of the press and release thresholds. Keep the stick active under the hat.
        var stick =
                arbitrary()
                        .pick(0f, .43f, .44f, .45f, .65f, .66f, .67f, 1f)
                        .zip(booleans().all(), (magnitude, neg) -> neg ? -magnitude : magnitude);
        var hat = arbitrary().pick(0, 0, 0, 0, 1, -1);
        var sample = hat.zip(hat, stick, stick, Sample::new);
        qt().withFixedSeed(seed)
                .withExamples(cases)
                .forAll(lists().of(sample).ofSizeBetween(1, 48))
                .checkAssert(InputProperties::check);
    }

    private static void check(List<Sample> samples) {
        int held = 0;
        for (Sample s : samples) {
            int next = Pad.direction(s.hatX, s.hatY, s.x, s.y, held);
            int expected;
            if (s.hatY != 0) expected = s.hatY < 0 ? KEYCODE_DPAD_UP : KEYCODE_DPAD_DOWN;
            else if (s.hatX != 0) expected = s.hatX < 0 ? KEYCODE_DPAD_LEFT : KEYCODE_DPAD_RIGHT;
            else {
                // Pick the largest projection onto a cardinal direction, with vertical priority.
                int[] keys = {
                    KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT
                };
                float[] projections = {-s.y, s.y, -s.x, s.x};
                int best = 0;
                for (int i = 1; i < keys.length; i++)
                    if (projections[i] > projections[best]) best = i;
                expected = projections[best] >= (held == 0 ? .66f : .44f) ? keys[best] : 0;
            }
            if (next != expected)
                throw new AssertionError(
                        "held "
                                + held
                                + " sample "
                                + s
                                + " expected "
                                + expected
                                + " actual "
                                + next);
            held = next;
        }
        if (Pad.direction(0, 0, 0, 0, held) != 0) throw new AssertionError("stick release");
    }
}
