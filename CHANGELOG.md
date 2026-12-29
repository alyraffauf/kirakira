# KiraKira releases

## 0.16.3

- **Now playing** shows how many sessions are open and puts **Resume** and **Options** below the list. With Game management connected, you can also **Close** a session or **Close all**.
- On wide single-screen handhelds, opening a folder keeps the full cover in view. The folder name and game count stay in place as you browse.
- **Settings** now opens over **Home** like a game folder. **Quick controls** makes switches easier to see and marks shortcuts that open Android settings with an arrow.
- In **Game details**, press **X** to open the screenshot gallery. The **Screenshots** button shows how many images are available.

## 0.16.2

- Maintenance release with no changes to your layout, settings, or controls.
- Android activity lifecycle checks now reject delayed background, audio, and network callbacks after **Home** pauses, stops, or restarts.
- Tile pickup, drag-and-drop placement, and focus restoration now run through one path in the library browser across **Home**, folders, and the shortcut tray.

## 0.16.1

- SteamGridDB artwork searches now treat **Pokémon** and **Pokemon** as the same title, so a sequel is less likely to win over an exact match.
- In **Settings**, opening the theme picker highlights your saved theme. Cycling through appearance options with a controller now wraps at the last choice on each row.
- RetroAchievements skips repeat syncs while your data is fresh. Refreshing the game list no longer delays the next progress update.
- Moving a tile on **Home** or inside a folder no longer fills the header with drop instructions.

## 0.16.0

