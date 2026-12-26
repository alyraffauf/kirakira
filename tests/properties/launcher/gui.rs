//! Replay mixed input across the live Rust renderer, including display changes
//! with a sheet open. Android intents and device settings stop at the boundary.
use super::*;
use crate::library::browser::Navigate;
use crate::{
    input::Key,
    launcher::{
        home::{Home, Route},
        pages::{Link, Output, Page, Pages},
        panels::{Body, Command, ResultAction, Sheets, items, quick, search},
    },
    library::{
        browser::{ALL, APPS, FAVORITES},
        shelf::{HOME, SETTINGS, TRAY},
    },
    testing::{Canvas, example, home, render, screen, set_playing},
    ui::{Density, Draw, Gesture, Hit, Metrics, Tree, screen_id},
};
use std::collections::HashSet;

#[derive(Debug, Clone)]
enum Event {
    Key(Key),
    Tap(u8),
    Hold(u8),
    Swipe(i8, bool),
    Attach(u8, bool),
    Session(bool),
    Uninstall(u8),
    Rescan(u8),
    Point(u8, u8, bool),
    Scroll(bool),
    Jump(bool),
}

fn event() -> impl Strategy<Value = Event> {
    use Key::*;
    prop_oneof![
        15 => prop::sample::select(vec![
            Left, Right, Up, Down, Confirm, Cancel, Cancel, Previous, Next,
            Controls, Options, Details, Menu, Apps, Search, Swap, Character('A'), Backspace,
        ]).prop_map(Event::Key),
        5 => any::<u8>().prop_map(Event::Tap),
        2 => any::<u8>().prop_map(Event::Hold),
        2 => any::<(i8, bool)>().prop_map(|(x, cancel)| Event::Swipe(x, cancel)),
        2 => any::<(u8, bool)>().prop_map(|(i, dual)| Event::Attach(i, dual)),
        1 => any::<bool>().prop_map(Event::Session),
        1 => any::<u8>().prop_map(Event::Uninstall),
        1 => (0..4u8).prop_map(Event::Rescan),
        2 => any::<(u8, u8, bool)>().prop_map(|(x, y, top)| Event::Point(x, y, top)),
        1 => any::<bool>().prop_map(Event::Scroll),
        1 => any::<bool>().prop_map(Event::Jump),
    ]
}

enum Input {
    Button(Key),
    Touch(Hit, Gesture),
}

struct Gui {
    h: Home,
    metrics: [Metrics; 2],
    sheets: Sheets,
    pages: Pages,
    frames: [Tree; 2],
    next: i32,
}

impl Gui {
    fn at_home(&self) -> bool {
        !self.sheets.open()
            && !self.pages.open()
            && self.h.b.home()
            && self.h.grid_focus()
            && !self.h.b.moving()
    }

    fn frame(&mut self, settled: bool) {
        let Self {
            h,
            sheets,
            pages,
            frames,
            next,
            ..
        } = self;
        if pages.open() {
            pages.refresh(h);
        }
        let mut focus = vec![];
        for (slot, prev) in frames.iter_mut().enumerate() {
            if slot == 1 && !h.dual {
                *prev = Tree::default();
                continue;
            }
            let (panel, p, now) = (h.panels[slot], h.palette(), h.now);
            let mut paint = |d: &mut Draw| {
                d.show_focus = !sheets.open();
                if pages.open() {
                    pages.draw(h, d, slot);
                } else {
                    crate::ui::home::library_screen(d, h, slot);
                }
                d.show_focus = true;
                sheets.draw(h, d, slot);
            };
            // A sliding page can have a partially clipped focus ring.
            let mut frame = if settled {
                render(panel, p, now, paint)
            } else {
                let mut canvas = Canvas::default();
                let mut d = Draw::new(&mut canvas, panel, p, now, true);
                paint(&mut d);
                d.tree
            };
            frame.screen = screen_id(h, sheets, pages);
            frame.assign(prev, next);
            if sheets.open() && slot != sheets.slot(h) {
                assert!(frame.nodes.is_empty(), "controls behind a modal");
            }
            if slot == sheets.slot(h)
                && matches!(sheets.current().map(|s| &s.body), Some(Body::Quick(_)))
            {
                for (name, available) in
                    [("Swap screens", h.dual), ("Second screen", h.info.physical)]
                {
                    assert_eq!(
                        frame.nodes.iter().any(|n| n.key == name),
                        available,
                        "{name}"
                    );
                }
            }
            let mut ids = HashSet::with_capacity(frame.nodes.len());
            for n in &frame.nodes {
                assert!(ids.insert(n.id), "duplicate {n:?}");
                if n.selected {
                    focus.push((slot, n.hit));
                }
                if settled && n.enabled && !matches!(n.hit, Hit::None | Hit::List | Hit::Scroll) {
                    let target = frame.hit(n.rect.x(), n.rect.y());
                    let row = match (n.hit, target) {
                        (Hit::Settings(_), Hit::Choice(i, _) | Hit::Cycle(i, _)) => {
                            Hit::Settings(i)
                        }
                        (_, hit) => hit,
                    };
                    assert_eq!(row, n.hit, "{n:?}");
                    assert!(frame.accepts(n.id, &h.b, frame.screen), "stale {n:?}");
                }
            }
            *prev = frame;
        }
        if !sheets.open() && pages.page() == Some(Page::Controls) {
            assert!(
                frames[h.grid_slot()]
                    .nodes
                    .iter()
                    .any(|n| n.hit == Hit::Shade)
            );
            assert!(focus.is_empty());
        } else if settled {
            assert_eq!(
                focus.len(),
                1,
                "focus {focus:?}, tab {}, page {:?}, sheet {:?}",
                h.b.tab().as_key(),
                pages.page(),
                sheets.current().map(|s| &s.title)
            );
        }
    }

