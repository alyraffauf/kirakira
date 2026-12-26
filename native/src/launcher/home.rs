//! Library state shared by the touch, controller and accessibility routes.
//! Nothing here retains an Android window. Reattaching either display keeps
//! the current shelf, highlighted item and user preferences.
use crate::library::browser::Edit;
use crate::library::browser::Navigate;
use crate::{
    device::Hardware,
    launcher::{
        controls::Dock,
        interaction::{DockTarget, Focus, HeaderTool, StatusButton, SurfaceFocus},
        layout::*,
        palette::Palette,
    },
    library::storage::Storage,
    library::{
        browser::{self, Browser},
        media,
        scan::Scan,
    },
    library::{prefs::Prefs, shelf},
    players::Installed,
};
use std::path::PathBuf;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Cue {
    Focus,
    Bump,
    Page,
    Confirm,
    Back,
    Folder,
    Favorite(bool),
    Toggle,
    Launch,
}
impl Cue {
    pub fn id(self) -> &'static str {
        match self {
            Self::Focus => "focus",
            Self::Bump => "bump",
            Self::Page => "page",
            Self::Confirm => "confirm",
            Self::Back => "back",
            Self::Folder => "folder_open",
            Self::Favorite(true) => "favorite_on",
            Self::Favorite(false) => "favorite_off",
            Self::Toggle => "toggle",
            Self::Launch => "game_launch",
        }
    }
}
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Route {
    Finish,
    Menu,
    Preference(crate::library::entry::Setting),
    SystemFolders,
    Quick,
    Search,
    Details,
    Organize,
    Move,
    Playing,
    Launch(String),
    AppInfo(String),
    Access,
    Choose,
    Scan,
    Swap,
    Density,
}
#[derive(Default, Debug, Clone, Copy, Eq, PartialEq)]
pub enum Access {
    #[default]
    NotInstalled,
    Stopped,
    Permission,
    Ready,
}
impl Access {
    pub fn label(self) -> &'static str {
        match self {
            Self::NotInstalled => "Not installed",
            Self::Stopped => "Not running",
            Self::Permission => "Permission needed",
            Self::Ready => "Connected",
        }
    }
}
#[derive(Default)]
pub struct Info {
    pub physical: bool,
    pub access: Access,
    pub provider: &'static str,
    pub account: String,
    pub achievement_status: String,
    pub steam: bool,
    pub scraper_user: String,
    pub scraping: bool,
    pub scrape_status: String,
    pub update: String,
}

