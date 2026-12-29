//! Selected game and system artwork. Both displays use the same image sources.
use super::*;
use crate::library::{embedded, entry::Entry};
use Point::*;

fn metadata(d: &mut Draw, item: &Entry, baseline: f32) {
    let title = item.platform();
    if title.is_empty() {
        return;
    }
    let (fill, edge, text) = d.p.system_pill(item.system_id());
    let size = d.panel.pick(35., 31.);
    let radius = d.panel.pick(26., 23.);
    let x = d.panel.w * 0.5;
    let width = d.width(title, size).min(d.panel.w - 132.);
    let rect = Rect::centered(x, baseline - size * 0.35, width + 68., radius * 2.);
    d.round(rect, radius, fill);
    d.edge(rect, radius, edge, 2.);
    d.fit(
        title,
        (x, baseline),
        TextStyle::bold(size, text, Align::Center),
        width,
    );
}

pub(in crate::launcher) struct Stage {
    area: Rect,
    w: f32,
    h: f32,
    cx: f32,
    outline: [Point; 2],
    mask: [Point; 5],
    single: bool,
}
pub(super) fn logo_pixels(panel: Panel) -> u16 {
    if !panel.single {
        return 960;
    }
    // The side illustration fits its logo into a 62.4% × 25.2% box.
    let edge = (panel.artwork_width() * 0.624).max(panel.h * 0.252);
    ((edge * panel.scale / 32.).ceil() as u16).clamp(4, 30) * 32
}
pub(super) fn hero_pixels(panel: Panel) -> u16 {
    let edge = panel.w.max(panel.h) * panel.scale;
    (((edge / 64.).ceil() as u16) * 64).clamp(1024, 1536)
}
struct ShortcutCopy<'a> {
    title: &'a str,
    detail: &'a str,
    reserve_cover: bool,
    tint: Color,
}
impl Stage {
    fn new(panel: Panel) -> Self {
        let single = panel.single;
        let w = panel.artwork_width();
        let h = panel.h;
        let cx = if single { w * 0.414 } else { panel.w * 0.782 };
        let area = Rect::new(0., 0., w, h);
        let end = if single { w * 0.635 } else { w * 0.675 };
        let line = if single {
            Curve(w * 0.65, h * 0.27, w * 1.1, h * 0.63, end, h)
        } else {
            Curve(w * 0.69, h * 0.37, w * 1.10, h * 0.58, end, h)
        };
        Self {
            area,
            w,
            h,
            cx,
            outline: [Move(w, 0.), line],
            mask: [Move(w, 0.), line, Line(0., area.b), Line(0., 0.), Close],
            single,
        }
    }
    fn target(&self, panel: Panel) -> Rect {
        if panel.single {
            Rect::new(0., 0., self.w * 0.77, self.h)
        } else {
            panel.below_header()
        }
    }
    fn edge(&self, d: &mut Draw) {
        let p = d.p;
        for (width, opacity) in [(38., 7), (26., 11), (16., 18)] {
            d.path(&self.outline, Ink::Stroke(alpha(p.accent, opacity), width));
        }
        d.path(
            &self.outline,
            Ink::Stroke(
                if p.dark {
                    mix(p.tile, p.accent, 0.26)
                } else {
                    WHITE
                },
                if self.single { 8. } else { 10. },
            ),
        );
    }
    fn photo(&self, d: &mut Draw, image: &Image) {
        let Some(size) = d.request_image(image) else {
            return;
        };
        let span = (size.h * self.area.w() / (self.area.h() * size.w)).min(1.);
        d.clipped_image(
            image,
            self.area.cover(size.w, size.h, size.focus + 0.092 * span),
            Shape::Path(&self.mask),
        );
        if self.single {
            d.path(
                &self.mask,
                Ink::Linear(0., self.h * 0.51, 0., self.h, &[0, 0x21311440, 0xc6150d27]),
            );
        }
        self.edge(d);
    }
    fn platform(&self, d: &mut Draw, item: &Entry, y: f32, size: f32, tint: Color) {
        let title = item.platform();
        if title.is_empty() {
            return;
        }
        let max = if self.single {
            self.w * 0.52
        } else {
            d.panel.w * 0.31
        };
        // Break after the maker when possible, keeping names like Game Boy Advance intact.
        let small = size * 0.76;
        let width = d.width(title, small);
        let (first, second) = if width <= max {
            (title, "")
        } else if width > 2. * max + small {
            (item.label(), "")
        } else {
            title
                .match_indices(char::is_whitespace)
                .map(|(i, _)| (&title[..i], title[i..].trim_start()))
                .find(|(a, b)| d.width(a, small) <= max && d.width(b, small) <= max)
                .unwrap_or((item.label(), ""))
        };
        let font = if second.is_empty() { size } else { small };
        let width = d.width(first, font).max(d.width(second, font)).min(max);
        let gap = size * 1.48;
        let mut x = self.cx - (width + gap) * 0.5;
        if self.single {
            // The mask narrows towards the bottom of the side panel.
            x = x.min(self.w * 0.66 - width - gap);
        }
        let icon = if item.system_id() == "steam" {
            "steam-logo"
        } else {
            "game-controller-fill"
        };
        d.glyph(icon, x + size * 0.59, y, size * 1.16, tint);
        let baseline = y + font * 0.34;
        if second.is_empty() {
            d.fit(
                first,
                (x + gap, baseline),
                TextStyle::bold(font, tint, Align::Left),
                max,
            );
        } else {
            for (line, offset) in [(first, -0.57), (second, 0.57)] {
                d.label(
                    line,
                    (x + gap, baseline + font * offset),
                    TextStyle::bold(font, tint, Align::Left),
                );
            }
        }
    }
    fn wash(&self, d: &mut Draw, tint: Color) {
        let p = d.p;
        let sheen = mix(p.tile, WHITE, if p.dark { 0.09 } else { 0.85 });
        d.path(
            &self.mask,
            Ink::Linear(
                0.,
                0.,
                self.w * 0.38,
                self.h,
                &[mix(p.tile, tint, 0.46), sheen, mix(p.tile, tint, 0.23)],
            ),
        );
        self.edge(d);
    }
    fn shortcut(
        &self,
        d: &mut Draw,
        copy: ShortcutCopy<'_>,
        image: Option<&Image>,
        face: impl FnOnce(&mut Draw, Rect),
    ) {
        let ShortcutCopy {
            title,
            detail,
            reserve_cover,
            tint,
        } = copy;
        let p = d.p;
        if let Some(img) = image {
            self.photo(d, img);
            if self.single {
                // Protect the title on bright covers without tinting the top of the art.
                d.path(
                    &self.mask,
                    Ink::Linear(0., self.h * 0.72, 0., self.h, &[0, 0xbd100c1d, 0x98100c1d]),
                );
            }
        } else {
            self.wash(d, tint);
            let x = if self.single { self.cx } else { self.w * 0.44 };
            let y = self.h * if self.single { 0.421 } else { 0.50 };
            let size = (self.w * 0.59).min(self.h * 0.61);
            face(d, Rect::square(x, y, size * 0.74));
            for (ox, oy, r, c) in [
                (-0.47, -0.38, 0.061, alpha(tint, 202)),
                (0.45, 0.39, 0.05, alpha(tint, 196)),
                (0.38, -0.5, 0.034, p.accent),
            ] {
                d.star(x + size * ox, y + size * oy, size * r, c);
            }
        }
        let ink = if self.single && image.is_some() {
            WHITE
        } else {
            p.ink
        };
        let label = if self.single { 54. } else { d.panel.w * 0.047 };
        let y = self.h
            * if !self.single {
                0.49
            } else if reserve_cover {
                0.875
            } else {
                0.759
            };
        let width = if self.single {
            self.w * 0.675
        } else {
            d.panel.w * 0.36
        };
        // Expand upward so the count stays put as selection moves between folders.
        let wrapped = label * 0.84;
        if d.width(title, wrapped) > width
            && let [first, second] = d.wrap(title, width, wrapped, Weight::Bold, 2).as_slice()
        {
            d.center(first, self.cx, y - label, wrapped, ink);
            d.center(second, self.cx, y, wrapped, ink);
        } else {
            d.fit(
                title,
                (self.cx, y),
                TextStyle::bold(label, ink, Align::Center),
                width,
            );
        }
        let size = label * 0.711;
        for (i, line) in d
            .wrap(detail, width, size, Weight::Bold, 2)
            .iter()
            .enumerate()
        {
            d.fit(
                line,
                (self.cx, y + 1.26 * label + i as f32 * size * 1.14),
                TextStyle::bold(size, alpha(ink, 218), Align::Center),
                width,
            );
        }
    }
    fn selected_shortcut(&self, d: &mut Draw, item: &Entry, photo: Option<&Image>) {
        let tint = if let Some(section) = item.setting() {
            widgets::tone(d.p, catalog_style::setting_icon(section))
        } else if item.folder() {
            catalog_style::tint(item)
        } else {
            d.p.accent_soft
        };
        let detail = if item.is_setup() {
            "Set up your library".into()
        } else if let Some(section) = item.setting() {
            section.subtitle().into()
        } else if item.folder() {
            item.count_label()
        } else {
            "Android app".into()
        };
        self.shortcut(
            d,
            ShortcutCopy {
                title: &item.title,
                detail: &detail,
                reserve_cover: item.art.hero.exists() || photo.is_some(),
                tint,
            },
            photo,
            |d, r| {
                if item.folder()
                    && let Some(portrait) = item.system().and_then(|s| s.portrait.as_ref())
                {
                    d.local(r.x(), r.y(), 1.);
                    d.rotate(-9.);
                    d.contain(
                        &Image::Portrait(portrait.clone()),
                        Rect::square(0., 0., r.w() * 1.05 / 0.74),
                    );
                    d.restore();
                } else {
                    d.face(item, r);
                }
            },
        );
    }
    fn game(&self, d: &mut Draw, item: &Entry, photo: Option<Image>, logo: Option<(Image, Size)>) {
        match (self.single, photo, logo) {
            (true, photo, logo) => self.game_single_screen(d, item, photo, logo),
            (false, Some(photo), logo) => self.game_dual_with_photo(d, item, &photo, logo),
            (false, None, Some((image, dims))) => {
                let (full, h) = (d.panel.w, self.h);
                let box_rect =
                    Rect::new(full * 0.12, h * 0.16, full * 0.88, h * 0.84).fit(dims.w, dims.h);
                draw_logo(d, &image, box_rect, !d.p.dark);
            }
            (false, None, None) => self.game_dual_fallback_card(d, item),
        }
    }
    fn game_dual_fallback_card(&self, d: &mut Draw, item: &Entry) {
        let p = d.p;
        let full = d.panel.w;
        let stage = d.panel.pick(340., 286.);
        let cy = d.panel.h * 0.42;
        let rect = Rect::square(full * 0.5, cy, stage);
        if let Some((image, dimensions)) = d.cover_art(item, d.panel.cover_pixels(stage)) {
            d.game_case(&image, dimensions, rect, None);
        } else {
            d.glow_tile(rect);
            d.glass(rect, true);
            d.cartridge(&item.title, rect.enlarge(0.86), false);
        }
        let size = d.panel.pick(64., 54.);
        let y = cy + stage * 0.78;
        d.fit(
            &catalog_style::fallback_title(&item.title),
            (full * 0.5, y),
            TextStyle::bold(size, p.ink, Align::Center),
            full - 180.,
        );
        metadata(d, item, y + d.panel.pick(74., 66.));
    }
    fn game_single_screen(
        &self,
        d: &mut Draw,
        item: &Entry,
        photo: Option<Image>,
        logo: Option<(Image, Size)>,
    ) {
        let p = d.p;
        let (h, w, x) = (self.h, self.w, self.cx);
        if let Some(img) = &photo {
            self.photo(d, img);
        } else {
            if let Some(name) = item.system().and_then(|s| s.portrait.as_ref()) {
                d.contain(
                    &Image::Portrait(name.clone()),
                    Rect::square(x, h * 0.40, 320.),
                );
            } else {
                d.face(item, Rect::square(x, h * 0.4, 224.));
            }
        }
        let ink = if photo.is_some() { WHITE } else { p.ink };
        let bottom = h * 0.875;
        if let Some((img, size)) = logo {
            let half = (w * 0.312).min(size.w * h * 0.126 / size.h);
            draw_logo(
                d,
                &img,
                Rect::new(
                    x - half,
                    bottom - half * 2. * size.h / size.w,
                    x + half,
                    bottom,
                ),
                photo.is_none() && !p.dark,
            );
        } else {
            d.fit(
                &item.title,
                (x, bottom - 32.),
                TextStyle::bold(58., ink, Align::Center),
                w * 0.67,
            );
        }
        self.platform(d, item, bottom + 51., 46., ink);
    }
    fn game_dual_with_photo(
        &self,
        d: &mut Draw,
        item: &Entry,
        photo: &Image,
        logo: Option<(Image, Size)>,
    ) {
        self.photo(d, photo);
        let (h, x) = (self.h, self.cx);
        let p = d.p;
        let full = d.panel.w;
        let max_w = full * 0.395;
        let size = (h * 0.095).min(full * 0.049);
        let ink = p.hero_ink;
        let height = logo
            .as_ref()
            .map_or(size * 1.3, |(_, s)| (h * 0.45).min(max_w * s.h / s.w));
        let bottom = h * 0.495 + (height - size * 1.46) * 0.5;
        if let Some((img, dims)) = logo {
            let box_rect =
                Rect::centered(x, bottom - height * 0.5, max_w, height).fit(dims.w, dims.h);
            draw_logo(d, &img, box_rect, !p.dark);
        } else {
            let wrapped = size * 0.88;
            if d.width(&item.title, wrapped) > max_w
                && let [first, second] = d
                    .wrap(&item.title, max_w, wrapped, Weight::Bold, 2)
                    .as_slice()
            {
                d.center(first, x, bottom - size * 1.15, wrapped, ink);
                d.center(second, x, bottom - size * 0.12, wrapped, ink);
            } else {
                d.fit(
                    &item.title,
                    (x, bottom - size * 0.3),
                    TextStyle::bold(size, ink, Align::Center),
                    max_w,
                );
            }
        }
        self.platform(d, item, bottom + size * 0.94, size * 0.91, ink);
        for (i, (ox, oy, r)) in [
            (0.69, 0.18, 0.27),
            (0.93, 0.22, 0.20),
            (0.62, 0.77, 0.21),
            (0.65, 0.82, 0.24),
            (0.91, 0.82, 0.28),
            (0.94, 0.76, 0.18),
        ]
        .into_iter()
        .enumerate()
        {
            d.star(
                full * ox,
                h * oy,
                size * r,
                if i % 2 == 0 {
                    alpha(p.accent, 180)
                } else {
                    alpha(p.accent_soft, 155)
                },
            );
        }
    }
    pub(in crate::launcher) fn shade_header(d: &mut Draw) {
        let h = d.panel.header_height();
        d.path(
            &Self::new(d.panel).mask,
            Ink::Linear(
                0.,
                h * 0.45,
                0.,
                h * 2.,
                &[0xb0090510, 0x50090510, 0x00090510],
            ),
        );
    }
}

