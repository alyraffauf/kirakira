# Luma

A Kotlin launcher for dual-screen Android handhelds, including the **Retroid Pocket Duo Lite** and **AYN Thor**. Browse your library on the lower screen while the upper screen shows the selected folder, game artwork or achievement progress. Press **Select** to swap them.

<p align="center">
  <a href="docs/screenshots/home.webp"><img src="docs/screenshots/home.webp" width="48%" alt="Light Home on the Duo Lite. A Game Boy Color artwork carousel sits above the system folders, pinned game and app tray."></a>
  <a href="docs/screenshots/thor.webp"><img src="docs/screenshots/thor.webp" width="48%" alt="Dark Home on the AYN Thor. Game Boy Advance artwork sits above the first page of systems and the shortcut tray."></a>
</p>

<p align="center"><em>Home on the Duo Lite in Light mode and on the Thor in Dark mode. Each pair shows both screens at their original proportions.</em></p>

[Install](#install) · [Controls](#controls) · [User guide](docs/guide.md) · [Device measurements](BENCHMARKS.md) · [Android CI](https://github.com/alyraffauf/luma/actions/workflows/ci.yml)

## Make it yours

- **Arrange Home.** Pin a game beside its system, mix games and apps in a folder, or pick separate artwork for a folder’s tile and banner. Your eight-slot tray stays with you across pages.
- **Keep your library.** Luma discovers systems and players from ES-DE and reads its metadata, favorites and artwork. [Browse a game library](docs/screenshots/library.webp) or [set up PC shortcuts](docs/guide.md#pc-games). Local changes to your layout, favorites and history stay in Luma. Your ROMs and saves stay where they are.
- **Use both screens in a game.** Launch a single-screen game to put the timer, achievements, shortcuts and app drawer below it. Open an app on the lower screen or blank it with the moon. Dual-screen games keep both displays.
- **Choose a look.** Follow Android or choose Light or Dark. Pick a mint glow or corner marks for focus. The in-game companion always stays dark.

## Install

Luma requires Android 13 or newer. It uses each panel’s native resolution. With one display, Luma automatically shows the grid and tray there. Press **X** for game details. The separate artwork view and in-game companion need a second display.

### Download a test build

Open a successful [Android CI run on main](https://github.com/alyraffauf/luma/actions/workflows/ci.yml?query=branch%3Amain), download `luma-apk-<commit>` under **Artifacts**, and extract `luma.apk`. Each artifact is available for 14 days.

Each CI run generates a fresh signing key. Android will reject an in-place update over a local build or another CI run. To keep your settings across updates, build locally with the same signing key each time.

### Build locally

Build with JDK 21, Android SDK Platform 35, Build Tools 35.0.0, platform tools, Bash and `zip`. Set `ANDROID_HOME` to your SDK directory. The build targets JVM 17 and runs the Android SDK tools directly. The first run uses `curl` and `shasum` to cache the Kotlin compiler and standard library pinned in [kotlin.lock](kotlin.lock). Later builds can run offline.

```sh
./build.sh
adb devices
export ANDROID_SERIAL="<serial from adb devices>"
adb install -r build/luma.apk
adb shell am start --display 0 -n town.aly.luma/.Home
```

The first build creates a local signing key at `~/.android/luma-dev.keystore`. Keep it private and reuse it for in-place upgrades. No games, scraped artwork or emulators are bundled.

### Set up Luma

1. Keep games in their ES-DE system folders, such as `ROMs/roms/gba/`. Luma checks removable storage first, then internal storage. Install the [emulators and cores](docs/guide.md#library-and-launching) you use.
2. Grant **All files access** when prompted. After a sync, choose **Start → Settings → Rescan library**. ES-DE lists and artwork come from `ES-DE/gamelists/` and `ES-DE/downloaded_media/` on the card or internal storage.
3. To use Luma as your launcher, choose **Start → Settings → Choose Home app → Luma**. The same menu switches back to your previous launcher.
4. Optionally [connect RetroAchievements](docs/guide.md#retroachievements) on the device. Luma matches games locally and displays progress. Your emulator handles unlocks.

## Controls

| Input | Action |
| --- | --- |
| D-pad or left stick | Move between tiles. Go up for tools or down for the tray. |
| A / B | Open or place / go back or cancel |
| X / Y | Details / options, including favorites, pins and folders |
| L / R or L2 / R2 | Turn a page within the current collection |
| L3 / R3 | Apps / search |
| Select / Start | Swap screens / open the menu |

At a row’s edge, **Right** keeps the same row on the next page. At the end of a system it continues to the next system in Home order. **Left** reverses direction.

**Touch** a tile to preview it, tap again to open it, or hold for options. Swipe across the grid to turn pages or across the artwork to browse one title at a time. Tap the artwork for details.

**Screen readers** can navigate individual tiles, toolbar buttons, shortcuts and companion controls. Use **Preview** to change the artwork without starting a game. The device tests use Android UiAutomation. Spoken TalkBack output still needs verification. See [screen-reader actions](docs/guide.md#screen-readers) and [what’s been verified](tests/README.md#screen-reader-checks).

## Development

The app, regression tests, property suites and Android test client are written in Kotlin. Run `./test.sh` for host checks. The first run downloads checksum-pinned test dependencies using `curl` and `shasum`. The [testing guide](tests/README.md) covers replaying a seed, running checks on both displays and testing the companion.

See [design notes](DESIGN.md) for the rendering approach and [frame pacing](BENCHMARKS.md) for measurements and commands. Luma draws the grid and artwork independently and stops scheduling animation frames at rest.

## License

Luma is [MIT licensed](LICENSE.md). Its system artwork comes from the [SVG sources](art/systems/). Luma includes the [Kotlin standard library](https://github.com/JetBrains/kotlin) under [Apache 2.0](assets/Kotlin-Apache-2.0.txt) and uses [Phosphor Icons](https://github.com/phosphor-icons/core) under the [MIT license](assets/Phosphor-MIT.txt) and [Inter](https://github.com/google/fonts/tree/main/ofl/inter) under the [SIL Open Font License](assets/Inter-OFL.txt). The screenshots show game artwork from a local library. That artwork belongs to its respective owners.
