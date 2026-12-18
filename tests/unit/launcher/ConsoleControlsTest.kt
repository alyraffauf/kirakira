package town.aly.kirakira

import android.view.KeyEvent
import java.io.File

object ConsoleControlsTest {
    @JvmStatic
    fun main(args: Array<String>) {
        buttonStylesAndSwappedAB()
        buttonPromptsContextualAndResponsive()
        quickJumpIndexingAndRightStick()
        libraryFilterChipsAndSearchIndex()
        controllerKeyboardNavigationAndEditing()
        sheetStackAndMotionCadence()
        println("Button glyph styles, prompt bar, Quick Jump, search filters, OSK and sheet stack passed")
    }

    private fun buttonStylesAndSwappedAB() {
        val prefs = Preferences.create()
        check(ButtonStyle.read(prefs) == ButtonStyle.NINTENDO)
        for (style in ButtonStyle.entries) {
            ButtonStyle.write(prefs, style)
            check(ButtonStyle.read(prefs) == style)
        }
        // Cycling forward and backward wraps across all 3 styles.
        check(ButtonStyle.NINTENDO.next(1) == ButtonStyle.XBOX)
        check(ButtonStyle.XBOX.next(1) == ButtonStyle.PLAYSTATION)
        check(ButtonStyle.PLAYSTATION.next(1) == ButtonStyle.NINTENDO)
        check(ButtonStyle.NINTENDO.next(-1) == ButtonStyle.PLAYSTATION)

        // Malformed / unknown prefs fall back cleanly to Nintendo.
        prefs.edit().putString(ButtonStyle.PREF_KEY, "SEGA").apply()
        check(ButtonStyle.read(prefs) == ButtonStyle.NINTENDO)
        prefs.edit().putBoolean(ButtonStyle.PREF_KEY, true).apply()
        check(ButtonStyle.read(prefs) == ButtonStyle.NINTENDO)

        // Backup persistence includes buttonStyle.
        check(!LauncherBackup.excludes(ButtonStyle.PREF_KEY))
        ButtonStyle.write(prefs, ButtonStyle.XBOX)
        val encoded = LauncherBackup.export(prefs.all)
        val restored = Preferences.create()
        LauncherBackup.read(encoded.inputStream()).restore(restored)
        check(ButtonStyle.read(restored) == ButtonStyle.XBOX)

        // Glyph tokens respect Swap A/B across all 3 styles.
        val std = ControllerButtons.STANDARD
        val swp = ControllerButtons.SWAPPED
        check(ButtonStyle.NINTENDO.confirmText(std) == "A" && ButtonStyle.NINTENDO.cancelText(std) == "B")
        check(ButtonStyle.NINTENDO.confirmText(swp) == "B" && ButtonStyle.NINTENDO.cancelText(swp) == "A")
        check(ButtonStyle.XBOX.token(PromptButton.L_R, std).text == "LB/RB")
        check(ButtonStyle.XBOX.token(PromptButton.SELECT, std).text == "View")
        check(ButtonStyle.XBOX.token(PromptButton.START, std).text == "Menu")
        check(ButtonStyle.PLAYSTATION.confirmText(std) == "✕" && ButtonStyle.PLAYSTATION.cancelText(std) == "○")
        check(ButtonStyle.PLAYSTATION.confirmText(swp) == "○" && ButtonStyle.PLAYSTATION.cancelText(swp) == "✕")
        check(ButtonStyle.PLAYSTATION.confirmSpoken(std) == "Cross")
        check(ButtonStyle.PLAYSTATION.confirmSpoken(swp) == "Circle")
        check(ButtonStyle.PLAYSTATION.token(PromptButton.X, std).glyph == ButtonGlyphKind.PS_SQUARE)
        check(ButtonStyle.PLAYSTATION.token(PromptButton.Y, std).glyph == ButtonGlyphKind.PS_TRIANGLE)
        check(ButtonStyle.PLAYSTATION.token(PromptButton.L_R, std).text == "L1/R1")

        // ResumeHint respects style and swap.
        val session =
            SuspendedGame(
                entryKey = "gba/Metroid.gba",
                title = "Metroid",
                systemLabel = "GBA",
                packageName = "com.retroarch",
                componentName = "",
                playerName = "RetroArch",
                isRom = true,
            )
        val psSwappedHint = ResumeHint(session, swp, ButtonStyle.PLAYSTATION)
        check(psSwappedHint.button == "Circle" && psSwappedHint.token.glyph == ButtonGlyphKind.PS_CIRCLE)
    }

