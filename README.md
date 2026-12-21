<h1 align="center">
  <img src="docs/kirakira.png" width="112" height="112" alt="A winking pink handheld with cat ears and a pixel heart"><br>
  KiraKira
</h1>

A fast, lightweight Kotlin launcher for dual-screen Android handhelds like the **Retroid Pocket Duo Lite** and **AYN Thor**.

Browse your library on the lower display while the upper display shows folder carousels, game artwork, and achievement progress. Press **Select** to swap displays.

<p align="center">
  <a href="docs/screenshots/home-dark.webp"><img src="docs/screenshots/home-dark.webp" width="520" alt="KiraKira Dark with Nintendo DS selected on the lower screen and its cover gallery above."></a>
</p>

<p align="center">
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22town.aly.kirakira%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Falyraffauf%2Fkirakira%22%2C%22author%22%3A%22alyraffauf%22%2C%22name%22%3A%22KiraKira%22%7D"><img src="docs/install/obtainium.png" width="184" alt="Get KiraKira on Obtainium"></a>
  <a href="https://github.com/alyraffauf/kirakira/releases/latest/download/kirakira.apk"><img src="docs/install/download.svg" width="184" alt="Download the latest stable APK"></a>
</p>

<p align="center"><em>Home on the Retroid Pocket Duo Lite. <a href="docs/screenshots/library.webp">See a game folder on the AYN Thor.</a> Each screenshot preserves both displays’ native proportions.</em></p>

<p align="center">
  <a href="#in-game-companion">Companion</a> ·
  <a href="#settings">Settings</a> ·
  <a href="#themes">Themes</a> ·
  <a href="#install">Install</a> ·
  <a href="#controls">Controls</a> ·
  <a href="docs/guide.md">User guide</a> ·
  <a href="#development">Development</a>
</p>

## Highlights