impl Draw<'_> {
    pub fn hero_image(&mut self, item: &Entry) -> Option<Image> {
        self.hero_with_cover(item, false)
    }
    fn hero_with_cover(&mut self, item: &Entry, prefer_cover: bool) -> Option<Image> {
        let hero = &item.art.hero;
        // A removed card can leave a folder's lead picture unavailable.
        // Try the rest of its artwork only after the lead fails to decode.
        let pixels = hero_pixels(self.panel);
        let files = prefer_cover
            .then_some(&item.art.cover)
            .into_iter()
            .chain(std::iter::once(hero))
            .chain(std::iter::once(&item.art.ambient).filter(|p| p.path != hero.path))
            .chain(&item.art.previews)
            .flat_map(|picture| picture.candidates())
            .map(|p| Image::File(p.clone(), pixels));
        let embedded = item
            .rom()
            .filter(|_| embedded::supported(item, true))
            .map(|p| Image::EmbeddedHero(p.into()));
        self.first_image(files.chain(embedded))
            .map(|(image, _)| image)
    }
    fn logo(&mut self, item: &Entry, wants_shadow: bool) -> Option<(Image, Size)> {
        if item.hide_logo {
            return None;
        }
        let img = Image::File(item.art.logo.as_ref()?.clone(), logo_pixels(self.panel));
        if wants_shadow
            && !self.p.dark
            && let Some(shadow) = logo_shadow(&img)
        {
            let _ = self.request_image(&shadow);
        }
        self.request_image(&img).map(|size| (img, size))
    }
}