    private fun buttonPromptsContextualAndResponsive() {
        val base =
            ButtonPrompts.GridState(
                loaded = true,
                overview = false,
                moving = false,
                inToolbar = false,
                inTray = false,
                emptyTrayFocused = false,
                hasSelection = true,
                isFolder = false,
                isRom = true,
                isSuspended = false,
                pages = 3,
                hasSecondDisplay = true,
                canQuickJump = true,
            )
        val gamePrompts = ButtonPrompts.forGrid(base)
        val text = ButtonPrompts.formatText(gamePrompts, ButtonStyle.NINTENDO, ControllerButtons.STANDARD)
        check("[A] Play" in text && "[X] Details" in text && "[Y] Options" in text)
        check("[R-Stick] A–Z" in text && "[L/R] Page" in text && "[Select] Swap" in text && "[B] Back" in text)

        // Suspended ROM switches Play -> Resume.
        val resumed = ButtonPrompts.forGrid(base.copy(isSuspended = true))
        check(resumed.first().label == "Resume")
        val resumedApp = ButtonPrompts.forGrid(base.copy(isRom = false, isSuspended = true))
        check(resumedApp.first().label == "Return" && resumedApp.any { it.button == PromptButton.X && it.label == "Info" })

        // Moving tile shows Place / Cancel only.
        val moving = ButtonPrompts.forGrid(base.copy(moving = true))
        check(moving.map { it.label } == listOf("Place", "Cancel"))

        // Folder on overview hides Details and Back.
        val homeFolder = ButtonPrompts.forGrid(base.copy(overview = true, isFolder = true, canQuickJump = false))
        check(homeFolder.first().label == "Open")
        check(homeFolder.none { it.button == PromptButton.X || it.button == PromptButton.CANCEL })

        // Now Playing & Details prompts.
        val np = ButtonPrompts.forNowPlaying(isRom = true, enhanced = true)
        check(ButtonPrompts.formatText(np, ButtonStyle.PLAYSTATION, ControllerButtons.SWAPPED).startsWith("[○] Resume"))
        val details = ButtonPrompts.forDetails(isSuspended = false, hasEmulatorOption = true)
        check(details.any { it.button == PromptButton.Y && it.label == "Emulator" })

        // Responsive width fitting drops lowest-priority prompts first while keeping order.
        val fitted =
            ButtonPrompts.fitToWidth(gamePrompts, maxWidth = 250f, gap = 10f) { 75f }
        check(fitted.size == 3)
        check(fitted.first().button == PromptButton.CONFIRM)
        check(fitted.none { it.button == PromptButton.SELECT })
    }

    private fun quickJumpIndexingAndRightStick() {
        val entries =
            listOf(
                Entry(Fixtures.ADVANCE, File("1942.gba"), emptyMap()),
                Entry(Fixtures.ADVANCE, File("Advance Wars.gba"), emptyMap()),
                Entry(Fixtures.ADVANCE, File("Élan.gba"), emptyMap()),
                Entry(Fixtures.ADVANCE, File("Étoile.gba"), emptyMap()),
                Entry(Fixtures.ADVANCE, File("Zelda.gba"), emptyMap()),
            )
        val idx = QuickJumpIndex.build(entries)
        check(QuickJump.bucketIndex("1942") == 0)
        check(QuickJump.bucketIndex("Élan") == 5) // E
        check(QuickJump.bucketIndex("...Zero") == 26) // Z
        check(idx.indexForBucket(0) == 0 && idx.countForBucket(0) == 1)
        check(idx.indexForBucket(1) == 1 && idx.countForBucket(1) == 1)
        check(idx.indexForBucket(5) == 2 && idx.countForBucket(5) == 2)
        check(idx.indexForBucket(26) == 4 && idx.countForBucket(26) == 1)
        check(!idx.hasBucket(2))

        // Forward and backward stepping wrap across populated buckets.
        val s1 = checkNotNull(idx.stepFromItem(entries[0], 1))
        check(s1.bucket == 1 && s1.itemIndex == 1)
        val s2 = checkNotNull(idx.stepFromItem(entries[4], 1))
        check(s2.bucket == 0 && s2.itemIndex == 0)
        val s3 = checkNotNull(idx.stepFromItem(entries[0], -1))
        check(s3.bucket == 26 && s3.itemIndex == 4)

        // Direct jump to unpopulated letter snaps cleanly to next populated bucket.
        val snap = checkNotNull(idx.jumpToBucket(3)) // C -> E
        check(snap.bucket == 5 && snap.itemIndex == 2)
        check(QuickJump.bucketForKeyCode(KeyEvent.KEYCODE_A) == 1)
        check(QuickJump.bucketForKeyCode(KeyEvent.KEYCODE_Z) == 26)
        check(QuickJump.bucketForKeyCode(KeyEvent.KEYCODE_5) == 0)
        check(QuickJump.bucketForKeyCode(KeyEvent.KEYCODE_DPAD_UP) == -1)

        // Right-stick hysteresis & NaN safety.
        check(Pad.rightStickDirection(Float.NaN, 0f, 0) == 0)
        check(Pad.rightStickDirection(0.65f, 0f, 0) == 0)
        check(Pad.rightStickDirection(0.66f, 0f, 0) == 1)
        check(Pad.rightStickDirection(0.45f, 0f, 1) == 1)
        check(Pad.rightStickDirection(0.43f, 0f, 1) == 0)
        check(Pad.rightStickDirection(0f, -0.70f, 0) == -1)
        check(Pad.rightStickDirection(0f, 0.70f, 0) == 1)
    }

