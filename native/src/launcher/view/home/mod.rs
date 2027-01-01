//! The two displays share a selection. A narrow lower display and a
//! standalone widescreen use identical controls in different rectangles.
use super::*;
use crate::{
    launcher::{
        home::Home,
        interaction::{DockButton, HeaderTool, SurfaceFocus},
    },
    library::{
        browser::{self, Empty},
        search,
    },
};

mod empty;
mod grid;
mod header;
use empty::{artwork, empty};
pub use grid::*;
pub use header::{caption_bounds, draw_grid_caption, draw_grid_dock, draw_grid_header};
use header::{draw_quick_jump, header};

pub const SEASONAL_PARTICLE_COUNT: usize = 18;

pub fn seasonal_effects(h: &Home) -> bool {
    h.prefs.flag("appearance.seasonalEffects", true)
}

pub fn particles_area(h: &Home, slot: usize) -> Rect {
    let panel = h.panels[slot];
    if slot != h.grid_slot() {
        panel.below_header()
    } else {
        let rects = Controls::library(h.layout()).rects;
        Rect::new(0., rects[HeaderTool::Primary].b, panel.w, panel.dock() - 2.)
    }
}

/// Paint Home behind the sheet without exposing its controls to touch or TalkBack.
pub fn draw_folder_background(d: &mut Draw, h: &Home, layout: Layout) {
    let Some(r) = layout.folder else { return };
    let home = Layout::home(d.panel, h.density, true);
    for (i, key) in h.b.home_backdrop(home.capacity()).iter().enumerate() {
        if let Some(item) = h.b.entry(key) {
            d.tile(item, home.tile(i), false, h.running.suspended.contains(key));
        }
    }
    d.tree.nodes.clear();
    d.fill(d.panel.screen(), d.p.pick(0x66303a49, 0x99000000));
    d.sheet(r);
}

fn library(d: &mut Draw, h: &Home, mut layout: Layout, mut opacity: u8) {
    let b = &h.b;
    let rects = Controls::library(layout).rects;
    draw_folder_background(d, h, layout);
    draw_grid_side_hero(d, h, layout);
    if layout.side() && b.moving() {
        d.tree.nodes.clear();
    }
    if b.items_count() == 0 && d.show_focus {
        empty(d, h, layout);
    } else if b.items_count() != 0 {
        let row_top = draw_pages(d, h, layout, rects[HeaderTool::Primary]);
        if !header::position_caption(h, &mut layout, row_top) {
            opacity = 0;
        }
    }
    if !d.show_focus {
        return;
    }
    header(d, h, layout, &rects, opacity);
    super::dock::footer(d, h, layout);
    draw_quick_jump(d, h, layout);
}

fn draw_pages(d: &mut Draw, h: &Home, layout: Layout, first: Rect) -> Option<f32> {
    let panel = d.panel;
    let b = &h.b;
    let turn = &h.focus.pager;
    let index = b.page_index() as i32;
    let pages = b.pages() as i32;
    let width = panel.w - layout.shift * 2.;
    let page = (index + turn.crossed).rem_euclid(pages);
    let dx = turn.offset;
    let move_page = dx != 0. || turn.crossed != 0;
    let cols = layout.grid.columns as usize;
    let n = b
        .items_count()
        .saturating_sub(b.start())
        .min(layout.capacity());
    d.tree.collection = Some((n.div_ceil(cols), cols));
    if move_page {
        d.save();
        // Home fills the page up to the header. Keep the focus outline
        // visible as the first row and column slide into place.
        let mut clip = Rect::new(0., first.b, panel.w, panel.dock());
        if b.home() {
            clip.l = layout.shift * 2.;
            clip.t -= Layout::MAX_FOCUS_BORDER;
        } else if layout.side() {
            clip.l = first.l - 16.;
        }
        if let Some(r) = layout.folder {
            clip = Rect::new(r.l + 3., first.b, r.r - 3., r.b - 75.);
        }
        d.clip(clip, 0.);
        if turn.duration_ms > 0 {
            d.animate();
        }
    }
    let row_top = draw_page(d, h, layout, page as usize, dx, !move_page || page == index);
    if move_page {
        let sign = if dx > 0. { -1 } else { 1 };
        let next = (page + sign).rem_euclid(pages);
        if pages > 1 {
            draw_page(
                d,
                h,
                layout,
                next as usize,
                dx + sign as f32 * width,
                next == index && next != page,
            );
        }
        d.restore();
    }
    row_top.filter(|_| !move_page)
}

