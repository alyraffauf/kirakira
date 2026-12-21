package town.aly.kirakira

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

enum class SoundCue(val fileName: String, val approxDurationMs: Long) {
    FOCUS("focus.wav", 30L),
    BUMP("bump.wav", 58L),
    PAGE("page.wav", 72L),
    CONFIRM("confirm.wav", 105L),
    BACK("back.wav", 90L),
    FOLDER_OPEN("folder_open.wav", 135L),
    FAVORITE_ON("favorite_on.wav", 145L),
    FAVORITE_OFF("favorite_off.wav", 88L),
    TOGGLE("toggle.wav", 48L),
    GAME_LAUNCH("game_launch.wav", 380L),
}

/**
 * Zero-asset procedural synthesizer for console-grade UI cues (44.1 kHz mono) and theme-matched
 * seamless ambient Home loops (24 kHz stereo). Pure Kotlin math with zero Android dependencies.
 */
object SoundSynth {
    const val SFX_SAMPLE_RATE = 44_100
    const val BGM_SAMPLE_RATE = 24_000
    const val BGM_DURATION_SEC = 16
    const val CACHE_VERSION = "v1"
    const val WAV_HEADER_BYTES = 44

    private const val TWO_PI = 2.0 * PI

    fun themeMood(theme: Palette.Theme): String =
        when (theme) {
            Palette.Theme.KIRAKIRA_LIGHT -> "Porcelain daylight"
            Palette.Theme.KIRAKIRA_DARK -> "Starlight nocturne"
            Palette.Theme.MADOROMI_HARU_DAY -> "Sakura breeze"
            Palette.Theme.MADOROMI_HARU_NIGHT -> "Spring evening"
            Palette.Theme.MADOROMI_NATSU_DAY -> "Summer tide"
            Palette.Theme.MADOROMI_NATSU_NIGHT -> "Firefly lagoon"
            Palette.Theme.MADOROMI_AKI_DAY -> "Amber afternoon"
            Palette.Theme.MADOROMI_AKI_NIGHT -> "Autumn hearth"
            Palette.Theme.MADOROMI_FUYU_DAY -> "First snow"
            Palette.Theme.MADOROMI_FUYU_NIGHT -> "Winter chimes"
        }