    fn action(&mut self, action: ResultAction) -> Option<Route> {
        let ResultAction::Command(command, key) = action else {
            return None;
        };
        match command {
            Command::Route(r) => {
                if !matches!(r, Route::Details | Route::AppInfo(_)) {
                    self.sheets.clear();
                    self.pages.close();
                }
                return Some(r);
            }
            Command::Quick(quick::Action::Tile(quick::TileAction::Swap)) => {
                self.sheets.pop();
                return Some(Route::Swap);
            }
            Command::Quick(quick::Action::Tile(quick::TileAction::Switch)) => {
                self.sheets.pop();
                self.h.prefs.set("singleScreen", self.h.dual);
                self.h.attach(self.metrics, self.h.info.physical);
            }
            Command::Search(a) => {
                search::apply(&mut self.sheets, &mut self.h, a);
                if !self.sheets.open() {
                    self.pages.close();
                }
            }
            _ if !key.is_empty() => {
                items::edit(&mut self.sheets, &mut self.h, command, &key);
            }
            _ => (),
        }
        None
    }
    fn step(&mut self, event: Event) {
        if let Some(event) = self.apply_system_event(event)
            && let Some(input) = self.to_input(event)
        {
            self.dispatch_input(input);
        }
    }

    fn apply_system_event(&mut self, event: Event) -> Option<Event> {
        let h = &mut self.h;
        match event {
            Event::Attach(i, dual) => {
                let sizes = [
                    (1920, 1080),
                    (640, 480),
                    (1080, 1080),
                    (800, 480),
                    (2400, 1080),
                    (720, 1280),
                ];
                self.metrics = [
                    i as usize % sizes.len(),
                    i as usize / sizes.len() % sizes.len(),
                ]
                .map(|n| screen(sizes[n].0, sizes[n].1));
                h.info.physical = dual;
                h.attach(self.metrics, dual);
            }
            Event::Session(active) => {
                set_playing(h, active.then_some("Playing"));
            }
            Event::Rescan(i) => {
                let (systems, games, apps) =
                    [(0, 0, 0), (0, 0, 18), (1, 1, 2), (7, 16, 31)][usize::from(i)];
                h.install(example(systems, games, apps), Default::default());
                self.sheets.close_missing_items(h);
                h.b.update_matches(|_| false);
            }
            Event::Uninstall(i) => {
                let keys = h.b.app_keys();
                if !keys.is_empty() && !h.b.moving() {
                    let entry = h.b.entry(&keys[usize::from(i) % keys.len()]).unwrap();
                    let package = entry.app().unwrap().package.clone();
                    h.b.replace_apps(&[package].into(), vec![], &mut h.prefs);
                    self.sheets.close_missing_items(h);
                    h.refresh_layout();
                }
            }
            Event::Swipe(x, cancel) => {
                if self.sheets.open() || self.pages.open() || h.b.moving() {
                    return None;
                }
                if h.dual && x % 2 == 0 {
                    let w = h.panels[1 - h.grid_slot()].w;
                    h.focus.artwork.drag(w, w * f32::from(x) / 128.);
                    h.finish_artwork(w, (!cancel).then_some(f32::from(x) * 25.));
                } else if h.b.pages() > 1 {
                    let w = h.page_width();
                    h.focus.pager.grab(w);
                    h.focus.pager.drag(w, w * f32::from(x) / 128.);
                    h.swipe(f32::from(x) * 25., cancel);
                }
            }
            Event::Jump(down) if !self.sheets.open() => {
                let delta = if down { 1 } else { -1 };
                if self.pages.open() {
                    self.pages.scroll(h, delta);
                } else {
                    h.jump(None, delta);
                }
            }
            other => return Some(other),
        }
        None
    }