    private fun libraryFilterChipsAndSearchIndex() {
        check(!LibraryFilter.isMultiplayer(""))
        check(!LibraryFilter.isMultiplayer("1"))
        check(!LibraryFilter.isMultiplayer("1 player"))
        check(LibraryFilter.isMultiplayer("2"))
        check(LibraryFilter.isMultiplayer("1-4"))
        check(LibraryFilter.isMultiplayer("2+"))
        check(LibraryFilter.isMultiplayer("1-2 (co-op)"))

        val library = Library()
        library.systems.add(Entry(Fixtures.ADVANCE.folder, Fixtures.ADVANCE.title, Fixtures.ADVANCE))
        library.systems.add(Entry(Fixtures.DS.folder, Fixtures.DS.title, Fixtures.DS))
        val pokemon =
            Entry(
                Fixtures.ADVANCE,
                File("Pokemon.gba"),
                mapOf("name" to "Pokémon Emerald", "genre" to "RPG, Adventure", "players" to "1-4"),
            ).apply { favorite = true }
        val mario =
            Entry(
                Fixtures.DS,
                File("Mario.nds"),
                mapOf("name" to "New Super Mario Bros", "genre" to "Platformer", "players" to "2"),
            ).apply { lastPlayed = 1000L }
        val metroid =
            Entry(
                Fixtures.ADVANCE,
                File("Metroid.gba"),
                mapOf("name" to "Metroid Fusion", "genre" to "Action / Adventure", "players" to "1"),
            )
        val clock = Entry.app("com.clock", "Main", "Clock").apply { favorite = true }
        library.games.addAll(listOf(pokemon, mario, metroid))
        library.apps.add(clock)

        val browser = Browser()
        browser.rebuild(library)
        val raSet = setOf(pokemon.key, metroid.key)
        val hasRa: (Entry) -> Boolean = { it.key in raSet }
        val searchIndex = LibraryFilter.SearchIndex.build(library, browser.shelf, browser.index)

        // Accent-insensitive text match.
        val byQuery = searchIndex.filter(SearchFilter(query = "pokemon"), hasRa)
        check(byQuery == listOf(pokemon))

        // Filter chips: System, Genre, Favorites, Unplayed, Multiplayer, RetroAchievements.
        check(searchIndex.filter(SearchFilter(system = Fixtures.DS.folder), hasRa) == listOf(mario))
        check(searchIndex.filter(SearchFilter(genre = "adventure"), hasRa) == listOf(pokemon, metroid))
        check(searchIndex.filter(SearchFilter(favoritesOnly = true), hasRa) == listOf(pokemon, clock))
        check(searchIndex.filter(SearchFilter(unplayedOnly = true), hasRa) == listOf(pokemon, metroid))
        check(searchIndex.filter(SearchFilter(multiplayerOnly = true), hasRa) == listOf(pokemon, mario))
        check(searchIndex.filter(SearchFilter(achievementsOnly = true), hasRa) == listOf(pokemon, metroid))

        // Combined chips: GBA + Multiplayer + Unplayed + RA + Favorite -> only Pokémon Emerald.
        val combined =
            SearchFilter(
                system = Fixtures.ADVANCE.folder,
                favoritesOnly = true,
                unplayedOnly = true,
                multiplayerOnly = true,
                achievementsOnly = true,
            )
        check(searchIndex.filter(combined, hasRa) == listOf(pokemon))
        for (entry in listOf(pokemon, mario, metroid, clock)) {
            check(LibraryFilter.matches(entry, combined, hasAchievements = hasRa) == (entry === pokemon))
        }
        val genres = LibraryFilter.extractGenres(library.games)
        check(genres.first() == "Adventure" && "RPG" in genres && "Platformer" in genres)

        // Browser.applySearch updates tab, title, and items cleanly.
        browser.applySearch(combined, hasRa)
        check(browser.tab == Browser.SEARCH && browser.items == listOf(pokemon))
        check("Favorites" in browser.title() && "Multiplayer" in browser.title())
        browser.applySearch(SearchFilter(), hasRa)
        check(browser.tab == Browser.ALL && browser.items.size == 3)
    }

