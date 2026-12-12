package town.aly.luma;

import static town.aly.luma.PlaySession.Destination.*;

import java.util.List;

public final class PlaySessionTest {
    public static void main(String[] args) {
        String game = "com.joeysretro.joey64";
        for (Platform system : Platform.values()) {
            boolean single =
                    switch (system) {
                        case DS, THREE_DS -> false;
                        case GAME_BOY, COLOR, ADVANCE, N64, NES, SNES -> true;
                    };
            assert PlaySession.supported(system, game) == single : system;
        }

        // The grid and the tray must both respect apps that take over the two displays.
        for (String dual :
                List.of(
                        "com.pokedaisy.app",
                        "com.seedlessds.app",
                        "io.github.rfandango.azahar",
                        "org.azahar_emu.azahar",
                        "org.citra.citra_emu",
                        "me.magnum.melonds",
                        "com.dsemu.drastic",
                        "rip.moth.cocoonshell",
                        "com.retroidpocket.dualscreen.assistant")) {
            assert !PlaySession.supported(null, dual) : dual;
            assert PlaySession.shortcut(game, dual, false) == LIBRARY : dual;
        }
        String app = "com.android.chrome";
        assert PlaySession.supported(null, app);
        assert PlaySession.shortcut(game, app, false) == LOWER;
        assert PlaySession.shortcut(game, app, true) == LIBRARY;
        assert PlaySession.shortcut(game, game, false) == ALREADY_RUNNING;
        assert PlaySession.shortcut(game, null, false) == LIBRARY; // Game or folder.

        assert PlaySession.elapsed(-1000).equals("0:00");
        assert PlaySession.elapsed(0).equals("0:00");
        assert PlaySession.elapsed(59_999).equals("0:59");
        assert PlaySession.elapsed(60_000).equals("1:00");
        assert PlaySession.elapsed(3_599_999).equals("59:59");
        assert PlaySession.elapsed(3_600_000).equals("1:00:00");
        assert PlaySession.elapsed(86_400_000).equals("24:00:00");
        System.out.println(
                "Companion launch policy, shortcut destinations and session timer passed");
    }
}