pub(super) fn logo_shadow(img: &Image) -> Option<Image> {
    let Image::File(path, max) = img else {
        return None;
    };
    Some(Image::Alpha(path.clone(), (*max / 2).max(256).min(*max)))
}

fn draw_logo(d: &mut Draw, img: &Image, rect: Rect, light_canvas: bool) {
    if light_canvas && let Some(shadow) = logo_shadow(img) {
        // Soft silhouette shadow so pale transparent marquees stay legible on light canvases.
        for (dx, dy, opacity) in [
            (0., 2.5, 168),
            (-1.5, 1.5, 92),
            (1.5, 1.5, 92),
            (0., -1., 64),
            (-3., 4.5, 44),
            (3., 4.5, 44),
        ] {
            d.image(&shadow, rect.offset(dx, dy), alpha(d.p.hero_ink, opacity));
        }
    }
    d.image(img, rect, WHITE);
}

pub(super) fn collection(d: &mut Draw, title: &str, folder: Option<&Entry>, icon: &str) {
    let stage = Stage::new(d.panel);
    let tint = folder.map_or(d.p.accent_soft, catalog_style::tint);
    let count = folder.map(Entry::count_label).unwrap_or_default();
    stage.shortcut(
        d,
        ShortcutCopy {
            title,
            detail: &count,
            reserve_cover: false,
            tint,
        },
        None,
        |d, r| {
            if let Some(item) = folder {
                d.face(item, r);
            } else {
                d.glass(r, false);
                d.glyph(icon, r.x(), r.y(), r.w() * 0.61, tint);
            }
        },
    );
    d.node(Node::new(Hit::None, stage.target(d.panel), title).kind(NodeKind::Text));
}