    private fun controllerKeyboardNavigationAndEditing() {
        check(ControllerKeyboard.ROWS.size == 4)
        check(ControllerKeyboard.ROWS.all { it.size == ControllerKeyboard.COLUMNS })
        var text = ""
        text = ControllerKeyboard.applyKey(text, checkNotNull(ControllerKeyboard.keyAt(1, 0))) // q
        text = ControllerKeyboard.applyKey(text, checkNotNull(ControllerKeyboard.keyAt(3, 7))) // space
        text = ControllerKeyboard.applyKey(text, checkNotNull(ControllerKeyboard.keyAt(3, 7))) // duplicate space ignored
        check(text == "q ")
        text = ControllerKeyboard.applyKey(text, checkNotNull(ControllerKeyboard.keyAt(3, 8))) // backspace
        check(text == "q")
        text = ControllerKeyboard.applyKey(text, checkNotNull(ControllerKeyboard.keyAt(3, 8))) // backspace
        check(text == "")
        // Horizontal wrap & vertical edge exit.
        check(ControllerKeyboard.stepHorizontal(0, 0, -1) == (0 to 9))
        check(ControllerKeyboard.stepHorizontal(0, 9, 1) == (0 to 0))
        check(ControllerKeyboard.stepVertical(0, 3, -1) == null)
        check(ControllerKeyboard.stepVertical(3, 3, 1) == null)
        check(ControllerKeyboard.stepVertical(1, 4, 1) == (2 to 4))
    }

    private fun sheetStackAndMotionCadence() {
        val stack = SheetStack<String>()
        check(stack.isEmpty() && stack.top() == null)
        check(stack.push("details", stackOnTop = false).isEmpty())
        check(stack.push("options", stackOnTop = true).isEmpty())
        check(stack.push("emulator", stackOnTop = true).isEmpty())
        check(stack.size == 3 && stack.top() == "emulator")
        // Replacing stack dismisses existing sheets in reverse LIFO order.
        val dismissed = stack.push("search", stackOnTop = false)
        check(dismissed == listOf("emulator", "options", "details"))
        check(stack.size == 1 && stack.top() == "search")
        check(stack.remove("search") && stack.isEmpty())

        // Motion cadence respects Android's animations-disabled setting.
        for (style in SheetStyle.entries) {
            check(SheetMotion.initialTranslation(style, wide = true, animatorsEnabled = false, scale = 1f) == (0f to 0f))
            check(SheetMotion.initialTranslation(style, wide = false, animatorsEnabled = false, scale = 1f) == (0f to 0f))
        }
        val (wideSlideX, wideSlideY) = SheetMotion.initialTranslation(SheetStyle.SLIDE_OVER, wide = true, animatorsEnabled = true, scale = 1f)
        val (narrowSlideX, narrowSlideY) = SheetMotion.initialTranslation(SheetStyle.SLIDE_OVER, wide = false, animatorsEnabled = true, scale = 1f)
        check(wideSlideX > 0f && wideSlideY == 0f)
        check(narrowSlideX == 0f && narrowSlideY > 0f)
    }
}
