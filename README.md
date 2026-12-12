# KiraKira

A fast, lightweight Kotlin launcher for dual-screen Android handhelds like the **Retroid Pocket Duo Lite** and **AYN Thor**.

Browse your library on the lower display while the upper display shows folder carousels, game artwork, and achievement progress. Press **Select** to swap displays.

<p align="center">
  <a href="docs/screenshots/home.webp"><img src="docs/screenshots/home.webp" width="48%" alt="KiraKira Light on the Retroid Pocket Duo Lite, showing the Game Boy Color gallery, themed top status pills, system folders, and shortcut tray."></a>
  <a href="docs/screenshots/thor.webp"><img src="docs/screenshots/thor.webp" width="48%" alt="KiraKira Dark on the AYN Thor, showing the PlayStation 2 cover fan with ambient wash, themed obsidian status pills, system folders, and shortcut tray."></a>
</p>

<p align="center"><em>Duo Lite in KiraKira Light and AYN Thor in KiraKira Dark, captured at native proportions. <a href="docs/screenshots/library.webp">View a game folder.</a></em></p>

<p align="center">
  <a href="#themes">Themes</a> ·
  <a href="#install">Install</a> ·
  <a href="#controls">Controls</a> ·
  <a href="docs/guide.md">User guide</a> ·
  <a href="BENCHMARKS.md">Benchmarks</a> ·
  <a href="#development">Development</a>
</p>

## Highlights