    fn to_input(&self, event: Event) -> Option<Input> {
        use Input::*;
        let h = &self.h;
        Some(match event {
            Event::Scroll(down) => Touch(Hit::List, Gesture::Page(if down { 1 } else { -1 })),
            Event::Jump(down) => Button(if down { Key::Down } else { Key::Up }),
            Event::Point(x, y, top) => {
                let slot = usize::from(h.dual && top);
                let panel = h.panels[slot];
                let target = self.frames[slot]
                    .hit(panel.w * f32::from(x) / 256., panel.h * f32::from(y) / 256.);
                Touch(target, Gesture::Tap)
            }
            Event::Tap(i) | Event::Hold(i) => {
                let choices = self
                    .frames
                    .iter()
                    .flat_map(|t| t.nodes.iter().map(move |n| (t, n)))
                    .filter(|(_, n)| {
                        n.enabled
                            && n.hit != Hit::None
                            && (matches!(event, Event::Tap(_)) || n.hold.is_some())
                    })
                    .collect::<Vec<_>>();
                if choices.is_empty() {
                    return None;
                }
                let (tree, n) = choices[usize::from(i) % choices.len()];
                let hit = tree.hit(n.rect.x(), n.rect.y());
                let gesture = if matches!(event, Event::Tap(_)) {
                    Gesture::Tap
                } else {
                    Gesture::Hold
                };
                Touch(hit, gesture)
            }
            Event::Key(k) => Button(k),
            Event::Attach(..)
            | Event::Uninstall(_)
            | Event::Rescan(_)
            | Event::Session(_)
            | Event::Swipe(..) => unreachable!("system events already applied"),
        })
    }

    fn dispatch_input(&mut self, input: Input) {
        use Input::*;
        let h = &mut self.h;
        let route = if self.sheets.open() {
            let action = match input {
                Touch(target, g) => self.sheets.hit(h, target, g),
                Button(k) => self.sheets.key(h, k),
            };
            self.action(action)
        } else if self.pages.open() {
            let output = match input {
                Touch(target, g) => self.pages.hit(h, target, g),
                Button(k) => self.pages.key(h, k),
            };
            match output {
                Some(Output::Route(r)) => Some(r),
                Some(Output::Link(Link::Prompt(p))) => {
                    self.sheets.prompt(h, p);
                    None
                }
                Some(Output::Link(Link::Displays)) => {
                    h.attach(self.metrics, h.info.physical);
                    None
                }
                _ => None,
            }
        } else {
            match input {
                Touch(target, g) => h.activate(target, g, false),
                Button(k) => h.key(k, false),
            }
        };
        let h = &mut self.h;
        match route.and_then(|r| self.sheets.route(h, r)) {
            Some(Route::Swap) if h.dual => {
                h.clear_focus();
                h.prefs.set("swap", !h.swapped());
                h.refresh_layout();
            }
            Some(Route::Preference(s)) => self.pages.enter(h, s.into()),
            Some(Route::SystemFolders) => self.pages.enter(h, Page::Folders),
            Some(Route::Menu) => self.pages.enter(h, Page::Menu),
            _ => (),
        }
    }
}

