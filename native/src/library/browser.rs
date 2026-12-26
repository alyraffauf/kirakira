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

pub const APPS: &str = ":apps";
pub const ALL: &str = ":all";
pub const FAVORITES: &str = ":favorites";
pub const RECENT: &str = ":recent";
pub const SEARCH: &str = ":search";

pub struct FolderPreview<'a> {
    keys: Cow<'a, [String]>,
    cursor: usize,
    pub has_art: bool,
}
impl FolderPreview<'_> {
    pub fn page(&self, size: usize) -> &[String] {
        let start = self.cursor / size.max(1) * size;
        &self.keys[start..self.keys.len().min(start + size)]
    }
}

#[derive(Default, Debug, Clone, Copy, Eq, PartialEq)]
pub enum Order {
    #[default]
    Title,
    Recent,
    Playtime,
}
impl Order {
    pub const ALL: [Self; 3] = [Self::Title, Self::Recent, Self::Playtime];
    pub fn read(prefs: &Prefs) -> Self {
        Self::ALL
            .into_iter()
            .find(|o| o.key() == prefs.string("sortOrder"))
            .unwrap_or_default()
    }
    pub fn key(self) -> &'static str {
        match self {
            Self::Title => "TITLE",
            Self::Recent => "RECENT",
            Self::Playtime => "PLAYTIME",
        }
    }
    pub fn label(self) -> &'static str {
        match self {
            Self::Title => "Title",
            Self::Recent => "Recent",
            Self::Playtime => "Most played",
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
    catalog: Arc<Catalog>,
    pub roots: Vec<PathBuf>,
    warnings: Vec<String>,
    pub fingerprint: String,
    pub loaded: bool,
    pub index: HashMap<String, Entry>,
    pub apps: Vec<String>,
    pub games: Vec<String>,
    pub systems: Vec<String>,
    by_system: HashMap<String, Vec<String>>,
    pub shelf: Shelf,
    pub order: Order,
    pub filter: Filter,
    pub achievements: HashSet<String>,
    search: OnceCell<search::Index>,
    pub search_revision: u64,
    jumps: OnceCell<JumpList>,
    pub items: Vec<String>,
    pub tray: Vec<String>,
    pub tab: String,
    surface: SurfaceFocus,
    pub cursor: usize,
    pub grid: Grid,
    origin: Option<usize>,
    home_backdrop: Vec<String>,
    positions: HashMap<String, usize>,
    pub version: u64,
    pub has_art: bool,
}
impl Browser {
    pub fn new(prefs: &mut Prefs) -> Self {
        Self {
            catalog: Arc::default(),
            roots: vec![],
            warnings: vec![],
            fingerprint: String::new(),
            loaded: false,
            index: HashMap::new(),
            apps: vec![],
            games: vec![],
            systems: vec![],
            by_system: HashMap::new(),
            shelf: prefs.load_or_recover_shelf(),
            order: Order::read(prefs),
            filter: Filter::default(),
            achievements: HashSet::new(),
            search: OnceCell::new(),
            search_revision: 0,
            jumps: OnceCell::new(),
            items: vec![],
            tray: vec![],
            tab: HOME.into(),
            surface: SurfaceFocus::Grid,
            cursor: 0,
            grid: Grid {
                columns: 4,
                rows: 2,
            },
            origin: None,
            home_backdrop: vec![],
            positions: HashMap::new(),
            version: 0,
            has_art: false,
        }
    }
    pub fn first_warning(&self) -> Option<&str> {
        self.warnings.first().map(String::as_str)
    }
    pub fn install(&mut self, scan: Scan, prefs: &mut Prefs, dual: bool) {
        self.catalog = Arc::new(scan.catalog);
        self.warnings = scan.warnings;
        self.roots = scan.roots;
        self.fingerprint = scan.fingerprint;
        self.index.clear();
        self.by_system.clear();
        self.games.clear();
        self.apps.clear();
        self.systems.clear();
        let updated = !scan.restored.ptr_eq(&prefs.snapshot());
        for mut g in scan.games {
            if updated {
                g.restore(prefs);
            }
            self.by_system
                .entry(g.system_id().into())
                .or_default()
                .push(g.key.clone());
            self.games.push(g.key.clone());
            self.index.insert(g.key.clone(), g);
        }
        for mut app in scan.apps {
            if updated {
                app.restore(prefs);
            }
            self.apps.push(app.key.clone());
            self.index.insert(app.key.clone(), app);
        }
        for system in scan.systems {
            self.systems.push(system.id.clone());
            self.index
                .insert(system.id.clone(), Entry::system_folder(system));
        }
        let first_load = !self.loaded;
        self.loaded = true;
        let new_layout = self.shelf.row(HOME).is_empty();
        let changed = self.shelf.reconcile(&self.systems, &self.games, &self.apps);
        if self
            .shelf
            .settings(Setting::ALL.into_iter().map(Setting::key), new_layout)
            || changed
        {
            prefs.save_shelf(&self.shelf);
        }
        for section in Setting::ALL {
            if section != Setting::Companion || dual {
                self.add_setting(section, prefs);
            }
        }
        self.rebuild();
        if first_load && self.home() {
            self.focus(prefs.string("homeFocus"));
        }
    }
    pub fn remember_home(&self, prefs: &mut Prefs) {
        let Some(item) = self.selected() else { return };
        let key = if self.home() && !item.is_setup() {
            &item.key
        } else if self.folder() {
            &self.tab
        } else {
            return;
        };
        prefs.set("homeFocus", key.as_str());
    }
    fn add_setting(&mut self, section: Setting, prefs: &Prefs) {
        let mut e = Entry::shortcut(section);
        e.restore(prefs);
        self.index.insert(e.key.clone(), e);
    }
    pub fn companion_available(&mut self, prefs: &Prefs, dual: bool) {
        let section = Setting::Companion;
        if !self.index.contains_key(SETTINGS) || self.index.contains_key(section.key()) == dual {
            return;
        }
        if dual {
            self.add_setting(section, prefs);
        } else {
            self.index.remove(section.key());
        }
        self.rebuild();
    }
    pub fn replace_apps(
        &mut self,
        packages: &HashSet<String>,
        replacements: Vec<Entry>,
        prefs: &mut Prefs,
    ) -> bool {
        let mut changed = HashSet::new();
        self.apps.retain(|k| {
            let remove = self
                .index
                .get(k)
                .and_then(Entry::app)
                .is_some_and(|a| packages.contains(&a.package));
            if remove {
                changed.insert(k.clone());
                self.index.remove(k);
            }
            !remove
        });
        for e in replacements {
            changed.insert(e.key.clone());
            self.apps.push(e.key.clone());
            self.index.insert(e.key.clone(), e);
        }
        if changed.is_empty() {
            return false;
        }
        self.apps
            .sort_by_cached_key(|key| self.index[key].title.to_lowercase());
        if self.shelf.reconcile(&self.systems, &self.games, &self.apps) {
            prefs.save_shelf(&self.shelf);
            self.rebuild();
            return true;
        }
        let affected = |row: &[String]| row.iter().any(|key| changed.contains(key));
        self.refresh_folders(|b, id| affected(b.shelf.row(id)));
        self.refresh_tray();
        if matches!(self.tab.as_str(), APPS | FAVORITES | SEARCH)
            || affected(self.shelf.row(&self.tab))
        {
            self.refresh();
        }
        true
    }
    /// The lower screen needs the app drawer, tray, and current game only.
    /// Do not retain ROMs or shortcuts left over from a previous launch.
    pub fn bind_companion(&mut self, source: &Self, key: &str) -> bool {
        let Some(current) = source.entry(key) else {
            return false;
        };
        self.index.clear();
        self.index.insert(key.to_owned(), current.clone());
        for id in source.apps.iter().chain(&source.tray) {
            if let Some(item) = source.entry(id) {
                self.index.insert(id.clone(), item.clone());
            }
        }
        self.apps.clone_from(&source.apps);
        self.tray.clone_from(&source.tray);
        self.catalog = Arc::clone(&source.catalog);
        self.achievements.clear();
        if source.has_achievements(key) {
            self.achievements.insert(key.to_owned());
        }
        self.loaded = true;
        true
    }
    pub fn update_matches(&mut self, matched: impl Fn(&str) -> bool) {
        self.search_revision += 1;
        self.achievements.clear();
        self.achievements
            .extend(self.games.iter().filter(|k| matched(k)).cloned());
        if self.tab == SEARCH && self.filter.achievements {
            self.refresh();
        }
    }
    pub fn has_achievements(&self, key: &str) -> bool {
        self.achievements.contains(key)
    }
    pub fn any_achievements(&self) -> bool {
        !self.achievements.is_empty()
    }
    pub fn entry(&self, key: &str) -> Option<&Entry> {
        self.index.get(key)
    }
    pub fn entry_mut(&mut self, key: &str) -> Option<&mut Entry> {
        self.index.get_mut(key)
    }
    pub fn games(&self) -> impl Iterator<Item = &Entry> {
        self.games.iter().filter_map(|k| self.entry(k))
    }
    pub fn games_mut(&mut self) -> impl Iterator<Item = &mut Entry> {
        self.index.values_mut().filter(|e| e.data().is_some())
    }
    pub fn apps(&self) -> impl Iterator<Item = &Entry> {
        self.apps.iter().filter_map(|k| self.entry(k))
    }
    pub fn systems(&self) -> impl Iterator<Item = &Entry> {
        self.systems.iter().filter_map(|k| self.entry(k))
    }
    pub fn catalog(&self) -> Arc<Catalog> {
        Arc::clone(&self.catalog)
    }
    pub fn key_at(&self, i: usize, tray: bool) -> Option<&String> {
        if tray {
            self.tray.get(i)
        } else {
            self.items.get(i)
        }
    }
    pub fn surface(&self) -> SurfaceFocus {
        self.surface
    }
    pub fn focus_surface(&mut self, focus: SurfaceFocus) {
        self.surface = match focus {
            SurfaceFocus::Tray(i) if i >= self.tray.len() => SurfaceFocus::Grid,
            _ => focus,
        };
    }
    pub fn tray_index(&self) -> Option<usize> {
        if let SurfaceFocus::Tray(i) = self.surface {
            Some(i)
        } else {
            None
        }
    }
    pub fn tray_focused(&self) -> bool {
        self.tray_index().is_some()
    }
    pub fn items_count(&self) -> usize {
        self.items.len()
    }
    pub fn counts(&self) -> (usize, usize) {
        (self.games.len(), self.systems.len())
    }
    // Temporarily unavailable entries keep their slots until explicitly replaced.
    pub fn tray_full(&self) -> bool {
        self.shelf.row(TRAY).len() >= TRAY_SIZE
    }
    pub fn tray_keys(&self) -> &[String] {
        &self.tray
    }
    pub fn app_keys(&self) -> &[String] {
        &self.apps
    }
    pub fn resize(&mut self, grid: Grid) {
        self.grid = grid;
        if self.tray_index().is_some_and(|i| i >= self.tray.len()) {
            self.surface = SurfaceFocus::Grid;
        }
    }
    pub fn focus_tray(&mut self, index: Option<usize>) {
        self.focus_surface(index.map_or(SurfaceFocus::Grid, SurfaceFocus::Tray));
    }
    pub fn select_order(&mut self, prefs: &mut Prefs, order: Order) {
        self.order = order;
        prefs.set("sortOrder", order.key());
        self.refresh();
    }
    pub fn order_label(&self) -> &'static str {
        self.order.label()
    }
    pub fn toggle_auto_add(&mut self, prefs: &mut Prefs) {
        self.shelf.toggle_auto_add();
        prefs.save_shelf(&self.shelf);
    }
    pub fn auto_add(&self) -> bool {
        self.shelf.show_new()
    }
    pub fn visible(&self, id: &str) -> bool {
        self.shelf.visible(id)
    }
    pub fn show_system(&mut self, prefs: &mut Prefs, id: &str, show: bool) {
        if show {
            self.shelf.remove(TRAY, id);
        }
        self.shelf.show(id, show);
        self.refresh_tray();
        self.save_shelf(prefs);
        self.refresh();
    }
    pub fn pinned(&self, row: &str, key: &str) -> bool {
        self.shelf.contains(row, key)
    }
    #[cfg(test)]
    pub fn set_pin(&mut self, prefs: &mut Prefs, row: &str, key: &str, pinned: bool) {
        let changed = if pinned {
            self.shelf.add(row, key)
        } else {
            self.shelf.remove(row, key)
        };
        if changed {
            self.save_shelf(prefs);
            self.rebuild();
        }
    }
    pub fn save_shelf(&self, prefs: &mut Prefs) {
        prefs.save_shelf(&self.shelf);
    }
    fn entry_at(&self, row: &[String], i: usize) -> Option<&Entry> {
        row.get(i).and_then(|key| self.entry(key))
    }
    pub fn selected(&self) -> Option<&Entry> {
        self.entry_at(&self.items, self.cursor)
    }
    pub fn has_options(&self) -> bool {
        self.selected().is_some_and(|e| !e.is_setup())
    }
    pub fn highlighted_row(&self) -> (&[String], usize) {
        match self.tray_index() {
            Some(i) => (&self.tray, i),
            None => (&self.items, self.cursor),
        }
    }
    pub fn highlighted(&self) -> Option<&Entry> {
        let (row, index) = self.highlighted_row();
        self.entry_at(row, index)
    }
    #[cfg(test)]
    pub fn find_app(&self, package: &str) -> Option<&Entry> {
        self.apps
            .iter()
            .filter_map(|k| self.index.get(k))
            .find(|e| e.app().is_some_and(|c| c.package == package))
    }
    pub fn system(&self) -> bool {
        self.index.get(&self.tab).and_then(Entry::system).is_some()
    }
    pub fn folder(&self) -> bool {
        self.index.get(&self.tab).is_some_and(Entry::folder)
    }
    pub fn game_folder(&self) -> bool {
        self.tab != SETTINGS && self.folder()
    }
    pub fn home(&self) -> bool {
        self.tab == HOME
    }
    pub fn moving(&self) -> bool {
        self.origin.is_some()
    }
    pub fn sortable(&self) -> bool {
        (self.home() || self.shelf.custom(&self.tab))
            && !self.entry_at(&self.items, 0).is_some_and(Entry::is_setup)
    }
    pub fn bottom_row(&self) -> bool {
        let columns = self.grid.columns.max(1) as usize;
        (self.cursor / columns + 1) * columns
            >= self.items.len().min(self.start() + self.capacity())
    }
    pub fn capacity(&self) -> usize {
        (self.grid.columns * self.grid.rows).max(1) as usize
    }
    pub fn page_index(&self) -> usize {
        self.cursor / self.capacity()
    }
    pub fn start(&self) -> usize {
        self.page_index() * self.capacity()
    }
    pub fn pages(&self) -> usize {
        self.items.len().div_ceil(self.capacity()).max(1)
    }
    pub fn empty(&self, access: bool, reading: bool) -> Option<Empty> {
        if !self.loaded {
            return Some(if reading {
                Empty::Scanning
            } else if access {
                Empty::Rescan
            } else {
                Empty::Access
            });
        }
        if (!self.items.is_empty() && !self.selected().is_some_and(Entry::is_setup))
            || (!self.home() && self.tab != ALL)
        {
            return None;
        }
        Some(if reading {
            Empty::Scanning
        } else if self.home() && !self.systems.is_empty() {
            Empty::Customize
        } else if !access {
            Empty::Access
        } else if self.roots.is_empty() {
            Empty::Choose
        } else {
            Empty::Rescan
        })
    }
    pub fn title(&self) -> String {
        match self.tab.as_str() {
            HOME => "Home".into(),
            APPS => "Apps".into(),
            ALL => "All games".into(),
            FAVORITES => "Favorites".into(),
            RECENT => "Recently played".into(),
            SEARCH => self.filter.summary(|id| {
                self.index
                    .get(id)
                    .map_or_else(|| id.into(), |e| e.title.clone())
            }),
            id => self
                .index
                .get(id)
                .map_or_else(|| "Games".into(), |e| e.title.clone()),
        }
    }
    pub fn rebuild(&mut self) {
        self.index
            .retain(|k, e| !matches!(e.kind, Kind::Collection) || self.shelf.custom(k));
        for key in &self.systems {
            if let Some(entry) = self.index.get_mut(key) {
                entry.title = self
                    .shelf
                    .name(key)
                    .unwrap_or_else(|| entry.platform())
                    .to_owned();
            }
        }
        for (id, name) in self.shelf.collections() {
            self.index.insert(id.clone(), Entry::collection(id, name));
        }
        self.refresh_folders(|_, _| true);
        self.refresh_tray();
        self.refresh();
    }
    fn refresh_folders(&mut self, affected: impl Fn(&Self, &str) -> bool) {
        self.search.take();
        self.search_revision += 1;
        let folders: Vec<_> = self
            .shelf
            .collections()
            .map(|(id, _)| id)
            .chain(&self.systems)
            .filter(|id| affected(self, id))
            .cloned()
            .collect();
        for key in folders {
            self.refresh_folder(&key);
        }
    }
    pub fn folders(&self) -> impl Iterator<Item = &String> {
        self.shelf
            .row(HOME)
            .iter()
            .chain(
                self.shelf
                    .row(TRAY)
                    .iter()
                    .filter(|key| !self.shelf.contains(HOME, key)),
            )
            .filter(|key| self.index.get(*key).is_some_and(Entry::folder))
    }
    fn refresh_folder(&mut self, id: &str) {
        let Some(e) = self.index.get(id) else { return };
        let entries = self.contents(id);
        let items: Vec<_> = entries.iter().filter_map(|k| self.index.get(k)).collect();
        let art = gallery::select(e, &items, &self.shelf);
        let count = entries.len();
        let illustrated = items.into_iter().any(Self::illustrated);
        let folder = self.index.get_mut(id).unwrap();
        folder.art = art;
        folder.count = count;
        folder.illustrated_folder = illustrated;
    }
    fn refresh_containers(&mut self, keys: &[impl AsRef<str>]) {
        self.refresh_folders(|b, id| {
            keys.iter().any(|k| {
                let key = k.as_ref();
                b.index.get(key).is_some_and(|e| e.system_id() == id) || b.shelf.contains(id, key)
            })
        });
    }
    // Metadata edits and downloads can add pictures. Use art_changed for
    // removals, which must also clear a folder's last picture.
    pub fn metadata_changed(&mut self, keys: &[impl AsRef<str>]) {
        let pictured: Vec<_> = keys
            .iter()
            .map(AsRef::as_ref)
            .filter(|&key| {
                self.index
                    .get(key)
                    .is_some_and(|e| e.art.box_art().exists() || e.art.logo.is_some())
            })
            .collect();
        self.refresh_containers(&pictured);
        if self.sortable() {
            // Reopening a manually ordered grid would undo an in-progress move.
            self.refresh_illustration();
        } else {
            self.refresh();
        }
    }
    pub fn art_changed(&mut self, key: &str) {
        self.refresh_containers(&[key]);
        self.refresh_illustration();
    }
    fn refresh_illustration(&mut self) {
        self.has_art =
            self.tab != APPS && self.items.iter().any(|k| Self::illustrated(&self.index[k]));
        self.version += 1;
    }
    pub fn favorite(&mut self, prefs: &mut Prefs, key: &str) {
        let Some(e) = self.index.get_mut(key) else {
            return;
        };
        e.set_favorite(prefs, !e.favorite);
        // Only games with pictures can change a folder's choice of banner.
        if e.art.box_art().exists() {
            self.refresh_containers(&[key]);
        } else {
            self.search_revision += 1;
        }
        // Favorites affect membership in these lists, never the sort order.
        if self.tab == FAVORITES || (self.tab == SEARCH && self.filter.favorites) {
            self.refresh();
        } else {
            self.version += 1;
        }
    }
    pub fn refresh_tray(&mut self) {
        let tray = self.resolve(TRAY);
        if let Some(i) = self.tray_index() {
            self.surface = self
                .tray
                .get(i)
                .and_then(|key| tray.iter().position(|candidate| candidate == key))
                .map_or(SurfaceFocus::Grid, SurfaceFocus::Tray);
        }
        self.tray = tray;
    }
    pub fn shift_tray(&mut self, delta: i32) {
        if let SurfaceFocus::Tray(i) = self.surface
            && i < self.tray.len()
        {
            let j = (i as i64 + delta as i64).rem_euclid(self.tray.len() as i64) as usize;
            self.tray.swap(i, j);
            self.surface = SurfaceFocus::Tray(j);
            self.shelf.reorder(TRAY, &self.tray);
        }
    }
    fn resolve(&self, id: &str) -> Vec<String> {
        self.shelf
            .row(id)
            .iter()
            .filter(|key| {
                self.index.get(*key).is_some_and(|e| {
                    if !e.folder() || id == TRAY {
                        return true;
                    }
                    id == HOME && (e.system().is_none() || self.shelf.visible(key))
                })
            })
            .cloned()
            .collect()
    }
    fn sort(&self, keys: &mut [String]) {
        keys.sort_by_cached_key(|key| {
            let e = &self.index[key];
            let rank = match self.order {
                Order::Title => (0, 0, 0),
                Order::Recent => (0, 0, e.last_played),
                Order::Playtime => (e.playtime, e.plays, e.last_played),
            };
            (
                Reverse(rank),
                e.sort_name().to_lowercase(),
                e.title.to_lowercase(),
            )
        });
    }
    // Title-ordered system folders can share the scanned list. Only
    // alternate sorting, pins or moves require an owned projection.
    fn contents(&self, id: &str) -> Cow<'_, [String]> {
        let mut pins = self.resolve(id);
        let Some(games) = self.by_system.get(id) else {
            return Cow::Owned(pins);
        };
        let moved = self.shelf.moved_from(id);
        if self.order == Order::Title && pins.is_empty() && moved.is_none() {
            return Cow::Borrowed(games);
        }
        let mut rest = if let Some(moved) = moved {
            pins.retain(|key| !moved.contains_key(key));
            games
                .iter()
                .filter(|key| !moved.contains_key(*key))
                .cloned()
                .collect()
        } else {
            games.clone()
        };
        if self.order != Order::Title {
            self.sort(&mut rest);
        }
        if pins.is_empty() {
            return Cow::Owned(rest);
        }
        let seen: HashSet<_> = pins.iter().collect();
        rest.retain(|k| !seen.contains(k));
        pins.extend(rest);
        Cow::Owned(pins)
    }
    fn position(&self, id: &str, len: usize) -> usize {
        self.positions
            .get(id)
            .copied()
            .unwrap_or(0)
            .min(len.saturating_sub(1))
    }
    fn illustrated(e: &Entry) -> bool {
        e.folder()
            || e.setting().is_some()
            || e.art.hero.exists()
            || e.art.logo.is_some()
            || crate::library::embedded::supported(e, true)
    }
    // Never sort a large folder just to guess what to decode during a frame.
    // Borrowed lists are cheap at any size.
    fn cheap_preview(&self, id: &str) -> bool {
        let pins = self.shelf.row(id).len();
        (pins == 0 && self.order == Order::Title && self.shelf.moved_from(id).is_none())
            || pins + self.by_system.get(id).map_or(0, Vec::len) <= 256
    }
    pub fn preview(&self, id: &str) -> Option<FolderPreview<'_>> {
        if !self.cheap_preview(id) {
            return None;
        }
        let keys = self.contents(id);
        Some(FolderPreview {
            cursor: self.position(id, keys.len()),
            has_art: self.index.get(id)?.illustrated_folder,
            keys,
        })
    }
    pub fn search_index(&self) -> &search::Index {
        self.search.get_or_init(|| {
            search::Index::new(
                self.games
                    .iter()
                    .chain(&self.apps)
                    .chain(self.shelf.collections().map(|(key, _)| key))
                    .filter_map(|k| self.index.get(k))
                    .chain(
                        Setting::ALL
                            .into_iter()
                            .filter_map(|s| self.index.get(s.key())),
                    ),
            )
        })
    }
    pub fn results(&self, f: &Filter) -> Vec<String> {
        self.search_index().find(&self.index, f, &self.achievements)
    }
    pub fn jumps(&self) -> Option<&JumpList> {
        if !self.loaded
            || self.home()
            || self.moving()
            || self.tab == RECENT
            || self.items.len() < 2
        {
            return None;
        }
        Some(
            self.jumps
                .get_or_init(|| JumpList::new(self.items.iter().filter_map(|k| self.index.get(k)))),
        )
    }
    pub fn refresh(&mut self) {
        let surface = self.surface;
        let selected = self.items.get(self.cursor).cloned();
        self.open(&self.tab.clone());
        if let Some(key) = selected {
            self.focus(&key);
        }
        self.focus_surface(surface);
    }
    pub fn home_backdrop(&self, capacity: usize) -> &[String] {
        let keys = &self.home_backdrop;
        let cursor = keys
            .iter()
            .position(|k| k == &self.tab)
            .unwrap_or_else(|| self.position(HOME, keys.len()));
        let capacity = capacity.max(1);
        let start = cursor / capacity * capacity;
        &keys[start..keys.len().min(start + capacity)]
    }
    pub fn open(&mut self, target: &str) {
        self.surface = SurfaceFocus::Grid;
        self.finish_move(false);
        self.positions.insert(self.tab.clone(), self.cursor);
        self.tab = target.into();
        let mut items = match target {
            HOME => self.resolve(HOME),
            APPS => self.apps.clone(),
            ALL => self.games.clone(),
            FAVORITES => self
                .games
                .iter()
                .chain(&self.apps)
                .chain(
                    Setting::ALL
                        .into_iter()
                        .filter_map(|s| self.index.get(s.key()).map(|e| &e.key)),
                )
                .filter(|k| self.index[*k].favorite)
                .cloned()
                .collect(),
            RECENT => {
                let mut recent: Vec<_> = self
                    .games
                    .iter()
                    .filter(|k| self.index[*k].last_played > 0)
                    .cloned()
                    .collect();
                recent.sort_by_key(|k| Reverse(self.index[k].last_played));
                recent
            }
            SEARCH => self.results(&self.filter),
            _ if self.folder() => self.contents(target).into_owned(),
            _ => {
                self.tab = HOME.into();
                self.resolve(HOME)
            }
        };
        // Keep setup available alongside Settings on a fresh device. This
        // temporary action is never written into the user's Home order.
        if self.home() && items == [SETTINGS] {
            let setup = Entry::setup(!self.systems.is_empty());
            items.insert(0, setup.key.clone());
            self.index.insert(setup.key.clone(), setup);
        }
        if matches!(target, ALL | FAVORITES | SEARCH) {
            self.sort(&mut items);
        }
        if self.game_folder() {
            self.home_backdrop = self.resolve(HOME);
        }
        self.items = items;
        self.cursor = self.position(&self.tab, self.items.len());
        self.jumps.take();
        self.refresh_illustration();
    }
    pub fn restore(&mut self, tab: &str, key: &str, filter: Filter) {
        self.filter = filter;
        if tab.starts_with(':') || self.entry(tab).is_some_and(|e| e.folder()) {
            self.open(tab);
            self.focus(key);
        }
    }
    pub fn apply(&mut self, mut filter: Filter, result: Option<&str>) {
        filter.query = filter.query.trim().into();
        self.filter = filter;
        self.open(if result.is_some() || self.filter.active() {
            SEARCH
        } else {
            ALL
        });
        self.cursor = 0;
        if let Some(key) = result {
            self.focus(key);
        }
    }
    pub fn focus(&mut self, key: &str) {
        if let Some(i) = self.items.iter().position(|k| k == key) {
            self.cursor = i;
        }
    }
    pub fn replace_tray(&mut self, prefs: &mut Prefs, old: &str, key: &str) {
        let mut order = self.shelf.row(TRAY).to_vec();
        let Some(slot) = order.iter_mut().find(|id| id.as_str() == old) else {
            return;
        };
        let Some(item) = self.index.get(key) else {
            return;
        };
        *slot = key.to_owned();
        // A removed card can leave both games and hidden system folders in the tray.
        let system = self
            .index
            .get(old)
            .map_or_else(
                || {
                    if !self.shelf.visible(old) {
                        old
                    } else if old.starts_with(super::shelf::APP_PREFIX) {
                        ""
                    } else {
                        old.split_once('/').map_or("", |(id, _)| id)
                    }
                },
                Entry::system_id,
            )
            .to_owned();
        self.shelf.relocate(old, &system, HOME);
        self.shelf.relocate(key, item.system_id(), TRAY);
        self.shelf.reorder(TRAY, &order);
        self.save_shelf(prefs);
        self.rebuild();
        self.focus_tray(self.tray.iter().position(|k| k == key));
    }
    pub fn transfer(&mut self, prefs: &mut Prefs, key: &str, to: &str) {
        let Some(item) = self.index.get(key) else {
            return;
        };
        self.shelf.relocate(key, item.system_id(), to);
        self.finish_move(to == HOME);
        self.save_shelf(prefs);
        self.rebuild();
    }
    pub fn can_drag(&self, item: &Entry) -> bool {
        !item.is_setup() && (!item.folder() || (self.sortable() && self.items_count() > 1))
    }
    pub fn destination_folder(&self, id: &str) -> bool {
        id != SETTINGS
            && (self.shelf.visible(id) || self.shelf.contains(TRAY, id))
            && self.entry(id).is_some_and(Entry::folder)
    }
    pub fn lift(&mut self) {
        self.origin = Some(self.cursor);
    }
    /// Stage a tile on the visible grid without editing the saved shelf.
    pub fn preview_home(&mut self) {
        let Some(key) = self.items.get(self.cursor).cloned() else {
            return;
        };
        let source = self.tab.clone();
        self.open(HOME);
        self.items.retain(|k| !self.index[k].is_setup());
        self.cursor = self
            .items
            .iter()
            .position(|k| k == &key)
            .unwrap_or_else(|| {
                let slot = self
                    .items
                    .iter()
                    .position(|k| k == &source)
                    .map_or(self.items.len(), |i| i + 1);
                self.items.insert(slot, key);
                slot
            });
        self.refresh_illustration();
        self.lift();
    }
    pub fn begin_move(&mut self) {
        if self.sortable() && self.selected().is_some() && !self.moving() {
            self.lift();
        }
    }
    pub fn finish_move(&mut self, save: bool) {
        if let Some(origin) = self.origin {
            if save && self.sortable() {
                self.shelf.reorder(&self.tab, &self.items);
                if self.shelf.custom(&self.tab) {
                    self.refresh_folder(&self.tab.clone());
                }
            } else {
                self.go(origin);
            }
        }
        self.origin = None;
    }
    pub fn go(&mut self, to: usize) {
        if to >= self.items.len() || to == self.cursor {
            return;
        }
        if self.moving() {
            let item = self.items.remove(self.cursor);
            self.items.insert(to, item);
            self.jumps.take();
            self.version += 1;
        }
        self.cursor = to;
    }
    pub fn page(&mut self, delta: i32) {
        let pages = self.pages();
        if pages > 1 {
            let page = (self.page_index() as i64 + delta as i64).rem_euclid(pages as i64) as usize;
            self.go(
                (page * self.capacity() + self.cursor % self.capacity()).min(self.items.len() - 1)
            );
        }
    }
    fn adjacent(&self, delta: i32) -> &str {
        if self.moving() || !self.system() {
            return &self.tab;
        }
        let home = self.shelf.row(HOME);
        if let Some(start) = home.iter().position(|k| k == &self.tab) {
            for step in 1..home.len() {
                let i = (start as i64 + step as i64 * delta.signum() as i64)
                    .rem_euclid(home.len() as i64) as usize;
                let id = &home[i];
                if self.shelf.visible(id)
                    && self
                        .index
                        .get(id)
                        .is_some_and(|e| matches!(e.kind, Kind::System(_)) && e.count > 0)
                {
                    return id;
                }
            }
        }
        &self.tab
    }
    fn destination(&self, delta: i32, folder_grid: impl FnOnce(bool) -> Grid) -> (&str, usize) {
        if let Some(index) =
            self.grid
                .destination(self.cursor as i32, self.items.len() as i32, delta, 0)
        {
            return (&self.tab, index as usize);
        }
        let tab = self.adjacent(delta);
        let row = (self.cursor - self.start()) as i32 / self.grid.columns.max(1);
        let (grid, count) = if tab == self.tab {
            (self.grid, self.items.len())
        } else {
            let folder = &self.index[tab];
            (folder_grid(folder.illustrated_folder), folder.count)
        };
        (tab, grid.enter(row, delta, count as i32) as usize)
    }
    pub fn predict(&self, delta: i32, folder_grid: impl FnOnce(bool) -> Grid) -> Option<&Entry> {
        if self.moving() {
            return self.selected();
        }
        let (tab, i) = self.destination(delta, folder_grid);
        if tab == self.tab {
            self.entry_at(&self.items, i)
        } else {
            self.entry_at(&self.preview(tab)?.keys, i)
        }
    }
    pub fn step(&mut self, delta: i32, folder_grid: impl FnOnce(bool) -> Grid) {
        if self.items.is_empty() {
            return;
        }
        let (tab, index) = self.destination(delta, folder_grid);
        if tab != self.tab {
            let destination = tab.to_owned();
            self.open(&destination);
        }
        self.go(index);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::{
        catalog::Platform,
        entry::{Component, Fields},
    };
    use std::sync::Arc;
    #[test]
    fn empty_preview_and_zero_page_size_are_safe() {
        let mut b = sample();
        b.home_backdrop = vec!["a".into(), "b".into()];
        assert_eq!(b.home_backdrop(0), b.home_backdrop(1));
        b.items.clear();
        b.grid.columns = 0;
        b.preview_home();
        assert!(b.items.is_empty());
        assert!(b.bottom_row());
    }
    #[test]
    fn rebinding_the_companion_drops_the_previous_game() {
        let mut source = sample();
        let mut lower = Browser::new(&mut Prefs::default());
        source.shelf.add(TRAY, "gbc/Zoo.bin");
        source.refresh_tray();
        assert!(lower.bind_companion(&source, "gba/Ace.bin"));
        assert!(lower.entry("gba/Ace.bin").is_some());
        assert!(lower.bind_companion(&source, "snes/Ace.bin"));
        assert!(lower.entry("gba/Ace.bin").is_none());
        assert!(lower.entry("snes/Ace.bin").is_some());
        assert!(lower.entry("gbc/Zoo.bin").is_some());
        assert!(lower.find_app("net.example").is_some());
        assert!(Arc::ptr_eq(&source.catalog, &lower.catalog));
    }
    #[test]
    fn new_covers_and_favorites_update_the_banner_without_canceling_a_move() {
        let mut b = sample();
        b.open(HOME);
        b.begin_move();
        b.go(1);
        let order = b.items.clone();
        let covers = ["gba/Ace.bin", "gba/Zoo.bin"];
        for key in covers {
            b.entry_mut(key).unwrap().art.cover.path = Some(key.into());
        }
        b.metadata_changed(&covers);
        let banner = |b: &Browser| b.entry("gba").unwrap().art.hero.path.clone();
        assert_eq!(banner(&b), Some("gba/Ace.bin".into()));
        assert!(b.moving());

        b.favorite(&mut Prefs::default(), "gba/Zoo.bin");
        assert_eq!(banner(&b), Some("gba/Zoo.bin".into()));
        assert!(b.moving());
        assert_eq!(b.items, order);
    }

    #[test]
    fn refreshing_one_hero_keeps_the_current_order_and_focus() {
        let mut b = sample();
        b.open("gba");
        let key = b.items[1].clone();
        b.go(1);
        let order = b.items.clone();
        for visible in [true, false] {
            b.entry_mut(&key).unwrap().art.hero.path =
                visible.then(|| "custom-art/game.jpg".into());
            b.art_changed(&key);
            assert_eq!(b.items, order);
            assert_eq!(b.cursor, 1);
            assert_eq!(b.has_art, visible);
            assert_eq!(b.preview("gba").unwrap().has_art, visible);
        }
    }

    fn sample() -> Browser {
        let mut scan = Scan::default();
        for id in ["gba", "gbc", "snes"] {
            let s = Arc::new(Platform::new(id, id, id, ".bin"));
            for title in ["Ace", "Pokémon", "Zoo"] {
                let file = format!("{title}.bin");
                let mut fields = Fields::new();
                if title == "Pokémon" {
                    fields.insert("players".into(), "1-2".into());
                    fields.insert("genre".into(), "RPG / Action".into());
                }
                scan.games
                    .push(Entry::game(s.clone(), file.as_str().into(), &file, fields));
            }
            scan.systems.push(s);
        }
        scan.apps.push(Entry::application(
            Component::parse("net.example/.Main").unwrap(),
            "Pokémon Guide".into(),
        ));
        let mut p = Prefs::default();
        let mut b = Browser::new(&mut p);
        b.install(scan, &mut p, false);
        b
    }
    #[test]
    fn replacing_a_missing_game_keeps_its_home_location_until_the_card_returns() {
        let mut b = sample();
        let mut prefs = Prefs::default();
        let old = "gba/Ace.bin";
        b.transfer(&mut prefs, old, TRAY);
        b.install(Scan::default(), &mut prefs, false);
        assert!(b.entry(old).is_none());
        b.replace_tray(&mut prefs, old, SETTINGS);
        assert!(b.shelf.contains(HOME, old));
        assert_eq!(b.shelf.moved_from("gba").unwrap()[old], HOME);
        assert!(b.shelf.contains(TRAY, SETTINGS));
    }
    #[test]
    fn replacing_apps_keeps_the_focused_shortcut_or_returns_to_the_grid() {
        let mut prefs = Prefs::default();
        let mut browser = Browser::new(&mut prefs);
        browser.install(crate::testing::example(1, 2, 3), &mut prefs, false);
        let apps = browser.apps.clone();
        let folder = browser.shelf.create("Utilities");
        browser.shelf.add(&folder, &apps[0]);
        for key in &apps {
            browser.shelf.add(TRAY, key);
        }
        browser.rebuild();
        browser.focus_tray(Some(1));
        assert_eq!(browser.entry(&folder).unwrap().count, 1);
        let version = browser.version;
        for name in ["background", "app0", "app1"] {
            browser.replace_apps(
                &HashSet::from([format!("net.example.{name}")]),
                vec![],
                &mut prefs,
            );
            match name {
                "background" => assert_eq!(browser.version, version),
                "app0" => {
                    assert_eq!(browser.entry(&folder).unwrap().count, 0);
                    assert_eq!(browser.highlighted().unwrap().key, apps[1]);
                }
                _ => assert!(!browser.tray_focused()),
            }
        }
    }
    #[test]
    fn cold_start_restores_home_without_overriding_a_rescan() {
        let mut prefs = Prefs::default();
        let mut browser = Browser::new(&mut prefs);
        browser.install(crate::testing::example(3, 1, 0), &mut prefs, false);
        browser.open("sys2");
        browser.remember_home(&mut prefs);
        let mut restored = Browser::new(&mut prefs);
        restored.install(crate::testing::example(3, 1, 0), &mut prefs, false);
        assert!(restored.home());
        assert_eq!(restored.selected().unwrap().key, "sys2");
        restored.focus("sys1");
        restored.install(crate::testing::example(3, 1, 0), &mut prefs, false);
        assert_eq!(restored.selected().unwrap().key, "sys1");
        restored.open(APPS);
        restored.remember_home(&mut prefs);
        assert_eq!(prefs.string("homeFocus"), "sys2");
    }
    #[test]
    fn achievement_sync_after_leaving_search_keeps_a_home_move() {
        let mut prefs = Prefs::default();
        let mut browser = Browser::new(&mut prefs);
        browser.install(crate::testing::example(1, 1, 0), &mut prefs, false);
        browser.apply(
            Filter {
                achievements: true,
                ..Default::default()
            },
            None,
        );
        browser.open(HOME);
        browser.begin_move();
        browser.go(1);
        browser.update_matches(|_| true);
        browser.finish_move(true);
        assert_eq!(browser.shelf.row(HOME), [SETTINGS, "sys0"]);
    }
    #[test]
    fn selecting_an_unfiltered_app_keeps_it_in_the_result_grid() {
        let mut b = sample();
        let app = b.apps[0].clone();
        b.apply(Filter::default(), Some(&app));
        assert_eq!(b.selected().unwrap().key, app);
        assert_eq!(b.tab, SEARCH);
        b.apply(Filter::default(), None);
        assert_eq!(b.tab, ALL);
        assert!(!b.items.contains(&app));
    }
    #[test]
    fn speculation_never_sorts_a_large_folder_or_changes_its_order() {
        let mut prefs = Prefs::default();
        let mut b = Browser::new(&mut prefs);
        let data = crate::testing::example(1, 1000, 0);
        let last = data.games.last().unwrap().key.clone();
        prefs.set(format!("play/{last}"), 500);
        b.install(data, &mut prefs, false);
        assert!(matches!(b.preview("sys0").unwrap().keys, Cow::Borrowed(_)));
        b.select_order(&mut prefs, Order::Recent);
        assert!(b.preview("sys0").is_none());
        b.open("sys0");
        assert_eq!(b.selected().unwrap().key, last);
    }
    #[test]
    fn preloads_the_page_that_opening_a_folder_will_restore() {
        let mut b = sample();
        b.open("gba");
        b.go(2);
        b.open(HOME);
        assert_eq!(b.preview("gba").unwrap().page(2), ["gba/Zoo.bin"]);
        b.shelf.add("gba", "gba/Zoo.bin");
        let page = b.preview("gba").unwrap().page(2).to_vec();
        b.open("gba");
        assert_eq!(page, b.items[2..]);
    }
    #[test]
    fn hides_systems_without_losing_carousel_or_home_pins() {
        let mut b = sample();
        assert!(b.shelf.remove(HOME, SETTINGS));
        b.shelf.show("gbc", false);
        b.shelf.add(HOME, "gbc/Ace.bin");
        b.rebuild();
        assert_eq!(b.items, ["gba", "snes", "gbc/Ace.bin"]);
        b.begin_move();
        b.go(2);
        b.finish_move(false);
        assert_eq!(b.items, ["gba", "snes", "gbc/Ace.bin"]);
        b.begin_move();
        b.go(2);
        b.finish_move(true);
        assert_eq!(b.shelf.row(HOME), ["snes", "gbc", "gbc/Ace.bin", "gba"]);
        b.open("gba");
        b.focus("gba/Zoo.bin");
        assert_eq!(b.predict(1, |_| b.grid).unwrap().key, "snes/Ace.bin");
        let grid = b.grid;
        b.step(1, |_| grid);
        assert_eq!(b.tab, "snes");
        assert_eq!(b.cursor, 0);
        b.step(-1, |_| grid);
        assert_eq!(b.tab, "gba");
        assert_eq!(b.cursor, 2);
        b.shelf.show("snes", false);
        b.shelf.show("gba", false);
        b.shelf.remove(HOME, "gbc/Ace.bin");
        b.open(HOME);
        assert_eq!(b.empty(true, false), Some(Empty::Customize));
    }
    #[test]
    fn search_includes_shortcuts_but_game_filters_exclude_them() {
        let mut b = sample();
        let id = b.shelf.create("Pokémon Club");
        b.shelf.add(&id, "snes/Ace.bin");
        b.rebuild();
        let mut f = Filter {
            query: "  pokemon ".into(),
            ..Default::default()
        };
        b.apply(f.clone(), None);
        assert_eq!(b.items.len(), 5);
        f.multiplayer = true;
        f.genre = Some("RPG".into());
        f.unplayed = true;
        b.apply(f.clone(), None);
        assert_eq!(b.items.len(), 3);
        f.achievements = true;
        b.achievements.insert("gbc/Pokémon.bin".into());
        b.apply(f, None);
        assert_eq!(b.items, ["gbc/Pokémon.bin"]);
        b.index.get_mut("gbc/Pokémon.bin").unwrap().plays = 1;
        b.refresh();
        assert!(b.items.is_empty());
    }
    #[test]
    fn custom_folders_manual_sort_and_tray() {
        let mut b = sample();
        let f = b.shelf.create("Custom");
        b.shelf.add(&f, "gbc/Zoo.bin");
        b.shelf.add(&f, "gba/Ace.bin");
        b.shelf.add(TRAY, &f);
        b.shelf.add(TRAY, "gba/Ace.bin");
        b.rebuild();
        b.open(&f);
        b.begin_move();
        let grid = b.grid;
        b.step(-1, |_| grid);
        b.finish_move(true);
        assert_eq!(b.tab, f);
        assert_eq!(b.shelf.row(&f), ["gba/Ace.bin", "gbc/Zoo.bin"]);
        b.focus_tray(Some(0));
        b.shift_tray(-1);
        b.refresh();
        assert_eq!(b.highlighted().unwrap().title, "Custom");
        assert_eq!(b.selected().unwrap().title, "Zoo");
        b.shelf.delete(&f);
        b.rebuild();
        assert!(b.home());
        assert_eq!(b.tray, ["gba/Ace.bin"]);
    }
}
