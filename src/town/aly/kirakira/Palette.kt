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
        when (theme) {
            Theme.KIRAKIRA_LIGHT -> {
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
            Theme.KIRAKIRA_DARK -> {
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
            Theme.MADOROMI_HARU_DAY -> {
                val kami = 0xfff6eff8.toInt()
                val hyoshi = 0xffece5ef.toInt()
                val chitsu = 0xffe2dbe5.toInt()
                val nijimi = 0xffd9ccdd.toInt()
                val sumi = 0xff584a5c.toInt()
                val usuzumi = 0xff77697c.toInt()
                val nadeshiko = 0xffd64891.toInt()
                val sakura = 0xffaa6e89.toInt()
                val fuji = 0xff6928bd.toInt()
                val sora = 0xff008bae.toInt()
                val yamabuki = 0xffbda343.toInt()
                val tokiwa = 0xff009162.toInt()
                val ai = 0xff1955bf.toInt()
                val akane = 0xffee3244.toInt()
                ink = sumi
                muted = usuzumi
                canvas = hyoshi
                tile = kami
                panel = withAlpha(kami, 0xfb)
                hairline = withAlpha(sumi, 0x2c)
                selection = blend(kami, nadeshiko, .22f)
                blue = ai
                accent = nadeshiko
                accentGlow = withAlpha(nadeshiko, 0x2c)
                accentSoft = fuji
                starGold = yamabuki
                accentInk = 0xffa82c6d.toInt()
                backdropRamp = intArrayOf(0xfffbf7fc.toInt(), kami, chitsu, hyoshi)
                backdropWashes =
                    intArrayOf(
                        withAlpha(nadeshiko, 0x28),
                        withAlpha(fuji, 0x1e),
                        withAlpha(yamabuki, 0x24),
                        withAlpha(sakura, 0x2a),
                    )
                tileRamp =
                    intArrayOf(
                        0xfffdfaff.toInt(),
                        withAlpha(kami, 0xdc),
                        withAlpha(hyoshi, 0x76),
                        withAlpha(0xffffffff.toInt(), 0xe8),
                    )
                litRamp =
                    intArrayOf(
                        0xfffffafd.toInt(),
                        blend(kami, nadeshiko, .14f),
                        blend(kami, nadeshiko, .34f),
                        blend(kami, sakura, .28f),
                    )
                litBounce = withAlpha(nadeshiko, 0x48)
                haloOuter = withAlpha(nadeshiko, 0x52)
                haloOuterShadow = withAlpha(nadeshiko, 0x86)
                haloCore = blend(nadeshiko, 0xffffffff.toInt(), .18f)
                haloCoreShadow = withAlpha(nadeshiko, 0xa4)
                hingeRamp =
                    intArrayOf(
                        withAlpha(0xfffcf8fd.toInt(), 0xc4),
                        withAlpha(kami, 0xa8),
                        withAlpha(hyoshi, 0x94),
                    )
                trayRamp =
                    intArrayOf(
                        withAlpha(0xfffdfaff.toInt(), 0xf2),
                        withAlpha(kami, 0xac),
                        withAlpha(chitsu, 0xd8),
                    )
                statusPillBg = withAlpha(blend(0xffffffff.toInt(), nadeshiko, .10f), 0xe6)
                statusPillRim = withAlpha(nadeshiko, 0x48)
                buttonPrimary = nijimi
                buttonSecondary = chitsu
                buttonFocus = blend(kami, nadeshiko, .36f)
                buttonPress = blend(kami, nadeshiko, .28f)
                topStars =
                    intArrayOf(
                        0x8cffffff.toInt(),
                        withAlpha(nadeshiko, 0x5c),
                        withAlpha(yamabuki, 0x58),
                        withAlpha(fuji, 0x44),
                    )
                bottomStars =
                    intArrayOf(
                        0x90ffffff.toInt(),
                        withAlpha(nadeshiko, 0x52),
                        withAlpha(yamabuki, 0x4e),
                        withAlpha(fuji, 0x3e),
                    )
                toolbar = intArrayOf(usuzumi, akane, yamabuki, tokiwa, sora, fuji, usuzumi)
            }
            Theme.MADOROMI_NATSU_DAY -> {
                val kami = 0xffe9f4f8.toInt()
                val hyoshi = 0xffddeaf0.toInt()
                val chitsu = 0xffd3e1e6.toInt()
                val nijimi = 0xffbed6df.toInt()
                val sumi = 0xff3b545e.toInt()
                val usuzumi = 0xff57717a.toInt()
                val sora = 0xff008bae.toInt()
                val ruri = 0xff2e79b6.toInt()
                val fuji = 0xff6526b9.toInt()
                val nadeshiko = 0xffce37a6.toInt()
                val yamabuki = 0xffe3940b.toInt()
                val tokiwa = 0xff028e7f.toInt()
                val akane = 0xffd64891.toInt()
                ink = sumi
                muted = usuzumi
                canvas = hyoshi
                tile = kami
                panel = withAlpha(kami, 0xfb)
                hairline = withAlpha(sumi, 0x2c)
                selection = blend(kami, sora, .22f)
                blue = ruri
                accent = sora
                accentGlow = withAlpha(sora, 0x2c)
                accentSoft = nadeshiko
                starGold = yamabuki
                accentInk = 0xff006b88.toInt()
                backdropRamp = intArrayOf(0xfff4fafc.toInt(), kami, chitsu, hyoshi)
                backdropWashes =
                    intArrayOf(
                        withAlpha(sora, 0x2a),
                        withAlpha(ruri, 0x22),
                        withAlpha(yamabuki, 0x20),
                        withAlpha(tokiwa, 0x24),
                    )
                tileRamp =
                    intArrayOf(
                        0xfff7fcfe.toInt(),
                        withAlpha(kami, 0xdc),
                        withAlpha(hyoshi, 0x76),
                        withAlpha(0xffffffff.toInt(), 0xe8),
                    )
                litRamp =
                    intArrayOf(
                        0xfff5fcff.toInt(),
                        blend(kami, sora, .14f),
                        blend(kami, sora, .32f),
                        blend(kami, ruri, .26f),
                    )
                litBounce = withAlpha(sora, 0x48)
                haloOuter = withAlpha(sora, 0x52)
                haloOuterShadow = withAlpha(sora, 0x86)
                haloCore = blend(sora, 0xffffffff.toInt(), .22f)
                haloCoreShadow = withAlpha(sora, 0xa4)
                hingeRamp =
                    intArrayOf(
                        withAlpha(0xfff6fbfd.toInt(), 0xc4),
                        withAlpha(kami, 0xa8),
                        withAlpha(hyoshi, 0x94),
                    )
                trayRamp =
                    intArrayOf(
                        withAlpha(0xfff7fcfe.toInt(), 0xf2),
                        withAlpha(kami, 0xac),
                        withAlpha(chitsu, 0xd8),
                    )
                statusPillBg = withAlpha(blend(0xffffffff.toInt(), sora, .10f), 0xe6)
                statusPillRim = withAlpha(sora, 0x48)
                buttonPrimary = nijimi
                buttonSecondary = chitsu
                buttonFocus = blend(kami, sora, .36f)
                buttonPress = blend(kami, sora, .28f)
                topStars =
                    intArrayOf(
                        0x8cffffff.toInt(),
                        withAlpha(sora, 0x5c),
                        withAlpha(yamabuki, 0x56),
                        withAlpha(nadeshiko, 0x48),
                    )
                bottomStars =
                    intArrayOf(
                        0x90ffffff.toInt(),
                        withAlpha(sora, 0x52),
                        withAlpha(yamabuki, 0x4c),
                        withAlpha(nadeshiko, 0x40),
                    )
                toolbar = intArrayOf(usuzumi, akane, yamabuki, tokiwa, ruri, fuji, usuzumi)
            }
            Theme.MADOROMI_AKI_DAY -> {
                val kami = 0xfff8f0e9.toInt()
                val hyoshi = 0xfff0e6dd.toInt()
                val chitsu = 0xffe6dcd3.toInt()
                val nijimi = 0xffdfcebf.toInt()
                val sumi = 0xff5d4c3c.toInt()
                val usuzumi = 0xff7d6b5a.toInt()
                val kaki = 0xffd84a32.toInt()
                val nadeshiko = 0xffc63368.toInt()
                val yamabuki = 0xffe3940b.toInt()
                val fuji = 0xff581ca7.toInt()
                val ruri = 0xff2973b0.toInt()
                val tokiwa = 0xff008b57.toInt()
                val akane = 0xffd80638.toInt()
                ink = sumi
                muted = usuzumi
                canvas = hyoshi
                tile = kami
                panel = withAlpha(kami, 0xfb)
                hairline = withAlpha(sumi, 0x2c)
                selection = blend(kami, kaki, .22f)
                blue = ruri
                accent = kaki
                accentGlow = withAlpha(kaki, 0x2c)
                accentSoft = nadeshiko
                starGold = yamabuki
                accentInk = 0xffa83220.toInt()
                backdropRamp = intArrayOf(0xfffdf8f3.toInt(), kami, chitsu, hyoshi)
                backdropWashes =
                    intArrayOf(
                        withAlpha(yamabuki, 0x2a),
                        withAlpha(kaki, 0x22),
                        withAlpha(nadeshiko, 0x20),
                        withAlpha(0xffd9a46c.toInt(), 0x28),
                    )
                tileRamp =
                    intArrayOf(
                        0xfffffbf7.toInt(),
                        withAlpha(kami, 0xdc),
                        withAlpha(hyoshi, 0x76),
                        withAlpha(0xffffffff.toInt(), 0xe8),
                    )
                litRamp =
                    intArrayOf(
                        0xfffffaf6.toInt(),
                        blend(kami, kaki, .14f),
                        blend(kami, kaki, .30f),
                        blend(kami, yamabuki, .28f),
                    )
                litBounce = withAlpha(kaki, 0x48)
                haloOuter = withAlpha(kaki, 0x52)
                haloOuterShadow = withAlpha(kaki, 0x86)
                haloCore = blend(kaki, 0xffffffff.toInt(), .18f)
                haloCoreShadow = withAlpha(kaki, 0xa4)
                hingeRamp =
                    intArrayOf(
                        withAlpha(0xfffdf9f4.toInt(), 0xc4),
                        withAlpha(kami, 0xa8),
                        withAlpha(hyoshi, 0x94),
                    )
                trayRamp =
                    intArrayOf(
                        withAlpha(0xfffffbf7.toInt(), 0xf2),
                        withAlpha(kami, 0xac),
                        withAlpha(chitsu, 0xd8),
                    )
                statusPillBg = withAlpha(blend(0xffffffff.toInt(), kaki, .09f), 0xe6)
                statusPillRim = withAlpha(kaki, 0x48)
                buttonPrimary = nijimi
                buttonSecondary = chitsu
                buttonFocus = blend(kami, kaki, .34f)
                buttonPress = blend(kami, kaki, .26f)
                topStars =
                    intArrayOf(
                        0x8cffffff.toInt(),
                        withAlpha(kaki, 0x58),
                        withAlpha(yamabuki, 0x60),
                        withAlpha(nadeshiko, 0x48),
                    )
                bottomStars =
                    intArrayOf(
                        0x90ffffff.toInt(),
                        withAlpha(kaki, 0x50),
                        withAlpha(yamabuki, 0x56),
                        withAlpha(nadeshiko, 0x40),
                    )
                toolbar = intArrayOf(usuzumi, akane, yamabuki, tokiwa, ruri, fuji, usuzumi)
            }
            Theme.MADOROMI_FUYU_DAY -> {
                val kami = 0xfff0f1f8.toInt()
                val hyoshi = 0xffe5e7f3.toInt()
                val chitsu = 0xffdbdde9.toInt()
                val nijimi = 0xffccd0e4.toInt()
                val sumi = 0xff4a4e63.toInt()
                val usuzumi = 0xff696d83.toInt()
                val ai = 0xff4a63c3.toInt()
                val fuji = 0xff5e21b0.toInt()
                val akane = 0xffe1376f.toInt()
                val sora = 0xff2678af.toInt()
                val tokiwa = 0xff028e7f.toInt()
                val yamabuki = 0xffe3940b.toInt()
                ink = sumi
                muted = usuzumi
                canvas = hyoshi
                tile = kami
                panel = withAlpha(kami, 0xfb)
                hairline = withAlpha(sumi, 0x2c)
                selection = blend(kami, ai, .22f)
                blue = sora
                accent = ai
                accentGlow = withAlpha(ai, 0x2c)
                accentSoft = akane
                starGold = yamabuki
                accentInk = 0xff344aa0.toInt()
                backdropRamp = intArrayOf(0xfff7f8fc.toInt(), kami, chitsu, hyoshi)
                backdropWashes =
                    intArrayOf(
                        withAlpha(ai, 0x24),
                        withAlpha(fuji, 0x1c),
                        withAlpha(sora, 0x24),
                        withAlpha(akane, 0x1c),
                    )
                tileRamp =
                    intArrayOf(
                        0xfffafbff.toInt(),
                        withAlpha(kami, 0xdc),
                        withAlpha(hyoshi, 0x76),
                        withAlpha(0xffffffff.toInt(), 0xe8),
                    )
                litRamp =
                    intArrayOf(
                        0xfff8f9ff.toInt(),
                        blend(kami, ai, .14f),
                        blend(kami, ai, .30f),
                        blend(kami, fuji, .22f),
                    )
                litBounce = withAlpha(ai, 0x46)
                haloOuter = withAlpha(ai, 0x52)
                haloOuterShadow = withAlpha(ai, 0x86)
                haloCore = blend(ai, 0xffffffff.toInt(), .22f)
                haloCoreShadow = withAlpha(ai, 0xa4)
                hingeRamp =
                    intArrayOf(
                        withAlpha(0xfff8f9fd.toInt(), 0xc4),
                        withAlpha(kami, 0xa8),
                        withAlpha(hyoshi, 0x94),
                    )
                trayRamp =
                    intArrayOf(
                        withAlpha(0xfffafbff.toInt(), 0xf2),
                        withAlpha(kami, 0xac),
                        withAlpha(chitsu, 0xd8),
                    )
                statusPillBg = withAlpha(blend(0xffffffff.toInt(), ai, .10f), 0xe6)
                statusPillRim = withAlpha(ai, 0x48)
                buttonPrimary = nijimi
                buttonSecondary = chitsu
                buttonFocus = blend(kami, ai, .36f)
                buttonPress = blend(kami, ai, .28f)
                topStars =
                    intArrayOf(
                        0x8cffffff.toInt(),
                        withAlpha(ai, 0x56),
                        withAlpha(akane, 0x4c),
                        withAlpha(sora, 0x52),
                    )
                bottomStars =
                    intArrayOf(
                        0x90ffffff.toInt(),
                        withAlpha(ai, 0x4e),
                        withAlpha(akane, 0x44),
                        withAlpha(sora, 0x48),
                    )
                toolbar = intArrayOf(usuzumi, akane, yamabuki, tokiwa, sora, fuji, usuzumi)
            }
            Theme.MADOROMI_HARU_NIGHT -> {
                val kami = 0xff241c26.toInt()
                val hyoshi = 0xff1c151f.toInt()
                val chitsu = 0xff160f18.toInt()
                val nijimi0 = 0xff392e3c.toInt()
                val nijimi1 = 0xff4e4352.toInt()
                val sumi = 0xffe1d1e7.toInt()
                val usuzumi = 0xffb7a8bd.toInt()
                val nadeshiko = 0xffffadda.toInt()
                val botan = 0xfffe8dc0.toInt()
                val fuji = 0xffddb3ff.toInt()
                val sora = 0xff88d9eb.toInt()
                val yamabuki = 0xffffc849.toInt()
                val tokiwa = 0xff7bd6b6.toInt()
                val akane = 0xffffa2b5.toInt()
                ink = sumi
                muted = usuzumi
                canvas = chitsu
                tile = kami
                panel = withAlpha(hyoshi, 0xfc)
                hairline = withAlpha(sumi, 0x2c)
                selection = blend(kami, botan, .30f)
                blue = sora
                accent = nadeshiko
                accentGlow = withAlpha(botan, 0x40)
                accentSoft = fuji
                starGold = yamabuki
                accentInk = nadeshiko
                backdropRamp = intArrayOf(hyoshi, kami, chitsu, 0xff100b12.toInt())
                backdropWashes = intArrayOf(withAlpha(fuji, 0x16), withAlpha(botan, 0x14), 0, 0)
                tileRamp =
                    intArrayOf(
                        nijimi1,
                        withAlpha(nijimi0, 0xfc),
                        withAlpha(kami, 0xfa),
                        withAlpha(hyoshi, 0xf9),
                    )
                litRamp =
                    intArrayOf(
                        blend(nijimi1, botan, .28f),
                        blend(kami, botan, .24f),
                        blend(kami, botan, .38f),
                        blend(kami, botan, .56f),
                    )
                litBounce = withAlpha(botan, 0x5c)
                haloOuter = withAlpha(botan, 0x6e)
                haloOuterShadow = withAlpha(botan, 0xb8)
                haloCore = nadeshiko
                haloCoreShadow = withAlpha(botan, 0xd4)
                hingeRamp =
                    intArrayOf(
                        withAlpha(kami, 0xd8),
                        withAlpha(hyoshi, 0xc4),
                        withAlpha(chitsu, 0xb4),
                    )
                trayRamp =
                    intArrayOf(
                        withAlpha(nijimi0, 0xe4),
                        withAlpha(kami, 0xee),
                        withAlpha(hyoshi, 0xf4),
                    )
                statusPillBg = withAlpha(blend(nijimi0, botan, .14f), 0xc8)
                statusPillRim = withAlpha(nadeshiko, 0x4c)
                buttonPrimary = nijimi1
                buttonSecondary = nijimi0
                buttonFocus = blend(kami, botan, .44f)
                buttonPress = blend(kami, botan, .34f)
                topStars =
                    intArrayOf(
                        withAlpha(sumi, 0x3c),
                        withAlpha(yamabuki, 0x32),
                        withAlpha(nadeshiko, 0x36),
                        withAlpha(fuji, 0x30),
                    )
                bottomStars =
                    intArrayOf(
                        withAlpha(sumi, 0x34),
                        withAlpha(yamabuki, 0x2c),
                        withAlpha(nadeshiko, 0x30),
                        withAlpha(fuji, 0x28),
                    )
                toolbar = intArrayOf(usuzumi, akane, yamabuki, tokiwa, sora, fuji, usuzumi)
            }
            Theme.MADOROMI_NATSU_NIGHT -> {
                val kami = 0xff132227.toInt()
                val hyoshi = 0xff0e1a1f.toInt()
                val chitsu = 0xff091317.toInt()
                val nijimi0 = 0xff23363d.toInt()
                val nijimi1 = 0xff374b53.toInt()
                val sumi = 0xffc0dde8.toInt()
                val usuzumi = 0xff97b3be.toInt()
                val sora = 0xff5cd7f5.toInt()
                val ruri = 0xff3ec7e8.toInt()
                val fuji = 0xffaea8ff.toInt()
                val sakura = 0xffffbde2.toInt()
                val yamabuki = 0xffeec307.toInt()
                val tokiwa = 0xff6cd2cc.toInt()
                val akane = 0xfffaa7ca.toInt()
                ink = sumi
                muted = usuzumi
                canvas = chitsu
                tile = kami
                panel = withAlpha(hyoshi, 0xfc)
                hairline = withAlpha(sumi, 0x2c)
                selection = blend(kami, ruri, .30f)
                blue = sora
                accent = sora
                accentGlow = withAlpha(sora, 0x40)
                accentSoft = sakura
                starGold = yamabuki
                accentInk = sora
                backdropRamp = intArrayOf(hyoshi, kami, chitsu, 0xff060c0f.toInt())
                backdropWashes = intArrayOf(withAlpha(sora, 0x16), withAlpha(fuji, 0x12), 0, 0)
                tileRamp =
                    intArrayOf(
                        nijimi1,
                        withAlpha(nijimi0, 0xfc),
                        withAlpha(kami, 0xfa),
                        withAlpha(hyoshi, 0xf9),
                    )
                litRamp =
                    intArrayOf(
                        blend(nijimi1, ruri, .28f),
                        blend(kami, ruri, .24f),
                        blend(kami, ruri, .38f),
                        blend(kami, sora, .52f),
                    )
                litBounce = withAlpha(sora, 0x5c)
                haloOuter = withAlpha(ruri, 0x6e)
                haloOuterShadow = withAlpha(ruri, 0xb8)
                haloCore = sora
                haloCoreShadow = withAlpha(sora, 0xd4)
                hingeRamp =
                    intArrayOf(
                        withAlpha(kami, 0xd8),
                        withAlpha(hyoshi, 0xc4),
                        withAlpha(chitsu, 0xb4),
                    )
                trayRamp =
                    intArrayOf(
                        withAlpha(nijimi0, 0xe4),
                        withAlpha(kami, 0xee),
                        withAlpha(hyoshi, 0xf4),
                    )
                statusPillBg = withAlpha(blend(nijimi0, ruri, .14f), 0xc8)
                statusPillRim = withAlpha(sora, 0x4c)
                buttonPrimary = nijimi1
                buttonSecondary = nijimi0
                buttonFocus = blend(kami, ruri, .44f)
                buttonPress = blend(kami, ruri, .34f)
                topStars =
                    intArrayOf(
                        withAlpha(sumi, 0x3c),
                        withAlpha(yamabuki, 0x32),
                        withAlpha(sora, 0x36),
                        withAlpha(sakura, 0x30),
                    )
                bottomStars =
                    intArrayOf(
                        withAlpha(sumi, 0x34),
                        withAlpha(yamabuki, 0x2c),
                        withAlpha(sora, 0x30),
                        withAlpha(sakura, 0x28),
                    )
                toolbar = intArrayOf(usuzumi, akane, yamabuki, tokiwa, sora, fuji, usuzumi)
            }
            Theme.MADOROMI_AKI_NIGHT -> {
                val kami = 0xff271d14.toInt()
                val hyoshi = 0xff20160e.toInt()
                val chitsu = 0xff181008.toInt()
                val nijimi0 = 0xff3d3024.toInt()
                val nijimi1 = 0xff534538.toInt()
                val sumi = 0xffe8d3c1.toInt()
                val usuzumi = 0xffbeaa98.toInt()
                val yamabuki = 0xffffae1e.toInt()
                val kaki = 0xffff9b8f.toInt()
                val fuji = 0xffd3a1ff.toInt()
                val sora = 0xff5ac6f1.toInt()
                val tokiwa = 0xff58c59f.toInt()
                val akane = 0xffff9cb5.toInt()
                ink = sumi
                muted = usuzumi
                canvas = chitsu
                tile = kami
                panel = withAlpha(hyoshi, 0xfc)
                hairline = withAlpha(sumi, 0x2c)
                selection = blend(kami, yamabuki, .28f)
                blue = sora
                accent = yamabuki
                accentGlow = withAlpha(yamabuki, 0x40)
                accentSoft = kaki
                starGold = yamabuki
                accentInk = yamabuki
                backdropRamp = intArrayOf(hyoshi, kami, chitsu, 0xff120b05.toInt())
                backdropWashes = intArrayOf(withAlpha(yamabuki, 0x16), withAlpha(kaki, 0x14), 0, 0)
                tileRamp =
                    intArrayOf(
                        nijimi1,
                        withAlpha(nijimi0, 0xfc),
                        withAlpha(kami, 0xfa),
                        withAlpha(hyoshi, 0xf9),
                    )
                litRamp =
                    intArrayOf(
                        blend(nijimi1, yamabuki, .26f),
                        blend(kami, yamabuki, .22f),
                        blend(kami, yamabuki, .36f),
                        blend(kami, yamabuki, .52f),
                    )
                litBounce = withAlpha(yamabuki, 0x5c)
                haloOuter = withAlpha(yamabuki, 0x6c)
                haloOuterShadow = withAlpha(yamabuki, 0xb4)
                haloCore = yamabuki
                haloCoreShadow = withAlpha(yamabuki, 0xd0)
                hingeRamp =
                    intArrayOf(
                        withAlpha(kami, 0xd8),
                        withAlpha(hyoshi, 0xc4),
                        withAlpha(chitsu, 0xb4),
                    )
                trayRamp =
                    intArrayOf(
                        withAlpha(nijimi0, 0xe4),
                        withAlpha(kami, 0xee),
                        withAlpha(hyoshi, 0xf4),
                    )
                statusPillBg = withAlpha(blend(nijimi0, yamabuki, .14f), 0xc8)
                statusPillRim = withAlpha(yamabuki, 0x4c)
                buttonPrimary = nijimi1
                buttonSecondary = nijimi0
                buttonFocus = blend(kami, yamabuki, .42f)
                buttonPress = blend(kami, yamabuki, .32f)
                topStars =
                    intArrayOf(
                        withAlpha(sumi, 0x3c),
                        withAlpha(yamabuki, 0x38),
                        withAlpha(kaki, 0x32),
                        withAlpha(fuji, 0x2c),
                    )
                bottomStars =
                    intArrayOf(
                        withAlpha(sumi, 0x34),
                        withAlpha(yamabuki, 0x32),
                        withAlpha(kaki, 0x2c),
                        withAlpha(fuji, 0x26),
                    )
                toolbar = intArrayOf(usuzumi, akane, yamabuki, tokiwa, sora, fuji, usuzumi)
            }
            Theme.MADOROMI_FUYU_NIGHT -> {
                val kami = 0xff1c1e2a.toInt()
                val hyoshi = 0xff151722.toInt()
                val chitsu = 0xff0f111b.toInt()
                val nijimi0 = 0xff2f3241.toInt()
                val nijimi1 = 0xff434757.toInt()
                val sumi = 0xffd2d6eb.toInt()
                val usuzumi = 0xffa8adc4.toInt()
                val fuji = 0xffbbb8ff.toInt()
                val ruri = 0xff8ac3ff.toInt()
                val sora = 0xff78d5fc.toInt()
                val sakura = 0xffffbee1.toInt()
                val yamabuki = 0xffecba09.toInt()
                val tokiwa = 0xff5eccc5.toInt()
                val akane = 0xffffa3d0.toInt()
                ink = sumi
                muted = usuzumi
                canvas = chitsu
                tile = kami
                panel = withAlpha(hyoshi, 0xfc)
                hairline = withAlpha(sumi, 0x2c)
                selection = blend(kami, fuji, .30f)
                blue = sora
                accent = fuji
                accentGlow = withAlpha(fuji, 0x42)
                accentSoft = sakura
                starGold = yamabuki
                accentInk = fuji
                backdropRamp = intArrayOf(hyoshi, kami, chitsu, 0xff0a0c14.toInt())
                backdropWashes = intArrayOf(withAlpha(fuji, 0x18), withAlpha(ruri, 0x14), 0, 0)
                tileRamp =
                    intArrayOf(
                        nijimi1,
                        withAlpha(nijimi0, 0xfc),
                        withAlpha(kami, 0xfa),
                        withAlpha(hyoshi, 0xf9),
                    )
                litRamp =
                    intArrayOf(
                        blend(nijimi1, fuji, .28f),
                        blend(kami, fuji, .24f),
                        blend(kami, fuji, .38f),
                        blend(kami, fuji, .52f),
                    )
                litBounce = withAlpha(fuji, 0x5c)
                haloOuter = withAlpha(fuji, 0x6e)
                haloOuterShadow = withAlpha(fuji, 0xb8)
                haloCore = fuji
                haloCoreShadow = withAlpha(fuji, 0xd4)
                hingeRamp =
                    intArrayOf(
                        withAlpha(kami, 0xd8),
                        withAlpha(hyoshi, 0xc4),
                        withAlpha(chitsu, 0xb4),
                    )
                trayRamp =
                    intArrayOf(
                        withAlpha(nijimi0, 0xe4),
                        withAlpha(kami, 0xee),
                        withAlpha(hyoshi, 0xf4),
                    )
                statusPillBg = withAlpha(blend(nijimi0, fuji, .14f), 0xc8)
                statusPillRim = withAlpha(fuji, 0x4c)
                buttonPrimary = nijimi1
                buttonSecondary = nijimi0
                buttonFocus = blend(kami, fuji, .44f)
                buttonPress = blend(kami, fuji, .34f)
                topStars =
                    intArrayOf(
                        withAlpha(sumi, 0x3c),
                        withAlpha(fuji, 0x36),
                        withAlpha(sakura, 0x30),
                        withAlpha(ruri, 0x32),
                    )
                bottomStars =
                    intArrayOf(
                        withAlpha(sumi, 0x34),
                        withAlpha(fuji, 0x30),
                        withAlpha(sakura, 0x28),
                        withAlpha(ruri, 0x2c),
                    )
                toolbar = intArrayOf(usuzumi, akane, yamabuki, tokiwa, sora, fuji, usuzumi)
            }
        }
    }

    fun color(light: Int, night: Int): Int = if (dark) night else light

    companion object {
        fun withAlpha(rgb: Int, alpha: Int): Int = ((alpha and 0xff) shl 24) or (rgb and 0x00ffffff)

        fun blend(a: Int, b: Int, t: Float): Int {
            val u = 1f - t
            val r = (((a ushr 16) and 0xff) * u + ((b ushr 16) and 0xff) * t).toInt().coerceIn(0, 255)
            val g = (((a ushr 8) and 0xff) * u + ((b ushr 8) and 0xff) * t).toInt().coerceIn(0, 255)
            val bl = ((a and 0xff) * u + (b and 0xff) * t).toInt().coerceIn(0, 255)
            return 0xff000000.toInt() or (r shl 16) or (g shl 8) or bl
        }
    }
}
