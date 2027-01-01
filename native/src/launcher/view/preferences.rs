use super::*;
use crate::launcher::{
    home::Home,
    pages::{self, Action, Page, Pages},
};

impl Pages {
    pub fn draw(&self, h: &mut Home, d: &mut Draw, slot: usize) {
        d.language = crate::launcher::language::effective(&h.prefs);
        let Some(page) = self.page() else {
            return;
        };
        let upper = slot != h.grid_slot();
        if upper {
            d.background(h, true);
            let theme = self.item().and_then(|item| item.theme).map(|i| &THEMES[i]);
            d.with_palette(theme.unwrap_or(d.p), |d| {
                if theme.is_some() {
                    d.backdrop(true);
                }
                let over_photo = self.preview(h, d, page);
                if over_photo {
                    hero::Stage::shade_header(d);
                }
                d.upper_status(h, Some(page.title()), over_photo);
            });
        } else {
            if page == Page::Library {
                d.background(h, false);
            } else {
                let foreground = std::mem::replace(&mut d.show_focus, false);
                home::library_screen(d, h, slot);
                d.show_focus = foreground;
            }
            if d.show_focus {
                self.choices(h, d, page);
            }
        }
    }
    fn preview(&self, h: &Home, d: &mut Draw, page: Page) -> bool {
        let panel = d.panel;
        let x = panel.w * 0.5;
        let y = panel.h * 0.405;
        let item = self.item();
        let (label, icon) = item.map_or(("Controls", "game-controller-fill"), |it| {
            (it.name.as_str(), it.icon)
        });
        let mut detail = item.map_or_else(String::new, |i| i.hint.clone());
        if detail.is_empty() {
            detail = match item.map(|i| &i.action) {
                Some(Action::Section(Page::Controls)) | None => h.hw.controllers(),
                Some(Action::Link(pages::Link::Update)) => {
                    if h.info.update.is_empty() {
                        format!(
                            "KiraKira {}  ·  Systematic icons by baxysquare  ·  MIT",
                            h.version
                        )
                    } else {
                        h.info.update.clone()
                    }
                }
                Some(Action::Show(key)) => {
                    h.b.entry(key).map_or_else(String::new, |e| e.count_label())
                }
                Some(Action::Link(pages::Link::Sync)) => h.info.achievement_status.clone(),
                Some(Action::Link(pages::Link::Scrape)) => h.info.scrape_status.clone(),
                Some(Action::Mode) => pages::MODE_NAMES[pages::mode(h)].into(),
                Some(Action::Density) => h.density.label().into(),
                Some(Action::Route(crate::launcher::home::Route::Quick)) => h.hw.summary(),
                _ => item.map_or_else(String::new, |i| {
                    i.checked.map_or_else(
                        || i.value.clone(),
                        |on| if on { "On".into() } else { "Off".into() },
                    )
                }),
            };
        }
        let s = panel.pick(326., 278.);
        let rect = Rect::square(x, y, s);
        let over_photo = if let Some(Action::Show(key)) = item.map(|i| &i.action)
            && let Some(e) = h.b.entry(key)
        {
            let photo = hero::title_art(d, e);
            d.tree.nodes.clear();
            photo
        } else {
            if home::seasonal_effects(h) {
                d.particles(panel.below_header(), home::SEASONAL_PARTICLE_COUNT);
            }
            if let Some(Action::Link(pages::Link::Prompt(pages::Prompt::Wallpaper(upper)))) =
                item.map(|i| &i.action)
                && let Some(path) = &h.wallpapers[usize::from(*upper)]
            {
                d.cover(
                    &Image::File(path.clone(), 2048),
                    Rect::centered(x, y, s * 1.8, s),
                    38.,
                );
            } else {
                d.glow_tile(rect);
                d.glass(rect, true);
                d.emblem(icon, rect.enlarge(0.895), widgets::tone(d.p, icon));
                if let Some(i) = item.and_then(|i| i.theme) {
                    d.swatch(&THEMES[i], x + 93., y + s * 0.38, 27.);
                }
            }
            let title = y + s * 0.86;
            d.fit(
                label,
                (x, title),
                TextStyle::bold(76., d.p.ink, Align::Center),
                panel.w - 210.,
            );
            d.fit(
                &detail,
                (x, title + 86.),
                TextStyle::bold(43., d.p.muted, Align::Center),
                panel.w - 230.,
            );
            if !h.info.account.is_empty()
                && matches!(
                    item.map(|i| &i.action),
                    Some(Action::Section(Page::Achievements) | Action::Link(pages::Link::Sync))
                )
            {
                for (n, line) in h.book.recent().into_iter().enumerate() {
                    let top = title + 166. + n as f32 * 53.;
                    if top < panel.h - 25. {
                        d.fit(
                            &line,
                            (x, top),
                            TextStyle::bold(34., d.p.muted, Align::Center),
                            panel.w - 270.,
                        );
                        detail.push_str(", ");
                        detail.push_str(&line);
                    }
                }
            }
            false
        };
        d.node(
            Node::new(
                Hit::None,
                panel.below_header(),
                format!("{label}, {}, {detail}", page.title()),
            )
            .kind(NodeKind::Text),
        );
        over_photo
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{example, home, render, screen};

    #[test]
    fn preview_restores_the_active_palette_after_drawing_the_upper_screen() {
        let mut h = home(true);
        let mut pages = Pages::default();
        let palette = h.palette();
        pages.enter(
            &mut h,
            if palette.dark {
                Page::Light
            } else {
                Page::Dark
            },
        );
        assert_ne!(THEMES[pages.item().unwrap().theme.unwrap()].id, palette.id);
        let upper = 1 - h.grid_slot();
        render(h.panels[upper], palette, h.now, |d| {
            pages.draw(&mut h, d, upper);
            assert_eq!(d.p.id, palette.id);
        });
    }
    #[test]
    fn tapping_a_segment_selects_that_value_even_when_already_active() {
        let mut h = home(false);
        let mut pages = Pages::default();
        pages.enter(&mut h, Page::Appearance);
        for mode in [2, 2, 0, 1] {
            let tree = render(h.panel(), h.palette(), h.now, |d| pages.draw(&mut h, d, 0));
            let label = format!("Mode, {}", pages::MODE_NAMES[mode]);
            let rect = tree.nodes.iter().find(|n| n.label == label).unwrap().rect;
            let hit = tree.hit(rect.x(), rect.y());
            pages.hit(&mut h, hit, Gesture::Tap);
            assert_eq!(pages::mode(&h), mode);
        }
    }

    #[test]
    fn appearance_keeps_the_confirm_target_visible_on_a_shorter_screen() {
        let mut h = home(false);
        let mut pages = Pages::default();
        h.attach([screen(1280, 800); 2], false);
        pages.enter(&mut h, Page::Appearance);
        let i = pages
            .items
            .iter()
            .position(|item| item.name == "Haptic feedback")
            .unwrap();
        pages.focus(&h, i);
        h.attach([screen(1280, 720); 2], false);
        pages.refresh(&h);
        let t = render(h.panel(), h.palette(), h.now, |d| pages.draw(&mut h, d, 0));
        assert_eq!(t.active().unwrap().hit, Hit::Settings(i));
        pages.key(&mut h, crate::input::Key::Confirm);
        assert!(!h.prefs.flag("appearance.haptics", true));
    }

    #[test]
    fn library_fits_all_six_rows_while_scanning_and_changing_order() {
        for (w, height, dual) in [(1280, 960, false), (1920, 1080, false), (1280, 960, true)] {
            let mut h = home(dual);
            h.attach([screen(w, height), screen(1280, 960)], dual);
            h.install(example(1, 12, 0), Default::default());
            let mut pages = Pages::default();
            pages.enter(&mut h, Page::Library);
            let slot = h.grid_slot();
            let draw = |pages: &Pages, h: &mut Home| {
                render(h.panel(), h.palette(), h.now, |d| pages.draw(h, d, slot))
            };
            let tree = draw(&pages, &mut h);
            let header = tree
                .nodes
                .iter()
                .find(|n| n.label == "Library" && n.hit == Hit::None)
                .unwrap();
            let summary = tree
                .nodes
                .iter()
                .find(|n| n.label == "12 games  ·  1 system")
                .unwrap();
            assert_eq!(summary.rect.y(), header.rect.y());
            assert!(!summary.rect.intersects(header.rect));
            let last = tree
                .nodes
                .iter()
                .find(|n| n.label == "Download artwork")
                .unwrap();
            assert_eq!(last.hit, Hit::Settings(5));
            assert!(tree.nodes.iter().all(|n| n.scroll_actions().is_none()));
            for delta in [-1, 1] {
                let arrow = tree
                    .nodes
                    .iter()
                    .find(|n| n.hit == Hit::Cycle(1, delta))
                    .unwrap();
                let hit = draw(&pages, &mut h).hit(arrow.rect.x(), arrow.rect.y());
                assert_eq!(hit, arrow.hit);
                pages.hit(&mut h, hit, Gesture::Tap);
                assert_eq!(
                    h.b.order().label(),
                    if delta < 0 { "Most played" } else { "Title" }
                );
            }
            h.reading = true;
            pages.focus(&h, 5);
            let scanning = draw(&pages, &mut h);
            assert_eq!(scanning.active().unwrap().rect, last.rect);
            assert!(
                scanning
                    .nodes
                    .iter()
                    .any(|n| n.label == "Scanning library…" && n.rect == summary.rect)
            );
        }
    }
    #[test]
    fn browse_press_cannot_open_activity_when_the_last_game_closes_before_redraw() {
        use crate::input::Key;

        let mut h = home(false);
        h.running.suspended.insert(h.b.app_keys()[0].clone());
        let mut pages = Pages::default();
        pages.enter(&mut h, Page::Menu);
        pages.key(&mut h, Key::Down);
        pages.key(&mut h, Key::Down);
        let slot = h.grid_slot();
        let mut tree = render(h.panel(), h.palette(), h.now, |d| {
            pages.draw(&mut h, d, slot)
        });
        let screen = |h: &Home, pages: &Pages| screen_id(h, &Default::default(), pages);
        tree.screen = screen(&h, &pages);
        tree.assign(&Tree::default(), &mut 0);
        let browse = tree.active().unwrap();
        assert_eq!(browse.label, "Browse");
        let (hit, node) = tree.target(browse.rect.x(), browse.rect.y());
        let id = node.unwrap().id;
        pages.refresh(&h);
        assert!(tree.accepts(id, &h.b, screen(&h, &pages)));

        h.running = Default::default();
        pages.refresh(&h);
        let tap = tree
            .accepts(id, &h.b, screen(&h, &pages))
            .then(|| pages.hit(&mut h, hit, Gesture::Tap));
        assert_eq!(tap, None);

        pages.key(&mut h, Key::Confirm);
        assert_eq!(pages.page(), Some(Page::Browse));
    }

    #[test]
    fn cancel_downloads_cannot_restart_a_finished_batch_before_redraw() {
        let mut h = home(true);
        h.info.steam = true;
        h.info.scraping = true;
        h.info.scrape_status = "Checking 0 / 2…".into();
        let mut pages = Pages::default();
        pages.enter(&mut h, Page::Scraper);
        let slot = h.grid_slot();
        let mut tree = render(h.panel(), h.palette(), h.now, |d| {
            pages.draw(&mut h, d, slot)
        });
        let screen = |h: &Home, pages: &Pages| screen_id(h, &Default::default(), pages);
        tree.screen = screen(&h, &pages);
        tree.assign(&Tree::default(), &mut 0);
        let cancel = tree.active().unwrap();
        assert_eq!(cancel.label, "Cancel downloads");
        h.info.scrape_status = "Checking 1 / 2…".into();
        pages.refresh(&h);
        assert!(tree.accepts(cancel.id, &h.b, screen(&h, &pages)));

        h.info.scraping = false;
        h.info.scrape_status = "Finished".into();
        pages.refresh(&h);
        assert_eq!(pages.item().unwrap().name, "Find missing artwork");
        let tap = tree
            .accepts(cancel.id, &h.b, screen(&h, &pages))
            .then(|| pages.hit(&mut h, cancel.hit, Gesture::Tap));
        assert_eq!(tap, None);
    }

    #[test]
    fn settings_list_identity_tracks_the_page_in_the_accessibility_tree() {
        let mut h = home(true);
        let mut previous = Tree::default();
        let mut next = 0;
        let mut ids = Vec::new();
        for page in [
            Page::Appearance,
            Page::Appearance,
            Page::Light,
            Page::Companion,
        ] {
            let mut pages = Pages::default();
            pages.enter(&mut h, page);
            let slot = h.grid_slot();
            let mut tree = render(h.panel(), h.palette(), h.now, |d| {
                pages.draw(&mut h, d, slot)
            });
            tree.assign(&previous, &mut next);
            let list = tree.nodes.iter().find(|n| n.hit == Hit::List).unwrap();
            ids.push(list.id);
            previous = tree;
        }
        assert_eq!(ids[0], ids[1]);
        assert_ne!(ids[1], ids[2]);
        assert_ne!(ids[2], ids[3]);
    }

    #[test]
    fn settings_have_visible_selected_actions_and_no_overlap() {
        for dual in [true, false] {
            let mut h = home(dual);
            for page in [
                Page::Menu,
                Page::Appearance,
                Page::Light,
                Page::Dark,
                Page::Companion,
                Page::Library,
                Page::Folders,
                Page::Scraper,
                Page::Achievements,
                Page::Controls,
                Page::System,
                Page::Access,
            ] {
                let mut pages = Pages::default();
                pages.enter(&mut h, page);
                for i in 0..pages.items.len().max(1) {
                    pages.focus(&h, i);
                    let slot = h.grid_slot();
                    let t = render(h.panel(), h.palette(), h.now, |d| {
                        pages.draw(&mut h, d, slot)
                    });
                    if page != Page::Controls {
                        assert_eq!(t.active().unwrap().hit, Hit::Settings(i));
                    }
                    assert!(t.modal.is_some());
                    assert!(
                        t.nodes
                            .iter()
                            .all(|n| !matches!(n.hit, Hit::Tile(_) | Hit::Tool(_)))
                    );
                    let options: Vec<_> = t
                        .nodes
                        .iter()
                        .filter(|n| matches!(n.hit, Hit::Settings(_) | Hit::Hint(_) | Hit::Shade))
                        .collect();
                    for (j, n) in options.iter().enumerate() {
                        for b in &options[j + 1..] {
                            assert!(!n.rect.intersects(b.rect), "{n:?} overlaps {b:?}");
                        }
                    }
                    if dual {
                        render(h.panels[0], h.palette(), h.now, |d| {
                            pages.draw(&mut h, d, 0)
                        });
                    }
                }
            }
        }
    }
}