    fun synthesizeCue(cue: SoundCue): ByteArray {
        val frames = ((cue.approxDurationMs * SFX_SAMPLE_RATE) / 1000L).toInt().coerceAtLeast(64)
        val mix = FloatArray(frames)
        when (cue) {
            SoundCue.FOCUS -> {
                addGlide(mix, 0.0, 0.026, 1420.0, 960.0, 0.0009, 0.0075, 0.24f)
                addGlide(mix, 0.0, 0.018, 2840.0, 2120.0, 0.0007, 0.0042, 0.08f)
            }
            SoundCue.BUMP -> {
                addGlide(mix, 0.0, 0.055, 185.0, 106.0, 0.0014, 0.020, 0.35f)
                addGlide(mix, 0.0, 0.032, 335.0, 215.0, 0.0010, 0.009, 0.15f)
            }
            SoundCue.PAGE -> {
                addSwellGlide(mix, 0.0, 0.068, 440.0, 880.0, 0.15f)
                addSwellGlide(mix, 0.004, 0.064, 880.0, 1540.0, 0.09f)
                val airFreqs = doubleArrayOf(1870.0, 2310.0, 2790.0, 3280.0, 3760.0)
                for (i in airFreqs.indices) {
                    addSwellGlide(
                        mix,
                        0.002,
                        0.062,
                        airFreqs[i],
                        airFreqs[i] * 1.18,
                        0.016f,
                    )
                }
            }
            SoundCue.CONFIRM -> {
                addChimeNote(mix, 0.0, 0.072, 1174.66, 0.0012, 0.030, 0.22f, 0.06f)
                addChimeNote(mix, 0.024, 0.080, 1760.00, 0.0014, 0.042, 0.25f, 0.05f)
            }
            SoundCue.BACK -> {
                addChimeNote(mix, 0.0, 0.060, 880.00, 0.0014, 0.026, 0.21f, 0.04f)
                addChimeNote(mix, 0.023, 0.066, 659.26, 0.0016, 0.036, 0.23f, 0.03f)
            }
            SoundCue.FOLDER_OPEN -> {
                addChimeNote(mix, 0.0, 0.090, 1046.50, 0.0015, 0.040, 0.18f, 0.04f)
                addChimeNote(mix, 0.020, 0.095, 1318.51, 0.0015, 0.044, 0.20f, 0.04f)
                addChimeNote(mix, 0.040, 0.094, 1567.98, 0.0015, 0.052, 0.22f, 0.05f)
            }
            SoundCue.FAVORITE_ON -> {
                addChimeNote(mix, 0.0, 0.085, 1396.91, 0.0012, 0.036, 0.19f, 0.04f)
                addChimeNote(mix, 0.022, 0.090, 1760.00, 0.0012, 0.040, 0.20f, 0.04f)
                addChimeNote(mix, 0.044, 0.100, 2093.00, 0.0012, 0.052, 0.23f, 0.05f)
            }
            SoundCue.FAVORITE_OFF -> {
                addChimeNote(mix, 0.0, 0.056, 1046.50, 0.0014, 0.024, 0.19f, 0.03f)
                addChimeNote(mix, 0.022, 0.065, 783.99, 0.0016, 0.034, 0.20f, 0.02f)
            }
            SoundCue.TOGGLE -> {
                addGlide(mix, 0.0, 0.026, 1180.0, 1060.0, 0.0009, 0.0085, 0.20f)
                addGlide(mix, 0.012, 0.034, 1580.0, 1480.0, 0.0009, 0.012, 0.22f)
            }
            SoundCue.GAME_LAUNCH -> {
                addChimeNote(mix, 0.0, 0.120, 1174.66, 0.0014, 0.042, 0.16f, 0.04f)
                addChimeNote(mix, 0.0, 0.360, 392.00, 0.018, 0.165, 0.15f, 0.04f)
                addChimeNote(mix, 0.012, 0.350, 587.33, 0.018, 0.160, 0.15f, 0.04f)
                addChimeNote(mix, 0.030, 0.335, 880.00, 0.016, 0.150, 0.14f, 0.03f)
                addChimeNote(mix, 0.052, 0.315, 987.77, 0.014, 0.145, 0.14f, 0.03f)
                addChimeNote(mix, 0.078, 0.295, 1567.98, 0.012, 0.140, 0.16f, 0.04f)
            }
        }
        applyBoundaryTaper(mix, taperFrames = 44)
        clampPeak(mix, maxPeak = 0.72f)
        return encodeMonoWav(mix, SFX_SAMPLE_RATE)
    }

    fun synthesizeThemeBgm(theme: Palette.Theme): ByteArray {
        val frames = BGM_SAMPLE_RATE * BGM_DURATION_SEC
        val out = ByteArrayOutputStream(WAV_HEADER_BYTES + frames * 4)
        writeThemeBgmWav(theme, out)
        return out.toByteArray()
    }

