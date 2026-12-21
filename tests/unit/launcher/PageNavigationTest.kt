package town.aly.kirakira

object PageNavigationTest {
    private val small = TileLayout.forPanel(wide = false, dense = false, overview = true)
    private val wide = TileLayout.forPanel(wide = true, dense = false, overview = true)

    private fun grid() {
        val panel = PanelLayout(false, 1280, 960)
        val large = PanelLayout(true, 1920, 1080)
        check(small.x(0, 6) == small.x(0, 8) && small.y(0, 6, panel) == 304f)
        check(small.x(4, 6) == small.x(5, 8) && small.x(5, 6) == small.x(6, 8))
        check(small.y(4, 6, panel) == 604f)
        check(wide.x(4, 6) == wide.x(4, 10) && wide.x(5, 6) == 0f)
        check(wide.y(5, 6, large) == 681f)

        val nav = PageNavigation()
        nav.push(Page.SETTINGS)
        for (i in 0..3) {
            nav.focus(i)
            nav.move(0, 1, 6, small)
            check(nav.index == if (i <= 1) 4 else 5)
            nav.move(0, -1, 6, small)
            check(nav.index == if (i <= 1) 1 else 2)
        }
        nav.focus(4)
        nav.move(-1, 0, 6, small)
        check(nav.index == 5)
        // Swapping displays moves System to the middle of a one-tile row.
        nav.move(1, 0, 6, wide)
        check(nav.index == 5)
        nav.move(0, -1, 6, wide)
        check(nav.index == 2)
        nav.move(0, 1, 6, wide)
        check(nav.index == 5)

        for (screen in listOf(panel, large)) {
            val dense = TileLayout.forPanel(screen.wide, dense = true, overview = true)
            check(dense.usedRows(6) == 1 && dense.x(0, 6) == -dense.x(5, 6))
            nav.move(0, -1, 6, dense)
            check(nav.index == 5)
            nav.move(1, 0, 6, dense)
            check(nav.index == 0)
            nav.push(Page.MENU, 5)
            nav.move(0, -1, 10, dense)
            check(nav.index == 9)
            nav.move(-1, 0, 10, dense)
            check(nav.index == 8)
            nav.move(0, 1, 10, dense)
            check(nav.index == dense.rowSize(0, 8) / 4)
            nav.back()
            nav.focus(5)
        }

        // Large density (narrow 3x2, wide 4x2) and docked profiles (6x2, 7x3, 10x5).
        val largeSmall = TileLayout.forPanel(panel, TileLayout.Density.LARGE, overview = true)
        check(largeSmall.columns == 3 && largeSmall.rows == 2 && largeSmall.usedRows(6) == 2)
        nav.focus(0)
        nav.move(0, 1, 6, largeSmall)
        check(nav.index == 3)
        nav.move(-1, 0, 6, largeSmall)
        check(nav.index == 5)
        nav.move(0, -1, 6, largeSmall)
        check(nav.index == 2)

        val largeWide = TileLayout.forPanel(large, TileLayout.Density.LARGE, overview = true)
        check(largeWide.columns == 4 && largeWide.rows == 2 && largeWide.usedRows(6) == 2)
        nav.focus(0)
        nav.move(0, 1, 6, largeWide)
        check(nav.index == 4)

        val docked = PanelLayout(true, 3840, 2160, docked = true)
        for (density in TileLayout.Density.entries) {
            val dockedLayout = TileLayout.forPanel(docked, density, overview = true)
            check(dockedLayout.usedRows(6) == 1 && dockedLayout.x(0, 6) == -dockedLayout.x(5, 6))
            nav.focus(5)
            nav.move(1, 0, 6, dockedLayout)
            check(nav.index == 0)
            nav.move(0, 1, 6, dockedLayout)
            check(nav.index == 0)
        }
    }