pub struct Home {
    pub info: Info,
    pub application: String,
    pub version: String,
    pub b: Browser,
    pub prefs: Prefs,
    pub hw: Hardware,
    pub storage: Storage,
    pub installed: Installed,
    pub panels: [Panel; 2],
    pub dual: bool,
    pub density: Density,
    pub focus: Focus,
    pub reading: bool,
    pub running: crate::sessions::now::Status,
    pub progress: String,
    pub book: crate::services::achievements::Book,
    pub now: i64,
    pub wall_time: i64,
    pub cue: Option<(Cue, i32)>,
    pub wallpapers: [Option<PathBuf>; 2],
}
impl Home {
    pub fn new(application: String, mut prefs: Prefs, storage: Storage, hw: Hardware) -> Self {
        let density = Density::read(&prefs);
        let b = Browser::new(&mut prefs);
        let mut model = Self {
            application,
            info: Info::default(),
            version: String::new(),
            b,
            wallpapers: media::wallpapers(&prefs, &storage.private),
            prefs,
            storage,
            hw,
            density,
            installed: Installed::default(),
            panels: [Panel::default(); 2],
            dual: false,
            focus: Focus::default(),
            reading: false,
            running: Default::default(),
            progress: String::new(),
            book: Default::default(),
            now: 0,
            wall_time: 0,
            cue: None,
        };
        model.refresh_layout();
        model
    }
    pub fn install(&mut self, scan: Scan, installed: Installed) {
        self.cancel_drag();
        self.reading = false;
        let first = !self.b.loaded();
        self.installed = installed;
        self.b.install(scan, &mut self.prefs, self.dual);
        if first {
            self.focus.entered_at = self.now;
        }
        self.refresh_layout();
    }
    pub fn attach(&mut self, metrics: [Metrics; 2], second: bool) {
        let dual = second && !self.prefs.flag("singleScreen", false);
        self.panels = metrics.map(|m| Panel::new(m, !dual));
        self.dual = dual;
        self.b.companion_available(&self.prefs, dual);
        self.focus.upper_status = None;
        self.focus.targets.clear();
        if self.b.surface() == SurfaceFocus::Tool(HeaderTool::Quick) && dual {
            self.b.focus_surface(SurfaceFocus::Grid);
        }
        self.refresh_layout();
    }
    pub fn grid_slot(&self) -> usize {
        usize::from(self.dual && !self.swapped())
    }
    pub fn swapped(&self) -> bool {
        self.prefs.flag("swap", false)
    }
    pub fn panel(&self) -> Panel {
        self.panels[self.grid_slot()]
    }
    pub fn linked_brightness(&self) -> bool {
        self.hw.write_settings && self.prefs.flag("linkBrightness", true)
    }
    pub fn set_running(&mut self, running: crate::sessions::now::Status) {
        self.running = running;
        // The grid can redraw before the artwork display updates its targets.
        if self.running.suspended.is_empty() {
            self.focus
                .targets
                .retain(|(id, _)| *id != StatusButton::Playing);
            if self.focus.upper_status == Some(StatusButton::Playing) {
                self.focus.upper_status = None;
            }
        }
    }
    pub fn library_summary(&self) -> String {
        if self.reading {
            return "Scanning library…".into();
        }
        let (games, systems) = self.b.counts();
        let game = if games == 1 { "game" } else { "games" };
        let system = if systems == 1 { "system" } else { "systems" };
        format!("{games} {game}  ·  {systems} {system}")
    }
    pub fn palette(&self) -> &'static Palette {
        Palette::active(&self.prefs, self.hw.night)
    }
    pub fn layout(&self) -> Layout {
        let mut layout = Layout::library(self.panel(), &self.b, self.density);
        if !self.grid_focus() {
            layout.close_gap();
        }
        layout
    }
    pub(super) fn drawer_layout(&self) -> Layout {
        Layout::apps(self.panel(), self.density)
    }
    pub fn page_width(&self) -> f32 {
        self.panel().w - 2. * self.layout().shift
    }
    pub fn refresh_layout(&mut self) {
        // Moving or replacing a shortcut focuses its new tray slot on Home.
        if self.b.game_folder()
            && let SurfaceFocus::Tray(i) = self.b.surface()
        {
            self.focus.reset(self.now);
            self.b.navigate(Navigate::Open(browser::Tab::Home));
            self.b.navigate(Navigate::Tray(Some(i)));
        }
        self.b.navigate(Navigate::Resize(self.layout().grid));
        if self.b.surface() == SurfaceFocus::Tool(HeaderTool::Sort) && !self.b.system() {
            self.b.focus_surface(SurfaceFocus::Grid);
        }
        self.focus.cancel_turn();
        if let SurfaceFocus::Dock(button) = self.b.surface()
            && !self
                .dock()
                .items()
                .any(|(hit, _)| hit == DockTarget::Button(button))
        {
            self.b.focus_surface(SurfaceFocus::Grid);
        }
        self.focus.sync(&self.b, self.page_width(), self.now);
    }
    pub fn set_density(&mut self, v: Density) {
        self.density = v;
        v.save(&mut self.prefs);
        self.refresh_layout();
        self.sound(Cue::Toggle, 0);
    }
    pub fn sound(&mut self, c: Cue, dir: i32) {
        self.cue = Some((c, dir.signum()));
    }
    pub fn favorite(&mut self, key: &str) {
        let Some(e) = self.b.entry(key) else {
            return;
        };
        if e.folder() || e.is_setup() {
            return;
        }
        self.sound(Cue::Favorite(!e.favorite), 0);
        self.b.edit(&mut self.prefs, Edit::Favorite(key));
        self.refresh_layout();
    }
    pub fn tab(&mut self, tab: &str) {
        if !self.b.loaded() || self.b.moving() {
            return;
        }
        self.focus.reset(self.now);
        self.b.navigate(Navigate::Open(browser::Tab::parse(tab)));
        self.refresh_layout();
        self.focus.entered_at = self.now;
    }
    pub fn clear_focus(&mut self) {
        self.focus.reset(self.now);
        self.b.focus_surface(SurfaceFocus::Grid);
    }
    pub fn grid_focus(&self) -> bool {
        self.focus.upper_status.is_none() && self.b.surface() == SurfaceFocus::Grid
    }
    pub fn item_focus(&self) -> bool {
        self.focus.upper_status.is_none()
            && matches!(self.b.surface(), SurfaceFocus::Grid | SurfaceFocus::Tray(_))
    }
    pub(super) fn dock(&self) -> Dock {
        Dock::new(self.layout(), &self.b)
    }
    pub fn dragging(&self) -> bool {
        self.focus.drag.is_some()
    }
    pub fn cancel_drag(&mut self) {
        if self.dragging() {
            self.drop_item(false);
        }
    }
    pub fn drop_item(&mut self, save: bool) {
        if self
            .focus
            .drag
            .as_ref()
            .is_some_and(|d| &d.source != self.b.tab())
            && let Some(key) = self.b.selected().map(|e| e.key.clone())
        {
            if save {
                self.transfer(&key, shelf::HOME);
                self.sound(Cue::Confirm, 0);
                return;
            }
            if let Some(drag) = self.focus.drag.take() {
                self.b.navigate(Navigate::Open(drag.source));
                self.b.navigate(Navigate::Key(&key));
                self.refresh_layout();
            }
        }
        self.focus.drag = None;
        self.b.navigate(Navigate::Finish(save));
        if !save {
            self.focus.cancel_turn();
        }
        if save {
            self.b.save_shelf(&mut self.prefs);
        }
        self.sound(if save { Cue::Confirm } else { Cue::Back }, 0);
    }
    pub fn transfer(&mut self, key: &str, to: &str) {
        if self
            .focus
            .drag
            .take()
            .is_some_and(|drag| drag.source.as_key() == to)
        {
            self.b.navigate(Navigate::Finish(false));
        } else {
            self.b.edit(&mut self.prefs, Edit::Transfer(key, to));
        }
        if to == shelf::TRAY {
            self.clear_focus();
            self.b.navigate(Navigate::Tray(
                self.b.tray_keys().iter().position(|k| k == key),
            ));
        } else {
            self.tab(to);
            self.b.navigate(Navigate::Key(key));
        }
        self.refresh_layout();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        input::Key,
        launcher::interaction::{DockButton, Gesture, Hit},
        testing::*,
    };
    use Key::*;

    #[test]
    fn companion_shortcuts_return_to_the_right_collection() {
        let mut h = home(true);
        let app = h.b.app_keys()[0].clone();
        let game = h.b.games().next().unwrap().key.clone();
        let setting = crate::library::entry::Setting::Appearance.key();
        for (key, tab) in [
            (app.as_str(), browser::APPS),
            (&game, browser::ALL),
            (setting, shelf::SETTINGS),
        ] {
            h.select_shortcut(key);
            assert_eq!(h.b.tab().as_key(), tab);
            assert_eq!(h.b.selected().unwrap().key, key);
        }
        h.select_shortcut(shelf::HOME);
        assert!(h.b.home());
        h.select_shortcut(shelf::SETTINGS);
        assert_eq!(h.b.tab().as_key(), shelf::SETTINGS);
    }

    #[test]
    fn tray_focus_does_not_change_the_empty_grid_action() {
        let mut h = home(false);
        h.install(example(0, 0, 1), Default::default());
        let app = h.b.app_keys()[0].clone();
        h.b.set_pin(&mut h.prefs, shelf::TRAY, &app, true);
        h.tab(browser::ALL);
        h.hw.file_access = false;
        for reading in [true, false] {
            h.reading = reading;
            h.b.navigate(Navigate::Tray(Some(0)));
            assert!(h.b.tray_focused());
            let t = tree(&mut h, 0);
            let button = t.nodes.iter().find(|n| n.hit == Hit::Empty);
            if reading {
                assert!(button.is_none());
                assert!(
                    t.nodes
                        .iter()
                        .any(|n| n.label.starts_with("Scanning library"))
                );
            } else {
                assert_eq!(button.unwrap().label, browser::Empty::Access.label());
                assert_eq!(
                    h.activate(Hit::Empty, Gesture::Tap, false),
                    Some(Route::Access)
                );
            }
        }
    }

    #[test]
    fn moving_only_exposes_placement_navigation_and_cancel() {
        for dual in [true, false] {
            let mut h = home(dual);
            h.install(example(54, 1, 0), Default::default());
            let game = h.b.games().next().unwrap().key.clone();
            h.b.set_pin(&mut h.prefs, shelf::HOME, &game, true);
            h.b.navigate(Navigate::Key(&game));
            h.b.navigate(Navigate::Reorder);
            h.b.navigate(Navigate::Tile(0));
            h.b.navigate(Navigate::Finish(true));
            h.b.navigate(Navigate::Reorder);
            let order = h.b.items().to_vec();
            let grid = h.grid_slot();
            assert!(h.b.pages() > 1 && h.b.moving());
            for key in [
                Menu,
                Apps,
                Controls,
                Swap,
                Search,
                Character('S'),
                Details,
                Options,
            ] {
                assert_eq!(h.key(key, false), None, "{key:?}");
            }
            for (hit, g) in [
                (Hit::Artwork, Gesture::Tap),
                (Hit::Artwork, Gesture::Hold),
                (Hit::Status(StatusButton::Quick), Gesture::Tap),
                (Hit::Tile(1), Gesture::Extra(0)),
                (Hit::Tile(1), Gesture::Extra(1)),
                (Hit::Tile(1), Gesture::Hold),
            ] {
                assert_eq!(h.activate(hit, g, true), None);
                assert!(h.b.moving());
                assert_eq!(h.b.items(), order);
            }
            if dual {
                let upper = tree(&mut h, 0);
                assert!(upper.pages.is_none());
                assert!(
                    !upper
                        .nodes
                        .iter()
                        .any(|n| matches!(n.hit, Hit::Artwork | Hit::Status(_)))
                );
            }
            let t = tree(&mut h, grid);
            assert_eq!(t.pages, Some((true, true)));
            assert!(
                t.nodes
                    .iter()
                    .all(|n| matches!(n.hit, Hit::Action(0 | 1) | Hit::Tile(_))
                        && n.extra.is_empty()
                        && n.hold.is_none())
            );
            h.activate(Hit::Page(1), Gesture::Tap, true);
            assert_eq!(h.b.page_index(), 1);
            h.key(Cancel, false);
            assert_eq!(h.b.items(), order);
            assert!(!h.b.moving());
        }
    }
    #[test]
    fn grid_size_cycles_without_opening_the_tile_underneath() {
        for dual in [false, true] {
            let mut h = home(dual);
            let original = h.density;
            let tile = h.b.cursor();
            h.b.focus_surface(SurfaceFocus::Tool(HeaderTool::Grid));
            for _ in Density::ALL {
                assert_eq!(h.key(Confirm, false), Some(Route::Density));
                assert_eq!(h.b.surface(), SurfaceFocus::Tool(HeaderTool::Grid));
            }
            assert_eq!(h.density, original);
            h.key(Down, false);
            assert!(h.grid_focus());
            assert_eq!(h.b.cursor(), tile);
            h.activate(Hit::Tool(HeaderTool::Grid), Gesture::Tap, false);
            assert!(h.grid_focus());
        }
    }

    #[test]
    fn changing_focus_hides_the_game_favorite_target() {
        for dual in [false, true] {
            let mut h = home(dual);
            h.tab(crate::library::browser::ALL);
            let grid = h.grid_slot();
            let has_heart =
                |h: &mut Home| tree(h, grid).nodes.iter().any(|n| n.hit == Hit::Favorite);
            assert!(has_heart(&mut h));
            h.key(Up, false);
            assert!(!has_heart(&mut h));
            h.key(Down, false);
            assert!(has_heart(&mut h));
            h.b.focus_surface(SurfaceFocus::Dock(DockButton::Add));
            assert!(!has_heart(&mut h));
        }
    }

    #[test]
    fn crossing_displays_requires_a_fresh_press() {
        let mut h = home(true);
        let original = h.b.highlighted().unwrap().key.clone();
        tree(&mut h, 0);
        tree(&mut h, 1);
        h.key(Up, false);
        let tool = h.b.surface();
        assert!(matches!(tool, SurfaceFocus::Tool(_)));
        h.key(Up, true);
        assert_eq!(h.focus.upper_status, None);
        h.key(Up, false);
        assert!(h.focus.upper_status.is_some());
        for _ in 0..4 {
            if h.focus.upper_status == Some(StatusButton::Quick) {
                break;
            }
            h.key(Right, false);
        }
        assert_eq!(h.key(Confirm, false), Some(Route::Quick));
        h.key(Right, false);
        assert_eq!(h.focus.upper_status, Some(StatusButton::Settings));
        h.key(Right, false);
        assert_eq!(h.focus.upper_status, Some(StatusButton::Home));
        h.key(Down, false);
        assert_eq!(h.b.surface(), tool);
        h.key(Up, false);
        h.key(Cancel, false);
        assert!(h.grid_focus());
        assert_eq!(h.b.highlighted().unwrap().key, original);
        h.prefs.set("swap", true);
        h.refresh_layout();
        tree(&mut h, 1);
        tree(&mut h, 0);
        for _ in 0..7 {
            h.key(Down, false);
            if matches!(h.b.surface(), SurfaceFocus::Dock(_)) {
                break;
            }
        }
        assert!(matches!(h.b.surface(), SurfaceFocus::Dock(_)));
        h.key(Down, false);
        assert!(h.focus.upper_status.is_some());
        h.key(Up, false);
        assert!(matches!(h.b.surface(), SurfaceFocus::Dock(_)));
        h.key(Down, false);
        h.key(Cancel, false);
        assert!(h.grid_focus());
    }
    #[test]
    fn dock_is_stable_across_navigation_and_the_grid_remembers_focus() {
        for dual in [true, false] {
            let mut h = home(dual);
            let slot = h.grid_slot();
            let folder = h.b.selected().unwrap().key.clone();
            assert_eq!(
                h.activate(Hit::Dock(DockButton::Add), Gesture::Tap, false),
                Some(Route::Move)
            );
            h.transfer(&folder, shelf::TRAY);
            assert_eq!(h.b.tray_keys(), std::slice::from_ref(&folder));
            assert_eq!(
                h.prefs.load_or_recover_shelf().row(shelf::TRAY),
                h.b.tray_keys()
            );
            h.tab(browser::APPS);
            let app = h.b.selected().unwrap().key.clone();
            h.b.set_pin(&mut h.prefs, shelf::TRAY, &app, true);
            h.b.navigate(Navigate::Tile(h.layout().capacity() - 1));
            let previous = h.b.cursor();
            let targets = |h: &mut Home| {
                tree(h, slot)
                    .nodes
                    .into_iter()
                    .filter(|n| matches!(n.hit, Hit::Tray(_)))
                    .map(|n| n.rect)
                    .collect::<Vec<_>>()
            };
            let original = targets(&mut h);
            assert_eq!(original.len(), 2);
            assert!(original[0].r <= original[1].l);
            h.key(Down, false);
            assert_eq!(h.b.tray_index(), Some(1));
            assert_eq!(original, targets(&mut h));
            assert_eq!(h.key(Confirm, false), Some(Route::Launch(app.clone())));
            h.key(Right, false);
            assert_eq!(h.b.tray_index(), Some(0));
            h.key(Up, false);
            assert!(h.grid_focus());
            assert_eq!(h.b.cursor(), previous);
            assert_eq!(
                h.activate(Hit::Tray(1), Gesture::Hold, false),
                Some(Route::Organize)
            );
            h.back();
            assert_eq!(
                h.activate(Hit::Tray(1), Gesture::Tap, false),
                Some(Route::Launch(app))
            );
            h.activate(Hit::Tray(0), Gesture::Tap, false);
            assert_eq!(h.b.tab().as_key(), folder);
        }
    }
    #[test]
    fn apps_is_reachable_with_any_number_of_pins_and_restores_the_grid() {
        for dual in [false, true] {
            let mut h = home(dual);
            let apps = Hit::Dock(DockButton::Apps);
            for count in 0..=shelf::TRAY_SIZE {
                if count > 0 {
                    let key = h.b.app_keys()[count - 1].clone();
                    h.b.set_pin(&mut h.prefs, shelf::TRAY, &key, true);
                }
                h.b.navigate(Navigate::Tile(h.b.items_count() - 1));
                let last = h.b.cursor();
                h.key(Down, false);
                for _ in 0..=count {
                    if DockTarget::from_surface(h.b.surface()).map(Hit::from) == Some(apps) {
                        break;
                    }
                    h.key(Left, false);
                }
                let slot = h.grid_slot();
                assert_eq!(tree(&mut h, slot).active().unwrap().hit, apps);
                assert_eq!(h.key(Details, false), None);
                assert_eq!(h.key(Options, false), None);
                h.key(Confirm, false);
                assert_eq!(h.b.tab().as_key(), browser::APPS);
                assert!(!tree(&mut h, slot).nodes.iter().any(|n| n.hit == apps));
                h.key(Cancel, false);
                assert!(h.b.home() && h.grid_focus());
                assert_eq!(h.b.cursor(), last);
                assert_eq!(h.b.tray_keys().len(), count);
            }
        }
    }
    #[test]
    fn eight_pins_fit_below_the_grid_at_every_density() {
        for dual in [false, true] {
            let mut h = home(dual);
            let keys = h.b.app_keys()[..shelf::TRAY_SIZE].to_vec();
            for key in &keys {
                h.b.set_pin(&mut h.prefs, shelf::TRAY, key, true);
            }
            let slot = h.grid_slot();
            for (w, height) in [
                (640, 480),
                (720, 720),
                (1280, 720),
                (1280, 800),
                (2520, 1080),
            ] {
                h.attach([screen(w, height); 2], dual);
                for density in Density::ALL {
                    h.set_density(density);
                    let t = tree(&mut h, slot);
                    let p = h.panel();
                    let dock = h.dock();
                    let (hit, button) = dock.items().next().unwrap();
                    let hit = Hit::from(hit);
                    assert_eq!(hit, Hit::Dock(DockButton::Apps));
                    assert_eq!(t.hit(button.x(), button.y()), hit);
                    assert!(button.l >= 2. * h.layout().shift && button.r < dock.tray.l);
                    assert_eq!(button.y(), dock.tray.y());
                    assert!(dock.tray.r <= p.w && dock.tray.b <= p.h);
                    assert!(t.nodes.iter().all(|n| n.hit != Hit::Dock(DockButton::Add)));
                    for i in 0..keys.len() {
                        let r = dock.slot(i);
                        assert_eq!(t.hit(r.x(), r.y()), Hit::Tray(i));
                        assert!(
                            t.nodes
                                .iter()
                                .all(|n| !matches!(n.hit, Hit::Page(_) | Hit::Tile(_))
                                    || n.rect.b <= r.t)
                        );
                    }
                }
            }
        }
    }
    #[test]
    fn rendered_buttons_match_touch_at_all_densities() {
        for dual in [true, false] {
            let mut h = home(dual);
            for w in [(1280, 960), (1920, 1080), (2520, 1080), (1280, 800)] {
                h.attach([screen(w.0, w.1); 2], dual);
                for density in Density::ALL {
                    h.set_density(density);
                    let slot = h.grid_slot();
                    let t = tree(&mut h, slot);
                    assert_eq!(t.nodes.iter().filter(|n| n.selected).count(), 1);
                    for n in t
                        .nodes
                        .iter()
                        .filter(|n| matches!(n.hit, Hit::Tool(_) | Hit::Tile(_)))
                    {
                        assert_eq!(
                            t.hit(n.rect.x(), n.rect.y()),
                            n.hit,
                            "{n:?} {density:?} {w:?}"
                        );
                    }
                    assert_eq!(
                        t.nodes
                            .iter()
                            .any(|n| n.hit == Hit::Tool(HeaderTool::Quick)),
                        !dual
                    );
                    assert!(
                        t.nodes.iter().all(|n| !matches!(n.hit, Hit::Tool(_))
                            || n.rect.b <= h.panel().header_height())
                    );
                    let plus = t
                        .nodes
                        .iter()
                        .find(|n| n.hit == Hit::Dock(DockButton::Add))
                        .unwrap();
                    assert_eq!(
                        t.hit(plus.rect.x(), plus.rect.y()),
                        Hit::Dock(DockButton::Add)
                    );
                    assert_eq!(t.hit(h.panel().w - 18., plus.rect.y()), Hit::None);
                    assert_eq!(
                        t.hit(18., plus.rect.y()),
                        if h.layout().side() {
                            Hit::Artwork
                        } else {
                            Hit::None
                        }
                    );
                }
            }
        }
    }
    #[test]
    fn quick_controls_return_to_the_header_before_back_leaves_the_grid() {
        let mut h = home(false);
        h.b.focus_surface(SurfaceFocus::Tool(HeaderTool::Quick));
        assert_eq!(h.key(Confirm, false), Some(Route::Quick));
        assert_eq!(
            tree(&mut h, 0).active().unwrap().hit,
            Hit::Tool(HeaderTool::Quick)
        );
        assert_eq!(h.key(Cancel, false), None);
        assert!(h.grid_focus());
    }
    #[test]
    fn suspended_shortcuts_keep_the_same_header_and_focus_path() {
        for dual in [false, true] {
            let mut h = home(dual);
            let key = h.b.app_keys()[0].clone();
            for row in [shelf::HOME, shelf::TRAY] {
                h.b.set_pin(&mut h.prefs, row, &key, true);
            }
            h.b.navigate(Navigate::Key(&key));
            let slot = h.grid_slot();
            let header = |h: &mut Home| {
                tree(h, slot)
                    .nodes
                    .into_iter()
                    .filter(|n| matches!(n.hit, Hit::Tool(_)))
                    .map(|n| (n.hit, n.rect))
                    .collect::<Vec<_>>()
            };
            let original = header(&mut h);
            h.running = crate::sessions::now::Status {
                suspended: [key].into(),
                title: "App 0".into(),
            };
            assert_eq!(header(&mut h), original);
            let t = tree(&mut h, slot);
            assert!(t.active().unwrap().label.starts_with("Suspended, "));
            assert!(
                t.nodes
                    .iter()
                    .any(|n| n.hit == Hit::Tray(0) && n.label.starts_with("Tray, Suspended, "))
            );
            if dual {
                let upper = tree(&mut h, 1 - slot);
                let playing = Hit::Status(StatusButton::Playing);
                assert!(upper.nodes.iter().any(|n| n.hit == playing));
                assert_eq!(
                    h.activate(playing, Gesture::Tap, false),
                    Some(Route::Playing)
                );
            }
            assert_eq!(h.key(Menu, false), Some(Route::Menu));
            h.running = Default::default();
            assert_eq!(header(&mut h), original);
            assert!(
                !tree(&mut h, slot)
                    .nodes
                    .iter()
                    .any(|n| n.label.contains("Suspended, "))
            );
        }
    }
    #[test]
    fn folder_keeps_home_inactive_until_dismissal_or_transfer_to_the_tray() {
        let mut h = home(true);
        let slot = h.grid_slot();
        h.open_folder("sys0");
        let t = tree(&mut h, slot);
        assert_eq!(t.collection, Some((2, 4)));
        assert!(
            !t.nodes
                .iter()
                .any(|n| matches!(n.hit, Hit::Dock(_) | Hit::Tray(_)))
        );
        h.b.navigate(Navigate::Tile(3));
        let key = h.b.selected().unwrap().key.clone();
        h.prefs.set(format!("play/{key}"), 1_i64);
        h.b.edit(&mut h.prefs, Edit::RefreshStats(&key));
        let sort = t
            .nodes
            .iter()
            .find(|n| n.hit == Hit::Tool(HeaderTool::Sort))
            .unwrap()
            .rect;
        h.activate(t.hit(sort.x(), sort.y()), Gesture::Tap, false);
        assert_eq!(h.b.order(), browser::Order::Recent);
        assert_eq!(h.b.cursor(), 0);
        assert_eq!(h.b.selected().unwrap().key, key);
        let outside = t.hit(10., 10.);
        assert_eq!(outside, Hit::Shade);
        h.activate(outside, Gesture::Tap, false);
        assert!(h.b.home());
        assert_eq!(h.b.selected().unwrap().key, "sys0");
        h.launch();
        h.transfer(&key, shelf::TRAY);
        assert!(h.b.home());
        assert_eq!(tree(&mut h, slot).active().unwrap().hit, Hit::Tray(0));
    }

    #[test]
    fn settings_is_a_home_folder_across_rescans_and_display_changes() {
        use crate::library::{entry::Setting, shelf::SETTINGS};
        for dual in [false, true] {
            let mut h = home(dual);
            let slot = h.grid_slot();
            assert_eq!(
                h.activate(Hit::Tool(HeaderTool::Primary), Gesture::Tap, true),
                Some(Route::Menu)
            );
            h.b.navigate(Navigate::Key(SETTINGS));
            let i = h.b.cursor();
            let t = tree(&mut h, slot);
            assert_eq!(t.active().unwrap().hit, Hit::Tile(i));
            let folder = h.b.selected().unwrap();
            assert!(folder.folder());
            assert_eq!(folder.count, if dual { 6 } else { 5 });
            assert_eq!(h.key(Confirm, false), None);
            assert_eq!(h.b.tab().as_key(), SETTINGS);
            assert!(h.b.folder() && h.b.sortable());
            assert!(
                h.b.selected()
                    .is_some_and(|e| e.setting() == Some(Setting::Appearance))
            );
            h.b.navigate(Navigate::Key(Setting::System.key()));
            h.b.navigate(Navigate::Reorder);
            h.b.navigate(Navigate::Tile(0));
            h.drop_item(true);
            h.install(example(7, 16, 31), Default::default());
            h.attach([screen(1280, 960), screen(1280, 720)], !dual);
            assert_eq!(h.b.cursor(), 0);
            assert_eq!(h.b.entry(Setting::Companion.key()).is_some(), !dual);
            assert_eq!(
                h.key(Confirm, false),
                Some(Route::Preference(Setting::System))
            );
            assert_eq!(h.key(Cancel, false), None);
            assert!(h.b.home());
            assert_eq!(h.b.cursor(), i);
            assert_eq!(h.b.selected().unwrap().key, SETTINGS);
            h.activate(Hit::Tile(i), Gesture::Tap, false);
            assert_eq!(h.b.tab().as_key(), SETTINGS);
            assert_eq!(
                h.activate(Hit::Tile(0), Gesture::Tap, false),
                Some(Route::Preference(Setting::System))
            );
            h.activate(Hit::Tool(HeaderTool::Primary), Gesture::Tap, false);
            assert!(h.b.home());
            assert_eq!(h.b.cursor(), i);
        }
    }
    #[test]
    fn failed_initial_scan_can_retry_without_seeding_an_empty_tray() {
        use crate::library::entry::{Component, Entry};
        let mut prefs = Prefs::default();
        prefs.set("homeFocus", "sys1");
        let mut h = Home::new("test".into(), prefs, Default::default(), Default::default());
        h.hw.file_access = true;
        h.reading = true;
        assert_eq!(h.key(Confirm, false), None);
        h.reading = false;
        assert_eq!(h.key(Confirm, false), Some(Route::Scan));
        let mut data = crate::testing::example(2, 1, 0);
        let app = Component::parse("com.android.chrome/.Main").unwrap();
        data.apps.push(Entry::application(app, "Chrome".into()));
        h.install(data, Default::default());
        assert_eq!(h.b.selected().unwrap().key, "sys1");
        assert_eq!(h.b.tray_keys().len(), 1);
    }
    #[test]
    fn empty_library_keeps_setup_and_the_settings_folder_accessible() {
        let mut h = home(false);
        h.install(Default::default(), Default::default());
        assert_eq!(h.b.items_count(), 2);
        assert!(h.b.selected().unwrap().is_setup());
        h.hw.file_access = false;
        assert_eq!(h.launch(), Some(Route::Access));
        h.hw.file_access = true;
        assert_eq!(h.launch(), Some(Route::Choose));
        h.key(Right, false);
        h.key(Confirm, false);
        assert_eq!(h.b.tab().as_key(), shelf::SETTINGS);
        h.key(Cancel, false);
        assert_eq!(h.b.selected().unwrap().key, shelf::SETTINGS);
    }
    #[test]
    fn a_tap_previews_a_tile_and_a_second_tap_opens_it() {
        let mut h = home(false);
        h.activate(Hit::Tile(1), Gesture::Tap, false);
        assert!(h.b.home());
        let key = h.b.selected().unwrap().key.clone();
        h.activate(Hit::Tile(1), Gesture::Tap, false);
        assert_eq!(h.b.tab().as_key(), key);
        h.back();
        assert_eq!(h.b.cursor(), 1);
        h.key(Apps, false);
        assert_eq!(h.b.tab().as_key(), browser::APPS);
        h.activate(Hit::Tile(3), Gesture::Preview, true);
        assert_eq!(h.b.cursor(), 3);
        let key = h.b.selected().unwrap().key.clone();
        assert_eq!(
            h.activate(Hit::Tile(3), Gesture::Tap, true),
            Some(Route::Launch(key))
        );
    }
    #[test]
    fn swipe_cancel_and_repeated_pages_keep_the_selection_visible() {
        let mut h = home(false);
        h.tab(browser::APPS);
        let w = h.page_width();
        h.focus.pager.drag(w, -w * 1.62);
        h.swipe(-1450., true);
        assert_eq!(h.b.page_index(), 0);
        h.now += 600;
        tree(&mut h, 0);
        h.page(1);
        h.now += 60;
        tree(&mut h, 0);
        h.page(1);
        h.now += 1000;
        let t = tree(&mut h, 0);
        assert_eq!(t.active().unwrap().hit, Hit::Tile(h.b.cursor()));
        assert_eq!(h.b.page_index(), 2 % h.b.pages());
        assert_eq!(h.focus.pager.offset, 0.);
    }
}
