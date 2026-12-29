<h1 align="center">
  <img src="docs/kirakira.png" width="112" height="112" alt="A winking pink handheld with cat ears and a pixel heart"><br>
  KiraKira
</h1>

A launcher for Android handhelds with one or two screens, including the **Retroid Pocket 5**, **Retroid Pocket Duo Lite** and **AYN Thor**.

Browse your library on the lower display while the upper display shows the selected folder’s banner, game artwork, and achievement progress. Press **Select** to swap displays.

<p align="center">
  <a href="docs/screenshots/home-dark.webp"><img src="docs/screenshots/home-dark.webp" width="520" alt="KiraKira Dark with Nintendo DS selected on the lower screen and Chrono Trigger artwork above."></a>
</p>

<p align="center">
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22town.aly.kirakira%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Falyraffauf%2Fkirakira%22%2C%22author%22%3A%22alyraffauf%22%2C%22name%22%3A%22KiraKira%22%7D"><img src="docs/install/obtainium.png" width="184" alt="Get KiraKira on Obtainium"></a>
  <a href="https://github.com/alyraffauf/kirakira/releases/latest/download/kirakira.apk"><img src="docs/install/download.svg" width="184" alt="Download the latest stable APK"></a>
</p>

<p align="center"><em>Home on a dual-screen Android 15 emulator. <a href="docs/screenshots/library.webp">Open the Nintendo DS folder.</a> Each capture pairs the 1280×720 upper screen with the 1280×960 lower screen.</em></p>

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
- **Yours to arrange.** Choose which system folders appear on Home, drag games out of folders onto Home, and organize games and Android apps together in personal folders. Each folder can have its own tile and banner. The shortcut tray holds up to eight items.
- **Fast and quiet.** KiraKira renders the grid and artwork independently, decodes covers off both UI paths, and stops scheduling frames at rest.

## Organize Home

Game folders open over Home. To close a folder and return to its tile, press **B** (**A** if you swapped the buttons). To move a game, press **Y → Move** and choose Home, the tray or another folder. With touch, drag it over the **Back** arrow until Home appears, then drop it into place.

<p align="center">
  <a href="docs/screenshots/library.webp"><img src="docs/screenshots/library.webp" width="48%" alt="Chrono Trigger selected in the Nintendo DS folder over Home."></a>
  <a href="docs/screenshots/move.webp"><img src="docs/screenshots/move.webp" width="48%" alt="Move menu for Mario Kart Super Circuit with Home, Tray and folder destinations."></a>
</p>

## In-game companion

