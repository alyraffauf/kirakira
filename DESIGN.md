# KiraKira on dual-screen handhelds

Use the supplied 3DS Home Menu reference for proportions and where the eye goes first. The player's two thumbs arrive at the lower grid, where a mint reflection and short underline mark the selected tile. Keep the top bright enough that artwork on the two panels feels like one composition.

## Layout

The early gallery used a single edge-to-edge poster above a titled dark grid. It left no place for the little shortcuts that make the 3DS Home Menu useful. The revised layout pulls the tools up to the hinge, removes the heading and reserves the top for status and a preview of what opens.

```
 Internet    trophy                         date    battery

             art    art   [ banner ]    art    art
                        Nintendo 3DS
                          24 titles

          Home    ♡   Recent   All   Search   Apps    Size
               ┌    ┐
                 3DS      DS      GBA     GBC
               └    ┘
                 GB       N64     SNES    game

                    ( ●   ●   ●   ● )
```

Center the preview, selection and tray on the physical hinge. Keep navigation tools near the hinge. Center the pinned shortcuts in a small translucent tray below the grid. Show a shortcut name only when focused. Reserve button hints for placing a tile. Touch, a D-pad and the left stick should all reach them. Keep the tile positions stable when moving across pages. Let covers fill the grid inside a folder. Use the top screen for artwork, game logos and achievement progress. A folder symbol identifies a collection. Put the platform alongside the selected game title, where it disambiguates games with the same name. Put longer descriptions behind X.

Use the current window bounds for each panel. Fit both axes with one scale, distribute additional height between rows and center the controls when extra width is available. Apply the same transform to touch and accessibility bounds. Render game posters at the artwork window’s pixel dimensions. When there is only one screen, keep the grid and skip the artwork surface.

## Visual language

Use milk white `#FCFDFE`, cool silver `#DFE4ED`, graphite `#293341`, slate `#62748B`, mint `#12D9AD` and sky `#149AEB`. Use Inter at optical size 28 with a medium weight for controls and semibold for the selected title. Color the shortcuts individually. Echo the pale offset rounded squares of the original top screen. The dark palette carries the same tints into deep graphite glass. The default System option tracks Android across both displays and dialogs.

Use a flat portrait of each handheld or controller above its short label. Preserve the silhouette, button layout and characteristic colors at tray size. A player's choice of folder artwork takes priority. Edit the vectors under `art/systems/` and refresh the packaged bitmaps with `art/render.sh`. Give pinned games their full cover. Keep the arrangement, artwork and labels local to the device.

Precompute reflections and shadows. Animate the focus area and stop at rest. Check the result on both screens with many games, an empty folder, long titles, a pin, a swapped layout and rapid changes of direction.

A heart marks a favorite on both grids and the tray. Keep Add to favorites or Remove from favorites first in a game or app's options. Pinning and favoriting are independent. When toolbar focus replaces the tray with a label, hide its touch targets too.

## Motion

Follow the thumb. Glow focus lifts the tile into a pool of mint light. With Corner focus, the corners stretch along the direction of travel and settle around the current tile. A quick reversal continues from the interpolated position. The selected icon lifts and light passes across it once. Folder tiles arrive in order of distance from the opening point, with at most 80 ms between the first start and the last. With a controller, use a short sideways motion for each page turn.

Once a touch moves far enough to count as a drag, match the full distance the finger has traveled. Keep the point under the finger fixed on a lifted tile, page or artwork. Ease into place on release. Let the user catch a moving page and reverse direction without a jump.

Keep the top status bar still. Let the image settle from a 3.9 percent enlargement over 374 ms when a user pauses. Rapid movement skips the enlargement. Full-screen crossfades were removed after their impact showed up on the lower display. Keep cover decoding off both UI paths and let the displays rest between actions.

## Companion

Keep the game on the upper screen and use the lower panel like an open game case. One uninterrupted illustration fades to graphite. Keep all companion views dark even when Home uses the pearl palette. Place the cover beside the full title and set the system name in smaller Inter. Keep the timer, gold trophy and mint progress line in one row. Avoid competing panels or permanent lists of achievements. For Android apps, center a glass tile on the dark Home background. Keep the glass tray centered where the player's thumbs already expect it.

Reuse Home's toolbar at the hinge, violet Apps symbol, glass tiles and tray position. The house returns to KiraKira. Apps or an upward swipe reveals two rows of five apps with their names. The drawer has its own page position. Track horizontal motion at the finger's speed and reveal the neighboring page as it moves. Keep the toolbar and tray fixed. Start easing only on release and let a new touch take over at the current position. Keep the tray accessible and close the drawer after opening an app.

The sun reveals the slider. Use a mint chain and the word Both when the screens are linked, a broken chain and Lower when independent. Start dim, brighten on touch, and dim after twelve idle seconds. Keep the drawer and trophies readable while open. The moon blanks the lower panel. A tap on the black screen only wakes it. Keep controller input on the game. Stop updating when hidden and give DS and 3DS software the whole display.
