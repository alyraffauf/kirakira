# Upgrading from Kotlin to Rust

These Android 15 emulator captures use the same sample library. The upper display is 1280 × 720 and the lower display is 1280 × 960. Select a screenshot for the original PNG.

## Home on two screens

The Game Boy Advance folder is selected. The upper screen shows the folder preview, and the lower screen shows the grid.

| Before · Kotlin 0.14.0 | After · Rust |
| --- | --- |
| [![Game Boy Advance preview on the upper display in Kotlin](kotlin-artwork.png)](kotlin-artwork.png)<br>[![Home grid on the lower display with Game Boy Advance selected in Kotlin](kotlin-home.png)](kotlin-home.png) | [![Game Boy Advance preview on the upper display in Rust](rust-artwork.png)](rust-artwork.png)<br>[![Home grid on the lower display with Game Boy Advance selected in Rust](rust-home.png)](rust-home.png) |

## Home on one screen

The preview, library and device status share the wide display when the second screen is off.

| Before · Kotlin 0.14.0 | After · Rust |
| --- | --- |
| [![Single-screen Home with Game Boy Advance selected in Kotlin](kotlin-single.png)](kotlin-single.png) | [![Single-screen Home with Game Boy Advance selected in Rust](rust-single.png)](rust-single.png) |

## Compact grid and Settings

The first pair shows the swapped layout. Game Boy Advance and Example kept their places in the tray after the upgrade. The second pair shows Appearance selected in Settings.

| Before · Kotlin 0.14.0 | After · Rust |
| --- | --- |
| [![Compact Home on the wide panel with GBA and Example pinned in Kotlin](kotlin-pins.png)](kotlin-pins.png) | [![Compact Home on the wide panel with GBA and Example pinned in Rust](rust-pins.png)](rust-pins.png) |
| [![Settings with Appearance selected on the wide display in Kotlin](kotlin-settings.png)](kotlin-settings.png) | [![Settings with Appearance selected on the wide display in Rust](rust-settings.png)](rust-settings.png) |

## Scrolling in System settings

Both captures show the Rust app. Starting on **Swap screens**, the same 110 px upward swipe used to jump to **Import backup** on row seven. It now selects **Use second screen** on row two. The [Android test](../../../tests/device/reader/settings.rs) checks that a short drag leaves the next row selected.

| Before · Rust | Fixed · Rust |
| --- | --- |
| [![Import backup at row 7](swipe-before.png)](swipe-before.png) | [![Use second screen at row 2](swipe-after.png)](swipe-after.png) |
