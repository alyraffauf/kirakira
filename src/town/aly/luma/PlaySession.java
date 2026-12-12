package town.aly.luma;

import java.util.Locale;
import java.util.Set;

/** Single-screen policy and elapsed awake time, independent of Home's grid position. */
final class PlaySession {
    private static final Set<String> BOTH =
            Set.of(
                    "com.seedlessds.app",
                    "com.pokedaisy.app",
                    "io.github.rfandango.azahar",
                    "org.azahar_emu.azahar",
                    "org.citra.citra_emu",
                    "me.magnum.melonds",
                    "com.dsemu.drastic",
                    "rip.moth.cocoonshell",
                    "com.retroidpocket.dualscreen.assistant");

    static boolean supported(Platform platform, String pkg) {
        return platform != Platform.DS && platform != Platform.THREE_DS && !BOTH.contains(pkg);
    }

    enum Destination {
        LIBRARY,
        LOWER,
        ALREADY_RUNNING
    }

    static Destination shortcut(String running, String target, boolean dual) {
        if (target == null || dual || !supported(null, target)) return Destination.LIBRARY;
        return target.equals(running) ? Destination.ALREADY_RUNNING : Destination.LOWER;
    }

    static String elapsed(long millis) {
        long seconds = Math.max(0, millis / 1000);
        if (seconds < 3600)
            return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
        return String.format(
                Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }
}