    fun writeThemeBgmWav(theme: Palette.Theme, out: OutputStream) {
        val frames = BGM_SAMPLE_RATE * BGM_DURATION_SEC
        val left = FloatArray(frames)
        val right = FloatArray(frames)
        val spec = themeScore(theme)
        val night = theme.dark
        val octaveScale = if (night) 0.5 else 1.0
        val overtoneMix = if (night) 0.10f else 0.20f
        val bellHarmonic = if (night) 0.14f else 0.28f

        // 4 chords at 0s, 4s, 8s, 12s; each 5.8s grain wraps smoothly across the 16s ring buffer.
        for (bar in spec.chords.indices) {
            val chord = spec.chords[bar]
            val startSec = bar * 4.0
            for (v in chord.indices) {
                val pan = -0.35f + 0.70f * (v.toFloat() / maxOf(1, chord.lastIndex))
                val freq = midiToHz(chord[v]) * if (v == 0 && night) 0.5 else 1.0
                addCyclicPadVoice(
                    left = left,
                    right = right,
                    startSec = startSec + v * 0.06,
                    durationSec = 5.8,
                    freqHz = freq,
                    amp = if (v == 0) 0.072f else 0.056f,
                    overtoneMix = overtoneMix,
                    pan = pan,
                )
            }
        }

        for (note in spec.notes) {
            val freq = midiToHz(note.midi) * octaveScale
            addCyclicBellNote(
                left = left,
                right = right,
                startSec = note.timeSec,
                durationSec = if (night) 2.9 else 2.5,
                freqHz = freq,
                amp = note.amp * (if (night) 0.88f else 1.0f),
                overtoneMix = bellHarmonic,
                pan = note.pan,
            )
        }

        normalizeStereo(left, right, ceiling = 0.28f)
        writeStereoWav(left, right, BGM_SAMPLE_RATE, out)
    }

    private class BellNote(val timeSec: Double, val midi: Int, val amp: Float, val pan: Float)

    private class ThemeScore(val chords: Array<IntArray>, val notes: Array<BellNote>)

