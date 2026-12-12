package town.aly.luma;

/** The slider is the awake level. Dimming and blanking never write to Android's setting. */
final class ScreenLevels {
    static final int MIN_PERCENT = 2;
    private float level;
    private boolean linked;
    private final boolean autoDim;
    private boolean idle = true;

    ScreenLevels(float initial, boolean linked, boolean autoDim) {
        level = initial;
        this.linked = linked;
        this.autoDim = autoDim;
    }

    // Android's primary setting spans 1..255. Window brightness spans 0..1.
    static float primaryLevel(int brightness) {
        return Math.min(1, Math.max(.01f, (brightness - 1) / 254f));
    }

    float level() {
        return level;
    }

    boolean linked() {
        return linked;
    }

    void link(boolean enabled, float top) {
        linked = enabled;
        follow(top);
    }

    void follow(float top) {
        if (linked) level = top;
    }

    void idle(boolean value) {
        idle = value;
    }

    float bottom(boolean black) {
        if (black) return .01f;
        if (idle && autoDim) return Math.min(level, Math.max(.01f, Math.min(.12f, level * .32f)));
        return level;
    }

    /** Only deliberate slider movement can request a change to the primary display. */
    int slide(float value) {
        idle = false;
        level = Math.max(MIN_PERCENT / 100f, Math.min(1f, value));
        if (!linked) return -1;
        int brightness = 1 + Math.round(level * 254);
        level = primaryLevel(brightness);
        return brightness;
    }
}
