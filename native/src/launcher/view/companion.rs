use super::*;
use crate::launcher::companion::light::{IDLE_DIM_MS, ShadeInput};
use crate::launcher::companion::manual::ManualPageState;
use crate::{
    launcher::{companion::*, home::Home},
    library::entry::Entry,
    sessions,
};

const HEADER: f32 = 118.;
fn info_label(e: &Entry) -> &'static str {
    match (e.art.manual.is_some(), e.rom().is_some()) {
        (true, true) => "Game info and manual",
        (true, false) => "Info and manual",
        (false, true) => "Game info",
        (false, false) => "App info",
    }
}
struct HeaderAction {
    node: Node,
    icon: &'static str,
    size: f32,
    color: Color,
}
fn header_item(d: &mut Draw, action: HeaderAction) {
    let zone = action.node.rect;
    d.glyph(action.icon, zone.x(), zone.y(), action.size, action.color);
    d.node(action.node);
}
fn header(d: &mut Draw, h: &Home) {
    let p = d.p;
    let w = d.panel.w;
    let left = Rect::new(15., 0., 156., HEADER);
    header_item(
        d,
        HeaderAction {
            node: Node::new(Hit::Companion(CompanionButton::Home), left, "Home")
                .hold("Session options"),
            icon: "house-simple",
            size: 58.,
            color: p.ink,
        },
    );
    let right = w - 20.;
    let end = right - 388.;
    let sun = Rect::new(end - 256., 0., end - 128., HEADER);
    let moon = Rect::new(sun.r, 0., end, HEADER);
    header_item(
        d,
        HeaderAction {
            node: Node::new(
                Hit::Companion(CompanionButton::Brightness),
                sun,
                "Brightness",
            ),
            icon: "sun-duotone",
            size: 65.,
            color: p.star_gold,
        },
    );
    d.divider(moon.l, moon.y(), 34.);
    header_item(
        d,
        HeaderAction {
            node: Node::new(
                Hit::Companion(CompanionButton::Blank),
                moon,
                "Blank lower screen",
            ),
            icon: "moon-stars-duotone",
            size: 58.,
            color: p.toolbar[5],
        },
    );
    d.heading("Now playing", Rect::new(left.r, 0., sun.l, HEADER));
    let quick = Rect::new(end, 0., right, HEADER);
    d.quick_status(Hit::Companion(CompanionButton::Quick), quick, &h.hw, false);
}
fn subheader(d: &mut Draw, h: &Home, e: &Entry, overlay: Overlay) {
    let p = d.p;
    let w = d.panel.w;
    let title = if overlay == Overlay::Drawer {
        "Apps"
    } else {
        &e.title
    };
    let back = Rect::new(15., 0., 150., HEADER);
    let prompt = match overlay {
        Overlay::Drawer => "Close apps",
        Overlay::Manual => "Close manual",
        _ => "Close game info",
    };
    header_item(
        d,
        HeaderAction {
            node: Node::new(Hit::Companion(CompanionButton::Close), back, prompt),
            icon: "arrow-left-bold",
            size: 58.,
            color: p.ink,
        },
    );
    let tabs = overlay != Overlay::Drawer && e.art.manual.is_some();
    let title_zone = Rect::new(back.r, 0., w - if tabs { 488. } else { 430. }, HEADER);
    d.heading(title, title_zone);
    d.node(Node::new(Hit::None, title_zone, title).kind(NodeKind::Text));
    if tabs {
        for (i, (label, selected)) in [
            ("Info", overlay == Overlay::Info),
            ("Manual", overlay == Overlay::Manual),
        ]
        .into_iter()
        .enumerate()
        {
            let tab = Rect::centered(w - 370. + i as f32 * 228., HEADER * 0.5, 206., 84.);
            d.pearl_key(
                tab,
                label,
                36.,
                KeyState {
                    pressed: h.focus.pressed == Hit::Tab(i),
                    selected,
                    tone: KeyTone::Neutral,
                },
            );
            d.node(
                Node::new(
                    Hit::Tab(i),
                    tab,
                    if i == 0 { "Game info" } else { "Manual" },
                )
                .selected(selected),
            );
        }
    } else {
        d.status_icons(Rect::new(w - 408., 0., w - 20., HEADER), &h.hw, false);
    }
}
fn tray(d: &mut Draw, h: &Home, e: &Entry, playing: bool) {
    let n = h.b.tray_keys().len();
    if n == 0 && !playing {
        return;
    }
    let panel = d.panel;
    d.shelf();
    let y = (panel.h + panel.dock()) * 0.5;
    let mut end = panel.w - 22.;
    if playing {
        let width = if n == 0 { 310. } else { panel.pick(278., 197.) };
        let start = if n == 0 {
            panel.w * 0.5 - width - 13.
        } else {
            end - 2. * width - 26.
        };
        for (i, (id, title, label)) in [
            (CompanionButton::Apps, "Apps", "Apps"),
            (
                CompanionButton::Info,
                if e.art.manual.is_some() {
                    "Manual"
                } else {
                    "Info"
                },
                info_label(e),
            ),
        ]
        .into_iter()
        .enumerate()
        {
            let rect = Rect::centered(
                start + width * 0.5 + i as f32 * (width + 26.),
                y,
                width,
                88.,
            );
            let hit = Hit::Companion(id);
            d.pearl_key(rect, title, 41., KeyState::touch(h.focus.pressed == hit));
            d.node(Node::new(hit, rect, label));
        }
        if n == 0 {
            return;
        }
        end = start - 26.;
        d.divider(end + 8., y, 65.);
    }
    let step = ((end - 22.) / n as f32).min(147.);
    let start = (22. + end - step * n as f32) * 0.5;
    for i in 0..n {
        let x = start + (i as f32 + 0.5) * step;
        let rect = Rect::square(x, y, (step * 0.8).min(105.));
        dock::draw_tray_pin(
            d,
            h,
            i,
            rect,
            Rect::centered(x, y, step, 126.),
            dock::TrayPin::Companion,
        );
    }
}
fn playing_hero_banner(d: &mut Draw, e: &Entry, area: Rect, summary_width: f32) -> (f32, f32) {
    let (p, w, bottom) = (d.p, area.r, area.b);
    if e.rom().is_some()
        && let Some(img) = d.hero_image(e)
        && d.cover(&img, area, 0.)
    {
        d.gradient(
            area,
            0.,
            &[
                alpha(p.canvas, 0),
                alpha(p.canvas, 54),
                alpha(p.canvas, 232),
                p.canvas,
            ],
        );
        let thumb = Rect::square(172., bottom - 181., 228.);
        d.tile(e, thumb, false, false);
        let start = thumb.r + 42.;
        d.fit(
            e.platform(),
            (start, bottom - 211.),
            TextStyle::bold(35., p.accent_ink, Align::Left),
            w - start - 45.,
        );
        d.fit(
            &e.title,
            (start, bottom - 133.),
            TextStyle::bold(61., p.ink, Align::Left),
            w - start - 45.,
        );
        (start, bottom - 65.)
    } else {
        let edge = (area.h() * 0.44).min(325.);
        let y = area.t + area.h() * 0.40;
        d.tile(e, Rect::square(w / 2., y, edge), false, false);
        d.fit(
            &e.title,
            (w / 2., y + edge * 0.5 + 88.),
            TextStyle::bold(60., p.ink, Align::Center),
            w - 115.,
        );
        (
            (w - summary_width) * 0.5,
            (y + edge * 0.5 + 161.).min(bottom - 38.),
        )
    }
}
fn playing_trophy_progress(
    d: &mut Draw,
    e: &Entry,
    area: Rect,
    score: crate::services::achievements::progress::Score,
    start: f32,
    y: f32,
) {
    let p = d.p;
    d.glyph("trophy-fill", start, y, 47., p.star_gold);
    d.fit(
        &format!("{} / {}", score.earned, score.total),
        (start + 39., y + 10.),
        TextStyle::bold(34., p.ink, Align::Left),
        240.,
    );
    let bar = Rect::new(start + 39., y + 23., start + 230., y + 29.);
    let fraction = if score.total > 0 {
        score.earned as f32 / score.total as f32
    } else {
        0.
    };
    d.progress_bar(bar, bar.w() * fraction, p.hairline, p.star_gold, None);
    d.node(
        Node::new(
            Hit::Companion(CompanionButton::Badges),
            Rect::new(start - 42., y - 51., bar.r + 18., y + 51.).intersection(area),
            format!("Achievements, {} of {} earned", score.earned, score.total),
        )
        .key(&e.key),
    );
}
fn playing(d: &mut Draw, h: &Home, c: &Companion, e: &Entry) {
    let p = d.p;
    let w = d.panel.w;
    let bottom = d.panel.dock();
    let area = Rect::new(0., HEADER, w, bottom);
    let elapsed = c.elapsed(d.now);
    let time = sessions::elapsed(elapsed);
    let score = h.book.score(&e.key);
    let score_w = if score.is_some() { 362. } else { 0. };
    let time_width = d.width(&time, 38.);
    let (x, y) = playing_hero_banner(d, e, area, time_width + 59. + score_w);
    d.glyph("timer-duotone", x + 22., y, 46., p.accent);
    d.fit(
        &time,
        (x + 58., y + 13.),
        TextStyle::bold(38., p.ink, Align::Left),
        350.,
    );
    let summary = format!("Playing {}, elapsed {time}", tiles::entry_label(e));
    d.node(
        Node::new(Hit::None, area.inset(24.), summary)
            .kind(NodeKind::Text)
            .key("playing"),
    );
    if let Some(score) = score {
        playing_trophy_progress(d, e, area, score, x + 117. + time_width, y);
    }
    d.after((1000 - elapsed % 1000) as u32);
    header(d, h);
    tray(d, h, e, true);
}
fn drawer(d: &mut Draw, h: &Home, c: &mut Companion, e: &Entry) {
    let keys = h.b.app_keys();
    let len = keys.len();
    let layout = h.drawer_layout();
    let capacity = layout.capacity();
    let count = len.div_ceil(capacity).max(1);
    // Gestures must start from the page still visible after a resize or removal.
    c.drawer.page = c.drawer.page.min(count - 1);
    let current = c.drawer.page;
    let w = d.panel.w;
    let y = d.panel.dock() - d.panel.pick(51., 48.);
    let area = Rect::new(0., HEADER, w, y - 36.);
    let parent = d.node(
        Node::new(Hit::List, area, "Apps")
            .kind(NodeKind::Grid)
            .scroll(current > 0, current + 1 < count),
    );
    if len == 0 {
        d.center("No apps available", area.x(), area.y(), 42., d.p.muted);
    }
    d.sliding_pages(&c.drawer.swipe, current, count, |d, page| {
        let columns = layout.grid.columns as usize;
        for (i, key) in keys.iter().enumerate().skip(page * capacity).take(capacity) {
            let Some(app) = h.b.entry(key) else {
                continue;
            };
            let rect = layout.tile(i);
            let hit = Hit::App(i);
            d.tile(app, rect, hit == h.focus.pressed, false);
            d.node(
                Node::new(hit, rect, tiles::entry_label(app))
                    .parent(parent)
                    .key(key.clone())
                    .hold("Favorite options")
                    .cell(i % capacity / columns, i % columns),
            );
        }
    });
    d.page_dots(w * 0.5, y, current, count);
    tray(d, h, e, false);
}
fn info(d: &mut Draw, h: &Home, c: &mut Companion, e: &Entry) {
    let body = Rect::new(50., HEADER + 18., d.panel.w - 50., d.panel.h - 40.);
    let box_art = Rect::new(body.l + 30., body.t + 54., body.l + 320., body.t + 465.);
    let area = Rect::new(box_art.r + 72., body.t, body.r - 30., body.b);
    let elapsed = c.elapsed(d.now);
    let copy = info::GameInfo::build(
        d,
        e,
        area.w(),
        info::facts(e).as_deref(),
        info::InfoContext::Companion { home: h, elapsed },
    );
    let height = copy.height + 32.;
    c.info_max = (height - body.h()).max(0.);
    c.info_scroll = c.info_scroll.clamp(0., c.info_max);
    let mut node = Node::new(Hit::Scroll, body, &copy.text).kind(NodeKind::Text);
    if c.info_max > 0. {
        node = node.scroll(c.info_scroll > 0., c.info_scroll < c.info_max);
    }
    d.node(node);
    d.save();
    d.clip(area, 0.);
    copy.draw(d, area, area.t - c.info_scroll);
    d.restore();
    d.tile(
        e,
        Rect::square(box_art.x(), box_art.y(), 290.),
        false,
        false,
    );
    if c.info_max > 0. {
        widgets::scrollbar(
            d,
            Rect::new(body.r + 4., body.t, body.r + 12., body.b),
            c.info_scroll / c.info_max,
            body.h() / height,
        );
    }
    d.after(1000);
}
fn manual(d: &mut Draw, c: &mut Companion, e: &Entry) {
    let Some(path) = e.art.manual.as_ref() else {
        return;
    };
    let m = &mut c.manual;
    let w = d.panel.w;
    let p = d.p;
    m.viewport = Rect::new(28., HEADER + 14., w - 28., d.panel.dock() - 14.);
    let r = m.viewport;
    if m.total == 0 {
        let state = if m.state == ManualPageState::Error {
            "Couldn’t open this manual"
        } else {
            "Opening manual…"
        };
        d.center(state, r.x(), r.y(), 35., p.ink);
        d.node(Node::new(Hit::None, r, state).kind(NodeKind::Text));
        return;
    }
    let image = if path
        .extension()
        .is_some_and(|s| s.eq_ignore_ascii_case("pdf"))
    {
        let viewport = (r.w() * d.panel.scale).max(1024.) as u16;
        Image::Pdf(path.clone(), m.page, viewport)
    } else {
        Image::File(path.clone(), 3072)
    };
    let page = format!("Page {} / {}", m.page + 1, m.total);
    manual_page(d, m, &image);
    d.node(
        Node::new(Hit::Manual, r, &page)
            .kind(NodeKind::Image)
            .scroll(m.page > 0, m.page + 1 < m.total),
    );
    manual_toolbar(d, m, &page);
}
fn manual_page(d: &mut Draw, m: &mut manual::Manual, image: &Image) {
    let r = m.viewport;
    let p = d.p;
    if let Some(size) = d.request_image(image) {
        m.state = ManualPageState::Displayed(m.page);
        m.fitted = r.fit(size.w, size.h);
        m.bound();
        d.save();
        d.clip(r, 0.);
        d.image(
            image,
            m.fitted.enlarge(m.zoom).offset(m.pan.0, m.pan.1),
            WHITE,
        );
        d.restore();
    } else {
        let state = if d.painter.failed(image) {
            m.state = ManualPageState::Error;
            "Couldn’t load this page"
        } else {
            m.state = ManualPageState::Loading;
            "Loading page…"
        };
        d.center(state, r.x(), r.y(), 34., p.muted);
        d.node(
            Node::new(Hit::None, Rect::centered(r.x(), r.y(), r.w(), 64.), state)
                .kind(NodeKind::Text),
        );
    }
}
fn manual_toolbar(d: &mut Draw, m: &manual::Manual, page: &str) {
    let w = d.panel.w;
    let p = d.p;
    d.shelf();
    let y = (d.panel.h + d.panel.dock()) * 0.5;
    let step = d.panel.pick(324., 279.);
    let mut x = w - 30. - step * 2.5;
    d.fit(
        page,
        (48., y + 14.),
        TextStyle::bold(39., p.ink, Align::Left),
        x - step * 0.5 - 75.,
    );
    for (title, label, hit, enabled) in [
        ("Previous", "Previous page", Hit::Page(-1), m.page > 0),
        (
            if m.zoom > 1.05 { "Fit page" } else { "Zoom in" },
            "Zoom",
            Hit::Companion(CompanionButton::Zoom),
            true,
        ),
        ("Next", "Next page", Hit::Page(1), m.page + 1 < m.total),
    ] {
        let zone = Rect::centered(x, y, step - 22., 86.);
        let key = d.key_base(zone, false);
        d.fit(
            title,
            (x, key.y() + 13.),
            TextStyle::bold(38., if enabled { p.ink } else { p.muted }, Align::Center),
            key.w() - 26.,
        );
        d.node(
            Node::new(
                hit,
                zone,
                if hit == Hit::Companion(CompanionButton::Zoom) {
                    title
                } else {
                    label
                },
            )
            .enabled(enabled),
        );
        x += step;
    }
}
pub fn draw(d: &mut Draw, h: &Home, c: &mut Companion, modal: bool) {
    // The game retains controller focus, including while a sheet is open.
    d.controller = false;
    let screen = d.panel.screen();
    if c.blank {
        d.fill(screen, 0xff000000);
        d.node(Node::new(
            Hit::Companion(CompanionButton::Blank),
            screen,
            "Wake lower screen",
        ));
        return;
    }
    d.background(h, false);
    if modal {
        return;
    }
    let Some(e) = h.b.entry(&c.key) else {
        return;
    };
    if c.drawer.swipe.tick(d.panel.w, d.now) {
        d.animate();
    }
    if c.drawer.pull != 0. {
        playing(d, h, c, e);
        let offset = if c.overlay == Overlay::Playing {
            d.panel.h + c.drawer.pull
        } else {
            c.drawer.pull
        };
        d.local(0., offset, 1.);
        d.background(h, false);
        subheader(d, h, e, Overlay::Drawer);
        drawer(d, h, c, e);
        d.restore();
        d.tree = Tree::default();
    } else {
        match c.overlay {
            Overlay::Playing => playing(d, h, c, e),
            Overlay::Drawer => {
                subheader(d, h, e, c.overlay);
                drawer(d, h, c, e);
            }
            Overlay::Info => {
                subheader(d, h, e, c.overlay);
                info(d, h, c, e);
            }
            Overlay::Manual => {
                subheader(d, h, e, c.overlay);
                manual(d, c, e);
            }
        }
    }
    let dim = h.prefs.flag("dimCompanion", true);
    let reading = c.reading(modal);
    let shade = c.light.shade(
        d.now,
        ShadeInput {
            dim,
            blank: false,
            reading,
        },
    );
    if shade > 0 {
        d.fill(screen, alpha(0xff000000, shade));
    } else if dim && !reading {
        d.after((c.light.awake_until_ms - d.now).clamp(1, IDLE_DIM_MS) as u32);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{home, render};
    #[test]
    fn manual_retries_failed_pages_and_only_remembers_displayed_frames() {
        struct Page(Result<Option<Size>, ()>);
        impl Painter for Page {
            fn draw(&mut self, _: Op) {}
            fn measure(&mut self, _: &str, _: f32, _: Weight) -> f32 {
                0.
            }
            fn request(&mut self, _: &Image) -> Option<Size> {
                self.0.ok().flatten()
            }
            fn failed(&self, _: &Image) -> bool {
                self.0.is_err()
            }
        }
        let mut h = home(true);
        let mut entry = crate::testing::example(1, 1, 0).games.remove(0);
        entry.art.manual = Some("manual.pdf".into());
        let mut c = Companion::default();
        c.manual.open(&h.prefs, &entry.key, 2);
        c.manual.step(1);
        for (result, expected) in [
            (Ok(None), ManualPageState::Loading),
            (Err(()), ManualPageState::Error),
            (Ok(Some(Size::new(512, 512))), ManualPageState::Displayed(1)),
        ] {
            let mut page = Page(result);
            let mut d = Draw::new(&mut page, h.panel(), h.palette(), h.now, true);
            manual(&mut d, &mut c, &entry);
            assert_eq!(c.manual.state, expected);
            assert_eq!(
                c.manual.remember(&mut h.prefs, &entry.key).is_some(),
                matches!(expected, ManualPageState::Displayed(_))
            );
        }
    }

    #[test]
    fn app_drawer_pans_without_publishing_controls_behind_it() {
        let mut h = home(true);
        let mut c = Companion {
            key: h.b.app_keys()[0].clone(),
            ..Default::default()
        };
        let panel = h.panel();
        let frame = |h: &Home, c: &mut Companion| {
            render(panel, h.palette(), h.now, |d| draw(d, h, c, false))
        };
        c.drawer.slide(false, 60., -panel.h, panel.h);
        assert_eq!(c.drawer.finish_pull(panel.h, Some(-1300.)), None);
        c.drawer
            .slide(false, panel.h * 0.8, -panel.h * 0.6, panel.h);
        assert!(
            !frame(&h, &mut c)
                .nodes
                .iter()
                .any(|n| matches!(n.hit, Hit::App(_)))
        );
        assert_eq!(c.drawer.finish_pull(panel.h, None), None);
        c.drawer
            .slide(false, panel.h * 0.8, -panel.h * 0.18, panel.h);
        assert_eq!(c.drawer.finish_pull(panel.h, Some(-1300.)), Some(true));
        c.hit(&mut h, Hit::Companion(CompanionButton::Apps), Gesture::Tap);
        c.drawer.swipe.drag(panel.w, -0.6 * panel.w);
        let app = |h: &Home, c: &mut Companion| {
            frame(h, c)
                .nodes
                .into_iter()
                .find(|n| matches!(n.hit, Hit::App(_)))
        };
        assert!(app(&h, &mut c).is_none());
        c.drawer
            .finish_swipe(crate::launcher::interaction::SwipeRelease {
                width: panel.w,
                count: c.drawer_pages(&h),
                velocity: Some(0.),
                now_ms: h.now,
                motion: true,
            });
        assert_eq!(c.drawer.page, 1);
        let capacity = h.drawer_layout().capacity();
        for _ in 0..4 {
            h.now += 16;
            assert!(app(&h, &mut c).is_none());
            assert_eq!(
                c.hit(&mut h, Hit::App(capacity), Gesture::Tap),
                Action::None
            );
        }
        h.now += 500;
        let target = app(&h, &mut c).unwrap();
        assert_eq!(target.hit, Hit::App(capacity));
        assert_eq!(
            c.hit(&mut h, target.hit, Gesture::Tap),
            Action::Shortcut(target.key)
        );
        c.drawer.slide(true, 200., panel.h * 0.6, panel.h);
        assert!(app(&h, &mut c).is_none());
        assert_eq!(c.drawer.finish_pull(panel.h, Some(0.)), Some(false));
    }

    #[test]
    fn score_checks_run_only_for_visible_progress_once_a_minute() {
        let mut c = Companion {
            start: 10_000,
            ..Default::default()
        };
        assert!(!c.score_due(69_999, false));
        assert!(c.score_due(70_000, false));
        c.last_score = 70_001;
        assert!(!c.score_due(130_000, false));
        assert!(!c.score_due(130_001, true));
        c.blank = true;
        assert!(!c.score_due(130_001, false));
        c.blank = false;
        c.overlay = Overlay::Drawer;
        assert!(!c.score_due(130_001, false));
        c.close();
        assert!(c.score_due(130_001, false));
    }
    #[test]
    fn only_a_matched_title_exposes_the_trophy_and_its_progress() {
        let mut h = home(true);
        let key = h.b.games().next().unwrap().key.clone();
        let mut c = Companion {
            key: key.clone(),
            ..Default::default()
        };
        let frame = |h: &Home, c: &mut Companion| {
            render(h.panel(), h.palette(), h.now, |d| draw(d, h, c, false))
        };
        let trophy = Hit::Companion(CompanionButton::Badges);
        assert!(!frame(&h, &mut c).nodes.iter().any(|n| n.hit == trophy));
        h.info.account = "Player".into();
        h.book.sets.set(key, 42);
        h.book.sets.set("total/42", 10);
        h.book.earned.set("game/42", 3);
        let tree = frame(&h, &mut c);
        let n = tree.nodes.iter().find(|n| n.hit == trophy).unwrap();
        assert!(n.label.contains("3 of 10"));
        assert_eq!(tree.hit(n.rect.l + 42., n.rect.y()), trophy);
        assert_eq!(c.hit(&mut h, n.hit, Gesture::Tap), Action::Badges);
    }

    #[test]
    fn companion_hides_inactive_surfaces_and_uses_native_slider_semantics() {
        let mut h = home(true);
        let mut c = Companion {
            key: h.b.app_keys()[0].clone(),
            ..Default::default()
        };
        let frame = |h: &Home, c: &mut Companion| {
            render(h.panel(), h.palette(), 700, |d| draw(d, h, c, false))
        };
        let tree = frame(&h, &mut c);
        let actions = tree
            .nodes
            .iter()
            .filter(|n| matches!(n.hit, Hit::Companion(_)))
            .collect::<Vec<_>>();
        assert_eq!(actions.len(), 6);
        for (i, a) in actions.iter().enumerate() {
            assert!(
                actions
                    .iter()
                    .skip(i + 1)
                    .all(|b| !b.rect.intersects(a.rect))
            );
        }
        use crate::launcher::panels::{Sheets, quick};
        let Action::Quick(source) = c.hit(
            &mut h,
            Hit::Companion(CompanionButton::Brightness),
            Gesture::Tap,
        ) else {
            panic!("Brightness must open Quick controls")
        };
        let mut sheets = Sheets::default();
        let sheet = quick::sheet(&h, source);
        sheets.push(&mut h, sheet);
        let t = render(h.panel(), h.palette(), 700, |d| {
            sheets.draw(&h, d, h.grid_slot())
        });
        assert_eq!(t.active().unwrap().hit, Hit::Slider(1));
        assert_eq!(t.nodes.iter().filter(|n| n.slider().is_some()).count(), 2);
        let moon = actions
            .iter()
            .find(|n| n.hit == Hit::Companion(CompanionButton::Blank))
            .unwrap()
            .rect;
        assert!(!matches!(t.hit(moon.x(), moon.y()), Hit::Slider(_)));
        assert_eq!(
            frame(&h, &mut c).hit(moon.x(), moon.y()),
            Hit::Companion(CompanionButton::Blank)
        );
        c.hit(&mut h, Hit::Companion(CompanionButton::Blank), Gesture::Tap);
        let t = frame(&h, &mut c);
        assert_eq!(t.nodes.len(), 1);
        assert_eq!(t.nodes[0].label, "Wake lower screen");
        c.hit(&mut h, Hit::Companion(CompanionButton::Blank), Gesture::Tap);
        assert!(frame(&h, &mut c).nodes.iter().any(|n| n.label == "Apps"));
    }
}
