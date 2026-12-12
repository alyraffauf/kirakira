# Luma

[![Android CI](https://github.com/alyraffauf/luma/actions/workflows/ci.yml/badge.svg)](https://github.com/alyraffauf/luma/actions/workflows/ci.yml)

Luma 0.5.3 is a native Android launcher designed for the Retroid Pocket Duo Lite. It opens to a movable Home grid. The upper screen previews the selected folder or shows the selected game's artwork. The lower screen holds the controls. Both run at native resolution. With one display, Luma keeps the grid on the primary panel. Android 13 or later is required. Testing used Android 15.

## Set up Home

Open **Luma** from the Android app drawer. To make it the default launcher, choose **Start → Settings → Choose Home app → Luma**. Use the same menu to switch back to Cocoon.

The upper screen uses full system names. Renaming a folder changes its display name without moving ROMs. Open a system with **A**, highlight a game and press **Y**. Pick **Pin to Home** to put its cover beside the system tiles. **Add to folder** creates a collection or adds a shortcut to an existing one. Games and Android apps can share a folder. Opening a system always includes its own games. To change how a system looks, choose **Folder artwork** on a game inside it. The lower tile and upper banner can use different games. **Restore original artwork** resets both choices.

Use **Y → Move** on Home or inside a personal folder. Move the tile with the D-pad, press **A** to place it or **B** to undo. Touch users can hold a tile and drag it. Names, positions and artwork choices survive a restart. If a game temporarily goes missing, its pin becomes visible again at its saved position when the same file returns. Removing a shortcut or a personal folder leaves games, applications and saves alone.

## Favorites

Select a game or Android app on the grid or in the tray. Press **Y → Add to favorites**, or hold the tile and choose **Add to favorites**. On a movable tile, release without dragging. Open the heart in the toolbar for a single alphabetical list. Choose **Remove from favorites** to undo it. Both actions leave your pins, folders and tray order alone.

A small heart marks favorites on the grid and in the tray. During a game, hold a shortcut in the companion tray or an app in its drawer and release to add or remove the heart. The prompt stays on the lower screen.

## Tray and appearance

Press **Y → Pin to tray** on any app, game or folder. The tray holds eight shortcuts across all pages. On the Duo, it starts with installed copies of Chrome, PXPlay, GeForce NOW and PokéDaisy. Removed shortcuts stay removed, even when you empty the tray.

Tap a shortcut once to open it. With a controller, press **Down** from the bottom row, use **Left / Right** to choose and **A** to open. **Up** or **B** returns to your previous tile. Press **Y** on a shortcut or hold it on the touch screen to move it left or right or unpin it.

Under **Start → Settings → Appearance**, choose **System** to follow Android or set **Light** or **Dark** manually. **Glow focus** lifts the tile and adds mint light and an underline. **Corner focus** uses four sliding corner marks. These choices are saved independently.

## In-game companion

Launch a single-screen game or app from Luma to keep it on the upper screen and use the lower screen by touch. The companion always uses a dark palette, even with Light or System selected for Home. It shows the game's artwork or the app icon. The timer counts awake time since launch, including pauses. Returning to Home ends the session.

- Tap the **trophy** to browse a matched game's RetroAchievements. Luma checks progress about once a minute while the companion is visible. The emulator handles unlocks.
- Tap **Apps** or swipe up to browse all the apps in Luma's drawer. Drag sideways to peek at the next page. Release past halfway or flick to turn the page. You can also tap the arrows. Swipe down or tap the back arrow to return.
- Tap an app in the **drawer** or **tray** to open it on the lower screen. Close it with **Back** to return controller focus to the game. An app can override Android's display choice.
- Tap **PokéDaisy**, another dual-screen app or a pinned game to select its tile in Luma. Press **A** when you want to switch. A pinned folder opens in Luma.
- Tap the **house** to return to Luma.

The companion starts dim. Touching it restores brightness and performs the action you tapped. It dims again after 12 seconds of inactivity on the artwork screen. The app drawer and achievement list stay bright while you read. Tap the **moon** for a black screen. The panel stays powered and the first tap only wakes it. Dimming and blanking leave the game and Home brightness alone.

Tap the **sun** and drag the slider. Tap the chain beside it to switch between **Both** and **Lower**. Both adjusts Android's main brightness and matches the awake companion to it. The main brightness setting persists. Lower adjusts just this companion session. Luma remembers whether you linked the screens.

Use **Start → Settings → Companion** to change **Dim when idle** or **Link screen brightness**. Linking needs Android's **Modify system settings** access. Luma only writes the primary screen brightness when you move the linked slider. Without access, the slider controls only the companion.

DS, 3DS and known dual-screen apps keep both screens. For another app, select it in Apps and choose **Y → Let this app use both screens**. To disable the companion for all launches, choose **Start → Settings → Companion → Off**.

## Controls

| Control | Action |
| --- | --- |
| D-pad or left stick | Move through the grid. Press Up from the first row for tools or Down from the last row for the tray |
| A / B | Open, play or place / back or cancel |
| X | Details, full cover and achievements. For an app, open Android app info |
| Y | Options for the selected game, app or folder |
| L / R or L2 / R2 | Previous or next page |
| L3 / R3 | Apps / search across systems |
| Select / Start | Swap screens / menu |

At the right edge of a row, press **Right** to continue on the same row of the next page. On a system’s last page, **Right** enters the next system in Home order, skipping pins and personal folders. **Left** takes the reverse route. If a page has fewer rows, focus lands on the nearest available row. The shoulder buttons stay within the current collection.

The small badge beside a game title shows the platform of that game, including in search, personal folders and pins. The strip at the hinge gives you the menu or Back, Favorites, Recently played, All games, Search, Apps and grid size. Home shows eight tiles on the lower screen. A folder shows ten games or eighteen in compact mode. Swap the screens for up to 36 games on the 1920 × 1080 panel.

Tap a tile to select it and tap again to open it. Drag sideways on the grid to turn pages or on the artwork to browse titles. Release past halfway or flick to advance. On the grid, pull up for the menu or down to go back. An empty search returns to All games. Tap the upper artwork for details or hold it to hide a duplicate game logo. Tap the upper left for Home or the upper right for settings. In Details, use left and right for actions, up and down to scroll, and B to close.

## Library and launching

Grant **All files access** when prompted. Luma reads the first removable storage volume with a `ROMs/roms` folder, falling back to the same path on internal shared storage. Games must be directly inside their system folders. Hidden ES-DE entries and non-game extensions are excluded. Use **Start → Settings → Rescan library** after a sync.

Luma reads ES-DE game lists from internal `ES-DE/gamelists/<system>/gamelist.xml` and artwork from `ES-DE/downloaded_media/<system>/`. It matches each metadata record by ROM path, including its extension. It matches artwork by filename without the extension. Cover art, fanart, marquees and screenshots take priority within each category. Local images from `Cocoon/downloaded_media/<system>/` fill gaps. The app includes no games or scraped artwork.

ES-DE supplies metadata and initial favorites. Luma keeps its own favorites, history and per-game logo choices in Android private storage. It does not write to the game folders, ES-DE configuration, save directories or Syncthing. Launching a game can update history and saves in the emulator.

| Folder | Player | Tested game launch |
| --- | --- | --- |
| n3ds | Azahar RF | Bravely Second |
| nds | SeedlessDS | Chrono Trigger |
| gba | RetroArch AArch64 with mGBA | Castlevania: Aria of Sorrow |
| gbc | RetroArch AArch64 with Gambatte | Dragon Warrior I & II |
| gb | RetroArch AArch64 with Gambatte | Final Fantasy Adventure |
| n64 | Joey64 | Star Fox 64 |
| snes | RetroArch AArch64 with Snes9x | Chrono Trigger |
| nes | RetroArch AArch64 with Nestopia | No titles on the test device |

The launch intents in `Players.java` target the installed apps directly. Azahar RF and Joey64 need their existing Android folder grants. RetroArch uses its installed cores and configuration. ES-DE emulator overrides are not imported.

## RetroAchievements

Use **Start → Settings → RetroAchievements** to connect, sync, change accounts or disconnect. Supply a username and Web API key in the on-device dialog. The key is encrypted with Android Keystore and application backups are disabled. Anyone who sees a key can reuse it, so replace a disclosed key in [RetroAchievements settings](https://retroachievements.org/controlpanel.php) and enter its replacement using **Change account**.

Luma downloads platform hash lists over HTTPS and compares them to game content locally. ROMs stay on the device. The per-platform catalog lasts a week. Progress refreshes when the launcher returns to the foreground after five minutes, or on manual sync. X opens details for the selected game. Choose **Achievements** to fetch the list with earned badges first. The trophy at the top shows the account total, or earned achievements and the set size when a matched game is selected. The emulator handles unlocking. A ROM match in Luma does not guarantee that its emulator supports that revision. 3DS has no match provider in Luma.

## Build and install

Use a JDK 21 installation, Android SDK Platform 35, Build Tools 35.0.0, Android platform tools, Bash and zip. Set `ANDROID_HOME` to the SDK directory if it differs from the default macOS location. The source targets Java 17. The APK builds offline using the Android SDK tools directly. The first test run needs curl, shasum and network access to fetch checksum-pinned test dependencies. See the [testing guide](tests/README.md) for the property suites, replay commands and CI checks.

```sh
export ANDROID_HOME="$HOME/Library/Android/sdk"
./test.sh
./build.sh
adb devices
export ANDROID_SERIAL="<serial from adb devices>"
adb install -r build/luma.apk
adb shell am start --display 0 -n town.aly.luma/.Home
```

All files access can also be granted on an authorized development device using `adb shell appops set --uid town.aly.luma MANAGE_EXTERNAL_STORAGE allow`. The APK is signed using a local development key generated on first build at `~/.android/luma-dev.keystore`. Keep it private and reuse it for in-place upgrades. The app is not debuggable.

## Artwork and licenses

Luma is available under the [MIT license](LICENSE.md). It draws the default system symbols itself. The shortcut and menu symbols come from [Phosphor Icons](https://github.com/phosphor-icons/core) 2.1.1 under the MIT license. [Inter](https://github.com/google/fonts/tree/main/ofl/inter) is distributed under the SIL Open Font License 1.1. Both notices ship in the APK under `assets/Phosphor-MIT.txt` and `assets/Inter-OFL.txt`. Game illustrations in the device previews come from the local media library and stay out of the APK.

## Frame pacing

With a game grid open and Android animations enabled, run these commands. Repeat after swapping screens. Use at least two pages of games.

```sh
./bench.sh 12 0.16
./bench.sh 32 0.035
```

The script injects right presses with the specified delay between Android input commands. The command itself also takes time. Raw captures go under `build/browse.*`. Android's frame and jank counters cover the full run. The grid FPS estimate uses the rolling window of actual presentation timestamps that Android retains, with any gaps longer than 25 ms called out. Deliberately idle periods lower this number. The artwork surface is change-driven, so its update count is separate. These tests cover launcher navigation, not emulation, sustained thermal performance or every possible input pattern.

See [the on-device results](BENCHMARKS.md). The cursor uses a small animated child view. Tiles appear in a staggered wave from the opened folder, with a moving highlight on the selection. The page indicator stretches when it moves. The upper image settles at native size under a fixed status line. The zoom is skipped while scrolling rapidly. Disabling Android animations also disables these effects. The icon cache holds up to 84 tiles. Two workers prepare the current and predicted posters, with a 36 MiB cache. A short pause on a folder prepares the covers for its remembered page. The launcher stops scheduling animation frames after the motion settles. It refreshes the clock once per minute. Rapid changes can skip intermediate artwork while the input selection continues to move.