While you play on the upper screen, the [companion](docs/guide.md#in-game-companion) keeps your session timer, RetroAchievements progress, and tray shortcuts within reach. Tap **Apps** or swipe up to open the app drawer without covering the game.

<p align="center">
  <a href="docs/screenshots/companion.webp"><img src="docs/screenshots/companion.webp" width="48%" alt="Mario Kart Super Circuit on the upper display with game artwork, a session timer, and tray shortcuts below."></a>
  <a href="docs/screenshots/companion-apps.webp"><img src="docs/screenshots/companion-apps.webp" width="48%" alt="Mario Kart Super Circuit stays on the upper screen with the companion’s app drawer open below."></a>
</p>

Press **Home** to suspend a game. Select a tile with a small green dot at the bottom and press **A** to resume (**B** if swapped), or open [**Start → Now playing**](docs/guide.md#now-playing-and-quick-kill) to see your running games and apps.

<p align="center">
  <a href="docs/screenshots/suspended.webp"><img src="docs/screenshots/suspended.webp" width="48%" alt="Home with a green dot on the suspended Mario Kart Super Circuit tray shortcut."></a>
  <a href="docs/screenshots/now-playing.webp"><img src="docs/screenshots/now-playing.webp" width="48%" alt="Now playing with Mario Kart Super Circuit selected and buttons for Options and Resume."></a>
</p>

## Settings

Open the **Settings** folder on Home or press **Start → Settings**. Settings opens in the same folder sheet as game folders. You can move an individual section, such as **Appearance**, to Home or the tray. On dual-screen devices the other screen previews your selection.

In **Appearance**, highlight a wallpaper to see it or toggle **Seasonal effects** to preview the current theme’s animation. To try a different palette, open **Light theme** or **Dark theme** and highlight a palette. Press **A** to apply it or **B** to go back.

<p align="center">
  <a href="docs/screenshots/settings.webp"><img src="docs/screenshots/settings.webp" width="48%" alt="Six Settings tiles on the lower screen with an Appearance preview above."></a>
  <a href="docs/screenshots/appearance.webp"><img src="docs/screenshots/appearance.webp" width="48%" alt="Appearance with Dark theme selected and a KiraKira Dark preview above."></a>
</p>

## Themes

Pick **System**, **Light**, or **Dark** under **Settings → Appearance**. Choose your light and dark themes separately. The 10 themes include [KiraKira Light](docs/screenshots/home.webp), [KiraKira Dark](docs/screenshots/home-dark.webp), and day and night versions of the four seasonal [Madoromi](https://madoromi.moonwit.ch/#palettes) palettes. The header and shortcut tray share the theme’s tint. The same solid highlight follows the selected cover, menu row or button. KiraKira uses plum, and the seasonal themes use their own hue.

<p align="center">
  <a href="docs/screenshots/theme-haru-day.webp"><img src="docs/screenshots/theme-haru-day.webp" width="48%" alt="Haru Day with Game Boy selected and Kirby’s Dream Land 2 artwork above."></a>
  <a href="docs/screenshots/theme-natsu-day.webp"><img src="docs/screenshots/theme-natsu-day.webp" width="48%" alt="Natsu Day with Mario Kart Super Circuit selected in the Game Boy Advance folder."></a>
</p>

<p align="center">
  <a href="docs/screenshots/theme-aki-night.webp"><img src="docs/screenshots/theme-aki-night.webp" width="48%" alt="Aki Night with Golden Sun selected in the Game Boy Advance folder."></a>
  <a href="docs/screenshots/theme-fuyu-night.webp"><img src="docs/screenshots/theme-fuyu-night.webp" width="48%" alt="Fuyu Night with Nintendo 64 selected and Super Mario 64 artwork above."></a>
</p>

<p align="center"><em>Haru Day and Natsu Day above, Aki Night and Fuyu Night below.</em></p>

## Install

KiraKira runs on Android 13 or newer. On a single wide screen, KiraKira shows the selected game’s artwork beside the grid when available. Press **X** for game details.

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

[Download the latest signed APK](https://github.com/alyraffauf/kirakira/releases/latest/download/kirakira.apk) or [read the release notes](https://github.com/alyraffauf/kirakira/releases/latest). Choose `kirakira-arm64-v8a.apk` for a smaller download on 64-bit ARM handhelds like the Retroid Pocket 5 when available. The universal `kirakira.apk` works across all supported architectures. Install either compatible APK over your existing copy to update.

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

Open a green [Android CI run on main](https://github.com/alyraffauf/kirakira/actions/workflows/ci.yml?query=branch%3Amain), download **`kirakira-apk-<commit>`** (kept for 14 days), and install the APK for your device. Skip `signing-input`, which contains unsigned builds.

Releases and `main` builds since [4127eb3](https://github.com/alyraffauf/kirakira/commit/4127eb33d365f9c40e6d83e40dcb8b7dc9bd5412) share a signing certificate. You can install updates over a matching KiraKira build and keep your settings.

Older CI builds, `kirakira-preview-<commit>` artifacts, and local builds signed with a different key cannot switch to the main build in place. Uninstalling KiraKira clears its settings.

If your development build is ahead of the latest release, wait for a newer stable version before switching back.

</details>

### Build locally

The [Rust launcher](native/src) owns the library, preferences, rendering, input, sessions and Android integration. The [host tool](native/entrypoints/src) generates the Android entry points from the [Rust callback signatures](native/src/android/bridge/callbacks.rs) and checks them against the SDK. The local build assembles DEX and signs development APKs with Rust tools. It needs no JDK. CI still uses the Android SDK tools to provision missing packages and sign releases.

On x86-64 Linux or Apple Silicon macOS, run `nix develop` from the repository root. The [development shell](nix/dev-shell.nix) provides OpenSSL, Android SDK Platform 35, Build Tools 35.0.0, platform tools, NDK r28c, Rust 1.95 with its Android targets, Bash, and `zip`.

If you supply those tools yourself, the [build scripts](android.sh) look for `ANDROID_HOME`, then `ANDROID_SDK_ROOT`. With neither set, they use `~/Android/Sdk` on Linux and `~/Library/Android/sdk` on macOS. Put `adb` on your path for the install commands below.

The first build fetches the [locked Rust dependencies](native/Cargo.lock) and caches the [pinned assembler and local signer](android.sh) under `${XDG_CACHE_HOME:-~/.cache}/kirakira` (or `KIRAKIRA_CACHE_DIR`) using their published lockfiles. Without Nix, install NDK 28.2.13676358 in the SDK or set `ANDROID_NDK_HOME` to its path. Use `rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android` to install the four Rust targets.

For a quick build on a 64-bit ARM handheld, run `KIRAKIRA_ABIS=arm64-v8a KIRAKIRA_PROFILE=dev ./build.sh`. The default produces `build/kirakira.apk` for ARM and x86, both 32-bit and 64-bit, plus `build/kirakira-arm64-v8a.apk` for 64-bit ARM. Setting `KIRAKIRA_ABIS` produces only `build/kirakira.apk` with the requested binaries.

```sh
./build.sh
adb install -r build/kirakira.apk
adb shell am start --display 0 -n town.aly.kirakira/.Home
```

The first build creates a local signing key at `~/.android/kirakira-dev.keystore`. Keep it to update in place. No games, artwork, or emulators are bundled.

### NextUI handhelds (preview)

KiraKira also runs on Linux handhelds with [NextUI](https://github.com/LoveRetro/NextUI), such as the TrimUI Brick. Build the pak with `nix develop -c ./pak.sh` and unzip `build/KiraKira-nextui.zip` at the root of the SD card. Open **Tools → KiraKira** in NextUI.

KiraKira reads the systems in `Roms` that have a NextUI emulator pak and shows box art from each folder's `.media` directory and names from its `map.txt`. Multi-disc games start from their first disc. Choosing a game starts that pak, and quitting the game returns to KiraKira. Press **B** on Home to go back to NextUI. Settings live in `.userdata/<platform>/KiraKira`, and the log is `KiraKira.txt` in NextUI's logs folder.

The preview draws in software and has no Android apps, accounts, scraping, text entry, sound, sleep or brightness control. Text uses only the bundled Nunito font, so titles in scripts it lacks, such as Japanese, show as boxes. Add `export KIRAKIRA_TRACE=1` before the `exec` line (or prefix `KIRAKIRA_TRACE=1` on the `exec` command) in `launch.sh` to log frame times.

<details>
<summary>Run the pak on a computer</summary>

`cargo run --release` in `native` runs the same frontend against a NextUI card layout. Point `SDCARD_PATH` at a folder with `Roms` and `.system/tg5040/paks/Emus`, set `KIRAKIRA_ASSETS` to the repository's `assets` folder, and set `KIRAKIRA_DISPLAY` to a `.png` path to receive each frame. `KIRAKIRA_INPUT` takes colon-separated evdev nodes or FIFOs of `struct input_event` records. `KIRAKIRA_SIZE` sets the frame size, such as `1280x720`.

</details>

### First launch

1. Place ROMs in ES-DE folders such as `ROMs/roms/gba/` (removable storage is checked before internal storage) and install your [emulators](docs/guide.md#library-and-launching).
2. Grant **All files access** when prompted. After adding games or downloading artwork in ES-DE, run **Start → Settings → Library → Rescan library**.
3. To set KiraKira as your launcher, open **Start → Settings → System → Choose Home app → KiraKira**.
4. Optionally [sign in to RetroAchievements](docs/guide.md#retroachievements) on the device.

## Controls

| Input | Action |
| --- | --- |
| D-pad or left stick | Press Up from the first row for the header or Down from the last row for the shortcut tray. |
| **A** / **B** | Open or place / go back or cancel |
| **X** / **Y** | Details / options (favorites, folders, move) |
| **L** / **R** or **L2** / **R2** | Turn pages |
| **L3** / **R3** | Apps / search |
| **Select** / **Start** | Swap displays / open menu |

On two displays, press **Up** from the header to reach the controls at the top of the artwork. With displays swapped, press **Down** from the tray instead. Release and press again to cross screens. Use **Left / Right** to choose a control, confirm to open it, or cancel to return to your tile.

**Start** opens the menu with **Now playing** selected if you have a session, or **Quick controls** otherwise. Choose **Browse** for All games, Apps, Favorites, Recently played or Search.

Moving past a row edge keeps the same row on the next page and flows across systems in Home order.

Tap the nine dots at the left end of the tray to open **Apps**, or press **L3**. The tray holds up to eight tiles. Hold a tile or press **Y**, then choose **Move → Tray**. The **+** button on an empty tray opens the same Move menu. Tap any shortcut once to open it.

Use the diagonal arrows above the tiles to change their size. The **X** and **Y** symbols at the edges of the dock show available controller actions. They fade when you touch the screen and return when you use the controller.

With **touch**, tap a tile to select it, tap again to open it, or hold for options. Swipe across the grid to turn pages, swipe across the upper artwork to step one title at a time, and tap the artwork for details. KiraKira also exposes individual tiles, header controls, tray shortcuts, and companion controls to [screen readers](docs/guide.md#screen-readers).

## Development

The [development shell](nix/dev-shell.nix) enables the Android SDK license in nixpkgs and includes the linters. Run `nix develop -c ./build.sh` to build or `nix develop -c ./test.sh` to run the host tests. Neither command needs hardware virtualization.

Run `./test.sh` for unit tests and fixed-seed [property suites](tests/properties). Host tests need Rust and Cargo. Use `./test.sh --unit` or `./test.sh --properties` to run either group. Replay a failure with the command printed for that suite, for example `SEED=31415926 CASES=20000 ./test.sh --properties navigation`. The test runner saves the failure and shrink report in `build/`.

Use `SEED=46133 CASES=1000 ./test.sh --properties gui` to mix controller, touch, library and display changes in the Rust renderer. The suite checks focus, hit targets, Back, drag cancellation, search results and companion paging. On failure, start with the shortest input in the saved report.

Run [`./lint.sh`](lint.sh) to check formatting, run Clippy with warnings as errors and verify both sets of Android entry points. [`./deslop.sh`](deslop.sh) checks the entire Rust workspace with [deslop-please](https://github.com/deterministic-machines/deslop-please). It runs with all features on the host to include the instrumentation and property tests, then checks the default Android ARM64 configuration. It also checks the Python release scripts. The first run builds the pinned analyzer with Cargo and caches it under `${XDG_CACHE_HOME:-~/.cache}/kirakira/deslop/`. CI also checks the shell scripts and workflows with ShellCheck and actionlint.

To avoid exhausting RAM during parallel worktree sessions, [`cargo.sh`](cargo.sh) and [`.cargo/config.toml`](.cargo/config.toml) default to `CARGO_BUILD_JOBS=4`, `RUST_TEST_THREADS=4`, and host-wide lock pools (`KIRAKIRA_BUILD_SLOTS=1`, `KIRAKIRA_EMULATOR_SLOTS=2`), while keeping `native/target/` isolated per worktree. Override any of those environment variables (or `KIRAKIRA_LOCK_DIR`) when needed.

Use `./art/render.sh` with resvg 0.50 or 0.51 to refresh [system portraits](art/systems/). Add `--check` to compare the packaged images without changing them.

### Live emulator testing

Run `nix develop .#emulator -c ./tests/device/emulator.sh` to build and install the current checkout on a fresh dual-screen Android 35 emulator and test swapping displays. The emulator runs headlessly, including over SSH. By default it builds the launcher and test client in the dev profile for the emulator’s ABI. Its APK stays with the run’s logs and screenshots. Set `KIRAKIRA_PROFILE=release` to exercise the optimized builds.

- On x86-64 Linux, the emulator uses an x86-64 image and needs read and write access to `/dev/kvm`.
- On Apple Silicon macOS, it uses an ARM64 image and Hypervisor.framework.

To check an in-place upgrade, set `KIRAKIRA_UPGRADE_FROM` to an older APK signed with the same local key and run the emulator command above. The [Rust test client](tests/device/reader) sets a favorite, pins a game to Home, adds a folder and game to the tray, changes the grid size and swaps the screens in the old app. The runner installs the new build over it and verifies those choices. See [Home and Settings before and after the upgrade](docs/screenshots/upgrade/README.md) with the disposable emulator’s sample library.

Set `KIRAKIRA_FIRST_RUN=1` instead to start without a sample library or file permission and check first-run setup. To test the Android ROM provider, image decoding and Android Keystore round trips, run `nix develop .#emulator -c ./tests/device/emulator.sh ./tests/device/run.sh platform`. That scenario uses synthetic files and accounts in the test APK's own storage.

The [android-emulator skill](.agents/skills/android-emulator/SKILL.md) covers interactive ADB sessions, screenshots, and first-run testing.

The emulator can replay 64 bursts of controller input, stick movement and swipes. Each burst checks Android focus before and after returning to Home. The runner switches between one and two screens and restricts fuzzing to disposable emulators.

```sh
# Start selects Quick controls on a fresh install.
nix develop .#emulator -c ./tests/device/emulator.sh ./tests/device/run.sh fuzz-46133

# Start selects Now playing while a stock app is suspended.
nix develop .#emulator -c ./tests/device/emulator.sh ./tests/device/run.sh open-companion fuzz-20261224
```

Use a positive seed of up to nine digits. Replay the same command to investigate a reported round.

### Screen reader and controller checks

Run several checks in sequence with one test installation, for example `./tests/device/run.sh home status empty-tray` on a clean dual-screen test device with enough installed apps to turn a page. Each check starts where the previous one left off.

Build and install KiraKira locally, authorize USB debugging and set `ANDROID_SERIAL` to the handheld. The [test client](tests/device/run.sh) installs temporarily. The Home and companion checks need at least two pages of apps.

- Run `./tests/device/run.sh home` from Home with no dialog open and at least two tiles on the current Apps page. Repeat after swapping displays with **Select**. Use Large on the 1280×960 display to check the Menu layout.
- On Android 14 or later, run `./tests/device/run.sh gestures` from dual-screen Home. It swipes through artwork, pulls up the menu and pulls down to return to Home.
- Run `./tests/device/run.sh status` from the first row of Home with default displays, an empty tray and no sessions. It checks held input, cycling all three grid sizes with the controller, moving between displays, Quick controls, Settings and focus restoration.
- On a fresh disposable emulator, run `./tests/device/run.sh move` to drag the sample game onto Home and use **Move** to send it through the tray and into Game Boy Advance again.
- On a dual-screen device, run `./tests/device/run.sh swap` from Home to verify that the Settings controls move to the other display. Run it again to swap back.
- On a dual-screen test profile, run `./tests/device/run.sh displays` to turn off the second display, check network, clock and battery controls and restore the original displays.
- Run `./tests/device/run.sh library` from Home to check that all six rows fit, changing the sort order works in both directions and Back restores focus to Download artwork.
- With custom wallpapers on both screens, run `./tests/device/run.sh settings` from Home to verify that canceling a reset preserves both wallpapers. To test this on a disposable emulator with two bundled images, run `KIRAKIRA_WALLPAPERS=1 nix develop .#emulator -c ./tests/device/emulator.sh ./tests/device/run.sh settings`. On a fresh profile with default wallpapers, use `settings-defaults` to check that Reset stays hidden.
- From Home with two or more shortcuts, run `./tests/device/run.sh tray` to check focus, wraparound and item options without launching a shortcut.
- From Home on a test profile with an empty tray and at least one app, run `./tests/device/run.sh empty-tray` to move an app to the tray, check navigation and remove the shortcut.
- On a disposable emulator, run `./tests/device/run.sh full-tray` from Home with an empty tray and eight or more apps on the first page. It fills the tray and checks controller navigation across Apps and all eight shortcuts.
- Highlight a game and run `./tests/device/run.sh details` to check initial Play or Resume focus, gallery navigation and return to the same tile. Repeat with a suspended game.
- Highlight a tile with at least two options and run `./tests/device/run.sh item-menu` to check Y, D-pad navigation, stick navigation after touch input and Back. Repeat after swapping displays.
- Highlight a game with a scrollable Y menu. Run `./tests/device/run.sh options` to check that the D-pad and a held stick move through full rows and the menu scrolls one row at a time.
- With a session in Now playing, run `./tests/device/run.sh sessions` from the grid to check the switcher and its Options menu without closing any games.
- Launch a single-screen app such as Clock and run `./tests/device/run.sh companion` with the lower screen awake.
- On a fresh disposable emulator, run `nix develop .#emulator -c ./tests/device/emulator.sh ./tests/device/run.sh status displays item-menu library open-companion management home gestures`. This also checks returning to the same suspended app, restoring the Activity log row and dismissing a session without game management.
- Launch a game with artwork and press Home. Check that the companion replaces the expanded artwork, then the same tile regains focus on return. Resume with **A** and repeat with the displays swapped. With Android animations disabled, check that both screens switch directly.

Run `./tests/device/run.sh --build-only` after `./build.sh` to compile and verify the test APK without a device. The client checks Android accessibility actions and bounds. Spoken labels, focus order across displays and controller focus in the game still need a person to check them.

### Check main-thread I/O

Run `./build.sh --strict` and install `build/kirakira-strict.apk` on a development device. This local APK is debuggable. Watch `adb logcat -s StrictMode` while browsing and syncing RetroAchievements. Inspect disk and network reports, particularly around sync completion. The normal and unsigned builds leave StrictMode unchanged.

### Publish a release

1. Increase both `android:versionName` and `android:versionCode` in [AndroidManifest.xml](AndroidManifest.xml). Add a matching heading such as `## 0.7.0` to [CHANGELOG.md](CHANGELOG.md). Write the changes players will see in Obtainium and on GitHub. Merge the release PR into `main` after the `verify` check passes.
2. To rehearse, run [Release APK](https://github.com/alyraffauf/kirakira/actions/workflows/release.yml) manually on `main` with the candidate tag, such as `v0.7.0`. Review the notes in the run summary and test the signed APK from the artifact. This creates no tag or release.
3. To publish, push a new `vMAJOR.MINOR.PATCH` tag on the tested commit. For example, if `HEAD` is the tested commit for 0.7.0, run `git tag -a v0.7.0 -m "KiraKira 0.7.0"` followed by `git push origin refs/tags/v0.7.0`.

The workflow checks both signed APKs from Android CI for that exact commit. It verifies the signing certificate, package ID and tag, and requires both versions to advance beyond the latest stable APK. It checks that the ARM64 library and app contents match across both APKs. Each release includes the universal and ARM64 APKs with their checksums in the notes. Tag within the 14-day CI artifact window. If the artifact expires, rerun Android CI for the same commit before retrying.

## License

KiraKira’s code is [MIT licensed](LICENSE.md).

The color system illustrations come from [Systematic by baxysquare](https://github.com/baxysquare/baxy-retroarch-themes/tree/3798875e3a592b2b5d737212be3a2d4bc9454629/Systematic). KiraKira centers the artwork on square tiles and uses the Steam Deck illustration for Steam. The [MIT license and attribution](assets/Systematic-MIT.txt) ship with the app.

System folders pair a short name with a [Monochrome icon by the RetroArch Assets contributors](https://github.com/libretro/retroarch-assets/tree/dd61d066d981ee34a7dc9ca56d98b78dcaa30855/xmb/monochrome/png). The app includes the [source list and CC BY 4.0 license](assets/Monochrome-CC-BY-4.0.txt). The [Xbox mark](https://github.com/simple-icons/simple-icons/blob/11.0.0/icons/xbox.svg) comes from Simple Icons.

The app includes [Rust dependency notices](assets/Rust-notices.txt). Other bundled third-party assets include [Phosphor Icons](https://github.com/phosphor-icons/core) ([MIT](assets/Phosphor-MIT.txt)), the [Steam mark](https://github.com/simple-icons/simple-icons/blob/develop/icons/steam.svg) from Simple Icons, and [Nunito](https://github.com/google/fonts/tree/main/ofl/nunito) ([OFL](assets/Nunito-OFL.txt)). The [Obtainium badge](https://github.com/ImranR98/Obtainium/blob/main/assets/graphics/badge_obtainium.png) comes from the Obtainium project. Screenshot artwork belongs to its respective owners.
