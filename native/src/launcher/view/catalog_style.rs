use super::*;
use crate::library::{
    entry::{Entry, Setting},
    shelf::SETTINGS,
};
use Point::*;
use std::borrow::Cow;

pub(super) fn fallback_title(title: &str) -> Cow<'_, str> {
    if !title.contains('_') {
        return Cow::Borrowed(title);
    }
    let readable = title
        .split(|ch: char| ch == '_' || ch.is_whitespace())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ");
    if readable.is_empty() {
        Cow::Borrowed(title)
    } else {
        Cow::Owned(readable)
    }
}

pub fn setting_icon(section: Setting) -> &'static str {
    match section {
        Setting::Appearance => "sparkle-duotone",
        Setting::Library => "folder-open-fill",
        Setting::Achievements => "trophy-fill",
        Setting::Companion => "monitor-play-duotone",
        Setting::Controls => "game-controller-fill",
        Setting::System => "gear-six-fill",
    }
}

pub(super) fn system_glyph(portrait: Option<&str>) -> Cow<'static, str> {
    match portrait {
        Some("steam") => "steam-logo".into(),
        Some("snesna") => "systems/snes".into(),
        Some("tg16") => "systems/pcengine".into(),
        Some("model3" | "daphne" | "vpinball") => "systems/arcade".into(),
        None | Some("ports" | "default") => "game-controller-fill".into(),
        Some(name) => format!("systems/{name}").into(),
    }
}
pub fn tint(item: &Entry) -> Color {
    if item.key == SETTINGS {
        return 0xff647a9a;
    }
    match item
        .system()
        .and_then(|s| s.portrait.as_deref())
        .unwrap_or(item.system_id())
    {
        "gb" => 0xfff34083,
        "gbc" => 0xffb054db,
        "gba" => 0xff22c88b,
        "n3ds" => 0xff249fee,
        "nds" => 0xff11b5bc,
        "gc" => 0xff7b60e9,
        "n64" => 0xffef5c5c,
        "steam" => 0xff357bcd,
        "psp" => 0xff395994,
        "snes" | "snesna" => 0xff8473c9,
        "" => 0xffff8a24,
        "nes" | "fds" | "switch" | "famicom" => 0xffd5495a,
        "psx" | "ps2" | "ps3" | "psvita" => 0xff3e6dcc,
        "xbox" | "xbox360" => 0xff388f66,
        "genesis" | "megadrive" | "dreamcast" | "saturn" => 0xff4175b1,
        _ => 0xff637bac,
    }
}

const LIGHT_CARTRIDGES: [[Color; 2]; 5] = [
    [0xff6bc8e8, 0xff539ee0],
    [0xff59d6b8, 0xff3ab2a6],
    [0xffa48ff4, 0xff7e72de],
    [0xfff58ca9, 0xffe06b95],
    [0xfff4b06b, 0xffe48b63],
];
const DARK_CARTRIDGES: [[Color; 2]; 5] = [
    [0xff385778, 0xff283c59],
    [0xff2b5e63, 0xff1f434c],
    [0xff4c4378, 0xff342e59],
    [0xff6b3e5a, 0xff4b2c43],
    [0xff684e3b, 0xff48362a],
];

// Keep the original color even for titles containing non-BMP characters.
fn cartridge_colors(title: &str, dark: bool) -> [Color; 2] {
    let hash = title
        .encode_utf16()
        .fold(0i32, |h, c| h.wrapping_mul(31).wrapping_add(i32::from(c)));
    let colors = if dark {
        DARK_CARTRIDGES
    } else {
        LIGHT_CARTRIDGES
    };
    colors[hash.rem_euclid(colors.len() as i32) as usize]
}
pub fn squircle(r: f32) -> [Point; 10] {
    let a = r * 0.8408964;
    let b = r * 0.438;
    let d = 2. * a - r;
    [
        Move(0., -r),
        Curve(b, -r, d, -r, a, -a),
        Curve(r, -d, r, -b, r, 0.),
        Curve(r, b, r, d, a, a),
        Curve(d, r, b, r, 0., r),
        Curve(-b, r, -d, r, -a, a),
        Curve(-r, d, -r, b, -r, 0.),
        Curve(-r, -b, -r, -d, -a, -a),
        Curve(-d, -r, -b, -r, 0., -r),
        Close,
    ]
}

// Exact intersection of the upper-left sheen circle (-70, -78, r=92) with squircle(122),
// eliminating per-cartridge clipPath and GPU stencil attachment allocations.
const CARTRIDGE_SHEEN: [Point; 7] = [
    Move(-122.0, -2.11),
    Curve(-122.0, -54.22, -121.74, -83.44, -102.59, -102.59),
    Curve(-83.18, -122.0, -53.44, -122.0, 0.0, -122.0),
    Curve(3.71, -122.0, 7.31, -122.0, 10.80, -121.99),
    Curve(31.14, -84.64, 23.22, -38.21, -8.35, -9.71),
    Curve(-39.92, 18.79, -86.91, 21.93, -122.0, -2.11),
    Close,
];

impl Draw<'_> {
    pub(super) fn cartridge(&mut self, title: &str, rect: Rect, show_title: bool) {
        let p = self.p;
        self.local(rect.x(), rect.y(), rect.w() / 244.);
        let shape = squircle(122.);
        let palette = cartridge_colors(title, p.dark);
        self.path(&shape, Ink::Linear(-122., -122., 122., 122., &palette));
        self.path(&CARTRIDGE_SHEEN, Ink::Solid(p.pick(0x32ffffff, 0x16ffffff)));
        for (x, y, r, angle, color) in [
            (62., -60., 13., 12., p.pick(0xccffffff, 0x99ffffff)),
            (-58., -52., 7.5, -8., p.pick(0x99ffffff, 0x70ffffff)),
        ] {
            self.save();
            self.translate(x, y);
            self.rotate(angle);
            self.star(0., 0., r, color);
            self.restore();
        }
        let ink = p.pick(0xff283241, 0xfff7fcff);
        if show_title {
            self.glyph("game-controller-fill", 0., -28., 82., ink);
            self.fit(
                &fallback_title(title),
                (0., 52.),
                TextStyle::bold(26., ink, Align::Center),
                200.,
            );
        } else {
            self.glyph("game-controller-fill", 0., 2., 108., ink);
        }
        self.restore();
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn cartridge_matches_installed_title_style() {
        assert_eq!(cartridge_colors("Example", false), [0xff59d6b8, 0xff3ab2a6]);
        assert_eq!(cartridge_colors("Example", true), [0xff2b5e63, 0xff1f434c]);
        assert_eq!(fallback_title("Test__Game_  2"), "Test Game 2");
        assert_eq!(fallback_title("___"), "___");
        assert_eq!(fallback_title("A   B"), "A   B");
    }
}
