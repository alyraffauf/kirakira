//! Color values shared with the original KiraKira and Madoromi themes.
use crate::library::prefs::Prefs;
pub type Color = u32;
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Season {
    Spring,
    Summer,
    Autumn,
    Winter,
    Stars,
}
#[derive(Debug)]
pub struct Palette {
    pub season: Season,
    pub hero_ink: Color,
    pub id: &'static str,
    pub dark: bool,
    pub swatch: Color,
    pub label: &'static str,
    pub ink: Color,
    pub muted: Color,
    pub canvas: Color,
    pub tile: Color,
    pub panel: Color,
    pub hairline: Color,
    pub selection: Color,
    pub focus: Color,
    pub blue: Color,
    pub accent: Color,
    pub accent_glow: Color,
    pub accent_soft: Color,
    pub star_gold: Color,
    pub accent_ink: Color,
    pub backdrop_ramp: [Color; 4],
    pub backdrop_washes: [Color; 4],
    pub halo_outer: Color,
    pub halo_outer_shadow: Color,
    pub halo_core: Color,
    pub halo_core_shadow: Color,
    pub button_secondary: Color,
    pub top_stars: [Color; 4],
    pub toolbar: [Color; 7],
}
pub static THEMES: [Palette; 10] = [
    Palette {
        id: "KIRAKIRA_LIGHT",
        dark: false,
        swatch: 0xffe44a82,
        label: "KiraKira Light",
        ink: 0xff283241,
        season: Season::Stars,
        hero_ink: 0xff2a305e,
        muted: 0xff52647b,
        canvas: 0xffe5e9f0,
        tile: 0xfff7fcff,
        panel: 0xfaf8fafd,
        hairline: 0x30465c79,
        selection: 0xffffd6e7,
        focus: 0xff9a4e70,
        blue: 0xff118ee5,
        accent: 0xffff3885,
        accent_glow: 0x2ce44a82,
        accent_soft: 0xff4eb2ff,
        star_gold: 0xffeeb422,
        accent_ink: 0xffc8386d,
        backdrop_ramp: [0xfffffcff, 0xfffbf8fc, 0xfffffaff, 0xfff6f3fb],
        backdrop_washes: [0x10b7ddec, 0x12d0beff, 0x16ffc6e2, 0x12ffd6e8],
        halo_outer: 0x58ff629a,
        halo_outer_shadow: 0x8ee6427d,
        halo_core: 0xffff72a8,
        halo_core_shadow: 0xacff5692,
        button_secondary: 0xffe7ecf3,
        top_stars: [0x88ffffff, 0x5eff92be, 0x58ffd268, 0x5872c8ff],
        toolbar: [
            0xff6885a1, 0xffff4164, 0xfff49a0d, 0xff14ba86, 0xff1497f6, 0xff9964f5, 0xff6885a1,
        ],
    },
    Palette {
        id: "MADOROMI_HARU_DAY",
        dark: false,
        swatch: 0xffd64891,
        label: "Madoromi Haru (Day)",
        ink: 0xff584a5c,
        season: Season::Spring,
        hero_ink: 0xff584a5c,
        muted: 0xff77697c,
        canvas: 0xffece5ef,
        tile: 0xfff6eff8,
        panel: 0xfbf6eff8,
        hairline: 0x2c584a5c,
        selection: 0xffeecae1,
        focus: 0xff974872,
        blue: 0xff1955bf,
        accent: 0xffd64891,
        accent_glow: 0x2cd64891,
        accent_soft: 0xff6928bd,
        star_gold: 0xffbda343,
        accent_ink: 0xffa82c6d,
        backdrop_ramp: [0xfffbf7fc, 0xfff6eff8, 0xffe2dbe5, 0xffece5ef],
        backdrop_washes: [0x28d64891, 0x1e6928bd, 0x24bda343, 0x2aaa6e89],
        halo_outer: 0x52d64891,
        halo_outer_shadow: 0x86d64891,
        halo_core: 0xffdd68a4,
        halo_core_shadow: 0xa4d64891,
        button_secondary: 0xffe2dbe5,
        top_stars: [0x8cffffff, 0x5cd64891, 0x58bda343, 0x446928bd],
        toolbar: [
            0xff77697c, 0xffee3244, 0xffbda343, 0xff009162, 0xff008bae, 0xff6928bd, 0xff77697c,
        ],
    },
    Palette {
        id: "MADOROMI_NATSU_DAY",
        dark: false,
        swatch: 0xff008bae,
        label: "Madoromi Natsu (Day)",
        ink: 0xff3b545e,
        season: Season::Summer,
        hero_ink: 0xff3b545e,
        muted: 0xff57717a,
        canvas: 0xffddeaf0,
        tile: 0xffe9f4f8,
        panel: 0xfbe9f4f8,
        hairline: 0x2c3b545e,
        selection: 0xffb5dce7,
        focus: 0xff116d82,
        blue: 0xff2e79b6,
        accent: 0xff008bae,
        accent_glow: 0x2c008bae,
        accent_soft: 0xffce37a6,
        star_gold: 0xffe3940b,
        accent_ink: 0xff006b88,
        backdrop_ramp: [0xfff4fafc, 0xffe9f4f8, 0xffd3e1e6, 0xffddeaf0],
        backdrop_washes: [0x2a008bae, 0x222e79b6, 0x20e3940b, 0x24028e7f],
        halo_outer: 0x52008bae,
        halo_outer_shadow: 0x86008bae,
        halo_core: 0xff38a4bf,
        halo_core_shadow: 0xa4008bae,
        button_secondary: 0xffd3e1e6,
        top_stars: [0x8cffffff, 0x5c008bae, 0x56e3940b, 0x48ce37a6],
        toolbar: [
            0xff57717a, 0xffd64891, 0xffe3940b, 0xff028e7f, 0xff2e79b6, 0xff6526b9, 0xff57717a,
        ],
    },
    Palette {
        id: "MADOROMI_AKI_DAY",
        dark: false,
        swatch: 0xffd84a32,
        label: "Madoromi Aki (Day)",
        ink: 0xff5d4c3c,
        season: Season::Autumn,
        hero_ink: 0xff5d4c3c,
        muted: 0xff7d6b5a,
        canvas: 0xfff0e6dd,
        tile: 0xfff8f0e9,
        panel: 0xfbf8f0e9,
        hairline: 0x2c5d4c3c,
        selection: 0xfff0cbc0,
        focus: 0xff9b4b36,
        blue: 0xff2973b0,
        accent: 0xffd84a32,
        accent_glow: 0x2cd84a32,
        accent_soft: 0xffc63368,
        star_gold: 0xffe3940b,
        accent_ink: 0xffa83220,
        backdrop_ramp: [0xfffdf8f3, 0xfff8f0e9, 0xffe6dcd3, 0xfff0e6dd],
        backdrop_washes: [0x2ae3940b, 0x22d84a32, 0x20c63368, 0x28d9a46c],
        halo_outer: 0x52d84a32,
        halo_outer_shadow: 0x86d84a32,
        halo_core: 0xffdf6a56,
        halo_core_shadow: 0xa4d84a32,
        button_secondary: 0xffe6dcd3,
        top_stars: [0x8cffffff, 0x58d84a32, 0x60e3940b, 0x48c63368],
        toolbar: [
            0xff7d6b5a, 0xffd80638, 0xffe3940b, 0xff008b57, 0xff2973b0, 0xff581ca7, 0xff7d6b5a,
        ],
    },
    Palette {
        id: "MADOROMI_FUYU_DAY",
        dark: false,
        swatch: 0xff4a63c3,
        label: "Madoromi Fuyu (Day)",
        ink: 0xff4a4e63,
        season: Season::Winter,
        hero_ink: 0xff4a4e63,
        muted: 0xff696d83,
        canvas: 0xffe5e7f3,
        tile: 0xfff0f1f8,
        panel: 0xfbf0f1f8,
        hairline: 0x2c4a4e63,
        selection: 0xffcbd1ec,
        focus: 0xff515c9a,
        blue: 0xff2678af,
        accent: 0xff4a63c3,
        accent_glow: 0x2c4a63c3,
        accent_soft: 0xffe1376f,
        star_gold: 0xffe3940b,
        accent_ink: 0xff344aa0,
        backdrop_ramp: [0xfff7f8fc, 0xfff0f1f8, 0xffdbdde9, 0xffe5e7f3],
        backdrop_washes: [0x244a63c3, 0x1c5e21b0, 0x242678af, 0x1ce1376f],
        halo_outer: 0x524a63c3,
        halo_outer_shadow: 0x864a63c3,
        halo_core: 0xff7185d0,
        halo_core_shadow: 0xa44a63c3,
        button_secondary: 0xffdbdde9,
        top_stars: [0x8cffffff, 0x564a63c3, 0x4ce1376f, 0x522678af],
        toolbar: [
            0xff696d83, 0xffe1376f, 0xffe3940b, 0xff028e7f, 0xff2678af, 0xff5e21b0, 0xff696d83,
        ],
    },
    Palette {
        id: "KIRAKIRA_DARK",
        dark: true,
        swatch: 0xffff78aa,
        label: "KiraKira Dark",
        ink: 0xfff5f6f8,
        season: Season::Stars,
        hero_ink: 0xfff5f6f8,
        muted: 0xffa6acb8,
        canvas: 0xff08090c,
        tile: 0xff1c1e24,
        panel: 0xfc15171c,
        hairline: 0x2ce4e8f0,
        selection: 0xff4c1e34,
        focus: 0xff9a4e70,
        blue: 0xff65c5ff,
        accent: 0xffff7eb0,
        accent_glow: 0x42ff7eb0,
        accent_soft: 0xff9ed8ff,
        star_gold: 0xffffe580,
        accent_ink: 0xffff92bc,
        backdrop_ramp: [0xff0b0c10, 0xff101217, 0xff090a0d, 0xff050608],
        backdrop_washes: [0x16ffffff, 0x0ed4d8e2, 0x00000000, 0x00000000],
        halo_outer: 0x74ff5492,
        halo_outer_shadow: 0xbeff4c8e,
        halo_core: 0xffff6aa2,
        halo_core_shadow: 0xd8ff66a0,
        button_secondary: 0xff22242b,
        top_stars: [0x3affffff, 0x30ffe8a8, 0x32ffb4d2, 0x28c8dcff],
        toolbar: [
            0xff9ab6d7, 0xffff617d, 0xffffb136, 0xff49e7ab, 0xff62c2ff, 0xffb28cff, 0xff9ab6d7,
        ],
    },
    Palette {
        id: "MADOROMI_HARU_NIGHT",
        dark: true,
        swatch: 0xffffadda,
        label: "Madoromi Haru (Night)",
        ink: 0xffe1d1e7,
        season: Season::Spring,
        hero_ink: 0xffe1d1e7,
        muted: 0xffb7a8bd,
        canvas: 0xff160f18,
        tile: 0xff241c26,
        panel: 0xfc1c151f,
        hairline: 0x2ce1d1e7,
        selection: 0xff653d54,
        focus: 0xff974872,
        blue: 0xff88d9eb,
        accent: 0xffffadda,
        accent_glow: 0x40fe8dc0,
        accent_soft: 0xffddb3ff,
        star_gold: 0xffffc849,
        accent_ink: 0xffffadda,
        backdrop_ramp: [0xff1c151f, 0xff241c26, 0xff160f18, 0xff100b12],
        backdrop_washes: [0x16ddb3ff, 0x14fe8dc0, 0x00000000, 0x00000000],
        halo_outer: 0x6efe8dc0,
        halo_outer_shadow: 0xb8fe8dc0,
        halo_core: 0xffffadda,
        halo_core_shadow: 0xd4fe8dc0,
        button_secondary: 0xff392e3c,
        top_stars: [0x3ce1d1e7, 0x32ffc849, 0x36ffadda, 0x30ddb3ff],
        toolbar: [
            0xffb7a8bd, 0xffffa2b5, 0xffffc849, 0xff7bd6b6, 0xff88d9eb, 0xffddb3ff, 0xffb7a8bd,
        ],
    },
    Palette {
        id: "MADOROMI_NATSU_NIGHT",
        dark: true,
        swatch: 0xff5cd7f5,
        label: "Madoromi Natsu (Night)",
        ink: 0xffc0dde8,
        season: Season::Summer,
        hero_ink: 0xffc0dde8,
        muted: 0xff97b3be,
        canvas: 0xff091317,
        tile: 0xff132227,
        panel: 0xfc0e1a1f,
        hairline: 0x2cc0dde8,
        selection: 0xff1f5360,
        focus: 0xff116d82,
        blue: 0xff5cd7f5,
        accent: 0xff5cd7f5,
        accent_glow: 0x405cd7f5,
        accent_soft: 0xffffbde2,
        star_gold: 0xffeec307,
        accent_ink: 0xff5cd7f5,
        backdrop_ramp: [0xff0e1a1f, 0xff132227, 0xff091317, 0xff060c0f],
        backdrop_washes: [0x165cd7f5, 0x12aea8ff, 0x00000000, 0x00000000],
        halo_outer: 0x6e3ec7e8,
        halo_outer_shadow: 0xb83ec7e8,
        halo_core: 0xff5cd7f5,
        halo_core_shadow: 0xd45cd7f5,
        button_secondary: 0xff23363d,
        top_stars: [0x3cc0dde8, 0x32eec307, 0x365cd7f5, 0x30ffbde2],
        toolbar: [
            0xff97b3be, 0xfffaa7ca, 0xffeec307, 0xff6cd2cc, 0xff5cd7f5, 0xffaea8ff, 0xff97b3be,
        ],
    },
    Palette {
        id: "MADOROMI_AKI_NIGHT",
        dark: true,
        swatch: 0xffffae1e,
        label: "Madoromi Aki (Night)",
        ink: 0xffe8d3c1,
        season: Season::Autumn,
        hero_ink: 0xffe8d3c1,
        muted: 0xffbeaa98,
        canvas: 0xff181008,
        tile: 0xff271d14,
        panel: 0xfc20160e,
        hairline: 0x2ce8d3c1,
        selection: 0xff634516,
        focus: 0xff9b4b36,
        blue: 0xff5ac6f1,
        accent: 0xffffae1e,
        accent_glow: 0x40ffae1e,
        accent_soft: 0xffff9b8f,
        star_gold: 0xffffae1e,
        accent_ink: 0xffffae1e,
        backdrop_ramp: [0xff20160e, 0xff271d14, 0xff181008, 0xff120b05],
        backdrop_washes: [0x16ffae1e, 0x14ff9b8f, 0x00000000, 0x00000000],
        halo_outer: 0x6cffae1e,
        halo_outer_shadow: 0xb4ffae1e,
        halo_core: 0xffffae1e,
        halo_core_shadow: 0xd0ffae1e,
        button_secondary: 0xff3d3024,
        top_stars: [0x3ce8d3c1, 0x38ffae1e, 0x32ff9b8f, 0x2cd3a1ff],
        toolbar: [
            0xffbeaa98, 0xffff9cb5, 0xffffae1e, 0xff58c59f, 0xff5ac6f1, 0xffd3a1ff, 0xffbeaa98,
        ],
    },
    Palette {
        id: "MADOROMI_FUYU_NIGHT",
        dark: true,
        swatch: 0xffbbb8ff,
        label: "Madoromi Fuyu (Night)",
        ink: 0xffd2d6eb,
        season: Season::Winter,
        hero_ink: 0xffd2d6eb,
        muted: 0xffa8adc4,
        canvas: 0xff0f111b,
        tile: 0xff1c1e2a,
        panel: 0xfc151722,
        hairline: 0x2cd2d6eb,
        selection: 0xff4b4c69,
        focus: 0xff515c9a,
        blue: 0xff78d5fc,
        accent: 0xffbbb8ff,
        accent_glow: 0x42bbb8ff,
        accent_soft: 0xffffbee1,
        star_gold: 0xffecba09,
        accent_ink: 0xffbbb8ff,
        backdrop_ramp: [0xff151722, 0xff1c1e2a, 0xff0f111b, 0xff0a0c14],
        backdrop_washes: [0x18bbb8ff, 0x148ac3ff, 0x00000000, 0x00000000],
        halo_outer: 0x6ebbb8ff,
        halo_outer_shadow: 0xb8bbb8ff,
        halo_core: 0xffbbb8ff,
        halo_core_shadow: 0xd4bbb8ff,
        button_secondary: 0xff2f3241,
        top_stars: [0x3cd2d6eb, 0x36bbb8ff, 0x30ffbee1, 0x328ac3ff],
        toolbar: [
            0xffa8adc4, 0xffffa3d0, 0xffecba09, 0xff5eccc5, 0xff78d5fc, 0xffbbb8ff, 0xffa8adc4,
        ],
    },
];

