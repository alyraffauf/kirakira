package town.aly.kirakira

import java.io.File
import org.xmlpull.v1.XmlPullParserFactory

object VisualEffectsTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val work = File(args[0], "visual-effects")
        work.mkdirs()
        verifyVideoSnapDefaultsAndRules()
        verifyVideoDiscoveryInLibrary(work)
        verifyAmbientParticles()
        println("Video snaps (default off, discovery, crop) and seasonal ambient particle tests passed")
    }

    private fun verifyVideoSnapDefaultsAndRules() {
        val prefs = Preferences.create()
        // Explicitly disabled by default.
        check(!VideoSnap.isEnabled(prefs)) { "Video snaps must be disabled by default" }
        VideoSnap.setEnabled(prefs, true)
        check(VideoSnap.isEnabled(prefs))
        VideoSnap.setEnabled(prefs, false)
        check(!VideoSnap.isEnabled(prefs))
        check(!Home.isExcludedBackupPref(VideoSnap.PREF_ENABLED))

        check(VideoSnap.isSupportedVideo("Chrono Trigger.mp4"))
        check(VideoSnap.isSupportedVideo("Chrono Trigger.MP4"))
        check(VideoSnap.isSupportedVideo("clip.webm"))
        check(VideoSnap.isSupportedVideo("clip.mkv"))
        check(VideoSnap.isSupportedVideo("clip.m4v"))
        check(!VideoSnap.isSupportedVideo("cover.png"))
        check(!VideoSnap.isSupportedVideo(".mp4"))
        check(!VideoSnap.isSupportedVideo("noext"))

        check(
            VideoSnap.isEligible(
                enabled = true,
                hasVideo = true,
                isFolder = false,
                pagesShowing = false,
                panelsOpen = false,
                moving = false,
                touchActive = false,
                windowFocused = true,
            )
        )
        check(
            !VideoSnap.isEligible(
                enabled = false,
                hasVideo = true,
                isFolder = false,
                pagesShowing = false,
                panelsOpen = false,
                moving = false,
                touchActive = false,
                windowFocused = true,
            )
        )
        check(
            !VideoSnap.isEligible(
                enabled = true,
                hasVideo = true,
                isFolder = true,
                pagesShowing = false,
                panelsOpen = false,
                moving = false,
                touchActive = false,
                windowFocused = true,
            )
        )
        check(
            !VideoSnap.isEligible(
                enabled = true,
                hasVideo = true,
                isFolder = false,
                pagesShowing = true,
                panelsOpen = false,
                moving = false,
                touchActive = false,
                windowFocused = true,
            )
        )

        // Center-crop math: 4:3 video in 16:9 container scales Y up; 21:9 in 16:9 scales X up.
        val fourThree = VideoSnap.centerCropTransform(1920f, 1080f, 640, 480)
        check(fourThree[0] == 1f && fourThree[1] > 1.3f)
        val ultraWide = VideoSnap.centerCropTransform(1920f, 1080f, 2560, 1080)
        check(ultraWide[0] > 1.3f && ultraWide[1] == 1f)
        val zero = VideoSnap.centerCropTransform(0f, 1080f, 640, 480)
        check(zero[0] == 1f && zero[1] == 1f)
    }

    private fun verifyVideoDiscoveryInLibrary(work: File) {
        val volume = File(work, "sd")
        val romRoot = File(volume, "ROMs/roms")
        val gbaDir = File(romRoot, "gba").apply { mkdirs() }
        File(gbaDir, "Aria.gba").writeText("rom")
        File(gbaDir, "Fusion.gba").writeText("rom")
        val esdeVideos = File(volume, "ES-DE/downloaded_media/gba/videos").apply { mkdirs() }
        val ariaVid = File(esdeVideos, "Aria.mp4").apply { writeText("mp4") }
        File(esdeVideos, ".hidden.mp4").writeText("hidden")
        val cocoonVideos = File(volume, "Cocoon/downloaded_media/gba/videos").apply { mkdirs() }
        val fusionVid = File(cocoonVideos, "Fusion.webm").apply { writeText("webm") }
        // ES-DE takes priority over Cocoon.
        File(cocoonVideos, "Aria.mp4").writeText("fallback")

        val catalog =
            SystemCatalog(
                File("assets/standalone.json").readText(),
                File("assets/systems/catalog.json").readText(),
                File("assets/systems/aliases.json").readText(),
            )
        val factory = XmlPullParserFactory.newInstance()
        val library =
            Library(
                root = romRoot,
                internal = File(work, "internal").apply { mkdirs() },
                prefs = Preferences.create(),
                parsers = { factory.newPullParser() },
                catalog = catalog,
            )
        val byKey = library.games.associateBy { it.key }
        check(byKey["gba/Aria.gba"]?.video?.canonicalFile == ariaVid.canonicalFile)
        check(byKey["gba/Fusion.gba"]?.video?.canonicalFile == fusionVid.canonicalFile)
    }

    private fun verifyAmbientParticles() {
        val prefs = Preferences.create()
        check(AmbientParticles.isEnabled(prefs)) { "Seasonal effects must be on by default" }
        check(!prefs.contains(AmbientParticles.PREF_ENABLED))
        AmbientParticles.setEnabled(prefs, false)
        check(!AmbientParticles.isEnabled(prefs))
        AmbientParticles.setEnabled(prefs, true)
        check(AmbientParticles.isEnabled(prefs))
        prefs.edit().putString(AmbientParticles.PREF_ENABLED, "invalid").apply()
        check(AmbientParticles.isEnabled(prefs))
        check(!Home.isExcludedBackupPref(AmbientParticles.PREF_ENABLED))

        check(AmbientParticles.kindFor(Palette.Theme.MADOROMI_HARU_DAY) == AmbientParticles.Kind.PETALS)
        check(AmbientParticles.kindFor(Palette.Theme.MADOROMI_HARU_NIGHT) == AmbientParticles.Kind.PETALS)
        check(AmbientParticles.kindFor(Palette.Theme.MADOROMI_NATSU_DAY) == AmbientParticles.Kind.FIREFLIES)
        check(AmbientParticles.kindFor(Palette.Theme.MADOROMI_AKI_NIGHT) == AmbientParticles.Kind.LEAVES)
        check(AmbientParticles.kindFor(Palette.Theme.MADOROMI_FUYU_NIGHT) == AmbientParticles.Kind.SNOW)
        check(AmbientParticles.kindFor(Palette.Theme.KIRAKIRA_DARK) == AmbientParticles.Kind.STARLIGHT)

        for (kind in AmbientParticles.Kind.entries) {
            val field = ParticleField(kind, 1920f, 1080f)
            // Guard against NaN, negative, and huge frame deltas.
            field.step(Float.NaN)
            field.step(-1f)
            field.step(100f)
            for (frame in 0 until 500) {
                field.step(0.033f)
                var seen = 0
                field.forEachParticle { i, x, y, size, angle, alpha ->
                    check(i == seen++)
                    check(x in -40f..1960f && y in -40f..1120f)
                    check(size > 0f && size.isFinite() && angle.isFinite())
                    check(alpha in 0f..1f)
                }
                check(seen == AmbientParticles.DEFAULT_COUNT)
            }
        }
    }
}