- **Reads your ES-DE library.** KiraKira discovers systems, emulators, metadata, favorites, and artwork from ES-DE on removable or internal storage, and supports [PC shortcuts](docs/guide.md#pc-games). Your ROMs and saves stay untouched.
- **Built for two screens.** Single-screen games open an in-game lower companion with a session timer, RetroAchievements progress, pinned shortcuts, an app drawer, and screen dimming or blanking. Dual-screen games keep both displays.
- **Yours to arrange.** Pin games beside systems, build mixed folders of games and apps, pick custom folder tiles and banners, and keep up to eight shortcuts in the bottom tray.
- **Fast and quiet.** KiraKira renders the grid and artwork independently, decodes covers off both UI paths, and stops scheduling frames at rest.

## Themes

Pick **System**, **Light**, or **Dark** under **Settings → Appearance**, then assign separate Light and Dark palettes from **KiraKira** and the four seasonal [Madoromi](https://madoromi.moonwit.ch/#palettes) palettes (10 themes total), paired with **Glow** or **Corner** focus. Surfaces, backdrops, top status pills, battery meters, folder accents, focus halos, and menus all follow the active palette.

<p align="center">
  <a href="docs/screenshots/theme-haru-day.webp"><img src="docs/screenshots/theme-haru-day.webp" width="48%" alt="Madoromi Haru (Day) theme on the Retroid Pocket Duo Lite, showing sakura washi surfaces, rose status pills, and the Game Boy gallery."></a>
  <a href="docs/screenshots/theme-natsu-day.webp"><img src="docs/screenshots/theme-natsu-day.webp" width="48%" alt="Madoromi Natsu (Day) theme on the Retroid Pocket Duo Lite, showing sky-blue status pills with RetroAchievements count inside the Nintendo 3DS folder."></a>
</p>

<p align="center">
  <a href="docs/screenshots/theme-aki-night.webp"><img src="docs/screenshots/theme-aki-night.webp" width="48%" alt="Madoromi Aki (Night) theme on the Retroid Pocket Duo Lite, showing warm espresso surfaces, amber status pills, and golden focus halo on Game Boy Advance."></a>
  <a href="docs/screenshots/theme-fuyu-night.webp"><img src="docs/screenshots/theme-fuyu-night.webp" width="48%" alt="Madoromi Fuyu (Night) theme on the Retroid Pocket Duo Lite, showing deep indigo surfaces, wisteria status pills, and lavender focus halo on SNES."></a>
</p>

<p align="center"><em>Top: Madoromi Haru (Day) and Madoromi Natsu (Day). Bottom: Madoromi Aki (Night) and Madoromi Fuyu (Night).</em></p>

## Install

KiraKira runs on Android 13 or newer. On single-screen devices, KiraKira shows the grid and tray on the main display and opens game details on **X**.

### Download an APK

Each [GitHub Release](https://github.com/alyraffauf/kirakira/releases) includes a signed **`kirakira.apk`** under **Assets**. Install it directly. Until the first release, use a development build below.

### Download a development build

Open a green [Android CI run on main](https://github.com/alyraffauf/kirakira/actions/workflows/ci.yml?query=branch%3Amain), download **`kirakira-apk-<commit>`** (kept for 14 days), and install `kirakira.apk`. Skip `signing-input`, which contains the unsigned intermediate build.

Releases and `main` builds since [4127eb3](https://github.com/alyraffauf/kirakira/commit/4127eb33d365f9c40e6d83e40dcb8b7dc9bd5412) share a signing certificate. You can install updates over a matching KiraKira build and keep your settings.

Older CI builds, `kirakira-preview-<commit>` artifacts, and local builds signed with a different key cannot switch to the main build in place. Uninstalling KiraKira clears its settings.

### Build locally

You need JDK 21, Android SDK Platform 35, Build Tools 35.0.0, Android platform tools, Bash, and `zip`, with `ANDROID_HOME` pointing to your SDK. The first run downloads the pinned Kotlin toolchain in [kotlin.lock](kotlin.lock). Later builds work offline.

```sh
./build.sh
adb install -r build/kirakira.apk
adb shell am start --display 0 -n town.aly.kirakira/.Home
```

The first build creates a local signing key at `~/.android/kirakira-dev.keystore`. Keep it to update in place. No games, artwork, or emulators are bundled.

### First launch

1. Place ROMs in ES-DE folders such as `ROMs/roms/gba/` (removable storage is checked before internal storage) and install your [emulators](docs/guide.md#library-and-launching).
2. Grant **All files access** when prompted. After adding games or scraping ES-DE media, run **Start → Settings → Rescan library**.
3. To set KiraKira as your launcher, open **Start → Settings → Choose Home app → KiraKira**.
4. Optionally [sign in to RetroAchievements](docs/guide.md#retroachievements) on the device.

## Controls

| Input | Action |
| --- | --- |
| D-pad or left stick | Move focus. Push up for tools or down for the tray. |
| **A** / **B** | Open or place / go back or cancel |
| **X** / **Y** | Details / options (favorites, pins, folders, move) |
| **L** / **R** or **L2** / **R2** | Turn pages |
| **L3** / **R3** | Apps / search |
| **Select** / **Start** | Swap displays / open menu |

Moving past a row edge keeps the same row on the next page and flows across systems in Home order.

With **touch**, tap a tile to select it, tap again to open it, or hold for options. Swipe across the grid to turn pages, swipe across the upper artwork to step one title at a time, and tap the artwork for details. KiraKira also exposes individual tiles, toolbar buttons, tray shortcuts, and companion controls to [screen readers](docs/guide.md#screen-readers).

## Development

Run `./test.sh` for host tests. To replay a property failure, run the command printed for that suite on the failing revision, for example `SEED=31415926 CASES=20000 ./test.sh --properties navigation`. The [benchmarks](BENCHMARKS.md) cover frame pacing on hardware.

Use `./art/render.sh` with resvg 0.50 to refresh [system portraits](art/systems/). Add `--check` to compare the packaged images without changing them.

### Screen reader checks

Build and install KiraKira locally, authorize USB debugging and set `ANDROID_SERIAL` to the handheld. The [test client](tests/device/run.sh) installs temporarily and needs at least two pages of apps.

- Run `./tests/device/run.sh home` from Home with no dialog open and at least two tiles on the current Apps page. Repeat after swapping displays with **Select**.
- Launch a single-screen app such as Clock and run `./tests/device/run.sh companion` with the lower screen awake.

The client checks Android accessibility actions and bounds. Spoken labels, focus order across displays and controller focus in the game still need a person to check them.

### Publish a release

1. Set `android:versionName` in [AndroidManifest.xml](AndroidManifest.xml) to the release version and increment `android:versionCode` for each update. Push the commit to `main`.
2. To rehearse, run [Release APK](https://github.com/alyraffauf/kirakira/actions/workflows/release.yml) manually on `main` with the candidate tag, such as `v0.6.0`. This checks the signed APK and saves a workflow artifact without creating a tag or release.
3. To publish, push a new `vMAJOR.MINOR.PATCH` tag on the tested commit. For example, if `HEAD` is the tested commit for 0.6.0, run `git tag -a v0.6.0 -m "KiraKira 0.6.0"` followed by `git push origin refs/tags/v0.6.0`.

The workflow waits for Android CI on that exact commit, checks the signing certificate, package name, and version, then publishes the same APK with its SHA-256 checksum in the release notes. Tag within the 14-day CI artifact window. If the artifact expires, rerun Android CI for the same commit before retrying.

## License

KiraKira is [MIT licensed](LICENSE.md). System portraits come from [art/systems/](art/systems/). Bundled third-party assets: [Kotlin standard library](https://github.com/JetBrains/kotlin) ([Apache 2.0](assets/Kotlin-Apache-2.0.txt)), [Phosphor Icons](https://github.com/phosphor-icons/core) ([MIT](assets/Phosphor-MIT.txt)), and [Inter](https://github.com/google/fonts/tree/main/ofl/inter) ([OFL](assets/Inter-OFL.txt)). Screenshot artwork belongs to its respective owners.
