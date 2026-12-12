# Testing KiraKira

Run from the repository root with JDK 21 and Android SDK Platform 35. The `./test.sh` suites use temporary files on the host. They need no device, ROMs, account or API key. On first use, `test.sh` uses curl to download QuickTheories, kXML and Android JSON from Maven Central. It checks their SHA-256 digests with shasum on every run. The cache lives under `build/test-deps`. The APK build uses none of these libraries.

```sh
./test.sh
./test.sh --unit
./test.sh --properties
SEED=31415926 CASES=20000 ./test.sh --properties navigation
```

Each run prints a command for each selected property suite. To investigate a failure, first check out the failing revision and run the printed command. QuickTheories shrinks the failure. Look for the shortest reported inputs and the first divergent step in the output. Save the actual failing sequence as a small example in `tests/*Test.kt` before changing the implementation. The generator can change even when the seed stays the same.

The default seed is 46133 and the example budget is 1,000. Increasing `CASES` increases the search budget, without guaranteeing that every combination will occur. The runner saves failing reports as `build/failure-*.log`. GitHub Actions runs that default search and a second pass using the workflow run ID as the seed with a budget of 3,000. Failed property reports are available as artifacts for 14 days.

## What each suite checks

| Suite | Inputs and expected behavior |
| --- | --- |
| `navigation` | Home and folder histories of up to 90 actions. Reconstruct each move from the saved order and check cursor, tile keys, page boundaries, layout changes, cancellation and the latest artwork snapshot. |
| `collections` | Toggle game and app favorites, play games, change focus, rescan and switch views. Compare alphabetical membership, recency order and both grid and tray focus with an independent model. |
| `shelf` | Pin, unpin, swap, lose media, recover media, delete a folder and restart. Compare the complete slot order and the visible tray. Round-trip the production JSON through an in-memory preferences adapter. |
| `input` | Press and release histories at the stick thresholds, with simultaneous D-pad signals. Compare the chosen direction to the closest cardinal direction with hat priority. |
| `art` | Shared image paths, partial coverage, explicit choices, resets, removals and reorders. Independently rank the candidates for the tile, banner and four previews. |
| `hash` | Synthesize cartridges with header, byte order and block boundary variations. Compare raw and ZIP digests with the expected logical bytes. Each of three file-heavy properties gets one tenth of the budget, between 1 and 200 examples. |
| `scan` | Exhaust all 96 combinations of two ROM metadata states, XML record ordering and cover source types. Include a nested namesake, save files and a hidden file. This suite ignores the random seed and budget. |

The host regressions also check mixed PC shortcuts, custom system discovery, playlist handling, panel geometry and every packaged system portrait. The geometry checks exercise both panel roles at multiple widths and heights. They check the math behind gesture and accessibility positions. They cannot confirm Android display routing.

## Screen reader checks

The host build compiles the Android test client. Run it separately on a dual-screen handheld with KiraKira installed, USB debugging authorized and `ANDROID_SERIAL` set. Each run installs a temporary test APK, reads KiraKira's controls through Android UiAutomation and uninstalls the client on exit. It leaves existing accessibility services enabled. Use an Apps collection with at least two pages and at least two tiles on the current page.

1. Start on the KiraKira Home grid with no dialog open. Run `./tests/device/run.sh home`. It focuses and previews an app, checks that its artwork changed on the other display, pages away and rejects the old tile's action. It scrolls back and returns Home. Repeat after swapping screens with Select.
2. Open a single-screen app such as Clock from KiraKira. With the companion visible and awake, run `./tests/device/run.sh companion`. It pages through the drawer, opens and cancels a favorite prompt, checks that the brightness slider advertises a range and an adjustment action, and blanks and wakes the lower screen. It does not adjust brightness or save a favorite.
3. On a device with TalkBack and speech installed, check spoken labels, touch exploration, swipe order, the actions menu, and focus after closing a dialog. Try a game, a folder and a tray shortcut. Confirm the D-pad still controls the upper app during a companion session.