impl Palette {
    pub fn system_pill(&self, system: &str) -> (Color, Color, Color) {
        match system.to_ascii_lowercase().as_str() {
            "n3ds" | "3ds" | "nes" | "famicom" | "fds" | "snes" | "snesna" | "switch"
            | "virtualboy" => self.pick(
                (0x28ff5c8a, 0x54ff88ab, 0xffa43056),
                (0x3aff7ca2, 0x5effacc7, 0xffffc4d8),
            ),
            "gba" | "gbc" | "gc" | "gamecube" | "wonderswan" | "wonderswancolor" | "pokemini" => {
                self.pick(
                    (0x288d6cf5, 0x54ab92ff, 0xff5a3ea8),
                    (0x3ab094ff, 0x5ecdbaff, 0xffdcd0ff),
                )
            }
            "gb" | "n64" | "xbox" | "xbox360" | "pico8" | "tic80" => self.pick(
                (0x2612c29d, 0x504ce0c2, 0xff0d7664),
                (0x3644ebc4, 0x5884ffe2, 0xffa2ffea),
            ),
            "nds" | "ds" | "wii" | "wiiu" | "psx" | "ps2" | "ps3" | "ps4" | "psp" | "psvita"
            | "dreamcast" | "genesis" | "megadrive" | "saturn" | "gamegear" | "mastersystem"
            | "segacd" | "sega32x" => self.pick(
                (0x261890f0, 0x5060bcff, 0xff1a63a6),
                (0x3864bfff, 0x5c9cdcff, 0xffc0e6ff),
            ),
            _ => self.pick(
                (0x28eb9420, 0x50ffc062, 0xff92560c),
                (0x38ffb864, 0x5affd69a, 0xffffe2b4),
            ),
        }
    }