/// Use the same full-bleed artwork and caption as Home, but keep taps
/// and accessibility focused on the game inside the folder.
pub(super) fn folder_game(d: &mut Draw, folder: &Entry, game: &Entry) {
    let stage = Stage::new(d.panel);
    let photo = d.hero_with_cover(game, true);
    stage.selected_shortcut(d, folder, photo.as_ref());
    d.node(
        Node::new(
            Hit::Artwork,
            stage.target(d.panel),
            format!("Game details for {}", tiles::entry_label(game)),
        )
        .key(&game.key),
    );
}

/// Reports whether the header sits over a loaded image, including embedded art.
pub(crate) fn title_art(d: &mut Draw, item: &Entry) -> bool {
    let stage = Stage::new(d.panel);
    let photo = d.hero_image(item);
    let over_photo = photo.is_some();
    if item.rom().is_none() {
        stage.selected_shortcut(d, item, photo.as_ref());
    } else {
        let logo = d.logo(item, !(stage.single && over_photo));
        stage.game(d, item, photo, logo);
    }
    let bounds = stage.target(d.panel);
    let action = if item.folder() || item.setting().is_some() || item.is_setup() {
        "Open "
    } else if item.rom().is_some() {
        "Game details for "
    } else {
        "App info for "
    };
    let mut node = Node::new(
        Hit::Artwork,
        bounds,
        format!("{action}{}", tiles::entry_label(item)),
    )
    .key(&item.key);
    if item.art.logo.is_some()
        && (over_photo || item.art.hero.exists() || !item.art.screenshots.is_empty())
    {
        node = node.hold(if item.hide_logo {
            "Show logo"
        } else {
            "Hide logo"
        });
    }
    d.node(node);
    over_photo
}