The client checks the controls presented to accessibility services. Listening to TalkBack and checking its behavior across displays are separate manual checks.

## Navigation on the handheld

Run `./test.sh --unit` to check system order, short pages, drag distances at both display widths and interrupted animations. On the Duo, try both the D-pad and the left stick at the end of a lower row. Check the same row on the next page, continue across a system boundary and reverse direction. Repeat with a pinned game between systems on Home.

Hold a partial swipe on the grid and then on the artwork. Reverse direction before releasing, then catch a settling page. The content should stay under the finger. Repeat after swapping displays. Hold a tile, drag it over another tile and cancel to check that the original order returns.

## Favorites and focus

1. Press Y on a game, an app and a tray shortcut. Check that the first action adds or removes the heart. Hold a tile to reach the same action by touch. Folders have no heart.
2. Add an app from the tray while Favorites is empty. Verify the heart on the grid and tray after a rescan and a restart. Remove the last favorite with the tray focused. The pin and tray position should survive.
3. Move focus to the toolbar. Y and X should leave the toolbar focused. Holding the footer where a tray shortcut used to be should only dismiss toolbar focus. Verify a blank search shows All games.
4. With a single-screen test app running, hold a shortcut in the companion and in its drawer. Verify the prompt leaves controller focus on the top screen. Tap outside, then confirm an edit. Cancelled or scrolling gestures must never launch the target.
5. Catch a settling horizontal swipe with a short downward pull in the drawer. The icons should settle completely. Repeat a caught swipe across a page boundary, then cancel with a second finger. Verify the original page stays selected.

## Companion

Run `./test.sh --unit` for the launch policy, shortcut routing and timer boundaries. To check Android's display and controller behavior, use a single-screen game with no unsaved session.

1. Set Home to Light. Launch the game and check that the companion shows its title. Tap the trophy on a matched game and scroll the list.
2. Verify that Apps and the trophy list are dark. Swipe up from the artwork to open Apps. Hold a partial horizontal swipe, reverse it and release. The icons should follow the finger in both directions while the toolbar and tray stay fixed. Check a short flick and a slow drag past halfway. Open Settings and press Back. The same game task should stay on the upper display. Check that `adb shell dumpsys input` reports the primary display as focused again.
3. Check the sun slider in Both and Lower modes. Only Both should move the upper screen. Restore the original brightness and link preference. After twelve idle seconds only the lower screen should dim. Check both values in `adb shell dumpsys display`.
4. Blank the lower screen. A tap on a shortcut should only wake it. The upper screen should keep its brightness and input focus.
5. Tap PokéDaisy. KiraKira should select its tile without launching it. Open it deliberately and confirm that it has both screens.
6. Return Home and restore the original appearance. The companion's dimming should never affect Home.

## Investigation notes

The initial baseline was `3a6cd00`. The standalone regressions cover these small witnesses.

- Two sibling ROMs share a stem. Hiding the ZIP must leave the raw cartridge's title and favorite state intact.
- A directory called `Twin.png` cannot supply artwork. The next available file should win.
- A 520-byte DS image has both programs and a pointer to an optional icon beyond EOF. Its ZIP and raw digests should agree. Truncated programs still fail.
- Move the first game past the second in a custom folder. The tray and Home should immediately agree on the new preview.
- Remove a shortcut chosen as a system tile. The default symbol should look the same whether the shortcut is still available elsewhere or disappears from storage.

Seed 1234 exposed the DS ZIP case. Seed 20261211 exercised the stale folder previews. Seed 46133 exposed the directory fallback before the scanner checks became exhaustive. Temporary mutations to cancellation, visible-slot replacement, artwork deduplication and the stick release threshold each triggered a failure. These mutations are absent from the repository.

Host tests cover Kotlin logic. They cannot verify Android input dispatch, storage grants, asynchronous bitmap delivery, real emulator launches, or the remote achievement catalog. See [device measurements](../BENCHMARKS.md) for the separate rendering checks.
