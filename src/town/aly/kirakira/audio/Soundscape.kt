package town.aly.kirakira

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.View
import java.io.File
import java.util.concurrent.atomic.AtomicIntegerArray

/**
 * Coordinates low-latency SoundPool UI cues, linear-actuator micro-haptics, and theme-matched or
 * custom ambient Home BGM with zero main-thread disk I/O and zero CPU/decoder usage at rest.
 */
object Soundscape {
    const val PREF_SFX_ENABLED = "appearance.uiSounds"
    const val DUCK_GAIN = 0.42f
    const val REPEAT_GAIN = 0.78f
    const val FOCUS_COOLDOWN_MS = 30L
    const val ACTION_COOLDOWN_MS = 18L
    const val REPEAT_WINDOW_MS = 135L

    data class SfxDecision(val play: Boolean, val volume: Float, val rate: Float)

    fun isSfxEnabled(prefs: SharedPreferences): Boolean =
        try {
            prefs.getBoolean(PREF_SFX_ENABLED, true)
        } catch (_: ClassCastException) {
            true
        }

    fun setSfxEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(PREF_SFX_ENABLED, enabled).apply()
    }

    internal fun cuePriority(cue: SoundCue): Int =
        when (cue) {
            SoundCue.FOCUS -> 0
            SoundCue.BUMP,
            SoundCue.PAGE -> 1
            SoundCue.TOGGLE,
            SoundCue.BACK,
            SoundCue.CONFIRM,
            SoundCue.FOLDER_OPEN,
            SoundCue.FAVORITE_ON,
            SoundCue.FAVORITE_OFF -> 2
            SoundCue.GAME_LAUNCH -> 3
        }

    internal fun baseGainFor(cue: SoundCue): Float =
        when (cue) {
            SoundCue.FOCUS -> 0.58f
            SoundCue.BUMP -> 0.72f
            SoundCue.PAGE -> 0.64f
            SoundCue.TOGGLE -> 0.66f
            SoundCue.BACK -> 0.68f
            SoundCue.CONFIRM -> 0.72f
            SoundCue.FOLDER_OPEN -> 0.74f
            SoundCue.FAVORITE_ON -> 0.76f
            SoundCue.FAVORITE_OFF -> 0.68f
            SoundCue.GAME_LAUNCH -> 0.84f
        }

    internal fun rateFor(cue: SoundCue, direction: Int, toggleOn: Boolean): Float =
        when (cue) {
            SoundCue.FOCUS ->
                when {
                    direction < 0 -> 0.985f
                    direction > 0 -> 1.015f
                    else -> 1.0f
                }
            SoundCue.PAGE ->
                when {
                    direction < 0 -> 0.96f
                    direction > 0 -> 1.04f
                    else -> 1.0f
                }
            SoundCue.TOGGLE -> if (toggleOn) 1.04f else 0.95f
            else -> 1.0f
        }

    internal fun isExternalMedia(
        activeMediaStreams: Int,
        bgmAudible: Boolean,
        videoSnapActive: Boolean,
    ): Boolean {
        val ownMedia = (if (bgmAudible) 1 else 0) + (if (videoSnapActive) 1 else 0)
        return activeMediaStreams > ownMedia
    }

    internal fun countMediaStreams(configs: List<AudioPlaybackConfiguration>): Int =
        configs.count { cfg ->
            val attrs = cfg.audioAttributes
            attrs != null &&
                attrs.usage == AudioAttributes.USAGE_MEDIA &&
                attrs.contentType != AudioAttributes.CONTENT_TYPE_SONIFICATION
        }
}

internal class SfxGate {
    private var lastCue: SoundCue? = null
    private var lastPriority: Int = -1
    private var lastUptimeMs: Long = Long.MIN_VALUE
    private var lastFocusUptimeMs: Long = Long.MIN_VALUE

    fun reset() {
        lastCue = null
        lastPriority = -1
        lastUptimeMs = Long.MIN_VALUE
        lastFocusUptimeMs = Long.MIN_VALUE
    }