- **Reads your ES-DE library.** KiraKira discovers systems, emulators, metadata, favorites, and artwork from ES-DE on removable or internal storage, and supports [PC shortcuts](docs/guide.md#pc-games). Your ROMs and saves stay untouched.
- **Built for two screens.** Single-screen games leave the lower display free for the companion. Dual-screen games keep both displays.
- **Yours to arrange.** Pin games beside systems, build mixed folders of games and apps, pick custom folder tiles and banners, and keep up to eight shortcuts in the bottom tray.
- **Fast and quiet.** KiraKira renders the grid and artwork independently, decodes covers off both UI paths, and stops scheduling frames at rest.

## In-game companion

While you play on the upper screen, the [companion](docs/guide.md#in-game-companion) keeps your session timer, RetroAchievements progress, and pinned shortcuts within reach. Tap **Apps** or swipe up to open the app drawer without covering the game.

<p align="center">
  <a href="docs/screenshots/companion.webp"><img src="docs/screenshots/companion.webp" width="48%" alt="Donkey Kong Country on the AYN Thor with game artwork, a session timer, and pinned shortcuts below."></a>
  <a href="docs/screenshots/companion-apps.webp"><img src="docs/screenshots/companion-apps.webp" width="48%" alt="Donkey Kong Country continues on the Thor’s upper screen with the companion’s app drawer open below."></a>
</p>

Press **Home** to suspend a game. Select its tile with the green dot and press **A** to resume (**B** if swapped), or tap the game’s name at the top of the screen to open [Now playing](docs/guide.md#now-playing-and-quick-kill).

<p align="center">
  <a href="docs/screenshots/library.webp"><img src="docs/screenshots/library.webp" width="48%" alt="The Thor’s SNES folder with a green dot on Donkey Kong Country and a prompt to press A to resume."></a>
  <a href="docs/screenshots/now-playing.webp"><img src="docs/screenshots/now-playing.webp" width="48%" alt="Now playing on the Thor with Donkey Kong Country selected and controls to resume or close it."></a>
</p>

## Settings

Tap the gear on Home or press **Start → Settings**. On dual-screen devices, move between tiles and rows to preview the selection on the other screen. **Library** shows scanned games, systems and folders. **Achievements** shows saved progress and the latest unlock dates by game after you sync. **System** shows the device model, display assignments and software versions.

In **Appearance**, highlight a wallpaper to see it or toggle **Seasonal effects** to preview the current theme’s animation. To try a different palette, open **Light theme** or **Dark theme** and highlight a palette. Press **A** to apply it or **B** to go back.

<p align="center">
  <a href="docs/screenshots/settings.webp"><img src="docs/screenshots/settings.webp" width="48%" alt="Six Settings tiles on the Thor’s lower screen with an Appearance preview above."></a>
  <a href="docs/screenshots/appearance.webp"><img src="docs/screenshots/appearance.webp" width="48%" alt="Appearance on the Thor with Dark theme selected and a Haru Night preview above."></a>
</p>

## Themes

Pick **System**, **Light**, or **Dark** under **Settings → Appearance**. Choose your light and dark themes separately. The 10 themes include [KiraKira Light](docs/screenshots/home.webp), [KiraKira Dark](docs/screenshots/home-dark.webp), and day and night versions of the four seasonal [Madoromi](https://madoromi.moonwit.ch/#palettes) palettes. The status pills, toolbar and dock share the theme’s tint. Glow highlights the current selection.

<p align="center">
  <a href="docs/screenshots/theme-haru-day.webp"><img src="docs/screenshots/theme-haru-day.webp" width="48%" alt="Haru Day with a pink toolbar and dock below the Game Boy gallery."></a>
  <a href="docs/screenshots/theme-natsu-day.webp"><img src="docs/screenshots/theme-natsu-day.webp" width="48%" alt="Natsu Day with a blue glow around Mario Kart: Super Circuit in the Game Boy Advance folder."></a>
</p>

<p align="center">
  <a href="docs/screenshots/theme-aki-night.webp"><img src="docs/screenshots/theme-aki-night.webp" width="48%" alt="Aki Night with amber status pills and a golden glow around NiGHTS into Dreams in the Sega Saturn folder."></a>
  <a href="docs/screenshots/theme-fuyu-night.webp"><img src="docs/screenshots/theme-fuyu-night.webp" width="48%" alt="Fuyu Night with an indigo toolbar and a lavender glow around SNES."></a>
</p>

<p align="center"><em>The top row shows Haru Day and Natsu Day on the Duo Lite. The bottom row shows Aki Night and Fuyu Night on the Thor.</em></p>

## Install

KiraKira runs on Android 13 or newer. On single-screen devices, KiraKira shows the grid and tray on the main display and opens game details on **X**.

### Install and update with Obtainium

Tap **Get it on Obtainium** above and confirm the import. On a computer, scan the code with your Android device. [Obtainium](https://obtainium.imranr.dev/) tracks stable GitHub releases with the default settings.

<details>
<summary>Show the Obtainium QR code</summary>

<img src="docs/install/obtainium-qr.png" width="207" alt="Scan to import KiraKira into Obtainium">

</details>

To add KiraKira manually, open **Add App** in Obtainium and paste the repository URL.

```text
https://github.com/alyraffauf/kirakira
```

### Install directly

[Download the latest signed APK](https://github.com/alyraffauf/kirakira/releases/latest/download/kirakira.apk) or [read the release notes](https://github.com/alyraffauf/kirakira/releases/latest). Open `kirakira.apk` on your handheld. To update manually, install the new APK over your existing copy.

<details>
<summary>Verify the app and signing certificate</summary>

The package ID is `town.aly.kirakira`. The SHA-256 fingerprint of the signing certificate stays the same across releases.

```text
F3:C0:F1:CD:2C:9B:F5:42:10:4F:B5:2C:0D:4B:1C:52:24:14:04:64:8F:5B:01:8A:E1:0F:5B:FC:81:27:40:8F
```

Each release also lists a SHA-256 checksum for that specific APK.

</details>

### Development builds

<details>
<summary>Test unreleased changes from Android CI</summary>

Open a green [Android CI run on main](https://github.com/alyraffauf/kirakira/actions/workflows/ci.yml?query=branch%3Amain), download **`kirakira-apk-<commit>`** (kept for 14 days), and install `kirakira.apk`. Skip `signing-input`, which contains the unsigned intermediate build.

Releases and `main` builds since [4127eb3](https://github.com/alyraffauf/kirakira/commit/4127eb33d365f9c40e6d83e40dcb8b7dc9bd5412) share a signing certificate. You can install updates over a matching KiraKira build and keep your settings.

Older CI builds, `kirakira-preview-<commit>` artifacts, and local builds signed with a different key cannot switch to the main build in place. Uninstalling KiraKira clears its settings.

If your development build is ahead of the latest release, wait for a newer stable version before switching back.

</details>

### Build locally

On x86-64 Linux or Apple Silicon macOS, run `nix develop` from the repository root. The [development shell](nix/dev-shell.nix) provides JDK 21, Android SDK Platform 35, Build Tools 35.0.0, platform tools, Bash, and `zip`.

If you supply those tools yourself, the [build scripts](android.sh) look for `ANDROID_HOME`, then `ANDROID_SDK_ROOT`. With neither set, they use `~/Android/Sdk` on Linux and `~/Library/Android/sdk` on macOS. Put `adb` on your path for the install commands below.

The first run downloads the pinned Kotlin toolchain in [kotlin.lock](kotlin.lock). Later builds work offline.

```sh
./build.sh
adb install -r build/kirakira.apk
adb shell am start --display 0 -n town.aly.kirakira/.Home
```

The first build creates a local signing key at `~/.android/kirakira-dev.keystore`. Keep it to update in place. No games, artwork, or emulators are bundled.

### First launch

1. Place ROMs in ES-DE folders such as `ROMs/roms/gba/` (removable storage is checked before internal storage) and install your [emulators](docs/guide.md#library-and-launching).
2. Grant **All files access** when prompted. After adding games or downloading artwork in ES-DE, run **Start → Settings → Library → Rescan library**.
3. To set KiraKira as your launcher, open **Start → Settings → System → Choose Home app → KiraKira**.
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

On two displays, press **Up** from the toolbar to reach the artwork screen’s status bar. With displays swapped, press **Down** from the tray instead. Release and press again to cross screens. Use **Left / Right** to choose a control, confirm to open it, or cancel to return to your tile.

**Start** selects **Now playing** when you have a session and **Quick controls** otherwise. Both actions appear above the menu tiles when a session is available.

Moving past a row edge keeps the same row on the next page and flows across systems in Home order.

Use the grid button at the far right of the Home toolbar to switch between larger and smaller tiles. Settings uses the same tile size.

With **touch**, tap a tile to select it, tap again to open it, or hold for options. Swipe across the grid to turn pages, swipe across the upper artwork to step one title at a time, and tap the artwork for details. KiraKira also exposes individual tiles, toolbar buttons, tray shortcuts, and companion controls to [screen readers](docs/guide.md#screen-readers).

## Development

The [development shell](nix/dev-shell.nix) enables the Android SDK license in nixpkgs and includes the linters. Run `nix develop -c ./build.sh` to build or `nix develop -c ./test.sh` to run the host tests. Neither command needs hardware virtualization.

Run [`./deslop.sh`](deslop.sh) to check Kotlin sources, tests, and Python release scripts with [deslop-please](https://github.com/deterministic-machines/deslop-please). The first run builds a pinned revision with Kotlin support using Cargo and caches it under `build/deslop/`. The script creates temporary project manifests for discovery because KiraKira builds with shell scripts. Any finding fails `verify`, the Android CI check required for merges into `main`.

Run `./lint.sh` for the [Detekt checks](.github/detekt.yml). The first run downloads the pinned CLI. Open `build/lint/detekt.html` for the full report. Method length, complexity, and numeric literals are advisory. Kotlin compiler warnings fail builds and tests. CI also runs ShellCheck and actionlint.

Run `./test.sh` for host tests. To replay a property failure, run the command printed for that suite on the failing revision, for example `SEED=31415926 CASES=20000 ./test.sh --properties navigation`.

Use `./art/render.sh` with resvg 0.50 or 0.51 to refresh [system portraits](art/systems/). Add `--check` to compare the packaged images without changing them.

### Live emulator testing

Run `nix develop .#emulator -c ./tests/device/emulator.sh` to build and install the current checkout on a fresh dual-screen Android 35 emulator and test swapping displays. The emulator runs headlessly, including over SSH.

- On x86-64 Linux, the emulator uses an x86-64 image and needs read and write access to `/dev/kvm`.
- On Apple Silicon macOS, it uses an ARM64 image and Hypervisor.framework.

The [android-emulator skill](.agents/skills/android-emulator/SKILL.md) covers interactive ADB sessions, screenshots, and first-run testing.

### Screen reader and controller checks

Build and install KiraKira locally, authorize USB debugging and set `ANDROID_SERIAL` to the handheld. The [test client](tests/device/run.sh) installs temporarily. The Home and companion checks need at least two pages of apps.

- Run `./tests/device/run.sh home` from Home with no dialog open and at least two tiles on the current Apps page. Repeat after swapping displays with **Select**. Use Large on the 1280×960 display to check the Menu layout.
- Run `./tests/device/run.sh status` from the first row of Home with default displays, an empty tray and no sessions. It checks held input, both crossing directions, Quick controls, Settings and focus restoration.
- On a dual-screen device, run `./tests/device/run.sh swap` from Home to verify that the Settings controls move to the other display. Run it again to swap back.
- On a test profile, set a disposable wallpaper for each screen. From Home, run `./tests/device/run.sh settings` to check the controller hints and verify that canceling a reset keeps the custom wallpapers.
- On a test profile with an empty shortcut tray and at least one app, run `./tests/device/run.sh empty-tray` to check accessibility focus after leaving the tray.
- Highlight a game and run `./tests/device/run.sh details` to check initial Play or Resume focus, gallery navigation and return to the same tile. Repeat with a suspended game.
- Highlight a tile with at least two options and run `./tests/device/run.sh item-menu` to check Y, D-pad navigation, stick navigation after touch input and Back. Repeat after swapping displays.
- Highlight a game whose Y menu has a partially visible row. Run `./tests/device/run.sh options` to check D-pad and held-stick scrolling.
- With a session in Now playing, run `./tests/device/run.sh sessions` from the grid to check the switcher and its Options menu without closing any games.
- Launch a single-screen app such as Clock and run `./tests/device/run.sh companion` with the lower screen awake.
- Launch a game with artwork and press Home. Check that the companion replaces the expanded artwork, then the same tile regains focus on return. Resume with **A** and repeat with the displays swapped. With Android animations disabled, check that both screens switch directly.

Run `./tests/device/run.sh --build-only` after `./build.sh` to compile and verify the test APK without a device. The client checks Android accessibility actions and bounds. Spoken labels, focus order across displays and controller focus in the game still need a person to check them.

### Check main-thread I/O

Run `./build.sh --strict` and install `build/kirakira-strict.apk` on a development device. This local APK is debuggable. Watch `adb logcat -s StrictMode` while browsing and syncing RetroAchievements. Inspect disk and network reports, particularly around sync completion. The normal and unsigned builds leave StrictMode unchanged.

### Publish a release

1. Increase both `android:versionName` and `android:versionCode` in [AndroidManifest.xml](AndroidManifest.xml). Add a matching heading such as `## 0.7.0` to [CHANGELOG.md](CHANGELOG.md). Write the changes players will see in Obtainium and on GitHub. Merge the release PR into `main` after the `verify` check passes.
2. To rehearse, run [Release APK](https://github.com/alyraffauf/kirakira/actions/workflows/release.yml) manually on `main` with the candidate tag, such as `v0.7.0`. Review the notes in the run summary and test the signed APK from the artifact. This creates no tag or release.
3. To publish, push a new `vMAJOR.MINOR.PATCH` tag on the tested commit. For example, if `HEAD` is the tested commit for 0.7.0, run `git tag -a v0.7.0 -m "KiraKira 0.7.0"` followed by `git push origin refs/tags/v0.7.0`.

The workflow checks the signed APK from Android CI for that exact commit. It verifies the signing certificate, package ID and tag, and requires both versions to advance beyond the latest stable APK. Each release publishes only `kirakira.apk`, with its checksum in the notes. Tag within the 14-day CI artifact window. If the artifact expires, rerun Android CI for the same commit before retrying.

## License

KiraKira’s code is [MIT licensed](LICENSE.md).

Most system icons come from [Systematic by baxysquare](https://github.com/baxysquare/baxy-retroarch-themes/tree/3798875e3a592b2b5d737212be3a2d4bc9454629/Systematic). KiraKira centers the artwork on square tiles and uses the Steam Deck illustration for Steam. The [MIT license and attribution](assets/Systematic-MIT.txt) ship with the app.

Other bundled third-party assets include the [Kotlin standard library](https://github.com/JetBrains/kotlin) ([Apache 2.0](assets/Kotlin-Apache-2.0.txt)), [Phosphor Icons](https://github.com/phosphor-icons/core) ([MIT](assets/Phosphor-MIT.txt)), and [Inter](https://github.com/google/fonts/tree/main/ofl/inter) ([OFL](assets/Inter-OFL.txt)). The [Obtainium badge](https://github.com/ImranR98/Obtainium/blob/main/assets/graphics/badge_obtainium.png) comes from the Obtainium project. Screenshot artwork belongs to its respective owners.
