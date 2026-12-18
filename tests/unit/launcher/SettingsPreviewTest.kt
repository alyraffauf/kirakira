package town.aly.kirakira

import org.json.JSONArray

object SettingsPreviewTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val library = Library()
        fun preview(scanning: Boolean, access: Boolean, hint: String = "") =
            SettingsPreview.library(library.scanSummary(), scanning, access, "Auto", "/shots", "Title", hint)
        check("Allow file access" in preview(false, false).describe())
        check(preview(false, false, "Sort games").hint == "Sort games")
        check(preview(true, true).headline == "Scanning library…")
        check(preview(false, true).headline == "No games found")
        library.games.add(Entry("game", "One"))
        library.systems.add(Entry("sys", "Game Boy"))
        val summary = preview(false, true, "Change order")
        check(summary.headline == "1 game")
        check(listOf("Game Boy", "/shots", "Change order").all { it in summary.describe() })

        val progress = linkedMapOf<Int, Achievements.GameProgress>()
        Achievements.collectCompletionDetails(
            JSONArray(
                """[
                    {"GameID":1,"NumAwarded":1,"Title":"One","MostRecentAwardedDate":"2026-01-02T13:33:00+00:00"},
                    {"GameID":2,"NumAwarded":0,"Title":"Two","MostRecentAwardedDate":"2026-01-01T00:00:00+00:00"},
                    {"GameID":3,"NumAwarded":2,"Title":"Three","MostRecentAwardedDate":null}
                ]"""
            ),
            progress,
        )
        val recent = progress.values.mapNotNull { it.lastUnlock }
        check(recent == listOf("2026-01-02  ·  One"))
        fun account(name: String, total: Int?) =
            SettingsPreview.achievements(name, total, recent, "", NetworkStatus.Offline, "").describe()
        check("One" !in account("", 3))
        check("No sync yet" in account("Player", null))
        check("0 earned" in account("Player", 0))
        check(listOf("Player", "offline", "3 earned", "One").all { it in account("Player", 3) })

        val unlinked = SettingsPreview.companion(true, false, false, false, "").describe()
        check("Modify system settings" in unlinked && "Companion only" in unlinked)
        val linked = SettingsPreview.companion(true, true, true, true, "").describe()
        check("Both screens" in linked && "Dim the companion" in linked)

        val sfxMuted =
            SettingsPreview.appearanceAudio(
                PreviewVisual.UI_SOUNDS,
                enabled = true,
                theme = Palette.Theme.MADOROMI_HARU_DAY,
                customTrack = null,
                ringerMuted = true,
            )
        check(sfxMuted.first == "UI sounds on" && "silent or vibrate" in sfxMuted.second)
        val bgmTheme =
            SettingsPreview.appearanceAudio(
                PreviewVisual.BGM,
                enabled = true,
                theme = Palette.Theme.MADOROMI_FUYU_NIGHT,
                customTrack = null,
                ringerMuted = false,
            )
        check(bgmTheme.first == "Ambient music on" && "Winter chimes" in bgmTheme.second)
        val bgmCustom =
            SettingsPreview.appearanceAudio(
                PreviewVisual.BGM_TRACK,
                enabled = true,
                theme = Palette.Theme.KIRAKIRA_DARK,
                customTrack = "Menu Loop",
                ringerMuted = false,
            )
        check(bgmCustom.first == "Menu Loop" && "Custom Home music" in bgmCustom.second)
    }
}
