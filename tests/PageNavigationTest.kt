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
            nav.move(0, 1, 7, dense)
            check(nav.index == 6)
            nav.move(-1, 0, 7, dense)
            check(nav.index == 6)
            nav.move(0, -1, 7, dense)
            check(nav.index == 5)
            nav.back()
            nav.focus(5)
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        grid()
        val nav = PageNavigation()
        nav.push(Page.MENU, 2)
        // The separate Settings button remembers the tile above it.
        nav.move(0, -1, 7, small)
        check(nav.index == 6)
        nav.move(0, -1, 7, small)
        check(nav.index == 5)
        nav.move(0, 1, 7, small)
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
        check(nav.page == Page.MENU && nav.index == 6)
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
        for (theme in Palette.Theme.entries) {
            val palette = Palette(theme)
            check(palette.trayRamp.size == 3)
            check(palette.trayRamp.all { it ushr 24 in 128..254 })
            check(theme.shortName.isNotBlank())
        }
        println("Launcher page navigation passed")
    }
}
