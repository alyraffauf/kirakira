//! Owns the library and its views. A saved row contains keys, including keys
//! absent on a removed card. Only the projection of that row is draggable.
use crate::{
    input::grid::Grid,
    library::{
        catalog::Catalog,
        entry::{Entry, Kind, Setting},
        gallery,
        scan::Scan,
        search::{self, Filter, JumpList},
    },
    library::{
        prefs::Prefs,
        shelf::{HOME, SETTINGS, Shelf, TRAY, TRAY_SIZE},
    },
};
use std::{
    borrow::Cow,
    cell::OnceCell,
    cmp::Reverse,
    collections::{HashMap, HashSet},
    path::PathBuf,
    sync::Arc,
};

pub const APPS: &str = ":apps";
pub const ALL: &str = ":all";
pub const FAVORITES: &str = ":favorites";
pub const RECENT: &str = ":recent";
pub const SEARCH: &str = ":search";

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum HeaderTool {
    Primary,
    Grid,
    Quick,
    Sort,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum DockButton {
    Apps,
    Add,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Default)]
pub enum SurfaceFocus {
    #[default]
    Grid,
    Tool(HeaderTool),
    Dock(DockButton),
    Tray(usize),
}
mod actions;
mod movement;
mod navigation;
pub use actions::{Destination, DragTarget, Location, MoveOutcome, Pickup, Placement};
mod projection;
mod query;
mod store;
#[cfg(test)]
mod tests;
mod updates;
use navigation::Navigation;
pub use projection::Order;
use projection::ShelfView;
use query::Query;
use store::CatalogIndex;

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub enum Tab {
    #[default]
    Home,
    Apps,
    All,
    Favorites,
    Recent,
    Search,
    Folder(String),
}
impl Tab {
    pub fn parse(key: &str) -> Self {
        match key {
            HOME => Self::Home,
            APPS => Self::Apps,
            ALL => Self::All,
            FAVORITES => Self::Favorites,
            RECENT => Self::Recent,
            SEARCH => Self::Search,
            id => Self::Folder(id.to_owned()),
        }
    }
    pub fn as_key(&self) -> &str {
        match self {
            Self::Home => HOME,
            Self::Apps => APPS,
            Self::All => ALL,
            Self::Favorites => FAVORITES,
            Self::Recent => RECENT,
            Self::Search => SEARCH,
            Self::Folder(id) => id,
        }
    }
}
#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum Empty {
    Scanning,
    Access,
    Choose,
    Customize,
    Rescan,
}
impl Empty {
    pub fn label(self) -> &'static str {
        match self {
            Self::Scanning => "Scanning library…",
            Self::Access => "Allow file access",
            Self::Choose => "Choose ROM folder",
            Self::Customize => "System folders",
            Self::Rescan => "Rescan library",
        }
    }
    pub fn hint(self) -> &'static str {
        match self {
            Self::Scanning => "",
            Self::Access => "KiraKira needs file access to find your games.",
            Self::Choose => "Select the folder that contains your system folders.",
            Self::Customize => "Show a system folder or move a tile here from All games or Apps.",
            Self::Rescan => "No games found. Add games to your ROM folder and scan again.",
        }
    }
}