    private fun themeScore(theme: Palette.Theme): ThemeScore =
        when (theme) {
            Palette.Theme.KIRAKIRA_LIGHT,
            Palette.Theme.KIRAKIRA_DARK ->
                ThemeScore(
                    chords =
                        arrayOf(
                            intArrayOf(53, 60, 64, 67), // Fmaj9
                            intArrayOf(52, 55, 60, 62), // Cmaj9/E
                            intArrayOf(50, 57, 60, 64), // Dm9
                            intArrayOf(46, 53, 57, 60), // Bbmaj7
                        ),
                    notes =
                        arrayOf(
                            BellNote(0.35, 76, 0.070f, -0.25f),
                            BellNote(1.25, 79, 0.062f, 0.20f),
                            BellNote(2.40, 81, 0.056f, -0.10f),
                            BellNote(4.45, 79, 0.068f, 0.28f),
                            BellNote(5.65, 74, 0.058f, -0.22f),
                            BellNote(8.35, 76, 0.066f, -0.18f),
                            BellNote(9.55, 72, 0.058f, 0.24f),
                            BellNote(10.85, 74, 0.052f, -0.12f),
                            BellNote(12.50, 77, 0.065f, 0.20f),
                            BellNote(14.10, 72, 0.056f, -0.20f),
                        ),
                )
            Palette.Theme.MADOROMI_HARU_DAY,
            Palette.Theme.MADOROMI_HARU_NIGHT ->
                ThemeScore(
                    chords =
                        arrayOf(
                            intArrayOf(55, 62, 66, 69), // Gmaj9
                            intArrayOf(52, 59, 62, 66), // Em9
                            intArrayOf(48, 55, 59, 62), // Cmaj9
                            intArrayOf(50, 57, 62, 64), // Dadd9
                        ),
                    notes =
                        arrayOf(
                            BellNote(0.40, 78, 0.068f, -0.22f),
                            BellNote(1.30, 81, 0.062f, 0.24f),
                            BellNote(2.55, 79, 0.056f, -0.15f),
                            BellNote(4.50, 74, 0.064f, 0.20f),
                            BellNote(6.05, 78, 0.054f, -0.26f),
                            BellNote(8.40, 76, 0.066f, 0.18f),
                            BellNote(9.80, 79, 0.058f, -0.20f),
                            BellNote(12.45, 81, 0.064f, 0.25f),
                            BellNote(13.85, 74, 0.055f, -0.16f),
                        ),
                )
            Palette.Theme.MADOROMI_NATSU_DAY,
            Palette.Theme.MADOROMI_NATSU_NIGHT ->
                ThemeScore(
                    chords =
                        arrayOf(
                            intArrayOf(51, 58, 62, 65), // Ebmaj9
                            intArrayOf(44, 51, 55, 58), // Abmaj9
                            intArrayOf(48, 55, 58, 62), // Cm9
                            intArrayOf(46, 53, 58, 60), // Bbadd9
                        ),
                    notes =
                        arrayOf(
                            BellNote(0.30, 74, 0.066f, -0.28f),
                            BellNote(1.15, 77, 0.060f, 0.22f),
                            BellNote(2.20, 79, 0.058f, -0.12f),
                            BellNote(4.35, 75, 0.066f, 0.26f),
                            BellNote(5.85, 82, 0.052f, -0.24f),
                            BellNote(8.45, 79, 0.064f, 0.16f),
                            BellNote(9.70, 74, 0.058f, -0.20f),
                            BellNote(12.40, 77, 0.064f, 0.24f),
                            BellNote(13.95, 75, 0.054f, -0.18f),
                        ),
                )
            Palette.Theme.MADOROMI_AKI_DAY,
            Palette.Theme.MADOROMI_AKI_NIGHT ->
                ThemeScore(
                    chords =
                        arrayOf(
                            intArrayOf(45, 52, 56, 59), // Amaj9
                            intArrayOf(54, 57, 61, 64), // F#m7
                            intArrayOf(50, 57, 61, 64), // Dmaj9
                            intArrayOf(52, 57, 59, 64), // E9sus4
                        ),
                    notes =
                        arrayOf(
                            BellNote(0.50, 73, 0.068f, -0.20f),
                            BellNote(1.65, 76, 0.060f, 0.22f),
                            BellNote(4.45, 80, 0.062f, -0.24f),
                            BellNote(5.90, 76, 0.056f, 0.18f),
                            BellNote(8.40, 78, 0.066f, -0.16f),
                            BellNote(9.95, 73, 0.058f, 0.25f),
                            BellNote(12.55, 76, 0.064f, -0.22f),
                            BellNote(14.20, 71, 0.056f, 0.15f),
                        ),
                )
            Palette.Theme.MADOROMI_FUYU_DAY,
            Palette.Theme.MADOROMI_FUYU_NIGHT ->
                ThemeScore(
                    chords =
                        arrayOf(
                            intArrayOf(49, 56, 60, 63), // Dbmaj9
                            intArrayOf(46, 53, 56, 60), // Bbm9
                            intArrayOf(42, 49, 53, 56), // Gbmaj9
                            intArrayOf(44, 51, 56, 58), // Abadd9
                        ),
                    notes =
                        arrayOf(
                            BellNote(0.45, 75, 0.066f, -0.24f),
                            BellNote(1.80, 80, 0.058f, 0.26f),
                            BellNote(4.55, 77, 0.064f, -0.18f),
                            BellNote(6.20, 73, 0.054f, 0.20f),
                            BellNote(8.50, 75, 0.064f, -0.22f),
                            BellNote(10.10, 72, 0.056f, 0.24f),
                            BellNote(12.50, 77, 0.064f, -0.16f),
                            BellNote(14.15, 75, 0.054f, 0.20f),
                        ),
                )
        }

    private fun midiToHz(midi: Int): Double =
        440.0 * Math.pow(2.0, (midi - 69) / 12.0)

