package town.aly.kirakira

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.json.JSONException

object SoundscapeTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val work = File(args[0], "soundscape").apply { mkdirs() }
        verifyCueSynthesis()
        verifyThemeBgmSynthesis()
        verifySfxPreferencesAndGate()
        verifyHapticPreferencesGateAndPlans()
        verifyBgmLifecycleFadesAndCustomFiles(work)
        verifyBackupRoundTripAndValidation()
        println("UI sound synthesis, micro-haptics, ambient BGM lifecycle and backup tests passed")
    }

    private fun verifyCueSynthesis() {
        val digests = HashSet<Int>()
        for (cue in SoundCue.entries) {
            val wav = SoundSynth.synthesizeCue(cue)
            check(wav.size > SoundSynth.WAV_HEADER_BYTES) { "Empty WAV for $cue" }
            val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
            check(ascii(wav, 0, 4) == "RIFF" && ascii(wav, 8, 4) == "WAVE")
            check(ascii(wav, 12, 4) == "fmt " && ascii(wav, 36, 4) == "data")
            check(buf.getInt(4) == wav.size - 8)
            check(buf.getShort(20).toInt() == 1) // PCM
            check(buf.getShort(22).toInt() == 1) // Mono
            check(buf.getInt(24) == SoundSynth.SFX_SAMPLE_RATE)
            check(buf.getShort(34).toInt() == 16)
            val dataBytes = buf.getInt(40)
            check(dataBytes == wav.size - SoundSynth.WAV_HEADER_BYTES && dataBytes % 2 == 0)
            val samples = dataBytes / 2
            val first = buf.getShort(SoundSynth.WAV_HEADER_BYTES).toInt()
            val last = buf.getShort(wav.size - 2).toInt()
            check(first == 0 && last == 0) { "Non-zero endpoints ($first, $last) would click on $cue" }
            var peak = 0
            for (i in 0 until samples) {
                val s = abs(buf.getShort(SoundSynth.WAV_HEADER_BYTES + i * 2).toInt())
                if (s > peak) peak = s
            }
            check(peak in 2000..26000) { "Unexpected peak amplitude $peak for $cue" }
            check(digests.add(wav.contentHashCode())) { "Duplicate waveform generated for $cue" }
        }
    }

    private fun verifyThemeBgmSynthesis() {
        // Verify representative light, dark, and seasonal theme loops for valid stereo WAV and seamless wrap.
        val sampleThemes =
            listOf(
                Palette.Theme.KIRAKIRA_LIGHT,
                Palette.Theme.KIRAKIRA_DARK,
                Palette.Theme.MADOROMI_HARU_DAY,
                Palette.Theme.MADOROMI_FUYU_NIGHT,
            )
        val hashes = HashSet<Int>()
        for (theme in Palette.Theme.entries) {
            check(SoundSynth.themeMood(theme).isNotBlank())
        }
        for (theme in sampleThemes) {
            val wav = SoundSynth.synthesizeThemeBgm(theme)
            val expectedFrames = SoundSynth.BGM_SAMPLE_RATE * SoundSynth.BGM_DURATION_SEC
            check(wav.size == SoundSynth.WAV_HEADER_BYTES + expectedFrames * 4)
            val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
            check(ascii(wav, 0, 4) == "RIFF" && ascii(wav, 8, 4) == "WAVE")
            check(buf.getShort(22).toInt() == 2) // Stereo
            check(buf.getInt(24) == SoundSynth.BGM_SAMPLE_RATE)
            var peak = 0
            var stereoDiff = 0L
            for (f in 0 until expectedFrames step 17) {
                val offset = SoundSynth.WAV_HEADER_BYTES + f * 4
                val l = buf.getShort(offset).toInt()
                val r = buf.getShort(offset + 2).toInt()
                peak = maxOf(peak, abs(l), abs(r))
                stereoDiff += abs(l - r)
            }
            check(peak in 3000..11000) { "Unexpected BGM peak $peak for $theme" }
            check(stereoDiff > 0L) { "Expected stereo chorus separation for $theme" }
            val startL = buf.getShort(SoundSynth.WAV_HEADER_BYTES).toInt()
            val endL = buf.getShort(wav.size - 4).toInt()
            check(abs(startL - endL) < 1200) { "Discontinuous loop seam ($startL vs $endL) for $theme" }
            check(hashes.add(wav.contentHashCode())) { "Duplicate BGM loop for $theme" }
        }
    }

    private fun verifySfxPreferencesAndGate() {
        val prefs = Preferences.create()
        check(Soundscape.isSfxEnabled(prefs))
        Soundscape.setSfxEnabled(prefs, false)
        check(!Soundscape.isSfxEnabled(prefs))
        Soundscape.setSfxEnabled(prefs, true)
        check(Soundscape.isSfxEnabled(prefs))
        prefs.edit().putString(Soundscape.PREF_SFX_ENABLED, "bad").apply()
        check(Soundscape.isSfxEnabled(prefs))
        check(!Home.isExcludedBackupPref(Soundscape.PREF_SFX_ENABLED))

        val gate = SfxGate()
        // Muted when preference off, ringer silent/vibrate, stream volume 0, or stream muted.
        check(!gate.decide(SoundCue.CONFIRM, prefEnabled = false, ringerNormal = true, streamVolume = 8, streamMuted = false, ducked = false, nowUptimeMs = 100L).play)
        check(!gate.decide(SoundCue.CONFIRM, prefEnabled = true, ringerNormal = false, streamVolume = 8, streamMuted = false, ducked = false, nowUptimeMs = 100L).play)
        check(!gate.decide(SoundCue.CONFIRM, prefEnabled = true, ringerNormal = true, streamVolume = 0, streamMuted = false, ducked = false, nowUptimeMs = 100L).play)
        check(!gate.decide(SoundCue.CONFIRM, prefEnabled = true, ringerNormal = true, streamVolume = 8, streamMuted = true, ducked = false, nowUptimeMs = 100L).play)

        val firstFocus =
            gate.decide(
                SoundCue.FOCUS,
                direction = 1,
                prefEnabled = true,
                ringerNormal = true,
                streamVolume = 10,
                streamMuted = false,
                ducked = false,
                nowUptimeMs = 1000L,
            )
        check(firstFocus.play && firstFocus.rate > 1.0f)
        // Duplicate focus within 30ms cooldown is suppressed.
        val dupFocus =
            gate.decide(
                SoundCue.FOCUS,
                direction = 1,
                prefEnabled = true,
                ringerNormal = true,
                streamVolume = 10,
                streamMuted = false,
                ducked = false,
                nowUptimeMs = 1012L,
            )
        check(!dupFocus.play)
        // Rapid repeat at +90ms plays with repeat attenuation.
        val repeatFocus =
            gate.decide(
                SoundCue.FOCUS,
                direction = -1,
                prefEnabled = true,
                ringerNormal = true,
                streamVolume = 10,
                streamMuted = false,
                ducked = false,
                nowUptimeMs = 1090L,
            )
        check(repeatFocus.play && repeatFocus.volume < firstFocus.volume && repeatFocus.rate < 1.0f)
        // Higher-priority confirm supersedes immediately even 5ms after a focus step.
        val confirm =
            gate.decide(
                SoundCue.CONFIRM,
                prefEnabled = true,
                ringerNormal = true,
                streamVolume = 10,
                streamMuted = false,
                ducked = false,
                nowUptimeMs = 1095L,
            )
        check(confirm.play)
        // Same-frame fallback bump cannot collide with an action cue just played.
        val blockedBump =
            gate.decide(
                SoundCue.BUMP,
                prefEnabled = true,
                ringerNormal = true,
                streamVolume = 10,
                streamMuted = false,
                ducked = false,
                nowUptimeMs = 1096L,
            )
        check(!blockedBump.play)
        // Ducking attenuates gain when external media or a video snap is active.
        val unducked =
            gate.decide(
                SoundCue.PAGE,
                direction = 1,
                prefEnabled = true,
                ringerNormal = true,
                streamVolume = 10,
                streamMuted = false,
                ducked = false,
                nowUptimeMs = 1300L,
            )
        val ducked =
            gate.decide(
                SoundCue.PAGE,
                direction = 1,
                prefEnabled = true,
                ringerNormal = true,
                streamVolume = 10,
                streamMuted = false,
                ducked = true,
                nowUptimeMs = 1500L,
            )
        check(ducked.play && ducked.volume < unducked.volume * 0.5f)

        // External media detection discounts KiraKira's own BGM and VideoSnap media streams.
        check(!Soundscape.isExternalMedia(activeMediaStreams = 0, bgmAudible = false, videoSnapActive = false))
        check(Soundscape.isExternalMedia(activeMediaStreams = 1, bgmAudible = false, videoSnapActive = false))
        check(!Soundscape.isExternalMedia(activeMediaStreams = 1, bgmAudible = true, videoSnapActive = false))
        check(Soundscape.isExternalMedia(activeMediaStreams = 2, bgmAudible = true, videoSnapActive = false))
        check(!Soundscape.isExternalMedia(activeMediaStreams = 2, bgmAudible = true, videoSnapActive = true))
        check(Soundscape.isExternalMedia(activeMediaStreams = 3, bgmAudible = true, videoSnapActive = true))
    }

    private fun verifyHapticPreferencesGateAndPlans() {
        val prefs = Preferences.create()
        check(Haptics.isEnabled(prefs))
        Haptics.setEnabled(prefs, false)
        check(!Haptics.isEnabled(prefs))
        Haptics.setEnabled(prefs, true)
        check(Haptics.isEnabled(prefs))
        prefs.edit().putInt(Haptics.PREF_ENABLED, 99).apply()
        check(Haptics.isEnabled(prefs))
        check(!Home.isExcludedBackupPref(Haptics.PREF_ENABLED))

        val gate = HapticGate()
        check(!gate.shouldFire(HapticCue.STEP, prefEnabled = false, systemEnabled = true, hasVibrator = true, nowUptimeMs = 100L))
        check(!gate.shouldFire(HapticCue.STEP, prefEnabled = true, systemEnabled = false, hasVibrator = true, nowUptimeMs = 100L))
        check(!gate.shouldFire(HapticCue.STEP, prefEnabled = true, systemEnabled = true, hasVibrator = false, nowUptimeMs = 100L))
        check(gate.shouldFire(HapticCue.STEP, prefEnabled = true, systemEnabled = true, hasVibrator = true, nowUptimeMs = 100L))
        check(!gate.shouldFire(HapticCue.STEP, prefEnabled = true, systemEnabled = true, hasVibrator = true, nowUptimeMs = 110L))
        // Higher-priority confirm supersedes step cooldown; same-frame bump is blocked.
        check(gate.shouldFire(HapticCue.CONFIRM, prefEnabled = true, systemEnabled = true, hasVibrator = true, nowUptimeMs = 112L))
        check(!gate.shouldFire(HapticCue.BUMP, prefEnabled = true, systemEnabled = true, hasVibrator = true, nowUptimeMs = 113L))

        val fullLra =
            Haptics.PrimitiveCapabilities(
                lowTick = true,
                tick = true,
                click = true,
                thud = true,
                quickRise = true,
                amplitudeControl = true,
            )
        val ampOnly = Haptics.PrimitiveCapabilities(amplitudeControl = true)
        val basicOnly = Haptics.PrimitiveCapabilities()
        for (cue in HapticCue.entries) {
            check(Haptics.planFor(cue, fullLra) is Haptics.HapticPlan.Composition)
            check(Haptics.planFor(cue, ampOnly) is Haptics.HapticPlan.OneShot)
            check(Haptics.planFor(cue, basicOnly) is Haptics.HapticPlan.Predefined)
        }
        // Boundary bump must be firmer than focus step across actuator classes.
        val stepOneShot = Haptics.planFor(HapticCue.STEP, ampOnly) as Haptics.HapticPlan.OneShot
        val bumpOneShot = Haptics.planFor(HapticCue.BUMP, ampOnly) as Haptics.HapticPlan.OneShot
        check(bumpOneShot.amplitude > stepOneShot.amplitude && bumpOneShot.durationMs > stepOneShot.durationMs)

        // Batched arePrimitivesSupported mapping matches PRIMITIVE_QUERY_IDS order and handles short arrays.
        check(Haptics.PRIMITIVE_QUERY_IDS.size == 5)
        val mapped = Haptics.capabilitiesFrom(booleanArrayOf(true, false, true, false, true), amplitudeControl = true)
        check(mapped.lowTick && !mapped.tick && mapped.click && !mapped.thud && mapped.quickRise && mapped.amplitudeControl)
        val emptyMapped = Haptics.capabilitiesFrom(booleanArrayOf(), amplitudeControl = false)
        check(emptyMapped == Haptics.PrimitiveCapabilities())
    }

    private fun verifyBgmLifecycleFadesAndCustomFiles(work: File) {
        val prefs = Preferences.create()
        check(AmbientBgm.isEnabled(prefs)) { "Ambient Home BGM must be on by default" }
        AmbientBgm.setEnabled(prefs, false)
        check(!AmbientBgm.isEnabled(prefs))
        AmbientBgm.setEnabled(prefs, true)
        check(AmbientBgm.isEnabled(prefs))
        check(!Home.isExcludedBackupPref(AmbientBgm.PREF_ENABLED))
        check(!Home.isExcludedBackupPref(AmbientBgm.PREF_CUSTOM_PATH))
        check(!Home.isExcludedBackupPref(AmbientBgm.PREF_CUSTOM_LABEL))
        check(!Home.isExcludedBackupPref(AmbientBgm.PREF_CUSTOM_SHA256))

        fun baseInputs() =
            AmbientBgm.PlaybackInputs(
                enabled = true,
                foreground = true,
                screenInteractive = true,
                launchingGame = false,
                videoSnapPlaying = false,
                ringerNormal = true,
                externalMusicActive = false,
            )

        val playing = AmbientBgm.evaluate(baseInputs())
        check(playing.shouldPlay && playing.targetVolume == AmbientBgm.BASE_VOLUME && playing.fadeMs == AmbientBgm.FADE_IN_MS)

        val ducked = AmbientBgm.evaluate(baseInputs().copy(focusState = AmbientBgm.FocusState.DUCKED))
        check(ducked.shouldPlay && ducked.targetVolume == AmbientBgm.DUCKED_VOLUME)

        val disabled = AmbientBgm.evaluate(baseInputs().copy(enabled = false))
        check(!disabled.shouldPlay && disabled.immediateRelease && disabled.releaseWhenSilent)

        val launching = AmbientBgm.evaluate(baseInputs().copy(launchingGame = true))
        check(!launching.shouldPlay && launching.releaseWhenSilent && launching.fadeMs == AmbientBgm.FADE_OUT_LAUNCH_MS)

        val videoSnap = AmbientBgm.evaluate(baseInputs().copy(videoSnapPlaying = true))
        check(!videoSnap.shouldPlay && videoSnap.releaseWhenSilent && videoSnap.fadeMs == AmbientBgm.FADE_OUT_MS)

        val silentMode = AmbientBgm.evaluate(baseInputs().copy(ringerNormal = false))
        check(!silentMode.shouldPlay && silentMode.releaseWhenSilent)

        val externalMusic = AmbientBgm.evaluate(baseInputs().copy(externalMusicActive = true))
        check(!externalMusic.shouldPlay && externalMusic.releaseWhenSilent)

        val focusLostPerm = AmbientBgm.evaluate(baseInputs().copy(focusState = AmbientBgm.FocusState.LOST))
        check(!focusLostPerm.shouldPlay && focusLostPerm.releaseWhenSilent)

        val focusLost = AmbientBgm.evaluate(baseInputs().copy(focusState = AmbientBgm.FocusState.LOST_TRANSIENT))
        check(!focusLost.shouldPlay && !focusLost.releaseWhenSilent)

        val background = AmbientBgm.evaluate(baseInputs().copy(foreground = false))
        check(!background.shouldPlay && background.releaseWhenSilent)

        val screenOff = AmbientBgm.evaluate(baseInputs().copy(screenInteractive = false))
        check(!screenOff.shouldPlay && screenOff.releaseWhenSilent)

        // Volume fader steps smoothly and reaches exact targets without overshoot.
        var vol = 0f
        repeat(30) {
            val next = AmbientBgm.stepVolume(vol, AmbientBgm.BASE_VOLUME, 35L, AmbientBgm.FADE_IN_MS)
            check(next >= vol && next <= AmbientBgm.BASE_VOLUME)
            vol = next
        }
        check(vol == AmbientBgm.BASE_VOLUME)
        repeat(15) {
            val next = AmbientBgm.stepVolume(vol, 0f, 35L, AmbientBgm.FADE_OUT_MS)
            check(next <= vol && next >= 0f)
            vol = next
        }
        check(vol == 0f)
        check(AmbientBgm.stepVolume(Float.NaN, 0.2f, 100L, 100L) == 0.2f)

        // Custom audio validation, atomic import, external fallback, and cleanup.
        check(AmbientBgm.isSupportedAudioFile("Theme.ogg"))
        check(AmbientBgm.isSupportedAudioFile("Menu.MP3"))
        check(AmbientBgm.isSupportedAudioFile("Ambient.flac"))
        check(!AmbientBgm.isSupportedAudioFile("Cover.png"))
        check(AmbientBgm.cleanTrackLabel("/storage/Music/Wii Shop Channel.ogg") == "Wii Shop Channel")

        val audioDir = File(work, "custom-audio")
        val externalFile = File(work, "sdcard/menu_theme.ogg").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
        }
        val savedPrivate =
            AmbientBgm.saveCustomAudio(
                input = ByteArrayInputStream(byteArrayOf(9, 8, 7, 6)),
                displayName = "My Menu Theme.ogg",
                externalPath = externalFile.absolutePath,
                prefs = prefs,
                baseDir = audioDir,
            )
        check(savedPrivate.isFile)
        check(AmbientBgm.customLabel(prefs) == "My Menu Theme")
        check(AmbientBgm.resolveCustomFile(prefs, audioDir)?.canonicalFile == externalFile.canonicalFile)

        // If the external SD card file disappears, resolveCustomFile falls back to the private copy.
        check(externalFile.delete())
        check(AmbientBgm.resolveCustomFile(prefs, audioDir)?.canonicalFile == savedPrivate.canonicalFile)

        // Importing a new format cleans up the previous private copy.
        val savedMp3 =
            AmbientBgm.saveCustomAudio(
                input = ByteArrayInputStream(byteArrayOf(4, 3, 2, 1)),
                displayName = "Night Breeze.mp3",
                externalPath = null,
                prefs = prefs,
                baseDir = audioDir,
            )
        check(savedMp3.isFile && !savedPrivate.exists())
        check(AmbientBgm.customLabel(prefs) == "Night Breeze")

        // Reject empty or unsupported custom files without clobbering existing track.
        val badExt =
            runCatching {
                AmbientBgm.saveCustomAudio(
                    ByteArrayInputStream(byteArrayOf(1, 2)),
                    "photo.png",
                    null,
                    prefs,
                    audioDir,
                )
            }.exceptionOrNull()
        check(badExt is IOException)
        val emptyErr =
            runCatching {
                AmbientBgm.saveCustomAudio(
                    ByteArrayInputStream(ByteArray(0)),
                    "silent.ogg",
                    null,
                    prefs,
                    audioDir,
                )
            }.exceptionOrNull()
        check(emptyErr is IOException)

        // Reject damaged audio via pre-commit validator without overwriting the playable .mp3 or prefs.
        val damagedErr =
            runCatching {
                AmbientBgm.saveCustomAudio(
                    input = ByteArrayInputStream(byteArrayOf(99, 98, 97)),
                    displayName = "Corrupt Track.mp3",
                    externalPath = null,
                    prefs = prefs,
                    baseDir = audioDir,
                    validator = { false },
                )
            }.exceptionOrNull()
        check(damagedErr is IOException)
        check(AmbientBgm.customLabel(prefs) == "Night Breeze")
        check(savedMp3.readBytes().contentEquals(byteArrayOf(4, 3, 2, 1)))
        check(AmbientBgm.resolveCustomFile(prefs, audioDir)?.canonicalFile == savedMp3.canonicalFile)

        // Strip control characters from imported labels so LauncherBackup export always succeeds.
        AmbientBgm.saveCustomAudio(
            input = ByteArrayInputStream(byteArrayOf(7, 7, 8, 8)),
            displayName = "Theme\u0001\u007f.mp3",
            externalPath = null,
            prefs = prefs,
            baseDir = audioDir,
        )
        check(AmbientBgm.customLabel(prefs) == "Theme")
        check(LauncherBackup.export(prefs.all).isNotEmpty())
        val backupForTrackA = LauncherBackup.export(prefs.all)

        // Restoring an earlier backup must not resolve an unrelated private home-bgm.* copy.
        AmbientBgm.saveCustomAudio(
            input = ByteArrayInputStream(byteArrayOf(11, 22, 33, 44, 55)),
            displayName = "Different Track.mp3",
            externalPath = null,
            prefs = prefs,
            baseDir = audioDir,
        )
        LauncherBackup.read(backupForTrackA.inputStream()).restore(prefs)
        check(AmbientBgm.resolveCustomFile(prefs, audioDir) == null)

        // File-aware document resolution resolves external audio files and rejects directories or traversal.
        val sdRoot = File(work, "primary_sd").apply { mkdirs() }
        val musicDir = File(sdRoot, "Music").apply { mkdirs() }
        val musicFile = File(musicDir, "HomeLoop.ogg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        check(
            Screenshots.resolveFileDocumentId("primary:Music/HomeLoop.ogg", emptyMap(), sdRoot)
                ?.canonicalFile == musicFile.canonicalFile
        )
        check(Screenshots.resolveFileDocumentId("primary:Music", emptyMap(), sdRoot) == null)
        check(Screenshots.resolveFileDocumentId("primary:../outside.ogg", emptyMap(), sdRoot) == null)

        // Wraparound Pager swipes preserve signed movement direction for focus pitch cues.
        val forwardWrap = Pager(pages = 3, page = 2, width = 100f)
        forwardWrap.dragBy(-60f)
        check(forwardWrap.finish(cancelled = false, velocity = 0f, now = 10L) == 0)
        check(forwardWrap.lastStep > 0)
        val backwardWrap = Pager(pages = 3, page = 0, width = 100f)
        backwardWrap.dragBy(60f)
        check(backwardWrap.finish(cancelled = false, velocity = 0f, now = 20L) == 2)
        check(backwardWrap.lastStep < 0)

        check(AmbientBgm.clearCustomAudio(prefs, audioDir))
        check(AmbientBgm.customLabel(prefs) == null)
        check(AmbientBgm.resolveCustomFile(prefs, audioDir) == null)
    }

    private fun verifyBackupRoundTripAndValidation() {
        val source = Preferences.create()
        Soundscape.setSfxEnabled(source, false)
        Haptics.setEnabled(source, false)
        AmbientBgm.setEnabled(source, false)
        source
            .edit()
            .putString(AmbientBgm.PREF_CUSTOM_PATH, "/storage/emulated/0/Music/menu.ogg")
            .putString(AmbientBgm.PREF_CUSTOM_LABEL, "Menu Theme")
            .apply()

        val exported = LauncherBackup.export(source.all)
        val target = Preferences.create()
        LauncherBackup.read(exported.inputStream()).restore(target)

        check(!Soundscape.isSfxEnabled(target))
        check(!Haptics.isEnabled(target))
        check(!AmbientBgm.isEnabled(target))
        check(target.getString(AmbientBgm.PREF_CUSTOM_PATH, null) == "/storage/emulated/0/Music/menu.ogg")
        check(AmbientBgm.customLabel(target) == "Menu Theme")

        // Missing custom file on another device gracefully yields null so theme BGM plays.
        val emptyDir = File(System.getProperty("java.io.tmpdir"), "kirakira-no-custom-bgm")
        emptyDir.deleteRecursively()
        check(AmbientBgm.resolveCustomFile(target, emptyDir) == null)

        // Control characters in custom audio backup strings are rejected before modifying prefs.
        val invalidBackup =
            """{"version":1,"prefs":{"appearance.ambientMusicLabel":{"type":"string","value":"bad\u0000name"}}}"""
        val err = runCatching { LauncherBackup.decode(invalidBackup) }.exceptionOrNull()
        check(err is JSONException)
    }

    private fun ascii(bytes: ByteArray, offset: Int, len: Int): String =
        String(bytes, offset, len, Charsets.US_ASCII)
}
