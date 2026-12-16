package town.aly.kirakira

object PropertySuite {
    @JvmStatic
    fun main(args: Array<String>) {
        val seed = checkNotNull(System.getenv("SEED")).toLong()
        val cases = checkNotNull(System.getenv("CASES")).toInt()
        require(cases > 0) { "CASES must be positive" }
        val selected = checkNotNull(System.getenv("SUITE"))
        val suites =
            mapOf<String, (Long, Int) -> Unit>(
                "shelf" to ShelfProperties::run,
                "input" to InputProperties::run,
                "navigation" to NavigationProperties::run,
                "collections" to CollectionProperties::run,
                "hash" to HashProperties::run,
                "art" to ArtProperties::run,
                "scan" to { _, _ -> ScanProperties.run() },
                "manual" to ManualProperties::run,
                "embedded" to EmbeddedArtProperties::run,
                "updates" to UpdateCheckProperties::run,
                "players" to PlayerProperties::run,
                "scaling" to DisplayScalingProperties::run,
                "activity" to ActivityProperties::run,
                "screenshots" to ScreenshotsProperties::run,
                "customart" to CustomArtProperties::run,
                "scraper" to ScraperProperties::run,
                "nowplaying" to NowPlayingProperties::run,
            )
        require(selected == "all" || selected in suites) { "Choose a suite from ${suites.keys}" }
        for ((name, run) in suites) {
            if (selected != "all" && selected != name) continue
            println("SEED=$seed CASES=$cases ./test.sh --properties $name")
            run(seed, cases)
        }
        println("Property checks passed")
    }
}