    private fun addGlide(
        out: FloatArray,
        startSec: Double,
        durationSec: Double,
        freqStart: Double,
        freqEnd: Double,
        attackSec: Double,
        tauSec: Double,
        amp: Float,
    ) {
        val start = (startSec * SFX_SAMPLE_RATE).toInt().coerceAtLeast(0)
        val count = (durationSec * SFX_SAMPLE_RATE).toInt()
        val end = minOf(out.size, start + count)
        if (end <= start) return
        val total = (end - start).toDouble()
        val attackSamples = maxOf(1.0, attackSec * SFX_SAMPLE_RATE)
        val tailSamples = minOf(total * 0.25, 0.004 * SFX_SAMPLE_RATE).coerceAtLeast(1.0)
        var phase = 0.0
        for (i in start until end) {
            val k = (i - start).toDouble()
            val u = k / total
            val freq = freqStart + (freqEnd - freqStart) * u
            phase += TWO_PI * freq / SFX_SAMPLE_RATE
            val tSec = k / SFX_SAMPLE_RATE
            val attack =
                if (k < attackSamples) 0.5 * (1.0 - cos(PI * k / attackSamples)) else 1.0
            val remain = (end - 1 - i).toDouble()
            val release =
                if (remain < tailSamples) 0.5 * (1.0 - cos(PI * remain / tailSamples)) else 1.0
            val env = attack * exp(-tSec / tauSec) * release
            out[i] += (sin(phase) * env * amp).toFloat()
        }
    }

    private fun addSwellGlide(
        out: FloatArray,
        startSec: Double,
        durationSec: Double,
        freqStart: Double,
        freqEnd: Double,
        amp: Float,
    ) {
        val start = (startSec * SFX_SAMPLE_RATE).toInt().coerceAtLeast(0)
        val count = (durationSec * SFX_SAMPLE_RATE).toInt()
        val end = minOf(out.size, start + count)
        if (end <= start) return
        val total = (end - start).toDouble()
        var phase = 0.0
        for (i in start until end) {
            val u = (i - start).toDouble() / total
            val freq = freqStart + (freqEnd - freqStart) * u
            phase += TWO_PI * freq / SFX_SAMPLE_RATE
            val bell = sin(PI * u)
            out[i] += (sin(phase) * bell * bell * amp).toFloat()
        }
    }

    private fun addChimeNote(
        out: FloatArray,
        startSec: Double,
        durationSec: Double,
        freqHz: Double,
        attackSec: Double,
        tauSec: Double,
        amp: Float,
        harmonicAmp: Float,
    ) {
        val start = (startSec * SFX_SAMPLE_RATE).toInt().coerceAtLeast(0)
        val count = (durationSec * SFX_SAMPLE_RATE).toInt()
        val end = minOf(out.size, start + count)
        if (end <= start) return
        val attackSamples = maxOf(1.0, attackSec * SFX_SAMPLE_RATE)
        val tailSamples = minOf((end - start) * 0.25, 0.005 * SFX_SAMPLE_RATE).coerceAtLeast(1.0)
        val step1 = TWO_PI * freqHz / SFX_SAMPLE_RATE
        val step2 = step1 * 2.0
        var p1 = 0.0
        var p2 = 0.0
        for (i in start until end) {
            val k = (i - start).toDouble()
            val tSec = k / SFX_SAMPLE_RATE
            val attack =
                if (k < attackSamples) 0.5 * (1.0 - cos(PI * k / attackSamples)) else 1.0
            val remain = (end - 1 - i).toDouble()
            val release =
                if (remain < tailSamples) 0.5 * (1.0 - cos(PI * remain / tailSamples)) else 1.0
            val body = sin(p1) * exp(-tSec / tauSec) * amp
            val shimmer = sin(p2) * exp(-tSec / (tauSec * 0.48)) * harmonicAmp
            out[i] += ((body + shimmer) * attack * release).toFloat()
            p1 += step1
            p2 += step2
        }
    }

