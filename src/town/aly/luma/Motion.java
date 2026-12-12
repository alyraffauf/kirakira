package town.aly.luma;

/** All curves start at zero and land exactly at one. No per-frame allocations. */
final class Motion {
    static float progress(long elapsed, int duration) {
        return Math.max(0, Math.min(1, elapsed / (float) duration));
    }

    static float spring(float t, float bounce) {
        float v = t - 1;
        return 1 + v * v * ((1 + bounce) * v + bounce);
    }

    static float smooth(float t) {
        return t * t * (3 - 2 * t);
    }

    static float peak(float t) {
        return 4 * t * (1 - t);
    }

    static float wave(float x, float y, float originX, float originY) {
        float a = x - originX, b = y - originY;
        return Math.min(80, (float) Math.sqrt(a * a + b * b) * .077f);
    }
}