    pub fn active(prefs: &Prefs, night: bool) -> &'static Self {
        let dark = match prefs.string("appearance") {
            "LIGHT" => false,
            "DARK" => true,
            _ => night,
        };
        Self::saved(prefs, dark)
    }
    pub fn saved(prefs: &Prefs, dark: bool) -> &'static Self {
        let name = prefs.string(if dark { "darkTheme" } else { "lightTheme" });
        THEMES
            .iter()
            .find(|p| p.dark == dark && p.id == name)
            .or_else(|| THEMES.iter().find(|p| p.dark == dark))
            .unwrap_or(&THEMES[0])
    }
    pub fn short(&self) -> String {
        self.label
            .trim_start_matches("Madoromi ")
            .replace(['(', ')'], "")
    }
    pub fn pick<T>(&self, light: T, dark: T) -> T {
        if self.dark { dark } else { light }
    }
}
pub fn alpha(color: Color, a: u8) -> Color {
    (color & 0xffffff) | ((a as u32) << 24)
}
pub fn fade(color: Color, amount: f32) -> Color {
    alpha(
        color,
        ((color >> 24) as f32 * amount.clamp(0., 1.)).round() as u8,
    )
}
pub fn mix(a: Color, b: Color, t: f32) -> Color {
    let t = t.clamp(0., 1.);
    let mut result = 0xff000000;
    for shift in [0u32, 8, 16] {
        let x = ((a >> shift) & 255) as f32;
        let y = ((b >> shift) & 255) as f32;
        result |= ((x + (y - x) * t) as Color) << shift;
    }
    result
}

#[test]
fn white_text_is_legible_on_every_focus_color() {
    for theme in &THEMES {
        let channel = |shift: u32| {
            let s = ((theme.focus >> shift) & 255) as f32 / 255.;
            if s <= 0.04045 {
                s / 12.92
            } else {
                ((s + 0.055) / 1.055).powf(2.4)
            }
        };
        let luminance = 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0);
        let ratio = 1.05 / (luminance + 0.05);
        assert!(
            ratio >= 4.5,
            "{} has contrast {ratio} against white",
            theme.id
        );
    }
}
