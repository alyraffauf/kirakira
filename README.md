# KiraKira idle frames

Each link opens an original PNG from the Nix Android emulator. Times are file save times in seconds from the start of each sequence. The last column counts pixels with any RGB change between consecutive full frames.

Scene | First frame | Second frame | Third frame | Changed pixels
--- | --- | --- | --- | ---
single before | [0.00 s](single-before-1.png) | [1.21 s](single-before-2.png) | [2.42 s](single-before-3.png) | 719, 712
single after | [0.00 s](single-after-1.png) | [1.19 s](single-after-2.png) | [2.37 s](single-after-3.png) | 0, 0
single enabled | [0.00 s](single-enabled-1.png) | [1.19 s](single-enabled-2.png) | [2.39 s](single-enabled-3.png) | 715, 711
dual before | [0.00 s](dual-before-1.png) | [1.17 s](dual-before-2.png) | [2.32 s](dual-before-3.png) | 1029, 1025
dual after | [0.00 s](dual-after-1.png) | [1.13 s](dual-after-2.png) | [2.24 s](dual-after-3.png) | 0, 0
dual enabled | [0.00 s](dual-enabled-1.png) | [1.12 s](dual-enabled-2.png) | [2.25 s](dual-enabled-3.png) | 1041, 1027

Before uses ce52efe. After uses 9e1df61. Enabled uses 9e1df61 with **Settings → Appearance → Seasonal effects** turned on.

The [fresh install](setting-default.png) starts with effects off. [Turning them on](setting-enabled.png) restores starlight. Installing the new APK over the baseline with `adb install -r` preserved both explicit choices.

Saved choice | Before update | After update
--- | --- | ---
Off | [Appearance](old-disabled.png) | [Appearance](updated-disabled.png)
On | [Appearance](old-enabled.png) | [Appearance](updated-enabled.png)

## Reproduce the comparison

1. Build each revision with `nix develop -c ./build.sh`. Use the Nix Android SDK with Emulator 37.3.10, adb 37.0.3, and Android 15 API 35 default arm64-v8a image revision 2. Set the primary screen to 1280×720 at 240 dpi, with SwiftShader, 2 cores, and 2 GB RAM.
2. Put a text file containing `demo` and a newline at each of `/sdcard/ROMs/gb/Lantern.gb`, `/sdcard/ROMs/gba/Meadow.gba`, and `/sdcard/ROMs/nes/Comet.nes`. These placeholders populate the launcher. No games run.
3. Start each APK with clean app data and file access granted. Leave KiraKira Light and the medium grid in place. Wait for Home to settle with GB selected. Use `adb exec-out screencap -p` three times with a one-second pause after each capture.
4. Add the lower display with `adb emu multidisplay add 1 960 720 200 0`. Wait three seconds and capture the primary screen again. It now shows the upper Game Boy preview. Remove the lower display with `adb emu multidisplay del 1`.
5. On the new APK, turn on Seasonal effects and repeat both sequences. Compare decoded RGB values at each pixel. The clock can change between sequences. Each sequence here fits within one minute on the clock.