    private fun addCyclicPadVoice(
        left: FloatArray,
        right: FloatArray,
        startSec: Double,
        durationSec: Double,
        freqHz: Double,
        amp: Float,
        overtoneMix: Float,
        pan: Float,
    ) {
        val loopFrames = left.size
        val startFrame = (startSec * BGM_SAMPLE_RATE).toInt()
        val grainFrames = (durationSec * BGM_SAMPLE_RATE).toInt().coerceAtLeast(1)
        val attackFrames = (1.65 * BGM_SAMPLE_RATE).toInt().coerceAtLeast(1)
        val releaseStart = (grainFrames - (2.15 * BGM_SAMPLE_RATE).toInt()).coerceAtLeast(attackFrames)
        val releaseSpan = (grainFrames - releaseStart).coerceAtLeast(1).toDouble()
        val gainL = amp * (0.5f * (1f - pan)).coerceIn(0.1f, 0.9f)
        val gainR = amp * (0.5f * (1f + pan)).coerceIn(0.1f, 0.9f)
        val stepL = TWO_PI * (freqHz - 0.18) / BGM_SAMPLE_RATE
        val stepR = TWO_PI * (freqHz + 0.18) / BGM_SAMPLE_RATE
        val step2 = TWO_PI * (freqHz * 2.0) / BGM_SAMPLE_RATE
        val csL = cos(stepL)
        val snL = sin(stepL)
        val csR = cos(stepR)
        val snR = sin(stepR)
        val cs2 = cos(step2)
        val sn2 = sin(step2)
        var sL = 0.0
        var cL = 1.0
        var sR = 0.0
        var cR = 1.0
        var s2 = 0.0
        var c2 = 1.0

        val attStep = PI / attackFrames
        val csAtt = cos(attStep)
        val snAtt = sin(attStep)
        var cAtt = 1.0
        var sAtt = 0.0

        val relStep = PI / releaseSpan
        val csRel = cos(relStep)
        val snRel = sin(relStep)
        var cRel = 1.0
        var sRel = 0.0

        var idx = Math.floorMod(startFrame, loopFrames)
        for (k in 0 until grainFrames) {
            if ((k and 4095) == 0 && k > 0) {
                val pL = stepL * k
                sL = sin(pL)
                cL = cos(pL)
                val pR = stepR * k
                sR = sin(pR)
                cR = cos(pR)
                val p2 = step2 * k
                s2 = sin(p2)
                c2 = cos(p2)
            }
            val env =
                when {
                    k < attackFrames -> {
                        val value = (0.5 * (1.0 - cAtt)).toFloat()
                        val nextC = cAtt * csAtt - sAtt * snAtt
                        val nextS = sAtt * csAtt + cAtt * snAtt
                        cAtt = nextC
                        sAtt = nextS
                        value
                    }
                    k >= releaseStart -> {
                        val value = (0.5 * (1.0 + cRel)).toFloat()
                        val nextC = cRel * csRel - sRel * snRel
                        val nextS = sRel * csRel + cRel * snRel
                        cRel = nextC
                        sRel = nextS
                        value
                    }
                    else -> 1.0f
                }
            val over = (s2 * overtoneMix).toFloat()
            left[idx] += ((sL.toFloat() + over) * env * gainL)
            right[idx] += ((sR.toFloat() + over) * env * gainR)

            val nextSL = sL * csL + cL * snL
            cL = cL * csL - sL * snL
            sL = nextSL
            val nextSR = sR * csR + cR * snR
            cR = cR * csR - sR * snR
            sR = nextSR
            val nextS2 = s2 * cs2 + c2 * sn2
            c2 = c2 * cs2 - s2 * sn2
            s2 = nextS2
            idx++
            if (idx == loopFrames) idx = 0
        }
    }