proptest! {
    #![proptest_config(super::cases())]

    #[test]
    fn dragging_only_moves_the_picked_tile(
        dual in any::<bool>(),
        start in 0..28usize,
        density in 0..3usize,
        points in prop::collection::vec(any::<(u8, u8, bool)>(), 1..20),
        cancel in any::<bool>(),
    ) {
        let mut h = home(dual);
        h.install(example(28, 1, 0), Default::default());
        h.set_density(Density::ALL[density]);
        h.b.navigate(Navigate::Tile(start));
        let original = h.b.items().to_vec();
        let (mut x, mut y) = h.layout().center(start);
        prop_assert!(h.begin_drag(start, x, y));
        let mut timer = None;
        for (a, b, wait) in points {
            x = h.panel().w * f32::from(a) / 255.;
            y = h.panel().h * f32::from(b) / 255.;
            timer = h.drag_to(x, y).or(timer);
            if wait && let Some(due) = timer {
                h.now = due;
                timer = h.drag_turn(due);
            }
            prop_assert_eq!(&h.b.items()[h.b.cursor()], &original[start]);
        }
        if cancel {
            h.cancel_drag();
        } else {
            h.end_drag(x, y);
        }
        if let Some(due) = timer {
            prop_assert!(h.drag_turn(due).is_none());
        }
        let mut expected = original;
        let tile = expected.remove(start);
        expected.insert(if cancel { start } else { h.b.cursor() }, tile);
        prop_assert_eq!(h.b.items(), &expected);
        prop_assert_eq!(h.b.shelf().row(HOME), expected.as_slice());
        prop_assert!(!h.dragging() && !h.b.moving());
    }

    #[test]
    fn search_result_stays_visible_after_resize(
        history in prop::collection::vec((0..9usize, any::<bool>()), 1..12),
    ) {
        let mut h = home(false);
        let mut sheets = Sheets::default();
        sheets.route(&mut h, Route::Search);
        sheets.key(&mut h, Key::Character('g'));
        sheets.key(&mut h, Key::Next);
        let mut expected = 0;
        for (down, narrow) in history {
            for _ in 0..down {
                sheets.key(&mut h, Key::Down);
                expected += 1;
            }
            let display = if narrow { screen(640, 480) } else { screen(1920, 1080) };
            h.attach([display; 2], false);
            let frame = render(h.panel(), h.palette(), h.now, |d| sheets.draw(&h, d, 0));
            prop_assert_eq!(frame.active().map(|n| n.hit), Some(Hit::Option(expected)));
        }
    }

    #[test]
    fn drawer_steps_from_the_page_on_screen(
        history in prop::collection::vec((0..3usize, any::<bool>(), any::<bool>()), 1..16),
    ) {
        use crate::launcher::companion::{APPS, Companion};
        let mut h = home(false);
        let mut c = Companion { key: h.b.app_keys()[0].clone(), ..Default::default() };
        c.hit(&mut h, Hit::Companion(APPS), Gesture::Tap);
        let mut expected = 0;
        for (density, narrow, forward) in history {
            let display = if narrow { screen(640, 480) } else { screen(1920, 1080) };
            h.attach([display; 2], false);
            h.set_density(Density::ALL[density]);
            let count = h.b.app_keys().len();
            let capacity = crate::ui::Layout::apps(h.panel(), h.density).capacity();
            let pages = count.div_ceil(capacity);
            expected = expected.min(pages - 1);
            for turn in [false, true] {
                if turn {
                    c.step(&mut h, if forward { 1 } else { -1 });
                    expected = (expected + if forward { 1 } else { pages - 1 }) % pages;
                }
                let frame = render(h.panel(), h.palette(), h.now, |d| {
                    crate::ui::companion::draw(d, &h, &mut c, false);
                });
                let first = frame.nodes.iter().find_map(|n| match n.hit {
                    Hit::App(i) => Some(i),
                    _ => None,
                });
                prop_assert_eq!(first, Some(expected * capacity));
            }
        }
    }

    #[test]
    fn visible_focus_survives_mixed_input(
        dual in any::<bool>(),
        pins in 0..=8usize,
        start in prop::sample::select(vec![HOME, SETTINGS, ALL, APPS, FAVORITES]),
        // Most traces shrink quickly. A few run long enough to empty the app drawer.
        steps in prop_oneof![
            127 => prop::collection::vec((event(), any::<bool>()), 1..48),
            1 => prop::collection::vec((event(), any::<bool>()), 48..=1536),
        ],
    ) {
        let mut h = home(dual);
        h.hw.motion = true;
        h.info.physical = dual;
        let keys = h.b.app_keys()[..pins].to_vec();
        h.b.edit_shelf(|s| {
            for key in &keys {
                s.add(TRAY, key);
            }
        });
        h.tab(start);
        let mut g = Gui {
            h,
            metrics: [screen(1920, 1080), screen(1280, 960)],
            sheets: Sheets::default(),
            pages: Pages::default(),
            frames: Default::default(),
            next: 0,
        };
        let limit = steps.len() + 3;
        g.frame(true);
        for (event, settle) in steps {
            g.step(event);
            g.h.now += if settle { 1200 } else { 16 };
            g.frame(settle);
        }
        g.h.now += 2000;
        g.frame(true);
        // Allow one Back per input, plus move mode, toolbar focus and the initial tab.
        for _ in 0..limit {
            if g.at_home() {
                break;
            }
            g.step(Event::Key(Key::Cancel));
            g.h.now += 1200;
            g.frame(true);
        }
        prop_assert!(g.at_home());
    }
}
