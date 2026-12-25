use super::*;
use crate::artwork::material::Surface;
use crate::library::{
    catalog::Platform,
    embedded,
    entry::{Entry, Kind, Setting},
    shelf::SETTINGS,
};
use Point::*;
use std::{borrow::Cow, sync::LazyLock};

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

#[test]
fn cartridge_matches_installed_title_style() {
    assert_eq!(cartridge_colors("Example", false), [0xff59d6b8, 0xff3ab2a6]);
    assert_eq!(cartridge_colors("Example", true), [0xff2b5e63, 0xff1f434c]);
    assert_eq!(fallback_title("Test__Game_  2"), "Test Game 2");
    assert_eq!(fallback_title("___"), "___");
    assert_eq!(fallback_title("A   B"), "A   B");
}

fn season(id: &str) -> usize {
    match id.split('_').nth(1) {
        Some("HARU") => 0,
        Some("NATSU") => 1,
        Some("AKI") => 2,
        Some("FUYU") => 3,
        _ => 4,
    }
}
#[test]
fn seasonal_particles_follow_the_complete_season_name() {
    for (i, p) in THEMES.iter().enumerate() {
        assert_eq!(season(p.id), [4, 0, 1, 2, 3][i % 5], "{}", p.id);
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

fn system_glyph(portrait: Option<&str>) -> Cow<'static, str> {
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

pub fn backdrop_image(panel: Panel, theme: &'static str, top: bool) -> Image {
    // Half-resolution RGB_565 backdrop cuts memory 8x and is baked once into the
    // opaque scene RenderNode rather than upscaled every frame.
    let scale = (960. / panel.w.max(panel.h))
        .min(panel.scale * 0.5)
        .max(0.1);
    Image::Backdrop {
        width: ((panel.w * scale).round() as i32).max(160),
        height: ((panel.h * scale).round() as i32).max(120),
        theme,
        top,
    }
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
    pub fn backdrop(&mut self, top: bool) {
        let panel = self.panel;
        let img = backdrop_image(panel, self.p.id, top);
        if self.info(&img).is_some() {
            self.image(&img, panel.screen(), WHITE);
        } else {
            self.gradient(panel.screen(), 0., &self.p.backdrop_ramp);
        }
    }
    // Rasterize the static stipple and washes once per theme and display.
    pub fn paint_backdrop(&mut self, top: bool) {
        static DOTS: LazyLock<Vec<f32>> = LazyLock::new(|| {
            let mut dots = vec![];
            for row in -1..=57 {
                for col in -1..=58 {
                    dots.extend([
                        col as f32 * 34. + if row % 2 == 0 { 0. } else { 17. },
                        row as f32 * 19.,
                    ]);
                }
            }
            dots
        });
        let p = self.p;
        let panel = self.panel;
        self.gradient(panel.screen(), 0., &p.backdrop_ramp);
        let s = (panel.w / 1920.).max(panel.h / 1080.);
        self.local((panel.w - 1920. * s) * 0.5, (panel.h - 1080. * s) * 0.5, s);
        let washes: &[(f32, f32, f32)] = if p.dark {
            &[(960., 180., 1080.), (960., 920., 940.)]
        } else {
            &[
                (160., 160., 920.),
                (1750., 720., 920.),
                (1620., 210., 740.),
                (380., 1050., 760.),
            ]
        };
        for (&(x, y, r), &tint) in washes.iter().zip(p.backdrop_washes.iter()) {
            if tint != 0 {
                self.glow(x, y, r, fade(tint, 0.5));
            }
        }
        self.paint(
            Shape::Dots(&DOTS),
            Ink::Stroke(p.pick(0x196b5375, 0x13dfdae3), 4.2),
        );
        if top {
            for (i, (x, y, r)) in [
                (152., 201., 14.),
                (1701., 170., 9.),
                (250., 870., 11.),
                (1610., 938., 17.),
                (77., 609., 7.),
                (1830., 672., 10.),
                (1030., 904., 6.),
                (1366., 240., 9.),
            ]
            .into_iter()
            .enumerate()
            {
                self.star(x, y, r, p.top_stars[i % 4]);
            }
        }
        self.restore();
    }
    /// Clip moving effects to the illustration area. The bottom controls
    /// and status bars remain readable at every density.
    pub fn particles(&mut self, area: Rect, count: usize) {
        if !self.motion || !area.valid() {
            return;
        }
        let p = self.p;
        let kind = season(p.id);
        let mut state = 0x51a7_u64 ^ (kind as u64).wrapping_mul(0x9e3779b97f4a7c15);
        let mut rand = || {
            state = state
                .wrapping_mul(6364136223846793005)
                .wrapping_add(1442695040888963407);
            (state >> 40) as f32 / 16777216.
        };
        let t = (self.now.rem_euclid(3600000) as f32) * 0.001;
        self.save();
        self.clip(area, 0.);
        for i in 0..count {
            let d = 0.45 + 0.55 * rand();
            let x = rand() * area.w();
            let y = rand() * area.h();
            let phase = rand() * std::f32::consts::TAU;
            let angle = rand() * 360.;
            let (vx, vy, r, spin) = match kind {
                0 => (
                    14. + 22. * rand(),
                    24. + 26. * rand(),
                    9. + 7. * rand(),
                    25. + 35. * rand(),
                ),
                1 => (
                    -10. + 20. * rand(),
                    -12. - 18. * rand(),
                    5. + 6. * rand(),
                    0.,
                ),
                2 => (
                    18. + 26. * rand(),
                    28. + 30. * rand(),
                    11. + 8. * rand(),
                    32. + 44. * rand(),
                ),
                3 => (
                    -8. + 16. * rand(),
                    22. + 26. * rand(),
                    4.5 + 5.5 * rand(),
                    0.,
                ),
                _ => (-4. + 8. * rand(), -5. + 10. * rand(), 7. + 8. * rand(), 10.),
            };
            let sway = (phase + t * 0.85).sin() * if kind == 4 { 5. } else { 17. };
            let x = area.l - 25. + (x + t * vx * d + sway).rem_euclid(area.w() + 50.);
            let y = area.t - 25. + (y + t * vy * d).rem_euclid(area.h() + 50.);
            let a = (0.40 + 0.26 * (phase + t * 1.9).sin()) * d;
            let r = r * d;
            let tint = fade([p.accent, p.star_gold, p.accent_soft, WHITE][i % 4], a);
            if kind == 1 {
                self.glow(x, y, r * 2.65, fade(p.star_gold, a));
                self.circle(x, y, r * 0.42, fade(WHITE, a));
                continue;
            }
            if kind == 3 {
                self.circle(x, y, r, fade(p.pick(0xff879dd5, WHITE), a));
                continue;
            }
            self.local(x, y, r);
            self.rotate(angle + spin * t * if i % 2 == 0 { 1. } else { -1. });
            match kind {
                0 | 2 => {
                    let color = if kind == 0 {
                        mix(p.accent, WHITE, d * 0.58)
                    } else {
                        mix(p.accent, p.star_gold, d)
                    };
                    self.path(
                        &[
                            Move(0., 1.),
                            Quad(-1.4, -0.13, -0.22, -1.),
                            Line(0., -0.65),
                            Line(0.30, -1.),
                            Quad(1.3, -0.2, 0., 1.),
                            Close,
                        ],
                        Ink::Solid(fade(color, a)),
                    );
                }
                _ => self.star(0., 0., 1., tint),
            }
            self.restore();
        }
        self.restore();
        // Ambient motion can wait two to three refreshes. Interaction and row slides
        // still ask for the next vsync and win over this delay.
        self.after(if kind == 4 { 48 } else { 33 });
    }
    pub fn glass(&mut self, r: Rect, active: bool) {
        self.plate(r, Surface::Tile { active });
    }
    fn plate(&mut self, r: Rect, kind: Surface) {
        let p = self.p;
        let image = Image::Surface {
            kind,
            tile: p.tile,
            tint: p.accent,
            dark: p.dark,
        };
        if self.info(&image).is_some() {
            self.image(&image, r.enlarge(1.25), WHITE);
        } else {
            self.round(r, r.w().min(r.h()) * kind.radius(), p.tile);
        }
    }
    pub fn glow_tile(&mut self, r: Rect) {
        self.halo(r, r.w() * 0.17);
    }
    fn halo(&mut self, r: Rect, radius: f32) {
        let p = self.p;
        let size = r.w().min(r.h());
        for i in (1..=5).rev() {
            let d = size * 0.036 * i as f32;
            self.round(
                r.inset(-d).offset(0., size * 0.035),
                radius + d,
                fade(p.halo_outer_shadow, 0.18 / i as f32),
            );
        }
        self.round(r.inset(-5.), radius + size * 0.01, p.halo_outer);
        self.round(
            r.offset(0., 4.).inset(-3.),
            radius + size * 0.01,
            p.halo_core_shadow,
        );
        self.round(r, radius, p.halo_core);
    }
    pub(in crate::launcher) fn cover_art(
        &mut self,
        e: &Entry,
        pixels: u16,
    ) -> Option<(Image, Size)> {
        let m = &e.art;
        let covers = m
            .cover
            .path
            .iter()
            .chain(&m.cover.fallback)
            .map(|p| Image::Cover(p.clone(), pixels));
        let embedded = e
            .rom()
            .filter(|_| embedded::supported(e, false))
            .map(|p| Image::EmbeddedCover(p.into(), pixels));
        let icon = e.app().cloned().map(Image::Icon);
        let fallback = m
            .hero
            .path
            .iter()
            .chain(&m.hero.fallback)
            .filter(|_| !e.folder())
            .map(|p| Image::File(p.clone(), pixels));
        self.first_image(covers.chain(embedded).chain(icon).chain(fallback))
    }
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
                0.,
                52.,
                26.,
                200.,
                ink,
                Align::Center,
            );
        } else {
            self.glyph("game-controller-fill", 0., 2., 108., ink);
        }
        self.restore();
    }
    fn folder_plate(&mut self, tint: Color) {
        let face = Image::Surface {
            kind: Surface::Folder,
            tile: self.p.tile,
            tint,
            dark: self.p.dark,
        };
        if self.info(&face).is_some() {
            self.image(&face, Rect::square(0., 0., 320.), WHITE);
        } else {
            self.round(Rect::square(0., 0., 320.), 58., tint);
        }
        self.translate(0., 18.);
    }
    fn system_face(&mut self, system: &Platform) {
        let (mark, label) = match system.id.as_str() {
            "androidapps" => (Some("androidapps"), "Android"),
            "emulators" => (None, "Emulators"),
            _ => (system.portrait.as_deref(), system.label.as_str()),
        };
        let size = match mark {
            Some("gba" | "psp" | "psvita" | "snes" | "snesna" | "saturn" | "switch" | "wiiu") => {
                192.
            }
            Some("steam" | "xbox") => 138.,
            _ => 152.,
        };
        self.glyph(&system_glyph(mark), 0., -40., size, WHITE);
        let weight = Weight::Heavy;
        let size = 64. * (274. / self.measure(label, 64., weight)).clamp(0.72, 1.);
        let name = self.ellipsis(label, 274., size, weight);
        self.label(
            &name,
            0.,
            76. + size * 0.34,
            size,
            WHITE,
            weight,
            Align::Center,
        );
    }
    pub fn face(&mut self, item: &Entry, r: Rect) {
        let art = self.cover_art(item, self.panel.cover_pixels(r.w().max(r.h())));
        self.draw_face(item, r, art);
    }
    fn draw_cover(&mut self, image: &Image, r: Rect, radius: f32) {
        self.clipped_image(image, r, Shape::Box(r, radius));
        self.edge(
            r,
            radius,
            self.p.pick(0x29283754, 0x48ffffff),
            r.w().min(r.h()) * 0.012,
        );
    }
    pub(in crate::launcher) fn draw_face(
        &mut self,
        item: &Entry,
        r: Rect,
        art: Option<(Image, Size)>,
    ) {
        if item.is_setup() {
            self.emblem("folder-simple-plus", r, self.p.accent);
            return;
        }
        if let Some(section) = item.setting() {
            let icon = setting_icon(section);
            self.emblem(icon, r, widgets::tone(self.p, icon));
            return;
        }
        self.local(r.x(), r.y(), r.w() / 320.);
        let p = self.p;
        if item.folder() {
            let tint = tint(item);
            self.folder_plate(tint);
            if let Some((art, size)) = art {
                let cover = Rect::square(0., 0., 182.).fit(size.w, size.h);
                self.round(cover.inset(-6.), 17., WHITE);
                self.draw_cover(&art, cover, 11.);
            } else if let Some(system) = item.system() {
                self.system_face(system);
            } else {
                self.glyph(
                    if item.key == SETTINGS {
                        "gear-six-fill"
                    } else {
                        "star-fill"
                    },
                    0.,
                    0.,
                    196.,
                    WHITE,
                );
            }
        } else if let Some((image, size)) = art {
            let rect = Rect::square(0., 0., 320.);
            if matches!(image, Image::Cover(..) | Image::EmbeddedCover(..)) {
                self.draw_cover(&image, rect.fit(size.w, size.h), 16.);
            } else {
                self.clipped_image(
                    &image,
                    rect.cover(size.w, size.h, size.focus),
                    Shape::Box(rect, 50.),
                );
                self.edge(rect, 50., p.pick(0x29283754, 0x48ffffff), 3.);
            }
        } else {
            self.cartridge(&item.title, Rect::square(0., 0., 320.), true);
        }
        self.restore();
    }
    fn favorite_badge(&mut self, tile: Rect) {
        let p = self.p;
        let d = tile.w() * 0.5;
        let r = 19f32.min(d * 0.30);
        let x = tile.r - 12f32.min(d * 0.19);
        let y = tile.t + 14f32.min(d * 0.22);
        self.circle(x, y + r * 0.16, r * 1.06, p.pick(0x28344c68, 0x6202060e));
        self.circle(x, y, r * 1.04, p.pick(0xf8fffcff, 0xf4222838));
        self.ring(x, y, r, 0x84ff95b6, 1.6f32.max(r * 0.12));
        self.glyph("heart-fill", x, y + r * 0.05, r * 1.46, 0xffff4574);
        self.circle(x - r * 0.2, y - r * 0.2, 1.8f32.max(r * 0.15), 0xd8ffffff);
    }
    fn suspended_light(&mut self, tile: Rect, selected: bool) {
        // Keep the live light on the case, inside the selection surface.
        let size = tile.w();
        let radius = (size * 0.027).max(3.7);
        let y = if selected {
            tile.b
        } else {
            tile.b - (size * 0.038).max(7.)
        };
        let light = Rect::centered(tile.x(), y, size * 0.30, radius * 2.);
        let green = self.p.pick(0xff00e783, 0xff48f5ad);
        for dx in [-0.4, -0.2, 0., 0.2, 0.4] {
            self.glow(light.x() + dx * light.w(), y, radius * 4., alpha(green, 62));
        }
        let bezel = light.inset(-radius * 0.34);
        self.gradient(bezel, bezel.h() * 0.5, &[0xff78efbb, green, 0xff69dda5]);
        self.gradient(
            light,
            radius,
            &[WHITE, 0xffa4ffcd, green, 0xff00d471, 0xff00b458],
        );
    }
    pub(super) fn game_case(
        &mut self,
        image: &Image,
        size: Size,
        slot: Rect,
        focus: Option<Hit>,
    ) -> Rect {
        let rim = slot.w().min(slot.h()) * 0.034;
        let art = slot.inset(rim).fit(size.w, size.h);
        let frame = art.inset(-rim);
        if let Some(hit) = focus {
            self.tile_focus(hit, frame, rim * 2.5);
        }
        self.plate(
            frame,
            Surface::Case {
                active: focus.is_some(),
            },
        );
        self.draw_cover(image, art, rim * 1.5);
        frame
    }
    fn tile_focus(&mut self, hit: Hit, frame: Rect, radius: f32) {
        let border = (frame.w().min(frame.h()) * 0.043).clamp(4., 8.);
        let target = frame.inset(-border);
        let rect = if matches!(hit, Hit::Tile(_)) {
            self.slide_focus(hit, target)
        } else {
            target
        };
        self.focus(rect, radius + border);
    }
    pub fn tile(&mut self, item: &Entry, slot: Rect, selected: bool, live: bool) -> Rect {
        self.tile_at(
            item,
            slot,
            selected.then_some(Hit::None),
            live,
            self.panel.cover_pixels(slot.w().max(slot.h())),
        )
    }
    pub(super) fn tile_at(
        &mut self,
        item: &Entry,
        slot: Rect,
        focus: Option<Hit>,
        live: bool,
        pixels: u16,
    ) -> Rect {
        let art = self.cover_art(item, pixels);
        let focus = focus.filter(|_| self.show_focus);
        let selected = focus.is_some();
        let side = slot.w();
        let r = match art {
            Some((image @ (Image::Cover(..) | Image::EmbeddedCover(..)), size))
                if item.rom().is_some() =>
            {
                self.game_case(&image, size, slot, focus)
            }
            _ => {
                let r = Rect::square(slot.x(), slot.y(), side);
                if let Some(hit) = focus {
                    self.tile_focus(hit, r, side * 0.19);
                }
                self.glass(r, selected);
                self.draw_face(item, r.enlarge(0.897), art);
                r
            }
        };
        if live && !item.folder() {
            self.suspended_light(r, selected);
        }
        if item.favorite {
            self.favorite_badge(r);
        }
        r
    }
}
impl Node {
    pub(super) fn tile(
        item: &Entry,
        hit: Hit,
        rect: Rect,
        selected: bool,
        live: bool,
        moving: bool,
    ) -> Self {
        let prefix = if matches!(hit, Hit::Tray(_)) {
            "Tray, "
        } else {
            ""
        };
        let active = if live { "Suspended, " } else { "" };
        let label = format!("{prefix}{active}{}", entry_label(item));
        let mut n = Node::new(hit, rect, label)
            .key(item.key.clone())
            .selected(selected);
        if moving {
            return n;
        }
        n = n.preview();
        if !item.is_setup() {
            n = n.hold("Options");
        }
        if !item.is_setup() && !item.folder() {
            n = n
                .extra(if item.favorite {
                    "Remove from favorites"
                } else {
                    "Add to favorites"
                })
                .extra(if item.setting().is_some() {
                    "Open setting"
                } else if item.app().is_some() {
                    "App info"
                } else {
                    "Game details"
                });
        }
        n
    }
}
pub fn entry_label(item: &Entry) -> String {
    let mut label = match &item.kind {
        Kind::Game(g) => format!("{}, {}", item.title, g.system.title),
        Kind::App(_) => format!("{}, app", item.title),
        _ if item.folder() => format!("{}, folder, {}", item.title, item.count_label()),
        _ => item.title.clone(),
    };
    if item.favorite {
        label.push_str(", favorite");
    }
    label
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{Canvas, example, home};

    #[test]
    fn covers_and_folder_banners_only_queue_their_fallback_after_failure() {
        struct Loader {
            requests: Vec<Image>,
            failed: bool,
        }
        impl Painter for Loader {
            fn draw(&mut self, _: Op) {}
            fn measure(&mut self, _: &str, _: f32, _: Weight) -> f32 {
                unreachable!()
            }
            fn request(&mut self, image: &Image) -> Option<Size> {
                self.requests.push(image.clone());
                (self.requests.len() == 2).then_some(Size::new(120, 180))
            }
            fn failed(&self, _: &Image) -> bool {
                self.failed
            }
        }
        let h = home(false);
        let mut item = example(1, 1, 0).games.remove(0);
        item.art.cover.path = Some("custom.png".into());
        item.art.cover.fallback = Some("box.png".into());
        for failed in [false, true] {
            let mut loader = Loader {
                requests: vec![],
                failed,
            };
            let mut d = Draw::new(&mut loader, h.panel(), h.palette(), 0, false);
            let result = d.cover_art(&item, 192);
            assert_eq!(
                result.map(|v| v.0),
                failed.then(|| Image::Cover("box.png".into(), 192))
            );
            assert_eq!(loader.requests.len(), if failed { 2 } else { 1 });

            let mut folder = Entry::system_folder(Platform::new("wii", "Wii", "wii", "").into());
            folder.art.hero.path = Some("banner.jpg".into());
            folder.art.ambient = folder.art.hero.clone();
            folder.art.previews.push(item.art.cover.clone());
            loader.requests.clear();
            let mut d = Draw::new(&mut loader, h.panel(), h.palette(), 0, false);
            assert_eq!(
                d.hero_image(&folder),
                failed.then(|| Image::File("custom.png".into(), 1536))
            );
            assert_eq!(loader.requests.len(), if failed { 2 } else { 1 });
        }
    }

    #[test]
    fn each_system_folder_has_a_bundled_mark_and_its_full_short_name() {
        let h = home(false);
        let catalog: Vec<serde_json::Value> =
            serde_json::from_str(include_str!("../../../../assets/systems/catalog.json")).unwrap();
        let folders = catalog.iter().map(|entry| {
            (
                entry["id"].as_str().unwrap(),
                entry["label"].as_str().unwrap(),
            )
        });
        for (id, label) in folders.chain([("androidapps", "Android"), ("emulators", "Emulators")]) {
            let item = Entry::system_folder(Platform::new(id, "", id, "").into());
            let mut canvas = Canvas::default();
            let mut d = Draw::new(&mut canvas, h.panel(), h.palette(), h.now, false);
            d.face(&item, Rect::square(160., 160., 320.));
            assert_eq!(canvas.labels, [label], "{id}");
            let mark = canvas
                .images
                .iter()
                .find_map(|(image, _)| match image {
                    Image::Glyph(name) => Some(name),
                    _ => None,
                })
                .unwrap();
            let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
                .join(format!("../assets/glyphs/{mark}.webp"));
            assert!(path.is_file(), "missing {mark} for {id}");
        }
    }

    #[test]
    fn custom_folder_art_replaces_both_the_mark_and_label() {
        let h = home(false);
        let mut item = Entry::system_folder(Platform::new("wii", "Nintendo Wii", "wii", "").into());
        item.art.cover.path = Some("custom.png".into());
        let mut canvas = Canvas::default();
        let mut d = Draw::new(&mut canvas, h.panel(), h.palette(), h.now, false);
        d.face(&item, Rect::square(160., 160., 320.));
        assert!(
            canvas
                .images
                .iter()
                .any(|(image, _)| matches!(image, Image::Cover(..)))
        );
        assert!(
            !canvas
                .images
                .iter()
                .any(|(image, _)| matches!(image, Image::Glyph(_)))
        );
        assert!(canvas.labels.is_empty());
    }

    #[test]
    fn fitted_cases_keep_the_full_cover_and_the_original_hit_target() {
        for dual in [false, true] {
            let mut h = home(dual);
            let mut scan = example(1, 16, 0);
            scan.games[0].art.cover.path = Some("box.png".into());
            scan.games[0].art.hero.path = Some("hero.jpg".into());
            h.install(scan, Default::default());
            h.tab("sys0");
            let slot = h.grid_slot();
            for density in Density::ALL {
                h.set_density(density);
                let cell = h.layout().tile(0, h.b.items_count());
                for (w, height) in [(398, 680), (486, 680), (500, 450), (1000, 696), (640, 640)] {
                    let mut canvas = Canvas::default();
                    canvas.cover_size = Some(Size::new(w, height));
                    let mut d = Draw::new(&mut canvas, h.panel(), h.palette(), h.now, false);
                    home::library_screen(&mut d, &mut h, slot);
                    let node = d.tree.nodes.iter().find(|n| n.hit == Hit::Tile(0)).unwrap();
                    assert_eq!(node.rect, cell);
                    assert_eq!(d.tree.hit(cell.l + 1., cell.t + 1.), Hit::Tile(0));
                    let rect = |test: fn(&Image) -> bool| {
                        canvas
                            .images
                            .iter()
                            .find(|(image, _)| test(image))
                            .unwrap()
                            .1
                    };
                    let art = rect(|image| matches!(image, Image::Cover(..)));
                    let frame = rect(|image| {
                        matches!(
                            image,
                            Image::Surface {
                                kind: Surface::Case { active: true },
                                ..
                            }
                        )
                    })
                    .enlarge(0.8);
                    let &(backing, _) = canvas
                        .fills
                        .iter()
                        .find(|(_, color)| *color == h.palette().focus)
                        .unwrap();
                    let rim = frame.l - backing.l;
                    assert!(rim > 0.);
                    for edge in [
                        backing.r - frame.r,
                        frame.t - backing.t,
                        backing.b - frame.b,
                    ] {
                        assert!((edge - rim).abs() < 0.01);
                    }
                    assert!((art.x() - cell.x()).abs() < 0.01);
                    assert!((art.w() / art.h() - w as f32 / height as f32).abs() < 0.0001);
                    assert!(frame.contains(art.l, art.t) && frame.contains(art.r, art.b));
                    assert!((frame.w() - art.w() - (frame.h() - art.h())).abs() < 0.01);
                }
            }
        }
    }
}