    private fun addCyclicBellNote(
        left: FloatArray,
        right: FloatArray,
        startSec: Double,
        durationSec: Double,
        freqHz: Double,
        amp: Float,
        overtoneMix: Float,
        pan: Float,
    ) {
        val loopFrames = left.size
        val startFrame = (startSec * BGM_SAMPLE_RATE).toInt()
        val grainFrames = (durationSec * BGM_SAMPLE_RATE).toInt().coerceAtLeast(1)
        val attackFrames = (0.014 * BGM_SAMPLE_RATE).toInt().coerceAtLeast(1)
        val tailFrames = (0.18 * BGM_SAMPLE_RATE).toInt().coerceAtLeast(1)
        val gainL = amp * (0.5f * (1f - pan)).coerceIn(0.12f, 0.88f)
        val gainR = amp * (0.5f * (1f + pan)).coerceIn(0.12f, 0.88f)
        val step1 = TWO_PI * freqHz / BGM_SAMPLE_RATE
        val cs1 = cos(step1)
        val sn1 = sin(step1)
        var s1 = 0.0
        var c1 = 1.0

        val decay1 = exp(-1.0 / (BGM_SAMPLE_RATE * 0.82))
        val decay2 = exp(-1.0 / (BGM_SAMPLE_RATE * 0.32))
        val decay3 = exp(-1.0 / (BGM_SAMPLE_RATE * 0.14))
        var env1 = 1.0
        var env2 = overtoneMix.toDouble()
        var env3 = (overtoneMix * 0.35f).toDouble()

        val attStep = PI / attackFrames
        val csAtt = cos(attStep)
        val snAtt = sin(attStep)
        var cAtt = 1.0
        var sAtt = 0.0

        val tailStart = (grainFrames - tailFrames).coerceAtLeast(0)
        val tailStep = PI / tailFrames
        val csTail = cos(tailStep)
        val snTail = sin(tailStep)
        val initialTailAngle = PI * (grainFrames - 1 - tailStart).toDouble() / tailFrames
        var cTail = cos(initialTailAngle)
        var sTail = sin(initialTailAngle)

        var idx = Math.floorMod(startFrame, loopFrames)
        for (k in 0 until grainFrames) {
            if ((k and 4095) == 0 && k > 0) {
                val p1 = step1 * k
                s1 = sin(p1)
                c1 = cos(p1)
            }
            val attack =
                if (k < attackFrames) {
                    val value = 0.5 * (1.0 - cAtt)
                    val nextC = cAtt * csAtt - sAtt * snAtt
                    val nextS = sAtt * csAtt + cAtt * snAtt
                    cAtt = nextC
                    sAtt = nextS
                    value
                } else 1.0
            val release =
                if (k >= tailStart) {
                    val value = 0.5 * (1.0 - cTail)
                    val nextC = cTail * csTail + sTail * snTail
                    val nextS = sTail * csTail - cTail * snTail
                    cTail = nextC
                    sTail = nextS
                    value
                } else 1.0
            val s2 = 2.0 * s1 * c1
            val s3 = s1 * (3.0 - 4.0 * s1 * s1)
            val sample = ((s1 * env1 + s2 * env2 + s3 * env3) * attack * release).toFloat()
            left[idx] += sample * gainL
            right[idx] += sample * gainR

            val nextS1 = s1 * cs1 + c1 * sn1
            c1 = c1 * cs1 - s1 * sn1
            s1 = nextS1
            env1 *= decay1
            env2 *= decay2
            env3 *= decay3
            idx++
            if (idx == loopFrames) idx = 0
        }
    }

    private fun applyBoundaryTaper(samples: FloatArray, taperFrames: Int) {
        val n = minOf(taperFrames, samples.size / 2)
        if (n <= 0) return
        for (i in 0 until n) {
            val w = (0.5 * (1.0 - cos(PI * i.toDouble() / n))).toFloat()
            samples[i] *= w
            samples[samples.lastIndex - i] *= w
        }
        samples[0] = 0f
        samples[samples.lastIndex] = 0f
    }

    private fun clampPeak(samples: FloatArray, maxPeak: Float) {
        var peak = 0f
        for (i in samples.indices) {
            val v = samples[i]
            if (!v.isFinite()) {
                samples[i] = 0f
            } else {
                val a = abs(v)
                if (a > peak) peak = a
            }
        }
        if (peak > maxPeak && peak > 0f) {
            val scale = maxPeak / peak
            for (i in samples.indices) {
                samples[i] *= scale
            }
        }
    }