impl Draw<'_> {
    pub fn background(&mut self, h: &Home, upper: bool) {
        self.backdrop(upper);
        if let Some(file) = &h.wallpapers[usize::from(upper)] {
            let screen = self.panel.screen();
            if self.cover(&Image::File(file.clone(), 2048), screen, 0.) {
                self.fill(
                    screen,
                    alpha(self.p.canvas, if self.p.dark { 91 } else { 54 }),
                );
            }
        }
    }
}

pub fn library_screen(d: &mut Draw, h: &mut Home, slot: usize) {
    let upper = slot != h.grid_slot();
    d.background(h, upper);
    if seasonal_effects(h) {
        d.particles(particles_area(h, slot), SEASONAL_PARTICLE_COUNT);
    }
    library_foreground(d, h, slot);
}

/// Paints the foreground of the library screen (everything above backdrop and particles).
pub fn library_foreground(d: &mut Draw, h: &mut Home, slot: usize) {
    d.language = crate::launcher::language::effective(&h.prefs);
    d.icon_shape = crate::launcher::pages::icon_shape(&h.prefs);
    d.icon_pack = h.prefs.string("iconPack").into();
    let upper = slot != h.grid_slot();
    if upper {
        if h.focus.artwork.tick(d.panel.w, d.now) {
            d.animate();
        }
        artwork(d, h);
        if h.b.moving() {
            d.tree = Tree::default();
        }
        if !d.show_focus {
            return;
        }
        h.focus.targets.clear();
        for n in &d.tree.nodes {
            if let Hit::Status(i) = n.hit {
                h.focus.targets.push((i, n.center_x() / d.panel.w));
            }
        }
        if h.focus
            .upper_status
            .is_some_and(|k| !h.focus.targets.iter().any(|t| t.0 == k))
        {
            h.focus.upper_status = None;
        }
    } else {
        let mut layout = h.layout();
        h.focus.sync(&h.b, d.panel.w - layout.shift * 2., d.now);
        let moving = h.focus.pager.offset != 0. || h.focus.pager.crossed != 0;
        let opacity = layout.animate_rows(&mut h.focus.rows, d.now, d.motion && !moving);
        if opacity < 255 {
            d.animate();
        }
        if let Some(delay) = preload::delay(h) {
            d.after(delay);
        }
        library(d, h, layout, opacity);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        artwork::material::{Key, Surface},
        launcher::interaction::StatusButton,
        testing::{Canvas, example, home, screen, tree},
    };

    #[test]
    fn the_cursor_follows_focus_off_the_grid_and_onto_the_other_display() {
        for dual in [false, true] {
            let mut h = home(dual);
            let grid = h.grid_slot();
            for node in tree(&mut h, grid).nodes {
                h.focus.reset(h.now);
                match node.hit {
                    Hit::Tool(i) => h.b.focus_surface(SurfaceFocus::Tool(i)),
                    Hit::Dock(button) => h.b.focus_surface(SurfaceFocus::Dock(button)),
                    _ => continue,
                }
                assert_eq!(tree(&mut h, grid).active().unwrap().hit, node.hit);
            }
            if dual {
                h.focus.upper_status = Some(StatusButton::Quick);
                assert!(tree(&mut h, grid).active().is_none());
                assert_eq!(
                    tree(&mut h, 0).active().unwrap().hit,
                    Hit::Status(StatusButton::Quick)
                );
            }
        }
    }

    #[test]
    fn now_playing_keeps_its_target_until_the_last_session_leaves() {
        let mut h = home(true);
        h.tab(browser::APPS);
        h.running.suspended.insert(h.b.app_keys()[0].clone());
        h.running.title = "App 0".into();
        h.b.go(1);
        let mut idle = Canvas::default();
        let mut d = Draw::new(&mut idle, h.panels[0], h.palette(), h.now, false);
        library_screen(&mut d, &mut h, 0);
        let first = d.tree;
        assert!(idle.labels.contains(&h.running.title));
        assert!(!idle.labels.iter().any(|s| s == "Now playing"));
        let button = first
            .nodes
            .iter()
            .find(|n| n.hit == Hit::Status(StatusButton::Playing))
            .unwrap();
        h.focus.upper_status = Some(StatusButton::Playing);
        h.running.suspended.insert(h.b.app_keys()[1].clone());
        h.running.title = "Second app (+1)".into();
        let mut canvas = Canvas::default();
        let mut d = Draw::new(&mut canvas, h.panels[0], h.palette(), h.now, false);
        library_screen(&mut d, &mut h, 0);
        let selected = d.tree.active().unwrap();
        assert_eq!(selected.rect.l, button.rect.l);
        assert_eq!(selected.hit, button.hit);
        assert_eq!(selected.label, "Now playing, Second app (+1)");
        assert!(canvas.labels.iter().any(|s| s == "View sessions"));
        assert!(canvas.labels.contains(&h.running.title));

        h.set_running(Default::default());
        assert!(h.focus.upper_status.is_none());
        assert!(!h.focus.targets.iter().any(|t| t.0 == StatusButton::Playing));
        assert!(tree(&mut h, 1).active().is_some());
        assert!(!tree(&mut h, 0).nodes.iter().any(|n| n.hit == button.hit));
    }

    #[test]
    fn artwork_and_header_never_compete_for_the_same_press() {
        let mut h = home(true);
        h.running.suspended.insert(h.b.app_keys()[0].clone());
        h.running.title = "An unusually long suspended game title ".repeat(3);
        h.progress = "1234 / 5678 earned".into();
        for (width, height) in [(1920, 1080), (1280, 960), (640, 480)] {
            h.attach([screen(width, height); 2], true);
            for time in ["9:41", "11:59 PM"] {
                h.hw.time = time.into();
                let mut end = 0.;
                for i in [
                    StatusButton::Home,
                    StatusButton::Playing,
                    StatusButton::Quick,
                    StatusButton::Settings,
                ] {
                    h.focus.upper_status = Some(i);
                    let t = tree(&mut h, 0);
                    let target = t.active().unwrap();
                    let r = target.rect;
                    assert_eq!(target.hit, Hit::Status(i));
                    assert_eq!(t.hit(r.x(), r.y()), target.hit);
                    assert!(r.l >= end && r.w() >= 100. && r.h() >= 100.);
                    if i == StatusButton::Playing {
                        assert!(r.w() >= 108. + 100., "no room for the session title");
                    }
                    end = r.r;
                    let progress = t
                        .nodes
                        .iter()
                        .find(|n| n.label == "1234 of 5678 earned")
                        .unwrap();
                    assert!(!r.intersects(progress.rect));
                    let artwork = t.nodes.iter().find(|n| n.hit == Hit::Artwork).unwrap();
                    assert!(!r.intersects(artwork.rect));
                    assert_eq!(t.hit(artwork.rect.x(), artwork.rect.y()), Hit::Artwork);
                }
            }
        }
    }

    #[test]
    fn app_and_settings_hearts_clear_the_header_on_both_displays() {
        use crate::library::{browser::APPS, shelf::SETTINGS};
        for swap in [false, true] {
            let mut h = home(true);
            h.prefs.set("swap", swap);
            h.attach([screen(1280, 720), screen(1280, 960)], true);
            let slot = h.grid_slot();
            for tab in [APPS, SETTINGS] {
                h.tab(tab);
                for density in Density::ALL {
                    h.set_density(density);
                    for i in 0..h.b.items_count() {
                        h.b.go(i);
                        h.refresh_layout();
                        h.now += 1000;
                        let t = tree(&mut h, slot);
                        let heart = t.nodes.iter().find(|n| n.hit == Hit::Favorite).unwrap();
                        // The target can be clipped at the header. Tap the painted glyph.
                        let r = heart.rect;
                        assert_eq!(t.hit(r.x(), r.b - 42.), Hit::Favorite);
                        assert!(r.b <= t.active().unwrap().rect.t + 0.01);
                    }
                }
            }
        }
    }

    #[test]
    fn game_label_follows_the_case_without_covering_a_button() {
        for (dual, width, height, art) in [
            (false, 1920, 1080, true),
            (false, 1280, 720, false),
            (false, 640, 480, false),
            (false, 720, 720, false),
            (false, 1280, 800, true),
            (true, 1280, 960, true),
            (false, 2560, 1440, false),
            (false, 2560, 1440, true),
        ] {
            let mut h = home(dual);
            h.attach([screen(width, height); 2], dual);
            for count in [4, 17, 51] {
                let mut scan = example(1, count, 0);
                if art {
                    scan.games[0].art.hero.path = Some("hero.jpg".into());
                }
                for game in &mut scan.games {
                    game.art.cover.path = Some("case.png".into());
                }
                h.install(scan, Default::default());
                h.tab("sys0");
                for density in Density::ALL {
                    h.set_density(density);
                    let cols = h.layout().grid.columns as usize;
                    for i in (0..count).step_by(cols).chain([count - 1]) {
                        h.b.go(i);
                        for (w, height) in [(398, 680), (1000, 696), (1600, 900)] {
                            check_game_caption(&mut h, w, height);
                        }
                    }
                }
            }
        }
    }

    fn check_game_caption(h: &mut Home, w: i32, height: i32) {
        let slot = h.grid_slot();
        let layout = h.layout();
        let mut canvas = Canvas::default();
        canvas.cover_size = Some(Size::new(w, height));
        let mut d = Draw::new(&mut canvas, layout.panel, h.palette(), h.now, false);
        library_screen(&mut d, h, slot);
        let t = d.tree;
        let heart = t.nodes.iter().find(|n| n.hit == Hit::Favorite).unwrap();
        assert_eq!(heart.key, h.b.selected().unwrap().key);
        assert_eq!(t.hit(heart.rect.x(), heart.rect.y()), Hit::Favorite);
        for n in &t.nodes {
            if n.hit != Hit::Favorite {
                assert!(!n.rect.intersects(heart.rect), "{n:?} {heart:?}");
            }
            if let Hit::Tile(j) = n.hit {
                assert_eq!(n.rect, layout.tile(j));
                assert_eq!(t.hit(n.rect.x(), n.rect.y()), n.hit);
            }
        }
        let frame = canvas
            .images
            .iter()
            .find(|(image, _)| {
                matches!(
                    image,
                    Image::Surface(Surface::Key {
                        kind: Key::Case { active: true },
                        ..
                    })
                )
            })
            .unwrap()
            .1
            .enlarge(0.8);
        // Follow the art until the heart reaches the square tap target.
        let cell = t.active().unwrap().rect;
        let gap = frame.t - heart.rect.b;
        assert!(
            gap >= 22. && (gap <= 45. || (heart.rect.b - cell.t).abs() < 0.01),
            "{heart:?} {frame:?}"
        );
    }

    #[test]
    fn moving_sideways_from_a_folder_to_a_game_keeps_home_tiles_in_place() {
        let mut h = home(false);
        h.install(example(1, 1, 0), Default::default());
        let game = h.b.games().next().unwrap().key.clone();
        h.b.set_pin(&mut h.prefs, crate::library::shelf::HOME, &game, true);
        h.b.go(0);
        assert!(h.b.selected().unwrap().folder());
        let before = h.layout();
        h.b.focus(&game);
        assert_eq!(h.b.selected().unwrap().key, game);
        let t = tree(&mut h, 0);
        let heart = t
            .nodes
            .iter()
            .find(|n| n.hit == Hit::Favorite)
            .unwrap()
            .rect;
        assert!(heart.valid());
        assert_eq!(t.hit(heart.x(), heart.y()), Hit::Favorite);
        assert!(
            Controls::library(before)
                .rects
                .iter()
                .all(|r| !r.intersects(heart))
        );
        for i in 0..h.b.items_count() {
            assert_eq!(before.tile(i), h.layout().tile(i));
        }
    }

    #[test]
    fn jumping_two_rows_moves_them_together_and_eases_both_ends() {
        let mut h = home(true);
        h.install(example(1, 17, 0), Default::default());
        h.tab("sys0");
        h.set_density(Density::Compact);
        let slot = h.grid_slot();
        let positions = |t: Tree| {
            [0, 6, 12].map(|i| {
                t.nodes
                    .iter()
                    .find(|n| n.hit == Hit::Tile(i))
                    .unwrap()
                    .rect
                    .y()
            })
        };
        let at_rest = positions(tree(&mut h, slot));
        h.b.go(13);
        let start = h.now;
        let mut last = 0.;
        for ms in [0, 16, 64, 96, 128, 174, 190] {
            h.now = start + ms;
            let ys = positions(tree(&mut h, slot));
            let rise = at_rest[0] - ys[0];
            assert!(
                (rise - (at_rest[1] - ys[1])).abs() < 0.01,
                "rows split at {ms} ms"
            );
            assert_eq!(ys[2], at_rest[2]);
            assert!(rise >= last);
            if ms == 16 || ms == 190 {
                assert!(rise - last < 4., "abrupt move at {ms} ms");
            }
            last = rise;
        }
        assert!(last > 70.);
        let settled = positions(tree(&mut h, slot));
        h.key(crate::input::Key::Right, false);
        assert_eq!(h.b.cursor(), 14);
        assert_eq!(positions(tree(&mut h, slot)), settled);
    }

    #[test]
    fn disabling_motion_settles_an_interrupted_slide_without_replaying_it() {
        let mut h = home(true);
        h.tab("sys0");
        let slot = h.grid_slot();
        let tile = |t: &Tree| t.nodes.iter().find(|n| n.hit == Hit::Tile(0)).unwrap().rect;
        let before = tile(&tree(&mut h, slot));
        h.key(crate::input::Key::Down, false);
        assert_eq!(tile(&tree(&mut h, slot)), before);
        h.now += 50;
        let mut canvas = Canvas::default();
        let mut d = Draw::new(&mut canvas, h.panel(), h.palette(), h.now, false);
        library_screen(&mut d, &mut h, slot);
        let after = h.layout().tile(0);
        assert!(after.t < before.t);
        assert_eq!(tile(&d.tree), after);
        assert!(d.tree.nodes.iter().any(|n| n.hit == Hit::Favorite));
        assert_eq!(tile(&tree(&mut h, slot)), after);
    }

    #[test]
    fn moving_the_gap_keeps_touch_and_focus_on_the_painted_rows() {
        let mut h = home(true);
        h.install(example(1, 17, 0), Default::default());
        h.tab("sys0");
        h.set_density(Density::Compact);
        let slot = h.grid_slot();
        let top = |t: &Tree| t.nodes.iter().find(|n| n.hit == Hit::Tile(0)).unwrap().rect;
        let at_rest = top(&tree(&mut h, slot));
        h.b.go(13);
        assert_eq!(top(&tree(&mut h, slot)), at_rest);
        h.now += 60;
        let moving = tree(&mut h, slot);
        assert!(!moving.nodes.iter().any(|n| n.hit == Hit::Favorite));
        let raised = top(&moving);
        assert!(raised.t < at_rest.t);
        let hit = moving.hit(raised.x(), raised.y());
        assert_eq!(hit, Hit::Tile(0));
        assert_eq!(h.activate(hit, Gesture::Tap, false), None);
        assert_eq!(h.b.cursor(), 0);
        assert_eq!(top(&tree(&mut h, slot)), raised);
        h.now += 160;
        let settled = tree(&mut h, slot);
        assert_eq!(top(&settled), at_rest);
        assert!(settled.nodes.iter().any(|n| n.hit == Hit::Favorite));
    }

    #[test]
    fn opening_a_folder_keeps_the_lead_cover_and_caption_but_targets_the_game() {
        let mut h = home(false);
        let mut scan = example(1, 2, 0);
        for (i, game) in scan.games.iter_mut().enumerate() {
            game.art.cover.path = Some(format!("{i}.png").into());
            game.art.hero.path = Some("landscape.jpg".into());
            game.art.logo = Some("logo.png".into());
        }
        h.install(scan, Default::default());
        let side = |h: &Home| {
            let mut canvas = Canvas::default();
            let mut d = Draw::new(&mut canvas, h.panel(), h.palette(), h.now, true);
            draw_grid_side_hero(&mut d, h, h.layout());
            let node = d.tree.nodes.iter().find(|n| n.hit == Hit::Artwork).unwrap();
            assert_eq!(node.key, h.b.highlighted().unwrap().key);
            (canvas.images, canvas.labels)
        };
        let home_art = side(&h);
        h.tab("sys0");
        assert_eq!(side(&h), home_art);
        h.activate(Hit::Artwork, Gesture::Hold, false);
        assert!(!h.b.highlighted().unwrap().hide_logo);
        let predicted = preload::Plan::new(&h).unwrap().images(&h.b);
        h.b.go(1);
        let (images, labels) = side(&h);
        assert_ne!(images, home_art.0);
        assert_eq!(predicted, [images[0].0.clone()]);
        assert_eq!(labels, home_art.1);
    }

    #[test]
    fn layered_grid_helpers_match_library_screen_targets() {
        for dual in [false, true] {
            let mut h = home(dual);
            let mut scan = example(1, 14, 0);
            // A wide selected cover between square neighbors makes the
            // caption body, rather than its tip, determine the clearance.
            scan.games[2].art.cover.path = Some("wide.png".into());
            h.install(scan, Default::default());
            h.tab("sys0");
            h.b.go(2);
            h.refresh_layout();
            h.now += 1000;
            let slot = h.grid_slot();

            let mut canvas = Canvas::default();
            canvas.cover_size = Some(Size::new(1600, 600));
            let mut direct = Draw::new(&mut canvas, h.panels[slot], h.palette(), h.now, true);
            library_screen(&mut direct, &mut h, slot);
            let expected = direct.tree;
            let now = h.now;
            let layout = prepare_stationary_grid(&mut h, slot, now, true).expect("stationary grid");
            let panel = h.panels[slot];
            let start = h.b.page_index() * layout.capacity();
            let end = h.b.items_count().min(start + layout.capacity());
            let active = h.b.cursor();

            let mut d = Draw::new(&mut canvas, panel, h.palette(), h.now, true);
            draw_grid_side_hero(&mut d, &h, layout);
            draw_grid_header(&mut d, &h, layout);
            let mut tops = Vec::new();
            for i in start..end {
                tops.push(draw_grid_tile(&mut d, &h, layout, i, i == active));
                let node = grid_tile_node(&h, layout, i, i == active).unwrap();
                let drawn = d.tree.nodes.iter().find(|n| n.hit == Hit::Tile(i)).unwrap();
                assert_eq!(node.hit, drawn.hit);
                assert_eq!(node.rect, drawn.rect);
                assert_eq!(node.selected, drawn.selected);
                assert_eq!(node.key, drawn.key);
            }
            let neighbor = neighbor_row_top(&h, layout, tops.iter().copied());
            assert!(neighbor < tops[active - start]);
            assert!((neighbor - layout.tile(active).t - Panel::CAPTION_TIP).abs() < 0.01);
            let row_top = neighbor.min(tops[active - start]);
            draw_grid_dock(&mut d, &h, layout);
            draw_grid_caption(&mut d, &h, layout, row_top);
            let bounds = caption_bounds(&mut d, &h, layout, row_top);
            let heart = d
                .tree
                .nodes
                .iter()
                .find(|node| node.hit == Hit::Favorite)
                .unwrap()
                .rect;
            assert_eq!(heart.intersection(bounds), heart);

            assert_eq!(d.tree.pages, expected.pages);
            assert_eq!(d.tree.nodes.len(), expected.nodes.len());
            for want in &expected.nodes {
                let got = d
                    .tree
                    .nodes
                    .iter()
                    .find(|n| n.hit == want.hit)
                    .unwrap_or_else(|| panic!("missing hit {:?} (dual={dual})", want.hit));
                assert_eq!(got.rect, want.rect, "rect mismatch for {:?}", want.hit);
                assert_eq!(
                    got.selected, want.selected,
                    "selected mismatch for {:?}",
                    want.hit
                );
            }
        }
    }

    #[test]
    fn settings_folder_uses_folder_sheet_heading_and_corner_cue() {
        let mut h = home(true);
        h.tab(crate::library::shelf::SETTINGS);
        let layout = h.layout();
        let sheet = layout
            .folder
            .expect("Settings should open in a folder sheet");
        let slot = h.grid_slot();
        let mut canvas = Canvas::default();
        let mut d = Draw::new(&mut canvas, h.panels[slot], h.palette(), h.now, false);
        library_screen(&mut d, &mut h, slot);
        assert!(canvas.labels.iter().any(|label| label == "Settings"));
        let cue = canvas
            .images
            .iter()
            .find(|(img, _)| *img == Image::Glyph("dots-three-bold".into()))
            .expect("Settings folder should show Y controller cue")
            .1;
        assert!(sheet.contains(cue.x(), cue.y()));
        assert_eq!(h.activate(Hit::Shade, Gesture::Tap, false), None);
        assert!(h.b.home());
    }
}