    fun decide(
        cue: SoundCue,
        direction: Int = 0,
        toggleOn: Boolean = true,
        prefEnabled: Boolean,
        ringerNormal: Boolean,
        streamVolume: Int,
        streamMuted: Boolean,
        ducked: Boolean,
        nowUptimeMs: Long,
    ): Soundscape.SfxDecision {
        if (!prefEnabled || !ringerNormal || streamMuted || streamVolume <= 0) {
            return Soundscape.SfxDecision(play = false, volume = 0f, rate = 1f)
        }
        val priority = Soundscape.cuePriority(cue)
        if (lastUptimeMs != Long.MIN_VALUE && nowUptimeMs >= lastUptimeMs) {
            val elapsed = nowUptimeMs - lastUptimeMs
            val cooldown =
                if (cue == SoundCue.FOCUS || cue == SoundCue.BUMP) Soundscape.FOCUS_COOLDOWN_MS
                else Soundscape.ACTION_COOLDOWN_MS
            if (cue == SoundCue.BUMP && elapsed <= 4L) {
                return Soundscape.SfxDecision(play = false, volume = 0f, rate = 1f)
            }
            if (elapsed < cooldown && (cue == lastCue || priority <= lastPriority)) {
                return Soundscape.SfxDecision(play = false, volume = 0f, rate = 1f)
            }
        }
        var gain = Soundscape.baseGainFor(cue)
        if (
            cue == SoundCue.FOCUS &&
                lastFocusUptimeMs != Long.MIN_VALUE &&
                nowUptimeMs >= lastFocusUptimeMs &&
                nowUptimeMs - lastFocusUptimeMs < Soundscape.REPEAT_WINDOW_MS
        ) {
            gain *= Soundscape.REPEAT_GAIN
        }
        if (ducked) {
            gain *= Soundscape.DUCK_GAIN
        }
        lastCue = cue
        lastPriority = priority
        lastUptimeMs = nowUptimeMs
        if (cue == SoundCue.FOCUS) {
            lastFocusUptimeMs = nowUptimeMs
        }
        val rate = Soundscape.rateFor(cue, direction, toggleOn)
        return Soundscape.SfxDecision(play = true, volume = gain.coerceIn(0f, 1f), rate = rate)
    }
}

