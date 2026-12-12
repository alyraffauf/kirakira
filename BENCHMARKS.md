# Frame pacing on the Retroid Pocket Duo Lite

## Luma 0.5.4

With **All games** on the lower display, `./bench.sh 32 0.035` sent 32 Right presses. Android marked 3 of 295 frames as janky (1.02%). The 95th percentile frame completion time was 38 ms. The last 115 presentation intervals averaged 60.05 FPS with no gap over 25 ms. The artwork surface updated 32 times.

The app was running at native resolution in System appearance with Glow focus. The accessibility test client had been removed and TalkBack was absent. The installed APK matched the local build, SHA-256 `0aa7e03386a73ba65c9ff4874d7dce1c4380b1158a51f99263b0dc9c1271906b`. This short run measures ordinary browsing. It cannot establish sustained performance or performance with a screen reader active.

## Reproduce a run

Choose the device with `ANDROID_SERIAL`, enable Android animations and open a grid with at least two pages. Run the commands again after swapping displays with Select.

```sh
./bench.sh 12 0.16
./bench.sh 32 0.035
```

The script saves captures under `build/browse.*`. The delay follows each input command, which also takes time. Android reports frame and jank counts for the full run but retains only a rolling window of presentation timestamps. Gaps in that window include any deliberately idle time. KiraKira updates artwork separately from the grid.

## Earlier measurements on Luma 0.3.1

The installed APK and the local build at the time of the benchmark shared SHA-256 digest `d2158e5abfdbfe3ff961a9f4f8d0b788da5060a8e2cb3d2faf1bfb02df0ae0e4`. The 1920 × 1080 and 1280 × 960 displays ran at their native 60 Hz modes with animations enabled. These measurements used the initial 0.3.1 build before the property-test fixes, with the full system names, System appearance in dark mode, Glow focus, the four-app tray, tile highlights, folder and page motion, cover preloading and artwork zoom.

| Grid | Right presses | Delay (ms) | Frames | Late | 95th percentile (ms) | Grid FPS, last 115 intervals | Capture |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| Home, lower | 8 | 320 | 201 | 0 | 14 | 60.05 | browse.cOo1wo |
| Home, lower | 32 | 35 | 269 | 1 | 21 | 60.05 | browse.c3y7V3 |
| All games, lower | 96 | 35 | 779 | 2 | 31 | 60.05 | browse.ZXzWIS |
| All games, upper | 12 | 160 | 199 | 1 | 23 | 60.05 | browse.jWBnlV |
| All games, upper | 32 | 35 | 266 | 1 | 12 | 60.05 | browse.eYe9bb |

Android marked 5 of 1,714 frames as janky (0.29%). Across the five retained samples there were no presentation intervals over 25 ms. The full-run counters include frames outside those samples. A separate 2.5-second idle check recorded zero new frames. Android can queue rendering work across multiple refresh periods, so the 95th percentile of frame completion time can exceed the time between visible frames.

The benchmark injects directional keys. Each delay comes after the input command finishes. The script reads Android's full-run counters and filters invalid presentation times in the rolling frame history. Artwork updates are counted separately because that display reuses one completed image during a zoom. Recording was off during measurement.

The results cover short browsing sessions. They cannot establish a guaranteed 60 FPS lock under different temperatures, background sync or power profiles. The raw frame data is under the local build directory. See [Reproduce a run](#reproduce-a-run) for the commands.
