# KiraKira idle frames

Each link opens an original PNG from the Nix Android emulator. Times are file save times in seconds from the start of each sequence. The last column counts pixels with any RGB change between consecutive full frames.

Scene | First frame | Second frame | Third frame | Changed pixels
--- | --- | --- | --- | ---
single before | [0.00 s](single-before-1.png) | [1.29 s](single-before-2.png) | [2.57 s](single-before-3.png) | 727, 715
single after | [0.00 s](single-after-1.png) | [1.21 s](single-after-2.png) | [2.41 s](single-after-3.png) | 711, 701
single disabled | [0.00 s](single-disabled-1.png) | [1.18 s](single-disabled-2.png) | [2.35 s](single-disabled-3.png) | 0, 0
dual before | [0.00 s](dual-before-1.png) | [1.22 s](dual-before-2.png) | [2.49 s](dual-before-3.png) | 1053, 1055
dual after | [0.00 s](dual-after-1.png) | [1.13 s](dual-after-2.png) | [2.29 s](dual-after-3.png) | 1028, 1042
dual disabled | [0.00 s](dual-disabled-1.png) | [1.12 s](dual-disabled-2.png) | [2.22 s](dual-disabled-3.png) | 0, 0
unplug before | [0.00 s](unplug-before-1.png) | [1.21 s](unplug-before-2.png) | [2.43 s](unplug-before-3.png) | 0, 0
unplug after | [0.00 s](unplug-after-1.png) | [1.18 s](unplug-after-2.png) | [2.37 s](unplug-after-3.png) | 718, 699
unplug disabled | [0.00 s](unplug-disabled-1.png) | [1.18 s](unplug-disabled-2.png) | [2.36 s](unplug-disabled-3.png) | 0, 0
toggle off | [0.00 s](toggle-off-1.png) | [1.18 s](toggle-off-2.png) | [2.37 s](toggle-off-3.png) | 0, 0

Before uses ce52efe. After uses bcdb393. Both builds enable effects by default. Disabled uses bcdb393 with **Settings → Appearance → Seasonal effects** turned off.

The [fresh install](setting-default.png) starts with effects on. [Turning them off](setting-disabled.png) stops starlight. Installing the new APK over the baseline with `adb install -r` preserved both explicit choices.

Saved choice | Before update | After update
--- | --- | ---
Off | [Appearance](old-disabled.png) | [Appearance](updated-disabled.png)
On | [Appearance](old-enabled.png) | [Appearance](updated-enabled.png)

## Reproduce the comparison

1. Build each revision with `nix develop -c ./build.sh`. Use the Nix Android SDK with Emulator 37.3.10, adb 37.0.3, and Android 15 API 35 default arm64-v8a image revision 2. Set the primary screen to 1280×720 at 240 dpi, with SwiftShader, 2 cores, and 2 GB RAM.
2. Put a text file containing `demo` and a newline at each of `/sdcard/ROMs/gb/Lantern.gb`, `/sdcard/ROMs/gba/Meadow.gba`, and `/sdcard/ROMs/nes/Comet.nes`. These placeholders populate the launcher. No games run.
3. Start each APK with clean app data and file access granted. Leave KiraKira Light and the medium grid in place. Wait for Home to settle with GB selected. Use `adb exec-out screencap -p` three times with a one-second pause after each capture.
4. Add the lower display with `adb emu multidisplay add 1 960 720 200 0`. Wait three seconds and capture the primary screen again. It now shows the upper Game Boy preview. Remove the lower display with `adb emu multidisplay del 1`.
5. After removing the display, capture the single screen again without opening Settings. These are the unplug frames. Repeat with Seasonal effects off. The disabled sequences use a saved opt-out from the baseline. Compare decoded RGB values at each pixel. The clock can change between sequences. Each sequence here fits within one minute on the clock.