internal class SoundscapeController(
    context: Context,
    private val prefs: SharedPreferences,
) {
    private val appContext = context.applicationContext
    private val audioManager: AudioManager? = appContext.getSystemService(AudioManager::class.java)
    private val powerManager: PowerManager? = appContext.getSystemService(PowerManager::class.java)
    private val haptics = HapticEngine(appContext, prefs)
    private val sfxGate = SfxGate()

    private val cueCount = SoundCue.entries.size
    private val loadedIds = AtomicIntegerArray(cueCount)
    private val pendingIds = AtomicIntegerArray(cueCount)
    @Volatile private var soundPool: SoundPool? = null
    @Volatile private var sfxLoadingStarted = false
    @Volatile private var started = false
    @Volatile private var closed = false
    @Volatile private var bgmAudible = false
    @Volatile private var bgmPlayerActive = false
    @Volatile private var videoSnapActive = false
    @Volatile private var ownSfxQuietUntilMs = 0L
    @Volatile private var cachedRingerNormal = true
    @Volatile private var cachedStreamVolume = 1
    @Volatile private var cachedStreamMuted = false
    @Volatile private var cachedExternalMediaActive = false

    private val workerLock = Any()
    private val bgmLock = Any()
    private var sessionGeneration = 0
    private var bgmPlayerGeneration = 0
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    // Accessed exclusively on workerHandler ("KiraKira-Audio") or under bgmLock during teardown.
    private var bgmPlayer: MediaPlayer? = null
    private var bgmTrackKey: String? = null
    private var failedCustomPath: String? = null
    private var customTrackDirty = true
    private var cachedCustomFile: File? = null
    private var cachedCustomKey: String? = null
    private var currentBgmVolume = 0f
    private var lastFadeTickMs = 0L
    private var desiredTheme: Palette.Theme = Palette.Theme.KIRAKIRA_DARK
    private var desiredTarget =
        AmbientBgm.PlaybackTarget(
            shouldPlay = false,
            targetVolume = 0f,
            fadeMs = 0L,
            releaseWhenSilent = true,
            immediateRelease = true,
        )
    private var focusState: AmbientBgm.FocusState = AmbientBgm.FocusState.NONE
    private var hasAudioFocus = false
    private var lastSyncedForeground = false
    private var lastSyncedLaunching = false
    private var lastObservedExternalActive = false
    private var audioReceiverRegistered = false
    private var playbackCallbackRegistered = false

    private val bgmAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }

    private val focusChangeListener =
        AudioManager.OnAudioFocusChangeListener { change ->
            postToWorker {
                if (closed || !started) return@postToWorker
                focusState =
                    when (change) {
                        AudioManager.AUDIOFOCUS_GAIN -> AmbientBgm.FocusState.GRANTED
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                            AmbientBgm.FocusState.DUCKED
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ->
                            AmbientBgm.FocusState.LOST_TRANSIENT
                        AudioManager.AUDIOFOCUS_LOSS -> {
                            hasAudioFocus = false
                            AmbientBgm.FocusState.LOST
                        }
                        else -> focusState
                    }
                recomputeWorkerTarget()
            }
        }

    private val focusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(bgmAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
    }

    private val audioStateReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (closed || !started) return
                when (intent?.action) {
                    AudioManager.RINGER_MODE_CHANGED_ACTION -> {
                        val mode =
                            intent.getIntExtra(
                                AudioManager.EXTRA_RINGER_MODE,
                                AudioManager.RINGER_MODE_NORMAL,
                            )
                        cachedRingerNormal = mode == AudioManager.RINGER_MODE_NORMAL
                        if (bgmPlayerActive || AmbientBgm.isEnabled(prefs)) {
                            postToWorker {
                                if (!closed && started) recomputeWorkerTarget()
                            }
                        }
                    }
                    HardwareStatus.ACTION_VOLUME_CHANGED -> {
                        val stream = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
                        if (stream == AudioManager.STREAM_MUSIC) {
                            val vol = intent.getIntExtra(EXTRA_VOLUME_STREAM_VALUE, -1)
                            if (vol >= 0) {
                                cachedStreamVolume = vol
                                if (vol > 0) cachedStreamMuted = false
                            }
                        }
                    }
                    HardwareStatus.ACTION_STREAM_MUTE_CHANGED -> {
                        val stream = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
                        if (stream == AudioManager.STREAM_MUSIC) {
                            cachedStreamMuted =
                                intent.getBooleanExtra(
                                    EXTRA_STREAM_VOLUME_MUTED,
                                    cachedStreamMuted,
                                )
                        }
                    }
                }
            }
        }

    private val playbackCallback =
        object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                if (closed || !started) return
                val externalNow =
                    Soundscape.isExternalMedia(
                        Soundscape.countMediaStreams(configs),
                        bgmAudible,
                        videoSnapActive,
                    )
                cachedExternalMediaActive = externalNow
                if (!bgmPlayerActive && !AmbientBgm.isEnabled(prefs)) return
                postToWorker {
                    if (closed || !started || !lastSyncedForeground) return@postToWorker
                    if (externalNow != lastObservedExternalActive) {
                        recomputeWorkerTarget()
                    }
                }
            }
        }

    fun onStart() {
        if (closed) return
        started = true
        if (!audioReceiverRegistered) {
            val filter =
                IntentFilter().apply {
                    addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                    addAction(HardwareStatus.ACTION_VOLUME_CHANGED)
                    addAction(HardwareStatus.ACTION_STREAM_MUTE_CHANGED)
                }
            try {
                appContext.registerReceiver(
                    audioStateReceiver,
                    filter,
                    Context.RECEIVER_NOT_EXPORTED,
                )
                audioReceiverRegistered = true
            } catch (_: RuntimeException) {
                audioReceiverRegistered = false
            }
        }
        if (!playbackCallbackRegistered) {
            try {
                audioManager?.registerAudioPlaybackCallback(playbackCallback, null)
                playbackCallbackRegistered = true
            } catch (_: RuntimeException) {
                playbackCallbackRegistered = false
            }
        }
        haptics.registerObserver()
    }

    /** Called after the first Home frame so startup stays free of audio/haptic Binder IPCs. */
    fun prepareAfterFirstFrame() {
        if (closed || !started) return
        val sfxEnabled = Soundscape.isSfxEnabled(prefs)
        val hapticsEnabled = Haptics.isEnabled(prefs)
        val bgmEnabled = AmbientBgm.isEnabled(prefs)
        if (!sfxEnabled && !hapticsEnabled && !bgmEnabled) return
        postToWorker {
            if (closed || !started) return@postToWorker
            customTrackDirty = true
            refreshCachedAudioState()
            haptics.probeHardwareAndSettings()
        }
        if (sfxEnabled) {
            ensureSfxLoaded()
        }
    }

    fun onStop() {
        started = false
        unregisterObservers()
        shutdownWorkerAndAudio()
    }

    private fun unregisterObservers() {
        if (audioReceiverRegistered) {
            try {
                appContext.unregisterReceiver(audioStateReceiver)
            } catch (_: RuntimeException) {}
            audioReceiverRegistered = false
        }
        if (playbackCallbackRegistered) {
            try {
                audioManager?.unregisterAudioPlaybackCallback(playbackCallback)
            } catch (_: RuntimeException) {}
            playbackCallbackRegistered = false
        }
        haptics.unregisterObserver()
    }

    private fun detachSoundPoolLocked(): SoundPool? {
        sfxLoadingStarted = false
        for (i in 0 until cueCount) {
            loadedIds.set(i, 0)
            pendingIds.set(i, 0)
        }
        val pool = soundPool
        soundPool = null
        return pool
    }

    private fun shutdownWorkerAndAudio() {
        val stopGen: Int
        val handler: Handler?
        val thread: HandlerThread?
        val pool: SoundPool?
        synchronized(workerLock) {
            stopGen = ++sessionGeneration
            handler = workerHandler
            thread = workerThread
            workerHandler = null
            workerThread = null
            pool = detachSoundPoolLocked()
        }
        if (handler != null) {
            handler.removeCallbacksAndMessages(null)
            handler.post {
                synchronized(bgmLock) {
                    if (bgmPlayerGeneration < stopGen) {
                        releaseBgmPlayerAndFocusLocked()
                    }
                }
                safeReleaseSoundPool(pool)
                thread?.quitSafely()
            }
        } else {
            synchronized(bgmLock) {
                if (bgmPlayerGeneration < stopGen) {
                    releaseBgmPlayerAndFocusLocked()
                }
            }
            safeReleaseSoundPool(pool)
        }
    }

    private fun safeReleaseSoundPool(pool: SoundPool?) {
        if (pool == null) return
        try {
            pool.release()
        } catch (_: RuntimeException) {}
    }

    fun focus(direction: Int = 0, view: View? = null) {
        val now = SystemClock.uptimeMillis()
        haptics.perform(HapticCue.STEP, now, view)
        playCue(SoundCue.FOCUS, now, direction = direction)
    }

    fun bump(view: View? = null) {
        val now = SystemClock.uptimeMillis()
        haptics.perform(HapticCue.BUMP, now, view)
        playCue(SoundCue.BUMP, now)
    }

    fun page(direction: Int = 0, view: View? = null) {
        val now = SystemClock.uptimeMillis()
        haptics.perform(HapticCue.PAGE, now, view)
        playCue(SoundCue.PAGE, now, direction = direction)
    }

    fun confirm(view: View? = null) {
        val now = SystemClock.uptimeMillis()
        haptics.perform(HapticCue.CONFIRM, now, view)
        playCue(SoundCue.CONFIRM, now)
    }

    fun back(view: View? = null) {
        val now = SystemClock.uptimeMillis()
        haptics.perform(HapticCue.BACK, now, view)
        playCue(SoundCue.BACK, now)
    }

    fun folderOpen(view: View? = null) {
        val now = SystemClock.uptimeMillis()
        haptics.perform(HapticCue.CONFIRM, now, view)
        playCue(SoundCue.FOLDER_OPEN, now)
    }

    fun favorite(added: Boolean, playSound: Boolean = true, view: View? = null) {
        val now = SystemClock.uptimeMillis()
        haptics.perform(HapticCue.TOGGLE, now, view)
        if (playSound) {
            playCue(if (added) SoundCue.FAVORITE_ON else SoundCue.FAVORITE_OFF, now)
        }
    }

    fun toggle(enabled: Boolean, view: View? = null) {
        val now = SystemClock.uptimeMillis()
        haptics.perform(HapticCue.TOGGLE, now, view)
        playCue(SoundCue.TOGGLE, now, toggleOn = enabled)
    }

    fun hapticOnly(cue: HapticCue, view: View? = null) {
        haptics.perform(cue, SystemClock.uptimeMillis(), view)
    }

    fun gameLaunch(view: View? = null) {
        val now = SystemClock.uptimeMillis()
        haptics.perform(HapticCue.LAUNCH, now, view)
        playCue(SoundCue.GAME_LAUNCH, now)
    }

    fun longPress(view: View? = null) {
        haptics.perform(HapticCue.LONG_PRESS, SystemClock.uptimeMillis(), view)
    }

    fun onSfxPreferenceChanged(enabled: Boolean) {
        if (enabled) {
            if (started && !closed) {
                postToWorker {
                    if (!closed && started) refreshCachedAudioState()
                }
                ensureSfxLoaded()
            }
        } else {
            releaseSoundPool()
        }
    }

    fun onHapticsPreferenceChanged(enabled: Boolean) {
        if (enabled && started && !closed) {
            postToWorker {
                if (!closed && started) haptics.probeHardwareAndSettings()
            }
        }
    }

    fun trimMemory() {
        releaseSoundPool()
    }

    private fun releaseSoundPool() {
        val pool: SoundPool?
        val handler: Handler?
        synchronized(workerLock) {
            pool = detachSoundPoolLocked()
            handler = workerHandler
        }
        if (pool != null) {
            if (handler != null) {
                handler.post { safeReleaseSoundPool(pool) }
            } else {
                safeReleaseSoundPool(pool)
            }
        }
    }

    fun invalidateCustomBgm() {
        if (closed) return
        if (!bgmPlayerActive && !AmbientBgm.isEnabled(prefs)) return
        postToWorker {
            if (closed) return@postToWorker
            failedCustomPath = null
            customTrackDirty = true
            cachedCustomFile = null
            cachedCustomKey = null
            if (bgmTrackKey?.startsWith("custom:") == true || AmbientBgm.hasCustomTrackPref(prefs)) {
                bgmTrackKey = null
                synchronized(bgmLock) { releaseBgmPlayerOnlyLocked() }
                recomputeWorkerTarget()
            }
        }
    }

    fun syncBgm(
        theme: Palette.Theme,
        foreground: Boolean,
        launchingGame: Boolean,
        videoSnapPlaying: Boolean,
        forceRelease: Boolean = false,
    ) {
        if (closed) return
        videoSnapActive = videoSnapPlaying
        val bgmEnabled = AmbientBgm.isEnabled(prefs)
        if (!bgmEnabled && !bgmAudible && !bgmPlayerActive) {
            return
        }
        postToWorker {
            if (closed || !started && !forceRelease) return@postToWorker
            desiredTheme = theme
            lastSyncedForeground = foreground
            lastSyncedLaunching = launchingGame
            recomputeWorkerTarget(forceRelease = forceRelease)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        started = false
        unregisterObservers()
        shutdownWorkerAndAudio()
    }

    private fun refreshCachedAudioState() {
        val am = audioManager ?: return
        try {
            cachedRingerNormal = am.ringerMode == AudioManager.RINGER_MODE_NORMAL
        } catch (_: RuntimeException) {}
        try {
            cachedStreamVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        } catch (_: RuntimeException) {}
        try {
            cachedStreamMuted = am.isStreamMute(AudioManager.STREAM_MUSIC)
        } catch (_: RuntimeException) {}
        cachedExternalMediaActive = isExternalMediaPlaying(am, SystemClock.uptimeMillis())
    }

    private fun ensureSfxLoaded() {
        if (closed || !started) return
        val loadGen: Int
        synchronized(workerLock) {
            if (closed || !started || sfxLoadingStarted) return
            sfxLoadingStarted = true
            loadGen = sessionGeneration
        }
        postToWorker {
            if (closed || !started) return@postToWorker
            synchronized(workerLock) {
                if (closed || !started || sessionGeneration != loadGen || !sfxLoadingStarted) {
                    return@postToWorker
                }
            }
            val attrs =
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            val pool =
                try {
                    SoundPool.Builder().setMaxStreams(6).setAudioAttributes(attrs).build()
                } catch (_: RuntimeException) {
                    synchronized(workerLock) {
                        if (sessionGeneration == loadGen) sfxLoadingStarted = false
                    }
                    return@postToWorker
                }
            val accepted =
                synchronized(workerLock) {
                    if (closed || !started || sessionGeneration != loadGen || !sfxLoadingStarted) {
                        false
                    } else {
                        soundPool = pool
                        true
                    }
                }
            if (!accepted) {
                safeReleaseSoundPool(pool)
                return@postToWorker
            }
            pool.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0 && sampleId != 0 && soundPool === pool) {
                    for (i in 0 until cueCount) {
                        if (pendingIds.get(i) == sampleId) {
                            loadedIds.set(i, sampleId)
                            break
                        }
                    }
                }
            }
            val sfxDir = File(appContext.cacheDir, "sfx-${SoundSynth.CACHE_VERSION}")
            for (cue in SoundCue.entries) {
                if (closed || soundPool !== pool) break
                try {
                    val wavFile = File(sfxDir, cue.fileName)
                    if (!wavFile.isFile || wavFile.length() <= SoundSynth.WAV_HEADER_BYTES) {
                        writeAtomic(wavFile, SoundSynth.synthesizeCue(cue))
                    }
                    val id = pool.load(wavFile.absolutePath, 1)
                    if (soundPool === pool) {
                        pendingIds.set(cue.ordinal, id)
                    }
                } catch (e: Exception) {
                    Log.w("KiraKira-Audio", "Could not prepare UI cue ${cue.name}", e)
                }
            }
        }
    }

    private fun playCue(
        cue: SoundCue,
        nowUptimeMs: Long,
        direction: Int = 0,
        toggleOn: Boolean = true,
    ) {
        if (closed || !started) return
        if (!Soundscape.isSfxEnabled(prefs)) return
        if (!sfxLoadingStarted) {
            ensureSfxLoaded()
        }
        val pool = soundPool ?: return
        val sampleId = loadedIds.get(cue.ordinal)
        if (sampleId == 0) return
        val decision =
            sfxGate.decide(
                cue = cue,
                direction = direction,
                toggleOn = toggleOn,
                prefEnabled = true,
                ringerNormal = cachedRingerNormal,
                streamVolume = cachedStreamVolume,
                streamMuted = cachedStreamMuted,
                ducked = videoSnapActive || cachedExternalMediaActive,
                nowUptimeMs = nowUptimeMs,
            )
        if (!decision.play) return
        ownSfxQuietUntilMs = maxOf(ownSfxQuietUntilMs, nowUptimeMs + cue.approxDurationMs + 480L)
        try {
            pool.play(sampleId, decision.volume, decision.volume, 1, 0, decision.rate)
        } catch (_: RuntimeException) {}
    }

    private fun isExternalMediaPlaying(am: AudioManager?, nowUptimeMs: Long): Boolean {
        if (am == null) return false
        try {
            val mediaStreams = Soundscape.countMediaStreams(am.activePlaybackConfigurations)
            return Soundscape.isExternalMedia(mediaStreams, bgmAudible, videoSnapActive)
        } catch (_: RuntimeException) {}
        return !bgmAudible &&
            !videoSnapActive &&
            nowUptimeMs > ownSfxQuietUntilMs &&
            am.isMusicActive
    }

    private fun postToWorker(task: () -> Unit) {
        if (closed) return
        val handler =
            synchronized(workerLock) {
                if (closed) return
                var existing = workerHandler
                if (existing == null) {
                    val thread =
                        HandlerThread("KiraKira-Audio", Process.THREAD_PRIORITY_AUDIO).apply {
                            start()
                        }
                    workerThread = thread
                    existing = Handler(thread.looper)
                    workerHandler = existing
                }
                existing
            }
        handler.post(task)
    }

    private val fadeTickRunnable =
        object : Runnable {
            override fun run() {
                if (closed || !started) return
                val handler = workerHandler ?: return
                val now = SystemClock.uptimeMillis()
                val dt = if (lastFadeTickMs > 0L) (now - lastFadeTickMs).coerceAtLeast(1L) else AmbientBgm.FADE_TICK_MS
                lastFadeTickMs = now

                val player = synchronized(bgmLock) { bgmPlayer }
                if (player == null) {
                    bgmAudible = false
                    bgmPlayerActive = false
                    currentBgmVolume = 0f
                    lastFadeTickMs = 0L
                    return
                }

                // Crossfade smoothly when the previewed theme or custom track changes mid-play.
                val wantedKey = resolveDesiredTrackKey()
                val switchingTrack = desiredTarget.shouldPlay && wantedKey != bgmTrackKey
                val effectiveTargetVol = if (switchingTrack) 0f else desiredTarget.targetVolume
                val effectiveFadeMs = if (switchingTrack) 160L else desiredTarget.fadeMs

                currentBgmVolume =
                    AmbientBgm.stepVolume(currentBgmVolume, effectiveTargetVol, dt, effectiveFadeMs)
                try {
                    player.setVolume(currentBgmVolume, currentBgmVolume)
                } catch (_: RuntimeException) {
                    synchronized(bgmLock) { releaseBgmPlayerAndFocusLocked() }
                    return
                }

                if (switchingTrack && currentBgmVolume <= 0.001f) {
                    synchronized(bgmLock) { releaseBgmPlayerOnlyLocked() }
                    lastFadeTickMs = 0L
                    startOrResumeBgmIfNeeded()
                    return
                }

                if (!desiredTarget.shouldPlay && currentBgmVolume <= 0.001f) {
                    currentBgmVolume = 0f
                    lastFadeTickMs = 0L
                    if (desiredTarget.releaseWhenSilent) {
                        synchronized(bgmLock) { releaseBgmPlayerAndFocusLocked() }
                    } else {
                        pauseBgmPlayer()
                    }
                    return
                }

                if (currentBgmVolume != effectiveTargetVol) {
                    handler.postDelayed(this, AmbientBgm.FADE_TICK_MS)
                } else {
                    lastFadeTickMs = 0L
                }
            }
        }

    private fun recomputeWorkerTarget(forceRelease: Boolean = false) {
        val am = audioManager
        val enabled = AmbientBgm.isEnabled(prefs)
        val screenOn = powerManager?.isInteractive != false
        val ringerNormal = am == null || am.ringerMode == AudioManager.RINGER_MODE_NORMAL
        cachedRingerNormal = ringerNormal
        val externalActive = isExternalMediaPlaying(am, SystemClock.uptimeMillis())
        cachedExternalMediaActive = externalActive
        lastObservedExternalActive = externalActive
        if (lastSyncedForeground && !externalActive && focusState == AmbientBgm.FocusState.LOST) {
            // Re-try audio focus cleanly when returning to unobstructed foreground after external media stops.
            focusState = AmbientBgm.FocusState.NONE
        }
        desiredTarget =
            AmbientBgm.evaluate(
                AmbientBgm.PlaybackInputs(
                    enabled = enabled,
                    foreground = lastSyncedForeground,
                    screenInteractive = screenOn,
                    launchingGame = lastSyncedLaunching,
                    videoSnapPlaying = videoSnapActive,
                    ringerNormal = ringerNormal,
                    externalMusicActive = externalActive,
                    focusState =
                        if (focusState == AmbientBgm.FocusState.NONE) AmbientBgm.FocusState.GRANTED
                        else focusState,
                    forceRelease = forceRelease,
                )
            )
        val handler = workerHandler ?: return
        handler.removeCallbacks(fadeTickRunnable)
        if (desiredTarget.immediateRelease) {
            synchronized(bgmLock) { releaseBgmPlayerAndFocusLocked() }
            return
        }
        if (desiredTarget.shouldPlay) {
            startOrResumeBgmIfNeeded()
        } else if (bgmPlayerActive) {
            lastFadeTickMs = SystemClock.uptimeMillis()
            handler.post(fadeTickRunnable)
        }
    }

    private fun requestBgmFocus(): Boolean {
        if (hasAudioFocus) return true
        val am = audioManager
        if (am == null) {
            hasAudioFocus = true
            focusState = AmbientBgm.FocusState.GRANTED
            return true
        }
        val res =
            try {
                am.requestAudioFocus(focusRequest)
            } catch (_: RuntimeException) {
                AudioManager.AUDIOFOCUS_REQUEST_FAILED
            }
        return if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            hasAudioFocus = true
            focusState = AmbientBgm.FocusState.GRANTED
            true
        } else {
            hasAudioFocus = false
            focusState = AmbientBgm.FocusState.NONE
            false
        }
    }

    private fun abandonBgmFocus() {
        focusState = AmbientBgm.FocusState.NONE
        if (!hasAudioFocus) return
        hasAudioFocus = false
        try {
            audioManager?.abandonAudioFocusRequest(focusRequest)
        } catch (_: RuntimeException) {}
    }

    private data class ResolvedTrack(val key: String, val file: File, val isCustom: Boolean)

    private fun refreshCustomTrackCacheIfNeeded() {
        if (!customTrackDirty) return
        val customDir = AmbientBgm.dir(appContext)
        val custom = AmbientBgm.resolveCustomFile(prefs, customDir)
        cachedCustomFile = custom
        cachedCustomKey = custom?.let { "custom:${it.absolutePath}:${it.lastModified()}" }
        customTrackDirty = false
    }

    private fun resolveDesiredTrackKey(): String {
        refreshCustomTrackCacheIfNeeded()
        val custom = cachedCustomFile
        val key = cachedCustomKey
        if (custom != null && key != null && custom.absolutePath != failedCustomPath) {
            return key
        }
        return "theme:${desiredTheme.name}"
    }

    private fun ensureDesiredTrackFile(): ResolvedTrack? {
        refreshCustomTrackCacheIfNeeded()
        val custom = cachedCustomFile
        val key = cachedCustomKey
        if (custom != null && key != null && custom.absolutePath != failedCustomPath) {
            return ResolvedTrack(
                key = key,
                file = custom,
                isCustom = true,
            )
        }
        val theme = desiredTheme
        val bgmDir = File(appContext.cacheDir, "bgm-${SoundSynth.CACHE_VERSION}")
        val wavFile = File(bgmDir, "${theme.name.lowercase(java.util.Locale.ROOT)}.wav")
        return try {
            if (!wavFile.isFile || wavFile.length() <= SoundSynth.WAV_HEADER_BYTES) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                try {
                    // Abort synthesis if the user already stepped to a different preview theme.
                    if (desiredTheme != theme) return null
                    writeAtomic(wavFile) { out -> SoundSynth.writeThemeBgmWav(theme, out) }
                } finally {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                }
            }
            ResolvedTrack(key = "theme:${theme.name}", file = wavFile, isCustom = false)
        } catch (e: Exception) {
            Log.w("KiraKira-Audio", "Could not synthesize theme BGM for ${theme.name}", e)
            null
        }
    }

    private fun startOrResumeBgmIfNeeded() {
        val handler = workerHandler ?: return
        if (!desiredTarget.shouldPlay || !started || closed) return
        val activeGen = synchronized(workerLock) { sessionGeneration }
        if (!requestBgmFocus()) {
            if (bgmPlayerActive) pauseBgmPlayer()
            return
        }

        val existing =
            synchronized(bgmLock) {
                if (bgmPlayer != null && bgmPlayerGeneration < activeGen) {
                    releaseBgmPlayerOnlyLocked()
                }
                bgmPlayer
            }
        val wantedKey = resolveDesiredTrackKey()
        if (existing != null && bgmTrackKey == wantedKey) {
            try {
                if (!existing.isPlaying) {
                    existing.setVolume(currentBgmVolume, currentBgmVolume)
                    existing.start()
                }
                bgmAudible = true
                lastFadeTickMs = SystemClock.uptimeMillis()
                handler.removeCallbacks(fadeTickRunnable)
                handler.post(fadeTickRunnable)
                return
            } catch (_: RuntimeException) {
                synchronized(bgmLock) { releaseBgmPlayerOnlyLocked() }
            }
        } else if (existing != null && currentBgmVolume > 0.001f) {
            // Let fadeTickRunnable fade out the current track before swapping.
            lastFadeTickMs = SystemClock.uptimeMillis()
            handler.removeCallbacks(fadeTickRunnable)
            handler.post(fadeTickRunnable)
            return
        } else if (existing != null) {
            synchronized(bgmLock) { releaseBgmPlayerOnlyLocked() }
        }

        val resolved = ensureDesiredTrackFile()
        if (resolved == null) {
            synchronized(bgmLock) { releaseBgmPlayerAndFocusLocked() }
            return
        }
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(bgmAttributes)
            mp.setDataSource(resolved.file.absolutePath)
            mp.isLooping = true
            mp.setOnErrorListener { erroredMp, _, _ ->
                postToWorker {
                    if (closed || !started || bgmPlayer !== erroredMp) return@postToWorker
                    if (resolved.isCustom) {
                        failedCustomPath = resolved.file.absolutePath
                        customTrackDirty = true
                        synchronized(bgmLock) { releaseBgmPlayerOnlyLocked() }
                        if (desiredTarget.shouldPlay) {
                            startOrResumeBgmIfNeeded()
                        } else {
                            abandonBgmFocus()
                        }
                    } else {
                        synchronized(bgmLock) { releaseBgmPlayerAndFocusLocked() }
                    }
                }
                true
            }
            mp.prepare()
            val stillValid =
                synchronized(workerLock) { !closed && started && sessionGeneration == activeGen }
            if (!stillValid) {
                safeReleasePlayer(mp)
                return
            }
            currentBgmVolume = 0f
            mp.setVolume(0f, 0f)
            mp.start()
            synchronized(bgmLock) {
                bgmPlayer = mp
                bgmPlayerGeneration = activeGen
                bgmTrackKey = resolved.key
                bgmPlayerActive = true
                bgmAudible = true
            }
            lastFadeTickMs = SystemClock.uptimeMillis()
            handler.removeCallbacks(fadeTickRunnable)
            handler.post(fadeTickRunnable)
        } catch (e: Exception) {
            Log.w("KiraKira-Audio", "Could not start BGM ${resolved.file.name}", e)
            safeReleasePlayer(mp)
            if (resolved.isCustom) {
                failedCustomPath = resolved.file.absolutePath
                customTrackDirty = true
                startOrResumeBgmIfNeeded()
            } else {
                synchronized(bgmLock) { releaseBgmPlayerAndFocusLocked() }
            }
        }
    }

    private fun pauseBgmPlayer() {
        val mp = synchronized(bgmLock) { bgmPlayer }
        if (mp != null) {
            try {
                if (mp.isPlaying) mp.pause()
            } catch (_: RuntimeException) {}
        }
        bgmAudible = false
        currentBgmVolume = 0f
        if (focusState != AmbientBgm.FocusState.LOST_TRANSIENT) {
            abandonBgmFocus()
        }
    }

    private fun releaseBgmPlayerOnlyLocked() {
        workerHandler?.removeCallbacks(fadeTickRunnable)
        val mp = bgmPlayer
        bgmPlayer = null
        bgmTrackKey = null
        bgmPlayerActive = false
        bgmAudible = false
        currentBgmVolume = 0f
        lastFadeTickMs = 0L
        safeReleasePlayer(mp)
    }

    private fun releaseBgmPlayerAndFocusLocked() {
        releaseBgmPlayerOnlyLocked()
        abandonBgmFocus()
    }

    private fun safeReleasePlayer(mp: MediaPlayer?) {
        if (mp == null) return
        try {
            mp.setOnErrorListener(null)
            mp.reset()
        } catch (_: RuntimeException) {}
        try {
            mp.release()
        } catch (_: RuntimeException) {}
    }

    companion object {
        private const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        private const val EXTRA_VOLUME_STREAM_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
        private const val EXTRA_STREAM_VOLUME_MUTED = "android.media.EXTRA_STREAM_VOLUME_MUTED"
    }
}