pub struct Browser {
    store: CatalogIndex,
    view: ShelfView,
    nav: Navigation,
    preview_source: Option<Tab>,
    query: Query,
}
impl Browser {
    pub fn new(prefs: &mut Prefs) -> Self {
        Self {
            store: CatalogIndex::default(),
            view: ShelfView {
                shelf: prefs.load_or_recover_shelf(),
                order: Order::read(prefs),
                apps_home: prefs.flag("appsHome", false),
            },
            nav: Navigation::default(),
            preview_source: None,
            query: Query::default(),
        }
    }
    pub fn tab(&self) -> &Tab {
        self.nav.tab()
    }
    pub fn cursor(&self) -> usize {
        self.nav.cursor()
    }
    pub fn grid(&self) -> Grid {
        self.nav.grid()
    }
    pub fn version(&self) -> u64 {
        self.nav.version()
    }
    pub fn has_art(&self) -> bool {
        self.nav.has_art()
    }
    pub fn items(&self) -> &[String] {
        self.nav.items()
    }
    pub fn shelf(&self) -> &Shelf {
        &self.view.shelf
    }
    pub fn order(&self) -> Order {
        self.view.order
    }
    pub fn filter(&self) -> &Filter {
        &self.query.filter
    }
    pub fn search_revision(&self) -> u64 {
        self.query.search_revision
    }
    pub fn loaded(&self) -> bool {
        self.store.loaded
    }
    pub fn fingerprint(&self) -> &str {
        &self.store.fingerprint
    }
    pub fn edit_shelf<T>(&mut self, edit: impl FnOnce(&mut Shelf) -> T) -> T {
        let result = edit(&mut self.view.shelf);
        self.rebuild();
        result
    }
    pub fn refresh_stats(&mut self, key: &str, prefs: &Prefs) {
        if let Some(e) = self.store.index.get_mut(key) {
            e.refresh_stats(prefs);
            self.rebuild();
        }
    }
    pub fn toggle_logo(&mut self, key: &str, prefs: &mut Prefs) -> Option<()> {
        self.store.index.get_mut(key)?.toggle_logo(prefs);
        self.nav.invalidate();
        Some(())
    }
}
impl Browser {
    pub fn remember_home(&self, prefs: &mut Prefs) {
        let Some(item) = self.selected() else { return };
        let key = if self.home() && !item.is_setup() {
            &item.key
        } else if self.folder() {
            self.tab().as_key()
        } else {
            return;
        };
        prefs.set("homeFocus", key);
    }
    pub fn items_count(&self) -> usize {
        self.items().len()
    }
    pub fn counts(&self) -> (usize, usize) {
        (self.store.games.len(), self.store.systems.len())
    }
    // Temporarily unavailable entries keep their slots until explicitly replaced.
    pub fn needs_tray_replacement(&self, key: &str) -> bool {
        self.shelf().row(TRAY).len() >= TRAY_SIZE && !self.shelf().contains(TRAY, key)
    }
    pub fn tray_keys(&self) -> &[String] {
        self.nav.tray_keys()
    }
    pub fn app_keys(&self) -> &[String] {
        &self.store.apps
    }
    fn entry_at(&self, row: &[String], i: usize) -> Option<&Entry> {
        row.get(i).and_then(|key| self.entry(key))
    }
    pub fn selected(&self) -> Option<&Entry> {
        self.entry_at(self.items(), self.cursor())
    }
    pub fn has_options(&self) -> bool {
        self.selected().is_some_and(|e| !e.is_setup())
    }
    pub fn highlighted_row(&self) -> (&[String], usize) {
        match self.tray_index() {
            Some(i) => (self.tray_keys(), i),
            None => (self.items(), self.cursor()),
        }
    }
    pub fn highlighted(&self) -> Option<&Entry> {
        let (row, index) = self.highlighted_row();
        self.entry_at(row, index)
    }
    #[cfg(test)]
    pub fn find_app(&self, package: &str) -> Option<&Entry> {
        self.store
            .apps
            .iter()
            .filter_map(|k| self.store.index.get(k))
            .find(|e| e.app().is_some_and(|c| c.package == package))
    }
    pub fn system(&self) -> bool {
        self.store
            .index
            .get(self.tab().as_key())
            .and_then(Entry::system)
            .is_some()
    }
    pub fn folder(&self) -> bool {
        self.store
            .index
            .get(self.tab().as_key())
            .is_some_and(Entry::folder)
    }
    pub fn side_cover_folder(&self, game: &Entry) -> Option<&Entry> {
        if !navigation::has_side_cover(game) {
            return None;
        }
        self.entry(self.tab().as_key()).filter(|e| e.folder())
    }
    pub fn home(&self) -> bool {
        self.tab() == &Tab::Home
    }
    pub fn sortable(&self) -> bool {
        (self.home() || self.view.shelf.custom(self.tab().as_key()))
            && !self.entry_at(self.items(), 0).is_some_and(Entry::is_setup)
    }
    pub fn empty(&self, access: bool, reading: bool) -> Option<Empty> {
        if !self.store.loaded {
            return Some(if reading {
                Empty::Scanning
            } else if access {
                Empty::Rescan
            } else {
                Empty::Access
            });
        }
        if (!self.items().is_empty() && !self.selected().is_some_and(Entry::is_setup))
            || (!self.home() && self.tab() != &Tab::All)
        {
            return None;
        }
        Some(if reading {
            Empty::Scanning
        } else if self.home() && !self.store.systems.is_empty() {
            Empty::Customize
        } else if !access {
            Empty::Access
        } else if self.store.roots.is_empty() {
            Empty::Choose
        } else {
            Empty::Rescan
        })
    }
    pub fn title(&self) -> String {
        match self.tab() {
            Tab::Home => "Home".into(),
            Tab::Apps => "Apps".into(),
            Tab::All => "All games".into(),
            Tab::Favorites => "Favorites".into(),
            Tab::Recent => "Recently played".into(),
            Tab::Search => self.query.filter.summary(|id| {
                self.store
                    .index
                    .get(id)
                    .map_or_else(|| id.into(), |e| e.title.clone())
            }),
            Tab::Folder(id) => self
                .store
                .index
                .get(id)
                .map_or_else(|| "Games".into(), |e| e.title.clone()),
        }
    }
    fn refresh(&mut self) {
        self.preview_source = None;
        let row = self.project_tab(self.tab().clone());
        self.nav.refresh(row, &self.store);
    }
    pub fn home_backdrop(&self, capacity: usize) -> &[String] {
        self.nav.home_backdrop(capacity)
    }
    pub(super) fn open(&mut self, target: Tab) {
        self.preview_source = None;
        let row = self.project_tab(target);
        self.nav.open(row, &self.store);
    }
    pub fn toggle_apps_home(&mut self, prefs: &mut Prefs) {
        self.view.apps_home = !self.view.apps_home;
        prefs.set("appsHome", self.view.apps_home);
        self.refresh();
    }
    pub fn apps_home(&self) -> bool {
        self.view.apps_home
    }
    fn home_items(&mut self) -> Vec<String> {
        if self.view.apps_home && !self.store.apps.is_empty() {
            let mut items = self.store.apps.clone();
            if self.store.index.contains_key(SETTINGS) {
                items.push(SETTINGS.into());
            }
            return items;
        }
        let mut items = self.view.resolve(&self.store, HOME);
        // Keep setup available alongside Settings on a fresh device. This
        // temporary action is never written into the user's Home order.
        if items.as_slice() == [SETTINGS] {
            let setup = Entry::setup(!self.store.systems.is_empty());
            items.insert(0, setup.key.clone());
            self.store.index.insert(setup.key.clone(), setup);
        }
        items
    }
    fn project_tab(&mut self, mut tab: Tab) -> Row {
        let mut items = match &tab {
            Tab::Home => self.home_items(),
            Tab::Apps => self.store.apps.clone(),
            Tab::All => self.store.games.clone(),
            Tab::Favorites => self.store.favorites(),
            Tab::Recent => self.store.recent(),
            Tab::Search => self.results(&self.query.filter),
            Tab::Folder(id) if self.entry(id).is_some_and(Entry::folder) => {
                self.view.contents(&self.store, id).into_owned()
            }
            Tab::Folder(_) => {
                tab = Tab::Home;
                self.home_items()
            }
        };
        if matches!(tab, Tab::All | Tab::Favorites | Tab::Search) {
            self.view.sort(&self.store, &mut items);
        }
        let backdrop = if matches!(&tab, Tab::Folder(_)) {
            self.home_items()
        } else {
            vec![]
        };
        Row {
            tab,
            items,
            backdrop,
        }
    }
}

#[derive(Default)]
struct Row {
    tab: Tab,
    items: Vec<String>,
    backdrop: Vec<String>,
}