#[cfg(test)]
#[test]
fn platform_names_fit_under_the_logo_on_both_displays() {
    use crate::library::{catalog::Platform, entry::Fields};
    use crate::testing::{Canvas, home, screen};

    let h = home(false);
    for (id, name) in [
        ("steam", "Steam"),
        ("gba", "Nintendo Game Boy Advance"),
        ("psp", "Sony PlayStation Portable"),
    ] {
        let mut item = Entry::game(
            Platform::new(id, name, id, "").into(),
            "game".into(),
            "game",
            Fields::new(),
        );
        item.art.hero.path = Some("hero.png".into());
        item.art.logo = Some("logo.png".into());
        for (w, height, single) in [(1920, 1080, true), (1920, 1080, false), (1280, 960, false)] {
            let panel = Panel::new(screen(w, height), single);
            let mut canvas = Canvas::default();
            let mut d = Draw::new(&mut canvas, panel, h.palette(), h.now, false);
            title_art(&mut d, &item);
            assert_eq!(canvas.labels.join(" "), name);
            assert!(canvas.labels.len() <= 2);
        }
    }
}

#[cfg(test)]
#[test]
fn folder_names_fit_above_the_count_on_both_displays() {
    use crate::library::catalog::Platform;
    use crate::testing::{Canvas, home, screen};

    for (w, height, single) in [(1920, 1080, true), (1920, 1080, false), (1280, 960, false)] {
        let h = home(!single);
        let panel = Panel::new(screen(w, height), single);
        for (id, title) in [
            ("gba", "Game Boy Advance"),
            ("wii", "Nintendo Wii"),
            ("psp", "Sony PlayStation Portable"),
            ("snes", "Nintendo SNES (Super Nintendo)"),
        ] {
            let item = Entry::system_folder(Platform::new(id, title, id, "").into());
            let mut canvas = Canvas::default();
            let mut d = Draw::new(&mut canvas, panel, h.palette(), h.now, false);
            title_art(&mut d, &item);
            assert_eq!(canvas.labels.pop(), Some(item.count_label()));
            assert_eq!(canvas.labels.join(" "), title);
        }
    }
}

