package town.aly.kirakira

import android.graphics.Canvas

internal class PageItem(
    val icon: String,
    val label: String,
    val toggle: Boolean? = null,
    val value: String? = null,
    val theme: Palette.Theme? = null,
    val destination: Page? = null,
    val detail: String? = null,
    val action: String = if (toggle != null) "Toggle" else "Open",
    val navigates: Boolean = destination != null,
    val hint: String = "",
    val visual: PreviewVisual? = null,
    val select: () -> Unit,
)

/** Navigation and presentation shared by the settings list and both display panels. */
internal interface PageModel {
    val palette: Palette
    val art: Artwork
    val density: TileLayout.Density
    val appearance: Palette.Mode
    val lightTheme: Palette.Theme
    val darkTheme: Palette.Theme
    val buttons: ControllerButtons
    val buttonStyle: ButtonStyle
    val reading: Boolean
    val updateStatus: String
    val appVersion: String?
    val account: String
    val achievementStatus: String
    val companionEnabled: Boolean
    val dim: Boolean
    val customBgmLabel: String?
        get() = null
    val statusHint: String
    fun menuDetail(item: PageItem): String
    fun previewInfo(): PreviewInfo?
    fun scraperStatus(): String
    fun screenshotFolder(): String
    fun blocked(): Boolean
    fun hasSecondDisplay(): Boolean
    fun drawStatus(status: StatusBar, c: Canvas, width: Float)
    fun back()
    fun focus(position: Int)
    fun activate(position: Int)
    fun mode(mode: Palette.Mode)
    fun density(density: TileLayout.Density)

    val page: Page?
    val index: Int
    val parent: String
    val gridPanel: PanelLayout
    val layout: TileLayout
    val items: List<PageItem>
    val action: String

    val selectedTheme: Palette.Theme
        get() =
            when (page) {
                Page.LIGHT,
                Page.DARK -> items.getOrNull(index)?.theme ?: palette.theme
                Page.APPEARANCE -> items.getOrNull(index)?.theme ?: palette.theme
                else -> palette.theme
            }

    val previewPage: Page
        get() = items.getOrNull(index)?.destination ?: checkNotNull(page)

    companion object {
        const val GRID_SIZE_INDEX = 3
    }
}