    private fun hubGeometry() {
        val panels = listOf(
            PanelLayout(false, 1280, 960),
            PanelLayout(true, 1920, 1080),
            PanelLayout(true, 3840, 2160, docked = true),
        )
        for (panel in panels) {
            for (density in TileLayout.Density.entries) {
                // Settings has 5 or 6 tiles depending on the display. Menu has 8.
                for (count in listOf(5, 6, 8)) {
                    val layout = TileLayout.forMenu(panel, density, count)
                    check(layout.capacity() >= count)
                    val expectedCols = if (count <= 6) 3 else 4
                    check(layout.columns == expectedCols && layout.usedRows(count) == 2) {
                        "Expected ${expectedCols}x2 hub for $count tiles at $density on $panel, got ${layout.columns}x${layout.rows}"
                    }
                    val radius = layout.tile * .61f
                    for (index in 0 until count) {
                        val x = layout.x(index, count)
                        val y = layout.y(index, count, panel)
                        val hits = (0 until count).count {
                            kotlin.math.abs(x - layout.x(it, count)) <= radius &&
                                kotlin.math.abs(y - layout.y(it, count, panel)) <= radius
                        }
                        check(hits == 1) { "Ambiguous tile $index at $density on $panel" }
                    }
                    val page = if (count == 8) Page.MENU else Page.SETTINGS
                    val firstTop = page.tileY(layout, 0, count, panel) - radius
                    val lastBottom = page.tileY(layout, count - 1, count, panel) + radius
                    if (page == Page.MENU) {
                        check(firstTop > Page.MENU_ACTION_Y + PanelLayout.BAR_HEIGHT / 2)
                        check(lastBottom < panel.height)
                    } else {
                        check(lastBottom < panel.height - PanelLayout.BAR_INSET - 74f)
                    }
                }
            }
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        grid()
        hubGeometry()
        val nav = PageNavigation()
        // With no sessions, Quick controls occupies the top row alone.
        nav.push(Page.MENU, Page.MENU_TILES)
        nav.move(-1, 0, 9, small)
        check(nav.index == 8)
        nav.move(0, 1, 9, small)
        check(nav.index == 2)
        nav.move(0, -1, 9, small)
        check(nav.index == 8)
        // Two actions. Move right to Quick controls, then down to the right half.
        nav.move(1, 0, 10, small)
        check(nav.index == 9)
        nav.move(0, 1, 10, small)
        check(nav.index == 2)
        nav.focus(3)
        nav.move(0, -1, 10, small)
        check(nav.index == 9)
        nav.move(0, 1, 10, small)
        check(nav.index == 3)
        nav.move(0, 1, 10, small)
        check(nav.index == 7)
        nav.push(Page.SETTINGS)
        check(nav.parent == Page.MENU)
        nav.move(-1, 0, 6, small)
        check(nav.index == 3)
        nav.move(0, 1, 6, small)
        check(nav.index == 5)
        nav.push(Page.SYSTEM)
        nav.move(0, -1, 3, small)
        check(nav.index == 2)
        nav.back()
        check(nav.page == Page.SETTINGS && nav.index == 5)
        nav.back()
        check(nav.page == Page.MENU && nav.index == 7)
        nav.close()
        check(nav.page == null && nav.parent == null)

        nav.push(Page.SETTINGS)
        nav.push(Page.APPEARANCE)
        nav.focus(2)
        nav.push(Page.DARK, 4)
        nav.move(0, 1, 5, small)
        check(nav.index == 0)
        nav.back()
        check(nav.page == Page.APPEARANCE && nav.index == 2)
        nav.back()
        check(nav.page == Page.SETTINGS && nav.parent == null)
        nav.push(Page.CONTROLS)
        nav.move(0, -1, 0, small)
        check(nav.index == 0)
        nav.close()

        // Single-screen Settings hides Companion (5 tiles instead of 6).
        nav.push(Page.SETTINGS)
        nav.focus(0)
        nav.move(0, 1, 5, small)
        check(nav.index == 4)
        nav.move(1, 0, 5, small)
        check(nav.index == 4)
        nav.move(0, -1, 5, small)
        check(nav.index == 2)
        nav.focus(4)
        nav.move(1, 0, 5, wide)
        check(nav.index == 0)
        nav.move(0, 1, 5, wide)
        check(nav.index == 0)
        nav.close()

        // Snapshot and restore preserve multi-level page stacks and handle empty focus safely.
        nav.focus(3)
        check(nav.page == null && nav.index == 0)
        nav.push(Page.MENU, 6)
        nav.push(Page.SETTINGS, 4)
        nav.push(Page.SYSTEM, 5)
        nav.move(0, 1, 7, small)
        check(nav.index == 6)
        nav.move(0, 1, 7, small)
        check(nav.index == 0)
        nav.focus(3)
        val saved = nav.snapshot()
        check(saved == listOf(Page.MENU to 6, Page.SETTINGS to 4, Page.SYSTEM to 3))
        val restored = PageNavigation()
        restored.restore(saved)
        check(restored.page == Page.SYSTEM && restored.parent == Page.SETTINGS && restored.index == 3)
        restored.back()
        check(restored.page == Page.SETTINGS && restored.parent == Page.MENU && restored.index == 4)
        restored.back()
        check(restored.page == Page.MENU && restored.parent == null && restored.index == 6)
        restored.restore(listOf(Page.SYSTEM to -2))
        check(restored.page == Page.SYSTEM && restored.index == 0)
        restored.restore(emptyList())
        check(restored.page == null && restored.parent == null)

        for (theme in Palette.Theme.entries) {
            val palette = Palette(theme)
            check(palette.trayRamp.size == 3)
            check(palette.trayRamp.all { it ushr 24 in 128..254 })
            check(theme.shortName.isNotBlank())
        }
        println("Launcher page navigation passed")
    }
}
