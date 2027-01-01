use super::catalog_style::{setting_icon, system_glyph, tint};
use super::*;
use crate::artwork::material::{Key, Surface};
use crate::library::{
    catalog::Platform,
    embedded,
    entry::{Entry, Kind},
    shelf::SETTINGS,
};
impl Draw<'_> {
    pub fn glass(&mut self, r: Rect, active: bool) {
        self.plate(r, Key::Tile { active });
    }
    fn plate(&mut self, r: Rect, kind: Key) {
        let p = self.p;
        let image = Image::Surface(Surface::Key {
            kind,
            tile: p.tile,
            tint: p.accent,
            dark: p.dark,
        });
        if self.request_image(&image).is_some() {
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
            .candidates()
            .map(|p| Image::Cover(p.clone(), pixels));
        let embedded = e
            .rom()
            .filter(|_| embedded::supported(e, false))
            .map(|p| Image::EmbeddedCover(p.into(), pixels));
        let icon = e
            .app()
            .cloned()
            .map(|app| Image::Icon(app, self.icon_pack.clone()));
        let fallback = m
            .hero
            .candidates()
            .filter(|_| !e.folder())
            .map(|p| Image::File(p.clone(), pixels));
        self.first_image(covers.chain(embedded).chain(icon).chain(fallback))
    }
    fn folder_plate(&mut self, tint: Color) {
        let face = Image::Surface(Surface::Folder { tint });
        if self.request_image(&face).is_some() {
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
        self.glyph(&system_glyph(mark), 0., -44., size * 1.1, WHITE);
        let weight = Weight::Heavy;
        let size = (72. * 274. / self.measure(label, 72., weight)).clamp(46., 72.);
        let name = self.ellipsis(label, 274., size, weight);
        self.label(
            &name,
            (0., 73. + size * 0.34),
            TextStyle::new(size, WHITE, weight, Align::Center),
        );
    }
    pub fn face(&mut self, item: &Entry, r: Rect) {
        let art = self.cover_art(item, self.panel.cover_pixels(r.w().max(r.h())));
        self.draw_face(item, r, art);
    }
    /// Fixed-aspect square thumbnail container for mixed-ratio list rows.
    pub fn thumbnail_well(&mut self, item: &Entry, rect: Rect) {
        let radius = (rect.w() * 0.18).min(14.);
        self.round(rect, radius, self.p.button_secondary);
        self.face(item, rect.inset(3.));
        self.edge(rect, radius, self.p.hairline, 1.5);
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
        let compact = tile.w() <= 116.;
        let x = tile.r
            - if compact {
                r * 0.85
            } else {
                12f32.min(d * 0.19)
            };
        let y = tile.t
            + if compact {
                r * 0.85
            } else {
                14f32.min(d * 0.22)
            };
        self.circle(
            x,
            y + r * 0.16,
            r * 1.06,
            p.pick(alpha(p.ink, 40), alpha(BLACK, 98)),
        );
        self.circle(
            x,
            y,
            r * 1.04,
            alpha(p.pick(mix(p.tile, WHITE, 0.5), p.tile), p.pick(248, 244)),
        );
        self.ring(x, y, r, alpha(p.accent, 132), 1.6f32.max(r * 0.12));
        self.glyph("heart-fill", x, y + r * 0.05, r * 1.46, p.accent);
        self.circle(
            x - r * 0.2,
            y - r * 0.2,
            1.8f32.max(r * 0.15),
            alpha(WHITE, 216),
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
            Key::Case {
                active: focus.is_some(),
            },
        );
        self.draw_cover(image, art, rim * 1.5);
        frame
    }
    fn tile_focus(&mut self, hit: Hit, frame: Rect, radius: f32) {
        let border = (frame.w().min(frame.h()) * 0.043).clamp(4., Layout::MAX_FOCUS_BORDER);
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
            Some((image @ Image::Icon(..), size)) if self.icon_shape != 0 => {
                let r = Rect::square(slot.x(), slot.y(), side);
                let radius = if self.icon_shape == 1 {
                    side * 0.5
                } else {
                    side * 0.22
                };
                if let Some(hit) = focus {
                    self.tile_focus(hit, r, radius);
                }
                self.clipped_image(
                    &image,
                    r.cover(size.w, size.h, size.focus),
                    Shape::Box(r, radius),
                );
                r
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
            let radius = (r.w().min(r.h()) * 0.065).clamp(7., 11.);
            let y = r.b - radius * 0.9;
            self.circle(r.x(), y, radius * 1.32, self.p.tile);
            self.session_light(r.x(), y, radius);
        }
        if item.favorite {
            self.favorite_badge(r);
        }
        r
    }
}
pub(super) struct TileState {
    pub selected: bool,
    pub live: bool,
    pub moving: bool,
}
impl Node {
    pub(super) fn tile_base(item: &Entry, hit: Hit, rect: Rect, live: bool) -> Self {
        let prefix = if matches!(hit, Hit::Tray(_)) {
            "Tray, "
        } else {
            ""
        };
        let active = if live { "Suspended, " } else { "" };
        let label = format!("{prefix}{active}{}", entry_label(item));
        Node::new(hit, rect, label).key(item.key.clone())
    }
    pub(super) fn tile(item: &Entry, hit: Hit, rect: Rect, state: TileState) -> Self {
        let TileState {
            selected,
            live,
            moving,
        } = state;
        let mut n = Self::tile_base(item, hit, rect, live).selected(selected);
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
                let cell = h.layout().tile(0);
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
                            Image::Surface(Surface::Key {
                                kind: Key::Case { active: true },
                                ..
                            })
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