- Game folders now open over **Home**. To close a folder and return to its tile, press **B** (**A** if you swapped the buttons).
- Home tiles are larger at every grid size. The highlight follows fast D-pad presses and stays visible as you turn pages.
- Press **Y → Move** to send a game or app to Home, the tray, or a folder. Folders can move between Home and the tray. With touch, drag a game over the **Back** arrow, wait for Home to appear, then drop it into place or onto another folder.
- Moving a tile consolidates any duplicate shortcuts from older layouts. Your game files and saves stay where they are. You can still find every game in **All games**.
- Linux handheld owners can [build the NextUI preview](https://github.com/alyraffauf/kirakira/tree/v0.16.0#nextui-handhelds-preview) to browse their SD card and launch games through installed emulator paks.

## 0.15.2

- On dual-screen handhelds, your most recently suspended game or app now appears beside **Home** on the artwork screen with a green dot, even in folders and **Apps**. Moving from the grid to the artwork screen with a controller lands on its title, where the prompt reads **View sessions**. Press Confirm to open **Now playing**.
- Suspended tiles in the grid and tray show a small green dot at the bottom instead of a light along the edge.
- The selected game or app tile and its label no longer flicker after the grid slides into place, such as when opening a folder, returning **Home**, or opening **Apps**.

## 0.15.1

- Grids now fill from the top left on **Home**, in folders, in **Apps**, and in the companion app drawer. Short pages no longer float in the middle of the screen, and every page starts in the same place.
- **Up** and **Down** keep your column as you move between rows. If the next row is shorter, focus goes to its last item.
- Picking up a tile in the top row to move it no longer shifts the grid.
- A short last row in **Quick controls** keeps the normal tile size instead of stretching across the panel.

## 0.15.0

- **Home**, **Settings**, and the companion screen now share one grid, focus highlight, and controller layout. On single-screen handhelds, game artwork and device status sit beside the library. On dual-screen handhelds, the preview moves to the other display, and swapping screens clears old touch targets cleanly.
- Upgrading from 0.14.0 keeps your favorites, pins, shortcut tray order, grid size, and screen order. Finishing an artwork download or toggling a favorite from the companion no longer interrupts a tile move in progress.
- Faster cold launches, hot returns, and library scans, with lower browsing CPU use and smoother grid scrolling while keeping seasonal effects, focus slides, and artwork intact.
- Lower memory use while idle, browsing large libraries, or sitting in the background during play, with faster cache trimming when you switch to a game or another app.

## 0.14.0

- Use the D-pad or left stick to reach the status bar on the artwork screen. Press **Up** from the toolbar, or **Down** from the tray if you swapped screens. Release and press again to cross screens.
- Press **Start** to see **Now playing** and **Quick controls** above the menu tiles. Press confirm to open **Now playing** when you have a session or **Quick controls** otherwise.
- Closing either panel returns focus to the button you used. From the status bar, press **B** to return to your tile (**A** if swapped).

## 0.13.1

- Faster startup, library scans, search, and **Quick Jump**, with a smaller download and install size while keeping every visual and audio effect intact.
- Smoother browsing across game grids, toolbars, Settings previews, and **Now playing**, with parallel artwork decoding and off-UI video snap setup.
- Lower memory use while browsing, switching themes, reading PDF manuals, or leaving KiraKira in the background during play.
- Lighter lower-screen companion updates during play, with quieter 1 Hz timer redraws, lower audio overhead when muted or paused by other media, and snappier **Quick controls** slider response.

## 0.13.0

- Game tiles on **Home**, in folders, and in collections now take the shape of each game's cover art instead of shrinking wide or tall boxes inside bars. Console tiles, folders, apps, and shortcut tray pins stay square.
- Folder previews on the upper screen keep each cover's proportions and center single-game folders. Unscraped systems and games now show dedicated artwork, and **Quick Jump** docks into the top bar so it does not cover the first row of tiles.
- Dialogs, search filters, **Quick controls**, and **Activity log** share consistent rounded framing, smoother scroll fades, and cleaner spacing on high-density dual-screen handhelds.
- During play, the lower companion screen dims only its own controls and gives **PXPlay** both screens automatically in **Auto** mode.

## 0.12.2

- Removed the controller hints below the Home dock and in Settings, search, and dialogs. The shortcuts still work. You can find the button guide in **Settings → Controls**.

## 0.12.1

- The bottom of **Menu** now shows only **Quick controls** and **Settings**. The controller buttons for **Back** and **Open** still work.

## 0.12.0

- Press **Y** on a tile and use the D-pad or left stick to move through its options. The menu now regains controller focus after touch input.
- Move the right stick to jump between letters in **All games**, **Favorites**, **Apps**, and folders. Click the stick to search or filter games by system or genre.
- Open **Menu → Quick controls** to adjust volume and brightness, check Wi-Fi and Bluetooth status, or swap screens on a dual-screen handheld.
- On-screen prompts show what each button does. Choose the labels that match your controller in **Settings → System → Button style**.
- In **Settings → Appearance**, you can turn UI sounds, haptic feedback, and ambient music on or off separately. Choose **Music track** to play your own music on Home.

## 0.11.1

- Look for the pink handheld with cat ears in your app drawer. The new icon uses your system colors when you turn on Android's themed icons.

## 0.11.0

- **Preview Settings on the other screen.** On dual-screen handhelds, highlight a wallpaper or theme to see how it looks before you apply it. Browse Library and Achievements to see scan results and recent unlocks.
- **Set up your library from the empty grid.** KiraKira shows the next step for your device. You can grant file access, choose a ROM folder, or rescan for games. Installing or updating Android apps no longer triggers a full ROM scan.
- **Find the right control.** Four squares open Apps, and diagonal arrows change the grid size. Suspended games show which button resumes play, even if you swapped A and B. Resetting both wallpapers now asks for confirmation.
- **Quieter navigation.** Moving between tiles no longer triggers flashes or sparkles. For a still backdrop, turn off **Seasonal effects** in **Settings → Appearance**.
- **RetroAchievements** now recognizes more PC Engine and Atari Lynx games with ROM headers.

## 0.10.1

- On the lower screen, the toolbar and shortcut tray now highlight your selection the same way. The selected icon lifts slightly above a soft glow and a short underline. The toolbar no longer shows a box or corner star.

## 0.10.0

- **Built-in enhanced access on AYN and Retroid.** On supported firmware, KiraKira connects automatically. Check **Settings → System → Enhanced access** to see the connection. You can close a game with **X** in **Now playing** without setting up Shizuku.
- **Resume games opened elsewhere.** With enhanced access, return Home to find running emulators in **Now playing**. KiraKira shows the game when it can identify the ROM. Otherwise, choose **Return to app** to pick up where you left off.
- **Smoother navigation.** Game launches and returns animate across both screens. Controller focus is more predictable in menus, Settings and Game Details. Long presses follow your Android touch delay, and you can swipe through the screenshot gallery.
- **Live status and safer restores.** The Wi-Fi indicator updates as your connection changes. KiraKira now checks the entire backup before replacing your settings and layout.

## 0.9.1

- **Smooth seasonal ambient effects:** Seasonal particles now sync to each display’s native VSync refresh rate (60Hz / 90Hz / 120Hz+) with sub-millisecond frame timing instead of capping at 30fps, while still pausing immediately in-game, during video snaps, in Settings/dialogs, or in the background.

## 0.9.0

- **Now Playing & Quick-Kill:** Pressing Home while playing suspends your game in **Now playing** with live badges on tiles, a center upper status pill, and a **Now playing** switcher (`A` to resume, `X` to close, `Y` for options). Enable optional **Enhanced access** via Shizuku (**Settings → System → Enhanced access**) for one-press Quick-Kill of emulators and companion apps, automatic liveness checks, and optional auto-closing of previous emulators when switching games.
- **Artwork, scraping & visual polish:** Scrape missing covers, logos, and metadata on-device with **SteamGridDB** and **ScreenScraper**, extract zero-scrape embedded artwork directly from ROMs, customize Home wallpapers and per-game covers/backdrops, browse a full-screen **Screenshots** gallery in Game Details, toggle optional **Video snaps** on the upper display (disabled by default), and enjoy lightweight theme-matched **Seasonal effects**.
- **Library, onboarding & PC streaming:** Set up primary and extra ROM folders across internal storage and SD cards with the guided **ROM folders & setup** picker, choose per-system or per-game emulators in-app, and launch **Moonlight**, **Artemis**, and **GameHub / GameHub Lite** streaming shortcuts alongside your retro library.
- **Companion, Activity Log & display scaling:** Read in-game **Game Info** and flip through **PDF manuals** right on the lower companion display, track universal playtime in the new **Activity Log** with a **Most played** sort option, cycle three grid zoom levels with automatic external/docked display scaling, and check for new GitHub releases under **Settings → System**.

## 0.8.0

- **Controls & navigation:** Swap **A / B** (Confirm / Back) in **Settings → System**, turn pages with analog **L2 / R2** triggers, drag tiles across pages by touch, focus the empty tray `+` with the D-pad, scroll **Settings** and **Achievements** with a controller, and get immediate haptic feedback when holding the upper artwork to toggle logos.
- **Dual-screen & companion:** Playtime now saves across sessions and appears in Game Details. Choose **Auto**, **Companion**, or **Both screens** for any ROM or Android app, toggle **Use second screen** off when plugged into an external display, and see the clock and battery level in the companion top bar. Dialogs now open on the lower touch screen in default dual-screen mode and scale cleanly on smaller displays.
- **Library & launching:** Expanded offline emulator and system profiles (including official Azahar, MelonDS, DraStic, Dolphin, NetherSX2, DuckStation, PPSSPP, Flycast, and standard RetroArch), added directory-based game support and nested ES-DE artwork matching, refreshed the library automatically on app or storage changes, added accent-insensitive search across games, apps and folders, and added a **Sort games by recent** toggle.
- **RetroAchievements:** Fixed SNES copier-header hashing and N64 header validation, added cartridge matching for Sega, NEC, Atari, SNK, WonderSwan, Virtual Boy and system aliases, distinguished hardcore unlocks and mastery status, cached per-game achievement lists for offline viewing, and improved sign-in validation and rate-limit handling.
- **Backup & reliability:** Export and import your shelves, folders, pins, favorites and settings as JSON under **Settings → System** (excluding RetroAchievements credentials), get notified if a corrupted shelf backup was created, and enjoy improved screen-reader semantics, 4:3 backdrop proportions, and foreground memory trimming.

## 0.7.3

- Fixed controller navigation in game details. Press **X** on a game, then move left or right with the D-pad or left stick to select **Back**, **Play** or **Achievements** when available. Up and Down scroll the description without moving the highlight.

## 0.7.2

- Tiles in Home, Menu and Settings no longer show a double outline or flash of color when you move between them.
- Focused tiles stay centered on the AYN Thor. Reversing direction mid-bounce no longer makes tiles jump in size.

## 0.7.1

- System tiles now use [Systematic icons by baxysquare](https://github.com/baxysquare/baxy-retroarch-themes/tree/3798875e3a592b2b5d737212be3a2d4bc9454629/Systematic). Look for the Steam Deck icon on the Steam tile.
- Keep your place when rearranging Home, even if folder artwork refreshes mid-move.
- Known game pins return when you reinsert a storage card. Changing a game's favorite status no longer affects an Android app with a matching name.
- RetroAchievements sync rejects invalid progress counts and reads Nintendo DS games more reliably.
- Large cover images now stay within the artwork memory budget.

## 0.7.0

**Bloom**

- Open Settings from the Home gear or **Start → Settings**. Browse six sections on the lower display and preview your selection on the upper display.
- Try light and dark palettes in **Appearance**. The status pills, toolbar and dock now share your theme's tint.
- Home, Menu and Settings share squircle tiles and the same glow and sparkle effects. Glow is now built in. Use the grid button at the far right of Home for larger tiles.
- Keep your place when swapping displays in Settings. Screen readers now announce page changes without repeating the selected action during a sync.
- Library scans handle duplicate entries more reliably. Achievement sync keeps existing progress if a download stops partway through.

## 0.6.0

First public release for Android 13 and newer. Browse ES-DE libraries, launch games and apps, and use the second display for artwork or in-game controls.
