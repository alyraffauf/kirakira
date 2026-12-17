package town.aly.kirakira

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import org.xmlpull.v1.XmlPullParserFactory

object OnboardingAndStreamingTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val work = File(args[0], "onboarding-streaming")
        work.mkdirs()
        verifyAppDiscoveryFailureAndCancellation()
        verifyMultiRootLibrary(work)
        verifyStreamingShortcuts()
        verifyStandaloneStreamingProfiles()
        println("Multi-root ROM setup, volume detection, and Moonlight/Artemis/GameHub shortcut tests passed")
    }

    private fun verifyAppDiscoveryFailureAndCancellation() {
        val error = IOException("Package scan failed")
        val failure = runCatching { Library.scanWithApps({ throw error }) {} }.exceptionOrNull()
        check(failure is ExecutionException && failure.cause === error)

        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val interrupted = runCatching {
                Library.scanWithApps({
                    started.countDown()
                    try {
                        release.await()
                        emptyList()
                    } finally {
                        stopped.countDown()
                    }
                }) {
                    check(started.await(5, TimeUnit.SECONDS))
                    Thread.currentThread().interrupt()
                }
            }.exceptionOrNull()
            check(Thread.interrupted())
            check(interrupted is InterruptedException)
            check(stopped.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
        }
    }

    private fun verifyMultiRootLibrary(work: File) {
        val sd = File(work, "sd").apply { mkdirs() }
        val internal = File(work, "internal").apply { mkdirs() }
        val sdRoms = File(sd, "ROMs/roms").apply { mkdirs() }
        val intRoms = File(internal, "ROMs").apply { mkdirs() }

        // Split systems across SD card and internal storage, plus overlapping gba folder.
        val sdGba = File(sdRoms, "gba").apply { mkdirs() }
        val sdSnes = File(sdRoms, "snes").apply { mkdirs() }
        val intGba = File(intRoms, "gba").apply { mkdirs() }
        val intN3ds = File(intRoms, "n3ds").apply { mkdirs() }
        val sdAria = File(sdGba, "Aria.gba").apply { writeText("sd-aria") }
        File(sd, "ES-DE/gamelists/gba").apply { mkdirs() }
        File(sd, "ES-DE/gamelists/gba/gamelist.xml")
            .writeText(
                """<alternativeEmulator><label>gpSP</label></alternativeEmulator><gameList><game><path>./Aria.gba</path><name>Castlevania: Aria of Sorrow</name></game></gameList>"""
            )
        File(sdSnes, "Chrono.sfc").apply { writeText("chrono") }
        File(intGba, "Aria.gba").apply { writeText("dup-internal-aria") }
        File(intGba, "Fusion.gba").apply { writeText("fusion") }
        val intGbaSub = File(intGba, "hacks").apply { mkdirs() }
        File(intGbaSub, "ZeroHack.gba").apply { writeText("int-hack") }
        File(internal, "ES-DE/gamelists/gba").apply { mkdirs() }
        File(internal, "ES-DE/gamelists/gba/gamelist.xml")
            .writeText(
                """<alternativeEmulator><label>VBA-M</label></alternativeEmulator><gameList><game><path>./hacks/ZeroHack.gba</path><name>Metroid Zero Hack</name></game></gameList>"""
            )
        File(intN3ds, "Bravely.3ds").apply { writeText("bravely") }

        val detected = LibraryRoots.detectCandidates(listOf(sd to true, internal to false))
        check(detected.size == 2)
        check(detected[0].removable && detected[0].dir.canonicalFile == sdRoms.canonicalFile)
        check(!detected[1].removable && detected[1].dir.canonicalFile == intRoms.canonicalFile)

        val prefs = Preferences.create()
        LibraryRoots.setPrimary(prefs, sdRoms.absolutePath)
        check(LibraryRoots.addExtra(prefs, intRoms.absolutePath))
        // Duplicate add is rejected.
        check(!LibraryRoots.addExtra(prefs, intRoms.absolutePath))
        check(!LibraryRoots.addExtra(prefs, sdRoms.absolutePath))

        val resolved =
            LibraryRoots.resolveAll(
                volumes = listOf(sd, internal),
                primaryCustom = LibraryRoots.readPrimary(prefs),
                extraCustom = LibraryRoots.readExtra(prefs),
            )
        check(resolved.map { it.canonicalFile } == listOf(sdRoms.canonicalFile, intRoms.canonicalFile))

        val catalog =
            SystemCatalog(
                File("assets/standalone.json").readText(),
                File("assets/systems/catalog.json").readText(),
                File("assets/systems/aliases.json").readText(),
            )
        val factory = XmlPullParserFactory.newInstance()
        val library =
            Library(
                romRoots = resolved,
                internal = internal,
                prefs = prefs,
                parsers = { factory.newPullParser() },
                catalog = catalog,
            )
        check(library.systems.map { it.key } == listOf("gba", "n3ds", "snes")) {
            "Unexpected merged systems: ${library.systems.map { it.key }}"
        }
        val byKey = library.games.associateBy { it.key }
        check(
            byKey.keys ==
                setOf(
                    "gba/Aria.gba",
                    "gba/Fusion.gba",
                    "gba/hacks/ZeroHack.gba",
                    "n3ds/Bravely.3ds",
                    "snes/Chrono.sfc",
                )
        ) { "Unexpected merged keys: ${byKey.keys}" }
        // Primary root (SD card) wins on duplicate key collision and keeps its metadata.
        check(byKey["gba/Aria.gba"]?.rom?.canonicalFile == sdAria.canonicalFile)
        check(byKey["gba/Aria.gba"]?.title == "Castlevania: Aria of Sorrow")
        // Extra root's local gamelist.xml resolves nested games and metadata independently.
        check(byKey["gba/hacks/ZeroHack.gba"]?.title == "Metroid Zero Hack")

        check(Players.resolvePlayer(byKey.getValue("gba/Aria.gba"), prefs)?.label == "gpSP")
        check(Players.resolvePlayer(byKey.getValue("gba/Fusion.gba"), prefs)?.label == "VBA-M")
        val gba = checkNotNull(library.systems.single { it.key == "gba" }.system)
        check(Players.resolveSystemPlayer(gba, prefs)?.label == "gpSP")
        check(Browser().apply { rebuild(library) }.contents("gba").size == 3)

        check(LibraryRoots.removeExtra(prefs, intRoms.absolutePath))
        check(LibraryRoots.readExtra(prefs).isEmpty())
        check(Home.isExcludedBackupPref(LibraryRoots.PREF_SETUP_SEEN))
    }

    private fun verifyStreamingShortcuts() {
        val kvMoonlight =
            StreamingShortcuts.parseMoonlight(
                """
                # Gaming desktop
                Name=LivingRoomPC
                UUID=12345678-1234-1234-1234-1234567890ab
                AppName=Hades II
                AppId=1145350
                HDR=true
                """.trimIndent()
            )
        check(kvMoonlight.hostName == "LivingRoomPC")
        check(kvMoonlight.hostUuid == "12345678-1234-1234-1234-1234567890ab")
        check(kvMoonlight.appName == "Hades II")
        check(kvMoonlight.appId == "1145350")
        check(kvMoonlight.hdr)

        val jsonMoonlight =
            StreamingShortcuts.parseMoonlight(
                """{"host":"DeckPC","app":"Desktop","hdr":false}"""
            )
        check(jsonMoonlight.hostName == "DeckPC" && jsonMoonlight.appName == "Desktop" && !jsonMoonlight.hdr)

        val shortMoonlight = StreamingShortcuts.parseMoonlight("StudioPC|Steam Big Picture")
        check(shortMoonlight.hostName == "StudioPC" && shortMoonlight.appName == "Steam Big Picture")

        for (title in listOf("Portal: Prelude", "2=2", "2048")) {
            val shortcut = StreamingShortcuts.parseMoonlight("StudioPC|$title")
            check(shortcut == StreamingShortcuts.parseMoonlight("Name=StudioPC\nAppName=$title"))
        }
        val uuid = "12345678-1234-1234-1234-1234567890ab"
        check(StreamingShortcuts.parseMoonlight("$uuid|123").appId == "123")

        val fallbackName = StreamingShortcuts.parseMoonlight("StudioPC", fallbackAppName = "Balatro")
        check(fallbackName.hostName == "StudioPC" && fallbackName.appName == "Balatro")

        fun expectFail(block: () -> Unit) {
            var failed = false
            try {
                block()
            } catch (_: IOException) {
                failed = true
            }
            check(failed) { "Expected IOException" }
        }
        expectFail { StreamingShortcuts.parseMoonlight("") }
        expectFail { StreamingShortcuts.parseMoonlight("UUID=not-a-uuid") }
        expectFail { StreamingShortcuts.parseMoonlight("Name=PC\nAppId=abc") }
        expectFail { StreamingShortcuts.parseMoonlight("AppName=OnlyApp") }

        val numericHub = StreamingShortcuts.parseGameHub("1145360", fallbackTitle = "Hades")
        check(numericHub.steamAppId == 1145360 && numericHub.appName == "Hades" && numericHub.autoStart)

        val kvHub =
            StreamingShortcuts.parseGameHub(
                """
                steamAppId=977880
                id=13492
                type=1
                gameType=0
                autoStartGame=true
                localAppName=Eastward
                """.trimIndent()
            )
        check(kvHub.steamAppId == 977880 && kvHub.gameId == "13492" && kvHub.appName == "Eastward")

        val litePlan = StreamingShortcuts.planGameHubLaunch(StreamingShortcuts.PKG_GAMEHUB_LITE, kvHub)
        check(litePlan.action == StreamingShortcuts.ACTION_GAMEHUB_LITE_LAUNCH)
        check(litePlan.stringExtras["steamAppId"] == "977880")
        check("steamAppId" !in litePlan.intExtras)

        val officialPlan = StreamingShortcuts.planGameHubLaunch("com.xiaoji.egggame", kvHub)
        check(officialPlan.action == android.content.Intent.ACTION_VIEW)
        check(officialPlan.intExtras["steamAppId"] == 977880)
        check("steamAppId" !in officialPlan.stringExtras)
        check(officialPlan.stringExtras["localPkg"] == "xj.gamehub.game13492")

        expectFail { StreamingShortcuts.parseGameHub("") }
        expectFail { StreamingShortcuts.parseGameHub("steamAppId=bad") }
        expectFail { StreamingShortcuts.parseGameHub("name=MissingId") }
    }

    private fun verifyStandaloneStreamingProfiles() {
        val catalog =
            SystemCatalog(
                File("assets/standalone.json").readText(),
                File("assets/systems/catalog.json").readText(),
                File("assets/systems/aliases.json").readText(),
            )
        val steam = checkNotNull(catalog.systems["steam"])
        val windows = checkNotNull(catalog.systems["windows"])

        val artemisEntry = Entry(windows, File("Hades II.artemis"), emptyMap())
        val moonlightEntry = Entry(windows, File("Balatro.moonlight"), emptyMap())
        val gameHubEntry = Entry(steam, File("Eastward.gamehub"), emptyMap())
        val steamEntry = Entry(steam, File("Hades.steam"), emptyMap())

        val artemisCmd = checkNotNull(windows.player(artemisEntry))
        check(artemisCmd.launcher == StreamingShortcuts.LAUNCHER_ARTEMIS)

        val moonlightCmd = checkNotNull(windows.player(moonlightEntry))
        check(moonlightCmd.launcher == StreamingShortcuts.LAUNCHER_MOONLIGHT)

        val gameHubCmd = checkNotNull(steam.player(gameHubEntry))
        check(gameHubCmd.launcher == StreamingShortcuts.LAUNCHER_GAMEHUB)

        // .steam works with both GameNative (default) and GameHub override.
        check(steam.isCompatible(steamEntry, checkNotNull(steam.commands["GameHub"])))
        // .artemis can also be launched with Moonlight if the user picks Moonlight.
        check(windows.isCompatible(artemisEntry, checkNotNull(windows.commands["Moonlight"])))

        // Installed ES-DE defaults preserve standalone streaming extensions/commands,
        // while explicit user custom_systems overrides take full precedence.
        val factory = XmlPullParserFactory.newInstance()
        val esdeXml =
            """
            <systemList>
              <system>
                <name>windows</name>
                <fullname>Windows</fullname>
                <path>%ROMPATH%/windows</path>
                <extension>.desktop .exe</extension>
                <command label="Winlator">%EMULATOR_WINLATOR% %EXTRA_shortcut_path%=%ROM%</command>
              </system>
              <system>
                <name>steam</name>
                <fullname>Steam</fullname>
                <path>%ROMPATH%/steam</path>
                <extension>.steam</extension>
                <command label="GameNative">%EMULATOR_GAMENATIVE% %EXTRA_app_id%=%FILECONTENT%</command>
              </system>
            </systemList>
            """.trimIndent()
        catalog.read(esdeXml.byteInputStream(), factory.newPullParser(), preserveStandaloneStreaming = true)
        val mergedWin = checkNotNull(catalog.systems["windows"])
        val mergedSteam = checkNotNull(catalog.systems["steam"])
        check(mergedWin.supportsExtension("artemis") && mergedWin.supportsExtension("moonlight"))
        check("Artemis" in mergedWin.commands && "Moonlight" in mergedWin.commands)
        check(mergedSteam.supportsExtension("gamehub") && "GameHub" in mergedSteam.commands)

        // Custom user override replaces the system without re-injecting streaming defaults.
        catalog.read(esdeXml.byteInputStream(), factory.newPullParser(), preserveStandaloneStreaming = false)
        val overriddenWin = checkNotNull(catalog.systems["windows"])
        check(!overriddenWin.supportsExtension("artemis") && "Artemis" !in overriddenWin.commands)
    }
}