#[cfg(test)]
#[test]
fn folder_caption_stays_in_place_while_the_cover_loads() {
    use crate::testing::{example, home};

    #[derive(Default)]
    struct Loader {
        ready: bool,
        baselines: Vec<f32>,
    }
    impl Painter for Loader {
        fn draw(&mut self, op: Op) {
            if let Op::Text("System 0" | "1 title", _, y, ..) = op {
                self.baselines.push(y);
            }
        }
        fn measure(&mut self, text: &str, size: f32, _: Weight) -> f32 {
            text.len() as f32 * size * 0.5
        }
        fn request(&mut self, _: &Image) -> Option<Size> {
            self.ready.then_some(Size::new(360, 510))
        }
    }

    let mut h = home(false);
    let mut scan = example(1, 1, 0);
    scan.games[0].art.cover.path = Some("cover.png".into());
    h.install(scan, Default::default());
    h.tab("sys0");
    let mut loader = Loader::default();
    for ready in [false, true] {
        loader.ready = ready;
        let mut d = Draw::new(&mut loader, h.panel(), h.palette(), h.now, true);
        folder_game(&mut d, h.b.entry("sys0").unwrap(), h.b.selected().unwrap());
    }
    assert_eq!(loader.baselines.len(), 4);
    assert_eq!(loader.baselines[..2], loader.baselines[2..]);
}

#[cfg(test)]
#[test]
fn light_theme_logos_cast_an_alpha_silhouette_shadow() {
    use crate::testing::{example, home, screen};

    #[derive(Default)]
    struct Images(Vec<Image>);
    impl Painter for Images {
        fn draw(&mut self, op: Op) {
            if let Op::Image(img, ..) = op {
                self.0.push(img.clone());
            }
        }
        fn measure(&mut self, text: &str, size: f32, _: Weight) -> f32 {
            text.len() as f32 * size * 0.5
        }
        fn request(&mut self, _: &Image) -> Option<Size> {
            Some(Size::new(600, 220))
        }
    }

    let mut h = home(true);
    let mut item = example(1, 1, 0).games.remove(0);
    item.art.hero.path = Some("fanart.png".into());
    item.art.logo = Some("logo.png".into());
    let panel = Panel::new(screen(1280, 720), false);

    let mut light = Images::default();
    let mut d = Draw::new(&mut light, panel, h.palette(), h.now, false);
    title_art(&mut d, &item);
    let logo_pos = light
        .0
        .iter()
        .position(|img| matches!(img, Image::File(p, _) if p == std::path::Path::new("logo.png")))
        .unwrap();
    let shadows: Vec<usize> = light
        .0
        .iter()
        .enumerate()
        .filter_map(|(i, img)| matches!(img, Image::Alpha(..)).then_some(i))
        .collect();
    assert!(!shadows.is_empty());
    assert!(shadows.iter().all(|&i| i < logo_pos));

    let single = Panel::new(screen(1280, 720), true);
    let mut single_photo = Images::default();
    let mut d = Draw::new(&mut single_photo, single, h.palette(), h.now, false);
    title_art(&mut d, &item);
    assert!(
        !single_photo
            .0
            .iter()
            .any(|img| matches!(img, Image::Alpha(..)))
    );

    h.hw.night = true;
    let mut dark = Images::default();
    let mut d = Draw::new(&mut dark, panel, h.palette(), h.now, false);
    title_art(&mut d, &item);
    assert!(!dark.0.iter().any(|img| matches!(img, Image::Alpha(..))));
}