    private fun normalizeStereo(left: FloatArray, right: FloatArray, ceiling: Float) {
        var peak = 0f
        for (i in left.indices) {
            val l = if (left[i].isFinite()) left[i] else 0f.also { left[i] = 0f }
            val r = if (right[i].isFinite()) right[i] else 0f.also { right[i] = 0f }
            val m = maxOf(abs(l), abs(r))
            if (m > peak) peak = m
        }
        if (peak > 0f) {
            val scale = ceiling / peak
            for (i in left.indices) {
                left[i] *= scale
                right[i] *= scale
            }
        }
    }

    internal fun encodeMonoWav(samples: FloatArray, sampleRate: Int): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteArray(WAV_HEADER_BYTES + dataBytes)
        writeWavHeader(out, channels = 1, sampleRate = sampleRate, dataBytes = dataBytes)
        var offset = WAV_HEADER_BYTES
        for (sample in samples) {
            val pcm = (sample.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32767, 32767)
            out[offset++] = (pcm and 0xff).toByte()
            out[offset++] = ((pcm shr 8) and 0xff).toByte()
        }
        return out
    }

    internal fun writeStereoWav(
        left: FloatArray,
        right: FloatArray,
        sampleRate: Int,
        out: OutputStream,
    ) {
        require(left.size == right.size) { "Stereo channels must have equal frame counts" }
        val dataBytes = left.size * 4
        val header = ByteArray(WAV_HEADER_BYTES)
        writeWavHeader(header, channels = 2, sampleRate = sampleRate, dataBytes = dataBytes)
        out.write(header)
        val chunk = ByteArray(8192)
        var offset = 0
        for (i in left.indices) {
            val l = (left[i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32767, 32767)
            val r = (right[i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32767, 32767)
            chunk[offset++] = (l and 0xff).toByte()
            chunk[offset++] = ((l shr 8) and 0xff).toByte()
            chunk[offset++] = (r and 0xff).toByte()
            chunk[offset++] = ((r shr 8) and 0xff).toByte()
            if (offset == chunk.size) {
                out.write(chunk, 0, offset)
                offset = 0
            }
        }
        if (offset > 0) out.write(chunk, 0, offset)
    }

    internal fun encodeStereoWav(left: FloatArray, right: FloatArray, sampleRate: Int): ByteArray {
        val out = ByteArrayOutputStream(WAV_HEADER_BYTES + left.size * 4)
        writeStereoWav(left, right, sampleRate, out)
        return out.toByteArray()
    }

    private fun writeWavHeader(out: ByteArray, channels: Int, sampleRate: Int, dataBytes: Int) {
        writeAscii(out, 0, "RIFF")
        writeInt32LE(out, 4, 36 + dataBytes)
        writeAscii(out, 8, "WAVE")
        writeAscii(out, 12, "fmt ")
        writeInt32LE(out, 16, 16)
        writeInt16LE(out, 20, 1) // PCM
        writeInt16LE(out, 22, channels)
        writeInt32LE(out, 24, sampleRate)
        writeInt32LE(out, 28, sampleRate * channels * 2)
        writeInt16LE(out, 32, channels * 2)
        writeInt16LE(out, 34, 16)
        writeAscii(out, 36, "data")
        writeInt32LE(out, 40, dataBytes)
    }

    private fun writeAscii(out: ByteArray, offset: Int, tag: String) {
        for (i in 0 until 4) {
            out[offset + i] = tag[i].code.toByte()
        }
    }

    private fun writeInt16LE(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xff).toByte()
        out[offset + 1] = ((value shr 8) and 0xff).toByte()
    }

    private fun writeInt32LE(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xff).toByte()
        out[offset + 1] = ((value shr 8) and 0xff).toByte()
        out[offset + 2] = ((value shr 16) and 0xff).toByte()
        out[offset + 3] = ((value shr 24) and 0xff).toByte()
    }
}
