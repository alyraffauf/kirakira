package town.aly.kirakira

import android.content.res.Configuration

/** Home shares a theme palette across displays. The in-game companion always uses a dark theme. */
class Palette(val theme: Theme) {
    constructor(dark: Boolean) : this(if (dark) Theme.KIRAKIRA_DARK else Theme.KIRAKIRA_LIGHT)

    enum class Mode {
        SYSTEM,
        LIGHT,
        DARK;

        fun night(uiMode: Int): Boolean =
            this == DARK ||
                this == SYSTEM &&
                    (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    enum class Theme(val label: String, val dark: Boolean, val swatch: Int) {
        KIRAKIRA_LIGHT("KiraKira Light", false, 0xffe44a82.toInt()),
        MADOROMI_HARU_DAY("Madoromi Haru (Day)", false, 0xffd64891.toInt()),
        MADOROMI_NATSU_DAY("Madoromi Natsu (Day)", false, 0xff008bae.toInt()),
        MADOROMI_AKI_DAY("Madoromi Aki (Day)", false, 0xffd84a32.toInt()),
        MADOROMI_FUYU_DAY("Madoromi Fuyu (Day)", false, 0xff4a63c3.toInt()),
        KIRAKIRA_DARK("KiraKira Dark", true, 0xffff78aa.toInt()),
        MADOROMI_HARU_NIGHT("Madoromi Haru (Night)", true, 0xffffadda.toInt()),
        MADOROMI_NATSU_NIGHT("Madoromi Natsu (Night)", true, 0xff5cd7f5.toInt()),
        MADOROMI_AKI_NIGHT("Madoromi Aki (Night)", true, 0xffffae1e.toInt()),
        MADOROMI_FUYU_NIGHT("Madoromi Fuyu (Night)", true, 0xffbbb8ff.toInt());

        companion object {
            fun byName(name: String?, fallback: Theme): Theme =
                entries.firstOrNull { it.name == name && it.dark == fallback.dark } ?: fallback

            fun lightThemes(): List<Theme> = entries.filter { !it.dark }

            fun darkThemes(): List<Theme> = entries.filter { it.dark }
        }
    }

    val dark: Boolean = theme.dark

    val ink: Int
    val muted: Int
    val canvas: Int
    val tile: Int
    val panel: Int
    val hairline: Int
    val selection: Int
    val blue: Int

    val accent: Int
    val accentGlow: Int
    val accentSoft: Int
    val starGold: Int
    val accentInk: Int

    val backdropRamp: IntArray
    val backdropWashes: IntArray // 4 washes (0 = skip)
    val tileRamp: IntArray
    val litRamp: IntArray
    val litBounce: Int
    val haloOuter: Int
    val haloOuterShadow: Int
    val haloCore: Int
    val haloCoreShadow: Int
    val hingeRamp: IntArray
    val trayRamp: IntArray
    val statusPillBg: Int
    val statusPillRim: Int
    val buttonPrimary: Int
    val buttonSecondary: Int
    val buttonFocus: Int
    val buttonPress: Int
    val topStars: IntArray
    val bottomStars: IntArray
    val toolbar: IntArray

    init {
        when {
            theme == Theme.KIRAKIRA_LIGHT -> {
                ink = 0xff283241.toInt()
                muted = 0xff52647b.toInt()
                canvas = 0xffe5e9f0.toInt()
                tile = 0xfff7fcff.toInt()
                panel = 0xfaf8fafd.toInt()
                hairline = 0x30465c79
                selection = 0xffffd6e7.toInt()
                blue = 0xff118ee5.toInt()
                accent = 0xffe44a82.toInt()
                accentGlow = 0x2ce44a82
                accentSoft = 0xff4eb2ff.toInt()
                starGold = 0xffeeb422.toInt()
                accentInk = 0xffc8386d.toInt()
                backdropRamp =
                    intArrayOf(
                        0xfffdfdff.toInt(),
                        0xffeaeef7.toInt(),
                        0xffe2e7f2.toInt(),
                        0xfff4f7fd.toInt(),
                    )
                backdropWashes = intArrayOf(0x56a4e4ff, 0x4cd0beff, 0x4effc6e2, 0x46ffd6e8)
                tileRamp =
                    intArrayOf(
                        0xffffffff.toInt(),
                        0xd6ffffff.toInt(),
                        0x68f6f8ff,
                        0xe8ffffff.toInt(),
                    )
                litRamp =
                    intArrayOf(
                        0xfffffbfd.toInt(),
                        0xffffebf3.toInt(),
                        0xffffc8df.toInt(),
                        0xffffd8e8.toInt(),
                    )
                litBounce = 0x52ff5a96
                haloOuter = 0x58ff629a
                haloOuterShadow = 0x8ee6427d.toInt()
                haloCore = 0xffff72a8.toInt()
                haloCoreShadow = 0xacff5692.toInt()
                hingeRamp = intArrayOf(0xb8ffffff.toInt(), 0x9ef7faff.toInt(), 0x8aeef4fc.toInt())
                trayRamp = intArrayOf(0xf2ffffff.toInt(), 0xa4f8fbff.toInt(), 0xd4ebf2fa.toInt())
                statusPillBg = 0xe8fff5f9.toInt()
                statusPillRim = 0x48e44a82
                buttonPrimary = 0xffd8e7f8.toInt()
                buttonSecondary = 0xffe7ecf3.toInt()
                buttonFocus = 0xffffadc9.toInt()
                buttonPress = 0xffffbfd8.toInt()
                topStars = intArrayOf(0x88ffffff.toInt(), 0x5eff92be, 0x58ffd268, 0x5872c8ff)
                bottomStars = intArrayOf(0x90ffffff.toInt(), 0x54ff92be, 0x50ffd268, 0x4c72c8ff)
                toolbar =
                    intArrayOf(
                        0xff6885a1.toInt(),
                        0xffff4164.toInt(),
                        0xfff49a0d.toInt(),
                        0xff14ba86.toInt(),
                        0xff1497f6.toInt(),
                        0xff9964f5.toInt(),
                        0xff6885a1.toInt(),
                    )
            }
            theme == Theme.KIRAKIRA_DARK -> {
                ink = 0xfff5f6f8.toInt()
                muted = 0xffa6acb8.toInt()
                canvas = 0xff08090c.toInt()
                tile = 0xff1c1e24.toInt()
                panel = 0xfc15171c.toInt()
                hairline = 0x2ce4e8f0
                selection = 0xff4c1e34.toInt()
                blue = 0xff65c5ff.toInt()
                accent = 0xffff7eb0.toInt()
                accentGlow = 0x42ff7eb0
                accentSoft = 0xff9ed8ff.toInt()
                starGold = 0xffffe580.toInt()
                accentInk = 0xffff92bc.toInt()
                backdropRamp =
                    intArrayOf(
                        0xff0b0c10.toInt(),
                        0xff101217.toInt(),
                        0xff090a0d.toInt(),
                        0xff050608.toInt(),
                    )
                backdropWashes = intArrayOf(0x16ffffff, 0x0ed4d8e2, 0, 0)
                tileRamp =
                    intArrayOf(
                        0xff2e3139.toInt(),
                        0xfc1f2128.toInt(),
                        0xfa15171c.toInt(),
                        0xf91b1d23.toInt(),
                    )
                litRamp =
                    intArrayOf(
                        0xff3a2430.toInt(),
                        0xff281821.toInt(),
                        0xff3d1a2e.toInt(),
                        0xff6e2a4d.toInt(),
                    )
                litBounce = 0x62ff66a2
                haloOuter = 0x74ff5492
                haloOuterShadow = 0xbeff4c8e.toInt()
                haloCore = 0xffff6aa2.toInt()
                haloCoreShadow = 0xd8ff66a0.toInt()
                hingeRamp = intArrayOf(0xd60e1014.toInt(), 0xc20a0b0e.toInt(), 0xb0060709.toInt())
                trayRamp = intArrayOf(0xe22a2c34.toInt(), 0xee16181e.toInt(), 0xf41c1e24.toInt())
                statusPillBg = 0xc8221d23.toInt()
                statusPillRim = 0x4aff8ab8
                buttonPrimary = 0xff2b2e36.toInt()
                buttonSecondary = 0xff22242b.toInt()
                buttonFocus = 0xff7a2d51.toInt()
                buttonPress = 0xff642442.toInt()
                topStars = intArrayOf(0x3affffff, 0x30ffe8a8, 0x32ffb4d2, 0x28c8dcff)
                bottomStars = intArrayOf(0x34ffffff, 0x2affe8a8, 0x2cffb4d2, 0x24c8dcff)
                toolbar =
                    intArrayOf(
                        0xff9ab6d7.toInt(),
                        0xffff617d.toInt(),
                        0xffffb136.toInt(),
                        0xff49e7ab.toInt(),
                        0xff62c2ff.toInt(),
                        0xffb28cff.toInt(),
                        0xff9ab6d7.toInt(),
                    )
            }
            // Madoromi (微睡) seasonal fountain-pen ink palettes from madoromi.moonwit.ch
            !dark -> {
                accent = theme.swatch
                val tileTop: Int
                val hingeTop: Int
                val litTop: Int
                val litStrength: Float
                val litEdge: Int
                when (theme) {
                    Theme.MADOROMI_HARU_DAY -> {
                        ink = 0xff584a5c.toInt()
                        muted = 0xff77697c.toInt()
                        canvas = 0xffece5ef.toInt()
                        tile = 0xfff6eff8.toInt()
                        buttonPrimary = 0xffd9ccdd.toInt()
                        buttonSecondary = 0xffe2dbe5.toInt()
                        blue = 0xff1955bf.toInt()
                        accentSoft = 0xff6928bd.toInt()
                        starGold = 0xffbda343.toInt()
                        accentInk = 0xffa82c6d.toInt()
                        tileTop = 0xfffdfaff.toInt()
                        hingeTop = 0xfffcf8fd.toInt()
                        litTop = 0xfffffafd.toInt()
                        litStrength = .34f
                        val sakura = 0xffaa6e89.toInt()
                        litEdge = blend(tile, sakura, .28f)
                        backdropRamp = intArrayOf(0xfffbf7fc.toInt(), tile, buttonSecondary, canvas)
                        backdropWashes =
                            intArrayOf(
                                withAlpha(accent, 0x28),
                                withAlpha(accentSoft, 0x1e),
                                withAlpha(starGold, 0x24),
                                withAlpha(sakura, 0x2a),
                            )
                        topStars =
                            intArrayOf(
                                0x8cffffff.toInt(),
                                withAlpha(accent, 0x5c),
                                withAlpha(starGold, 0x58),
                                withAlpha(accentSoft, 0x44),
                            )
                        bottomStars =
                            intArrayOf(
                                0x90ffffff.toInt(),
                                withAlpha(accent, 0x52),
                                withAlpha(starGold, 0x4e),
                                withAlpha(accentSoft, 0x3e),
                            )
                        toolbar =
                            intArrayOf(
                                muted,
                                0xffee3244.toInt(),
                                starGold,
                                0xff009162.toInt(),
                                0xff008bae.toInt(),
                                accentSoft,
                                muted,
                            )
                    }
                    Theme.MADOROMI_NATSU_DAY -> {
                        ink = 0xff3b545e.toInt()
                        muted = 0xff57717a.toInt()
                        canvas = 0xffddeaf0.toInt()
                        tile = 0xffe9f4f8.toInt()
                        buttonPrimary = 0xffbed6df.toInt()
                        buttonSecondary = 0xffd3e1e6.toInt()
                        blue = 0xff2e79b6.toInt()
                        accentSoft = 0xffce37a6.toInt()
                        starGold = 0xffe3940b.toInt()
                        accentInk = 0xff006b88.toInt()
                        tileTop = 0xfff7fcfe.toInt()
                        hingeTop = 0xfff6fbfd.toInt()
                        litTop = 0xfff5fcff.toInt()
                        litStrength = .32f
                        litEdge = blend(tile, blue, .26f)
                        val tokiwa = 0xff028e7f.toInt()
                        backdropRamp = intArrayOf(0xfff4fafc.toInt(), tile, buttonSecondary, canvas)
                        backdropWashes =
                            intArrayOf(
                                withAlpha(accent, 0x2a),
                                withAlpha(blue, 0x22),
                                withAlpha(starGold, 0x20),
                                withAlpha(tokiwa, 0x24),
                            )
                        topStars =
                            intArrayOf(
                                0x8cffffff.toInt(),
                                withAlpha(accent, 0x5c),
                                withAlpha(starGold, 0x56),
                                withAlpha(accentSoft, 0x48),
                            )
                        bottomStars =
                            intArrayOf(
                                0x90ffffff.toInt(),
                                withAlpha(accent, 0x52),
                                withAlpha(starGold, 0x4c),
                                withAlpha(accentSoft, 0x40),
                            )
                        toolbar =
                            intArrayOf(muted, 0xffd64891.toInt(), starGold, tokiwa, blue, 0xff6526b9.toInt(), muted)
                    }
                    Theme.MADOROMI_AKI_DAY -> {
                        ink = 0xff5d4c3c.toInt()
                        muted = 0xff7d6b5a.toInt()
                        canvas = 0xfff0e6dd.toInt()
                        tile = 0xfff8f0e9.toInt()
                        buttonPrimary = 0xffdfcebf.toInt()
                        buttonSecondary = 0xffe6dcd3.toInt()
                        blue = 0xff2973b0.toInt()
                        accentSoft = 0xffc63368.toInt()
                        starGold = 0xffe3940b.toInt()
                        accentInk = 0xffa83220.toInt()
                        tileTop = 0xfffffbf7.toInt()
                        hingeTop = 0xfffdf9f4.toInt()
                        litTop = 0xfffffaf6.toInt()
                        litStrength = .30f
                        litEdge = blend(tile, starGold, .28f)
                        backdropRamp = intArrayOf(0xfffdf8f3.toInt(), tile, buttonSecondary, canvas)
                        backdropWashes =
                            intArrayOf(
                                withAlpha(starGold, 0x2a),
                                withAlpha(accent, 0x22),
                                withAlpha(accentSoft, 0x20),
                                withAlpha(0xffd9a46c.toInt(), 0x28),
                            )
                        topStars =
                            intArrayOf(
                                0x8cffffff.toInt(),
                                withAlpha(accent, 0x58),
                                withAlpha(starGold, 0x60),
                                withAlpha(accentSoft, 0x48),
                            )
                        bottomStars =
                            intArrayOf(
                                0x90ffffff.toInt(),
                                withAlpha(accent, 0x50),
                                withAlpha(starGold, 0x56),
                                withAlpha(accentSoft, 0x40),
                            )
                        toolbar =
                            intArrayOf(
                                muted,
                                0xffd80638.toInt(),
                                starGold,
                                0xff008b57.toInt(),
                                blue,
                                0xff581ca7.toInt(),
                                muted,
                            )
                    }
                    Theme.MADOROMI_FUYU_DAY -> {
                        ink = 0xff4a4e63.toInt()
                        muted = 0xff696d83.toInt()
                        canvas = 0xffe5e7f3.toInt()
                        tile = 0xfff0f1f8.toInt()
                        buttonPrimary = 0xffccd0e4.toInt()
                        buttonSecondary = 0xffdbdde9.toInt()
                        blue = 0xff2678af.toInt()
                        accentSoft = 0xffe1376f.toInt()
                        starGold = 0xffe3940b.toInt()
                        accentInk = 0xff344aa0.toInt()
                        tileTop = 0xfffafbff.toInt()
                        hingeTop = 0xfff8f9fd.toInt()
                        litTop = 0xfff8f9ff.toInt()
                        litStrength = .30f
                        val fuji = 0xff5e21b0.toInt()
                        litEdge = blend(tile, fuji, .22f)
                        backdropRamp = intArrayOf(0xfff7f8fc.toInt(), tile, buttonSecondary, canvas)
                        backdropWashes =
                            intArrayOf(
                                withAlpha(accent, 0x24),
                                withAlpha(fuji, 0x1c),
                                withAlpha(blue, 0x24),
                                withAlpha(accentSoft, 0x1c),
                            )
                        topStars =
                            intArrayOf(
                                0x8cffffff.toInt(),
                                withAlpha(accent, 0x56),
                                withAlpha(accentSoft, 0x4c),
                                withAlpha(blue, 0x52),
                            )
                        bottomStars =
                            intArrayOf(
                                0x90ffffff.toInt(),
                                withAlpha(accent, 0x4e),
                                withAlpha(accentSoft, 0x44),
                                withAlpha(blue, 0x48),
                            )
                        toolbar =
                            intArrayOf(muted, accentSoft, starGold, 0xff028e7f.toInt(), blue, fuji, muted)
                    }
                    else -> error("Expected a Madoromi day theme")
                }
                val autumn = theme == Theme.MADOROMI_AKI_DAY
                val cool = theme == Theme.MADOROMI_NATSU_DAY || theme == Theme.MADOROMI_FUYU_DAY
                val white = 0xffffffff.toInt()
                panel = withAlpha(tile, 0xfb)
                hairline = withAlpha(ink, 0x2c)
                selection = blend(tile, accent, .22f)
                accentGlow = withAlpha(accent, 0x2c)
                tileRamp =
                    intArrayOf(
                        tileTop,
                        withAlpha(tile, 0xdc),
                        withAlpha(canvas, 0x76),
                        withAlpha(white, 0xe8),
                    )
                litRamp =
                    intArrayOf(
                        litTop,
                        blend(tile, accent, .14f),
                        blend(tile, accent, litStrength),
                        litEdge,
                    )
                litBounce = withAlpha(accent, if (theme == Theme.MADOROMI_FUYU_DAY) 0x46 else 0x48)
                haloOuter = withAlpha(accent, 0x52)
                haloOuterShadow = withAlpha(accent, 0x86)
                haloCore = blend(accent, white, if (cool) .22f else .18f)
                haloCoreShadow = withAlpha(accent, 0xa4)
                hingeRamp =
                    intArrayOf(
                        withAlpha(hingeTop, 0xc4),
                        withAlpha(tile, 0xa8),
                        withAlpha(canvas, 0x94),
                    )
                trayRamp =
                    intArrayOf(
                        withAlpha(tileTop, 0xf2),
                        withAlpha(tile, 0xac),
                        withAlpha(buttonSecondary, 0xd8),
                    )
                statusPillBg = withAlpha(blend(white, accent, if (autumn) .09f else .10f), 0xe6)
                statusPillRim = withAlpha(accent, 0x48)
                buttonFocus = blend(tile, accent, if (autumn) .34f else .36f)
                buttonPress = blend(tile, accent, if (autumn) .26f else .28f)
            }
            else -> {
                accent = theme.swatch
                val cover: Int
                val tint: Int
                when (theme) {
                    Theme.MADOROMI_HARU_NIGHT -> {
                        ink = 0xffe1d1e7.toInt()
                        muted = 0xffb7a8bd.toInt()
                        canvas = 0xff160f18.toInt()
                        tile = 0xff241c26.toInt()
                        buttonPrimary = 0xff4e4352.toInt()
                        buttonSecondary = 0xff392e3c.toInt()
                        blue = 0xff88d9eb.toInt()
                        accentSoft = 0xffddb3ff.toInt()
                        starGold = 0xffffc849.toInt()
                        cover = 0xff1c151f.toInt()
                        tint = 0xfffe8dc0.toInt()
                        backdropRamp = intArrayOf(cover, tile, canvas, 0xff100b12.toInt())
                        backdropWashes =
                            intArrayOf(
                                withAlpha(accentSoft, 0x16),
                                withAlpha(tint, 0x14),
                                0,
                                0,
                            )
                        topStars =
                            intArrayOf(
                                withAlpha(ink, 0x3c),
                                withAlpha(starGold, 0x32),
                                withAlpha(accent, 0x36),
                                withAlpha(accentSoft, 0x30),
                            )
                        bottomStars =
                            intArrayOf(
                                withAlpha(ink, 0x34),
                                withAlpha(starGold, 0x2c),
                                withAlpha(accent, 0x30),
                                withAlpha(accentSoft, 0x28),
                            )
                        toolbar =
                            intArrayOf(
                                muted,
                                0xffffa2b5.toInt(),
                                starGold,
                                0xff7bd6b6.toInt(),
                                blue,
                                accentSoft,
                                muted,
                            )
                    }
                    Theme.MADOROMI_NATSU_NIGHT -> {
                        ink = 0xffc0dde8.toInt()
                        muted = 0xff97b3be.toInt()
                        canvas = 0xff091317.toInt()
                        tile = 0xff132227.toInt()
                        buttonPrimary = 0xff374b53.toInt()
                        buttonSecondary = 0xff23363d.toInt()
                        blue = accent
                        accentSoft = 0xffffbde2.toInt()
                        starGold = 0xffeec307.toInt()
                        cover = 0xff0e1a1f.toInt()
                        tint = 0xff3ec7e8.toInt()
                        val fuji = 0xffaea8ff.toInt()
                        backdropRamp = intArrayOf(cover, tile, canvas, 0xff060c0f.toInt())
                        backdropWashes =
                            intArrayOf(
                                withAlpha(accent, 0x16),
                                withAlpha(fuji, 0x12),
                                0,
                                0,
                            )
                        topStars =
                            intArrayOf(
                                withAlpha(ink, 0x3c),
                                withAlpha(starGold, 0x32),
                                withAlpha(accent, 0x36),
                                withAlpha(accentSoft, 0x30),
                            )
                        bottomStars =
                            intArrayOf(
                                withAlpha(ink, 0x34),
                                withAlpha(starGold, 0x2c),
                                withAlpha(accent, 0x30),
                                withAlpha(accentSoft, 0x28),
                            )
                        toolbar =
                            intArrayOf(muted, 0xfffaa7ca.toInt(), starGold, 0xff6cd2cc.toInt(), accent, fuji, muted)
                    }
                    Theme.MADOROMI_AKI_NIGHT -> {
                        ink = 0xffe8d3c1.toInt()
                        muted = 0xffbeaa98.toInt()
                        canvas = 0xff181008.toInt()
                        tile = 0xff271d14.toInt()
                        buttonPrimary = 0xff534538.toInt()
                        buttonSecondary = 0xff3d3024.toInt()
                        blue = 0xff5ac6f1.toInt()
                        accentSoft = 0xffff9b8f.toInt()
                        starGold = accent
                        cover = 0xff20160e.toInt()
                        tint = accent
                        val fuji = 0xffd3a1ff.toInt()
                        backdropRamp = intArrayOf(cover, tile, canvas, 0xff120b05.toInt())
                        backdropWashes =
                            intArrayOf(
                                withAlpha(accent, 0x16),
                                withAlpha(accentSoft, 0x14),
                                0,
                                0,
                            )
                        topStars =
                            intArrayOf(
                                withAlpha(ink, 0x3c),
                                withAlpha(accent, 0x38),
                                withAlpha(accentSoft, 0x32),
                                withAlpha(fuji, 0x2c),
                            )
                        bottomStars =
                            intArrayOf(
                                withAlpha(ink, 0x34),
                                withAlpha(accent, 0x32),
                                withAlpha(accentSoft, 0x2c),
                                withAlpha(fuji, 0x26),
                            )
                        toolbar =
                            intArrayOf(muted, 0xffff9cb5.toInt(), accent, 0xff58c59f.toInt(), blue, fuji, muted)
                    }
                    Theme.MADOROMI_FUYU_NIGHT -> {
                        ink = 0xffd2d6eb.toInt()
                        muted = 0xffa8adc4.toInt()
                        canvas = 0xff0f111b.toInt()
                        tile = 0xff1c1e2a.toInt()
                        buttonPrimary = 0xff434757.toInt()
                        buttonSecondary = 0xff2f3241.toInt()
                        blue = 0xff78d5fc.toInt()
                        accentSoft = 0xffffbee1.toInt()
                        starGold = 0xffecba09.toInt()
                        cover = 0xff151722.toInt()
                        tint = accent
                        val ruri = 0xff8ac3ff.toInt()
                        backdropRamp = intArrayOf(cover, tile, canvas, 0xff0a0c14.toInt())
                        backdropWashes =
                            intArrayOf(
                                withAlpha(accent, 0x18),
                                withAlpha(ruri, 0x14),
                                0,
                                0,
                            )
                        topStars =
                            intArrayOf(
                                withAlpha(ink, 0x3c),
                                withAlpha(accent, 0x36),
                                withAlpha(accentSoft, 0x30),
                                withAlpha(ruri, 0x32),
                            )
                        bottomStars =
                            intArrayOf(
                                withAlpha(ink, 0x34),
                                withAlpha(accent, 0x30),
                                withAlpha(accentSoft, 0x28),
                                withAlpha(ruri, 0x2c),
                            )
                        toolbar =
                            intArrayOf(muted, 0xffffa3d0.toInt(), starGold, 0xff5eccc5.toInt(), blue, accent, muted)
                    }
                    else -> error("Expected a Madoromi night theme")
                }
                val autumn = theme == Theme.MADOROMI_AKI_NIGHT
                val spring = theme == Theme.MADOROMI_HARU_NIGHT
                val glow = if (spring) tint else accent
                panel = withAlpha(cover, 0xfc)
                hairline = withAlpha(ink, 0x2c)
                selection = blend(tile, tint, if (autumn) .28f else .30f)
                accentGlow = withAlpha(glow, if (theme == Theme.MADOROMI_FUYU_NIGHT) 0x42 else 0x40)
                accentInk = accent
                tileRamp =
                    intArrayOf(
                        buttonPrimary,
                        withAlpha(buttonSecondary, 0xfc),
                        withAlpha(tile, 0xfa),
                        withAlpha(cover, 0xf9),
                    )
                litRamp =
                    intArrayOf(
                        blend(buttonPrimary, tint, if (autumn) .26f else .28f),
                        blend(tile, tint, if (autumn) .22f else .24f),
                        blend(tile, tint, if (autumn) .36f else .38f),
                        blend(tile, glow, if (spring) .56f else .52f),
                    )
                litBounce = withAlpha(glow, 0x5c)
                haloOuter = withAlpha(tint, if (autumn) 0x6c else 0x6e)
                haloOuterShadow = withAlpha(tint, if (autumn) 0xb4 else 0xb8)
                haloCore = accent
                haloCoreShadow = withAlpha(glow, if (autumn) 0xd0 else 0xd4)
                hingeRamp =
                    intArrayOf(
                        withAlpha(tile, 0xd8),
                        withAlpha(cover, 0xc4),
                        withAlpha(canvas, 0xb4),
                    )
                trayRamp =
                    intArrayOf(
                        withAlpha(buttonSecondary, 0xe4),
                        withAlpha(tile, 0xee),
                        withAlpha(cover, 0xf4),
                    )
                statusPillBg = withAlpha(blend(buttonSecondary, tint, .14f), 0xc8)
                statusPillRim = withAlpha(accent, 0x4c)
                buttonFocus = blend(tile, tint, if (autumn) .42f else .44f)
                buttonPress = blend(tile, tint, if (autumn) .32f else .34f)
            }
        }
    }

    fun color(light: Int, night: Int): Int = if (dark) night else light

    companion object {
        fun withAlpha(rgb: Int, alpha: Int): Int = ((alpha and 0xff) shl 24) or (rgb and 0x00ffffff)

        fun blend(a: Int, b: Int, t: Float): Int {
            val c = if (t.isNaN()) 0f else t.coerceIn(0f, 1f)
            val ar = (a ushr 16) and 0xff
            val ag = (a ushr 8) and 0xff
            val ab = a and 0xff
            val br = (b ushr 16) and 0xff
            val bg = (b ushr 8) and 0xff
            val bb = b and 0xff
            val r = (ar + (br - ar) * c).toInt().coerceIn(0, 255)
            val g = (ag + (bg - ag) * c).toInt().coerceIn(0, 255)
            val bl = (ab + (bb - ab) * c).toInt().coerceIn(0, 255)
            return 0xff000000.toInt() or (r shl 16) or (g shl 8) or bl
        }
    }
}
