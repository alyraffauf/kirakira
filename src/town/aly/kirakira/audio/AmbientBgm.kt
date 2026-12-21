package town.aly.kirakira

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

/**
 * Optional theme-matched or user-chosen ambient Home background music.
 * Releases decoder and audio focus completely when disabled, backgrounded, or in-game.
 */
object AmbientBgm {
    const val PREF_ENABLED = "appearance.ambientMusic"
    const val PREF_CUSTOM_PATH = "appearance.ambientMusicCustom"
    const val PREF_CUSTOM_LABEL = "appearance.ambientMusicLabel"
    const val PREF_CUSTOM_SHA256 = "appearance.ambientMusicSha256"
    const val DIR_NAME = "custom-audio"
    const val MAX_CUSTOM_BYTES = 24 * 1024 * 1024
    const val MAX_LABEL_CHARS = 72
    const val MAX_PATH_CHARS = 1024
    private const val SHA256_HEX_CHARS = 64

    const val BASE_VOLUME = 0.32f
    const val DUCKED_VOLUME = 0.08f
    const val FADE_IN_MS = 650L
    const val FADE_OUT_MS = 240L
    const val FADE_OUT_LAUNCH_MS = 200L
    const val FADE_OUT_PAUSE_MS = 110L
    const val FADE_TICK_MS = 35L

    private const val PRIVATE_STEM = "home-bgm"
    private const val PRIVATE_HASH_FILE = "$PRIVATE_STEM.sha256"
    private val SUPPORTED_EXTENSIONS =
        setOf("mp3", "ogg", "oga", "opus", "flac", "wav", "m4a", "aac", "mp4")
    private val fileLock = Any()

    enum class FocusState {
        NONE,
        GRANTED,
        DUCKED,
        LOST_TRANSIENT,
        LOST,
    }

    data class PlaybackInputs(
        val enabled: Boolean,
        val foreground: Boolean,
        val screenInteractive: Boolean,
        val launchingGame: Boolean,
        val videoSnapPlaying: Boolean,
        val ringerNormal: Boolean,
        val externalMusicActive: Boolean,
        val focusState: FocusState = FocusState.GRANTED,
        val forceRelease: Boolean = false,
    )

    data class PlaybackTarget(
        val shouldPlay: Boolean,
        val targetVolume: Float,
        val fadeMs: Long,
        val releaseWhenSilent: Boolean,
        val immediateRelease: Boolean,
    )

    fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR_NAME)

    fun isEnabled(prefs: SharedPreferences): Boolean =
        try {
            prefs.getBoolean(PREF_ENABLED, true)
        } catch (_: ClassCastException) {
            true
        }

    fun setEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_ENABLED, enabled).apply()
    }

    fun hasCustomTrackPref(prefs: SharedPreferences): Boolean =
        try {
            !prefs.getString(PREF_CUSTOM_PATH, null).isNullOrBlank()
        } catch (_: ClassCastException) {
            false
        }

    fun customLabel(prefs: SharedPreferences): String? {
        if (!hasCustomTrackPref(prefs)) return null
        val raw =
            try {
                prefs.getString(PREF_CUSTOM_LABEL, null)
            } catch (_: ClassCastException) {
                null
            }
        val cleaned = cleanTrackLabel(raw)
        if (cleaned.isNotEmpty()) return cleaned
        val path =
            try {
                prefs.getString(PREF_CUSTOM_PATH, null)
            } catch (_: ClassCastException) {
                null
            }
        val fallback = cleanTrackLabel(path?.substringAfterLast('/'))
        return fallback.ifEmpty { "Custom" }
    }

    fun isSupportedAudioFile(fileName: String): Boolean {
        val ext = extractExtension(fileName) ?: return false
        return ext in SUPPORTED_EXTENSIONS
    }

    internal fun extractExtension(fileName: String?): String? {
        if (fileName.isNullOrBlank()) return null
        val leaf = fileName.trim().substringAfterLast('/').substringAfterLast('\\')
        val dot = leaf.lastIndexOf('.')
        if (dot <= 0 || dot == leaf.lastIndex) return null
        val ext = leaf.substring(dot + 1).lowercase(Locale.ROOT)
        return ext.takeIf { it.all { ch -> ch in 'a'..'z' || ch in '0'..'9' } }
    }

    fun cleanTrackLabel(rawName: String?): String {
        if (rawName.isNullOrBlank()) return ""
        val sanitized = rawName.filter { it.code >= 0x20 && it.code != 0x7f }
        val leaf =
            sanitized
                .trim()
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .trim()
        if (leaf.isEmpty()) return ""
        val dot = leaf.lastIndexOf('.')
        val stem =
            if (dot > 0 && leaf.substring(dot + 1).lowercase(Locale.ROOT) in SUPPORTED_EXTENSIONS) {
                leaf.substring(0, dot)
            } else {
                leaf
            }
        val collapsed = stem.replace(WHITESPACE, " ").trim()
        return collapsed.take(MAX_LABEL_CHARS)
    }

    private val WHITESPACE = Regex("\\s+")

    internal fun isValidBackupString(key: String, value: String): Boolean {
        if (value.any { it.code < 0x20 || it.code == 0x7f }) return false
        return when (key) {
            PREF_CUSTOM_PATH -> value.length <= MAX_PATH_CHARS
            PREF_CUSTOM_LABEL -> value.length <= MAX_LABEL_CHARS
            PREF_CUSTOM_SHA256 ->
                value.length == SHA256_HEX_CHARS &&
                    value.all { ch -> ch in '0'..'9' || ch in 'a'..'f' }
            else -> true
        }
    }

    @Throws(IOException::class)
    fun saveCustomAudio(
        input: InputStream,
        displayName: String?,
        externalPath: String?,
        prefs: SharedPreferences,
        baseDir: File,
        validator: ((File) -> Boolean)? = null,
    ): File {
        val ext = extractExtension(displayName) ?: extractExtension(externalPath)
        if (ext != null && ext !in SUPPORTED_EXTENSIONS) {
            throw IOException("Unsupported audio format: .$ext")
        }
        val safeExt = ext ?: "ogg"
        val relativeName = "$PRIVATE_STEM.$safeExt"
        val target =
            CustomArt.safeResolve(baseDir, relativeName)
                ?: throw IOException("Invalid audio destination")
        return synchronized(fileLock) {
            if (!baseDir.exists() && !baseDir.mkdirs()) {
                throw IOException("Could not create custom audio directory")
            }
            val staged = File(baseDir, "$PRIVATE_STEM.staging.$safeExt")
            val sha256: String
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0
                FileOutputStream(staged).use { out ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read
                        if (total > MAX_CUSTOM_BYTES) {
                            throw IOException("Audio file exceeds 24 MB limit")
                        }
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                    }
                    if (total == 0) {
                        throw IOException("Selected audio file is empty")
                    }
                    out.fd.sync()
                }
                if (validator != null && !validator(staged)) {
                    throw IOException("Could not decode that audio file.")
                }
                sha256 = digest.digest().joinToString("") { "%02x".format(it) }
                try {
                    Files.move(
                        staged.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (_: IOException) {
                    Files.move(
                        staged.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            } finally {
                if (staged.exists()) staged.delete()
            }
            val hashFile = File(baseDir, PRIVATE_HASH_FILE)
            writeAtomic(hashFile) { out ->
                out.write(sha256.toByteArray(Charsets.US_ASCII))
                out.fd.sync()
            }
            if (baseDir.isDirectory) {
                for (existing in baseDir.listFiles().orEmpty()) {
                    if (
                        existing.isFile &&
                            existing != target &&
                            existing != hashFile &&
                            existing.name.startsWith("$PRIVATE_STEM.")
                    ) {
                        existing.delete()
                    }
                }
            }
            val normalizedExternal =
                externalPath
                    ?.trim()
                    ?.takeIf {
                        it.startsWith("/") &&
                            isValidBackupString(PREF_CUSTOM_PATH, it) &&
                            File(it).isFile
                    }
            val savedPath = normalizedExternal ?: relativeName
            val label =
                cleanTrackLabel(displayName)
                    .ifEmpty { cleanTrackLabel(externalPath) }
                    .ifEmpty { "Custom" }
            prefs
                .edit()
                .putString(PREF_CUSTOM_PATH, savedPath)
                .putString(PREF_CUSTOM_LABEL, label)
                .putString(PREF_CUSTOM_SHA256, sha256)
                .apply()
            target
        }
    }

    /** Background-thread resolution of a configured custom BGM file; returns null to fall back to theme BGM. */
    fun resolveCustomFile(prefs: SharedPreferences, baseDir: File): File? =
        synchronized(fileLock) {
            val raw =
                try {
                    prefs.getString(PREF_CUSTOM_PATH, null)
                } catch (_: ClassCastException) {
                    null
                }?.trim()
            if (raw.isNullOrEmpty()) return null
            val expectedSha =
                try {
                    prefs.getString(PREF_CUSTOM_SHA256, null)
                } catch (_: ClassCastException) {
                    null
                }?.trim()
            if (raw.startsWith("/")) {
                val external = File(raw)
                if (external.isFile && external.length() > 0L) return external
                if (baseDir.isDirectory) {
                    val privateCopy =
                        baseDir.listFiles().orEmpty().firstOrNull {
                            it.isFile &&
                                it.name.startsWith("$PRIVATE_STEM.") &&
                                it.name != PRIVATE_HASH_FILE &&
                                !it.name.contains(".staging.") &&
                                it.length() > 0L
                        }
                    if (
                        privateCopy != null &&
                            matchesPrivateIdentity(privateCopy, baseDir, expectedSha)
                    ) {
                        return privateCopy
                    }
                }
            } else {
                val local = CustomArt.safeResolve(baseDir, raw)
                if (
                    local != null &&
                        local.isFile &&
                        local.length() > 0L &&
                        matchesPrivateIdentity(local, baseDir, expectedSha)
                ) {
                    return local
                }
            }
            null
        }

    private fun matchesPrivateIdentity(
        file: File,
        baseDir: File,
        expectedSha256: String?,
    ): Boolean {
        if (
            expectedSha256.isNullOrEmpty() ||
                !isValidBackupString(PREF_CUSTOM_SHA256, expectedSha256)
        ) {
            return false
        }
        val hashFile = File(baseDir, PRIVATE_HASH_FILE)
        val recorded =
            if (hashFile.isFile && hashFile.length() in 1L..128L) {
                try {
                    hashFile.readText(Charsets.US_ASCII).trim()
                } catch (_: IOException) {
                    null
                }
            } else {
                null
            }
        val actual = recorded?.takeIf { it.length == SHA256_HEX_CHARS } ?: computeFileSha256(file)
        return actual == expectedSha256
    }

    private fun computeFileSha256(file: File): String? =
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) digest.update(buffer, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (_: IOException) {
            null
        }

    fun clearCustomAudio(prefs: SharedPreferences, baseDir: File): Boolean =
        synchronized(fileLock) {
            val hadPref =
                prefs.contains(PREF_CUSTOM_PATH) ||
                    prefs.contains(PREF_CUSTOM_LABEL) ||
                    prefs.contains(PREF_CUSTOM_SHA256)
            prefs
                .edit()
                .remove(PREF_CUSTOM_PATH)
                .remove(PREF_CUSTOM_LABEL)
                .remove(PREF_CUSTOM_SHA256)
                .apply()
            var deleted = false
            if (baseDir.isDirectory) {
                for (file in baseDir.listFiles().orEmpty()) {
                    if (file.isFile && file.delete()) deleted = true
                }
            }
            hadPref || deleted
        }

    fun evaluate(inputs: PlaybackInputs): PlaybackTarget {
        if (!inputs.enabled || inputs.forceRelease) {
            return PlaybackTarget(
                shouldPlay = false,
                targetVolume = 0f,
                fadeMs = 0L,
                releaseWhenSilent = true,
                immediateRelease = true,
            )
        }
        if (!inputs.foreground || !inputs.screenInteractive) {
            return PlaybackTarget(
                shouldPlay = false,
                targetVolume = 0f,
                fadeMs = FADE_OUT_PAUSE_MS,
                releaseWhenSilent = true,
                immediateRelease = false,
            )
        }
        if (inputs.launchingGame) {
            return PlaybackTarget(
                shouldPlay = false,
                targetVolume = 0f,
                fadeMs = FADE_OUT_LAUNCH_MS,
                releaseWhenSilent = true,
                immediateRelease = false,
            )
        }
        if (inputs.videoSnapPlaying) {
            return PlaybackTarget(
                shouldPlay = false,
                targetVolume = 0f,
                fadeMs = FADE_OUT_MS,
                releaseWhenSilent = true,
                immediateRelease = false,
            )
        }
        if (
            !inputs.ringerNormal ||
                inputs.externalMusicActive ||
                inputs.focusState == FocusState.LOST
        ) {
            return PlaybackTarget(
                shouldPlay = false,
                targetVolume = 0f,
                fadeMs = FADE_OUT_MS,
                releaseWhenSilent = true,
                immediateRelease = false,
            )
        }
        if (inputs.focusState == FocusState.LOST_TRANSIENT) {
            return PlaybackTarget(
                shouldPlay = false,
                targetVolume = 0f,
                fadeMs = FADE_OUT_MS,
                releaseWhenSilent = false,
                immediateRelease = false,
            )
        }
        val volume = if (inputs.focusState == FocusState.DUCKED) DUCKED_VOLUME else BASE_VOLUME
        return PlaybackTarget(
            shouldPlay = true,
            targetVolume = volume,
            fadeMs = FADE_IN_MS,
            releaseWhenSilent = false,
            immediateRelease = false,
        )
    }

    fun stepVolume(current: Float, target: Float, dtMs: Long, fadeMs: Long): Float {
        val safeCurrent = if (current.isFinite()) current.coerceIn(0f, 1f) else 0f
        val safeTarget = if (target.isFinite()) target.coerceIn(0f, 1f) else 0f
        if (safeCurrent == safeTarget) return safeTarget
        if (fadeMs <= 0L || dtMs >= fadeMs) return safeTarget
        if (dtMs <= 0L) return safeCurrent
        val maxSpan = BASE_VOLUME.coerceAtLeast(0.01f)
        val step = (maxSpan * (dtMs.toFloat() / fadeMs.toFloat())).coerceAtLeast(0.002f)
        return if (safeTarget > safeCurrent) {
            minOf(safeTarget, safeCurrent + step)
        } else {
            maxOf(safeTarget, safeCurrent - step)
        }
    }
}
