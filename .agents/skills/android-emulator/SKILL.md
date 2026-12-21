---
name: android-emulator
description: Build and exercise KiraKira changes live on a disposable dual-screen Android emulator with Nix and ADB. Use for launcher UI, controller navigation, display swaps, first-run flows, screenshots and device regressions.
---

# Test KiraKira live

Run from the checkout root on Apple Silicon macOS with Hypervisor.framework
or x86-64 Linux with read and write access to `/dev/kvm`. Nix with flakes
supplies the SDK, ADB, emulator and native API 35 image. Allow several GB
for the first run. Over SSH, run the build and ADB commands on the same
host. The headless emulator needs no display server or port forwarding.

## Pick a run

For a two-screen smoke test, run this command.

```sh
nix develop .#emulator -c ./tests/device/emulator.sh
```

It builds and signs this checkout, boots a fresh headless AVD, installs the
APK, opens Home and runs `./tests/device/run.sh swap`. Expect
`KiraKira accessibility passed` and exit 0. This checks that the grid and
Settings move between displays. Exercise the specific change too.

For live iteration, start a persistent terminal session with this command.
Send subsequent commands to that same session. End it with `exit`.

```sh
nix develop .#emulator -c ./tests/device/emulator.sh bash --norc -i
```

The helper runs any supplied command in place of the smoke test. It exports
`ANDROID_SERIAL` for ADB and the [device tests](../../../README.md#screen-reader-and-controller-checks).
Keep that target throughout the run. The AVD disappears when the command
exits. Screenshots and logs stay in the printed `$KIRAKIRA_OUT` under `build/`.

The emulator has file access and one empty Game Boy Advance placeholder for
library navigation. It cannot play the file. To test onboarding without the
placeholder or grant, prefix the live command with `KIRAKIRA_FIRST_RUN=1`.

## Drive and verify the change

Start with a concrete expectation. For example, opening Menu from Home
should show Quick controls selected on a fresh install. To reproduce without a
persistent terminal, run a command like this and inspect the saved PNGs.

```sh
nix develop .#emulator -c ./tests/device/emulator.sh bash -euc '
  ./tests/device/capture.sh home
  adb shell input keyevent KEYCODE_MENU
  sleep 1
  ./tests/device/capture.sh menu
'
```

Inside a live session, use the same commands directly. Check both images
after transitions settle. The primary panel is 1280×720. The grid starts
on the 1280×960 secondary panel and can move. A UI Automator dump of
the default display can miss the entire grid.

- Send controller events with `adb shell input keyevent KEYCODE_DPAD_RIGHT`,
  `KEYCODE_BUTTON_A`, `KEYCODE_BACK` or `KEYCODE_BUTTON_SELECT` (swap).
- Take coordinates from the current PNG. For example, with the default
  Menu on the secondary panel, `adb shell input -d "$SECONDARY_DISPLAY" tap 1070 714`
  opens Settings. Use `-d 0` for primary taps. The capture helper resolves
  the separate SurfaceFlinger ID for screenshots.
- Check focus with `adb shell dumpsys window | grep mCurrentFocus` and
  crashes with `adb logcat -b crash -d`. The runner saves final images and
  logcat even when the test command fails.
- Use `./tests/device/run.sh swap` from unobstructed Home for an assertion
  across both panels. Check the README prerequisites before picking other
  scenarios. The stock image may have too few apps for paging tests.

After editing, rebuild and relaunch inside the session to retain app state.

```sh
./build.sh && adb install -r --no-incremental build/kirakira.apk &&
  adb shell am start -S -W --display 0 -n town.aly.kirakira/.Home
```

If boot fails, check the printed `emulator.log` and run
`nix develop .#emulator -c emulator -accel-check`. Report the action,
observed result, and any remaining hardware-specific gaps such as physical
controller focus or vendor Home behavior.
