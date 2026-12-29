use super::*;

pub(super) fn has_side_cover(e: &Entry) -> bool {
    e.rom().is_some() && !e.app_shortcut() && e.art.box_art().exists()
}

pub(super) fn illustrated(e: &Entry, folder: bool) -> bool {
    e.folder()
        || e.setting().is_some()
        || (folder && has_side_cover(e))
        || e.art.hero.exists()
        || e.art.logo.is_some()
        || crate::library::embedded::supported(e, true)
}

#[derive(Clone, Copy)]
enum Focus {
    Surface(SurfaceFocus),
    Dragging { origin: usize },
}
pub(super) struct Navigation {
    focus: Focus,
    jumps: OnceCell<JumpList>,
    row: Row,
    tray: Vec<String>,
    cursor: usize,
    grid: Grid,
    positions: HashMap<String, usize>,
    version: u64,
    has_art: bool,
}
impl Default for Navigation {
    fn default() -> Self {
        Self {
            focus: Focus::Surface(SurfaceFocus::Grid),
            jumps: OnceCell::new(),
            row: Row::default(),
            tray: vec![],
            cursor: 0,
            grid: Grid {
                columns: 4,
                rows: 2,
            },
            positions: HashMap::new(),
            version: 0,
            has_art: false,
        }
    }
}
impl Browser {
    pub fn surface(&self) -> SurfaceFocus {
        self.nav.surface()
    }
    pub fn focus_surface(&mut self, surface: SurfaceFocus) {
        self.nav.focus_surface(surface)
    }
    pub fn tray_index(&self) -> Option<usize> {
        self.nav.tray_index()
    }
    pub(super) fn focus_tray(&mut self, index: Option<usize>) {
        self.focus_surface(index.map_or(SurfaceFocus::Grid, SurfaceFocus::Tray));
    }
    pub fn resize(&mut self, grid: Grid) {
        self.nav.resize(grid)
    }
    pub fn tray_focused(&self) -> bool {
        self.tray_index().is_some()
    }
    pub fn moving(&self) -> bool {
        self.nav.moving()
    }
    pub fn bottom_row(&self) -> bool {
        self.nav.bottom_row()
    }
    #[cfg(test)]
    pub fn capacity(&self) -> usize {
        self.nav.capacity()
    }
    pub fn page_index(&self) -> usize {
        self.nav.page_index()
    }
    pub fn start(&self) -> usize {
        self.nav.start()
    }
    pub fn pages(&self) -> usize {
        self.nav.pages()
    }

    pub fn focus(&mut self, key: &str) {
        self.nav.focus(key)
    }
    pub(super) fn lift(&mut self) {
        self.nav.lift()
    }
    pub fn go(&mut self, to: usize) {
        self.nav.go(to)
    }
    pub fn page(&mut self, delta: i32) {
        self.nav.page(delta)
    }
}

impl Navigation {
    pub(super) fn tab(&self) -> &Tab {
        &self.row.tab
    }
    pub(super) fn cursor(&self) -> usize {
        self.cursor
    }
    pub(super) fn grid(&self) -> Grid {
        self.grid
    }
    pub(super) fn version(&self) -> u64 {
        self.version
    }
    pub(super) fn has_art(&self) -> bool {
        self.has_art
    }
    pub(super) fn items(&self) -> &[String] {
        &self.row.items
    }

    pub(super) fn tray_keys(&self) -> &[String] {
        &self.tray
    }
    pub(super) fn home_backdrop(&self, capacity: usize) -> &[String] {
        let keys = &self.row.backdrop;
        let cursor = keys
            .iter()
            .position(|k| k == self.row.tab.as_key())
            .unwrap_or_else(|| self.position(HOME, keys.len()));
        let capacity = capacity.max(1);
        let start = cursor / capacity * capacity;
        &keys[start..keys.len().min(start + capacity)]
    }
    pub(super) fn surface(&self) -> SurfaceFocus {
        match self.focus {
            Focus::Surface(surface) => surface,
            Focus::Dragging { .. } => SurfaceFocus::Grid,
        }
    }
    pub(super) fn focus_surface(&mut self, surface: SurfaceFocus) {
        if !self.moving() {
            self.focus = Focus::Surface(match surface {
                SurfaceFocus::Tray(i) if i >= self.tray.len() => SurfaceFocus::Grid,
                other => other,
            });
        }
    }
    pub(super) fn tray_index(&self) -> Option<usize> {
        match self.surface() {
            SurfaceFocus::Tray(i) => Some(i),
            SurfaceFocus::Grid | SurfaceFocus::Tool(_) | SurfaceFocus::Dock(_) => None,
        }
    }

    fn resize(&mut self, grid: Grid) {
        if self.grid.columns != grid.columns || self.grid.rows != grid.rows {
            self.grid = grid;
            self.invalidate();
        }
    }
    fn moving(&self) -> bool {
        matches!(self.focus, Focus::Dragging { .. })
    }
    pub(super) fn position(&self, id: &str, len: usize) -> usize {
        self.positions
            .get(id)
            .copied()
            .unwrap_or(0)
            .min(len.saturating_sub(1))
    }
    pub(super) fn focus(&mut self, key: &str) {
        if !self.moving()
            && let Some(i) = self.row.items.iter().position(|k| k == key)
        {
            self.go(i);
        }
    }
    pub(super) fn lift(&mut self) {
        if matches!(self.focus, Focus::Surface(SurfaceFocus::Grid)) && !self.row.items.is_empty() {
            self.focus = Focus::Dragging {
                origin: self.cursor,
            };
        }
    }
    pub(super) fn end_drag(&mut self, commit: bool) -> Option<&Row> {
        let Focus::Dragging { origin } = self.focus else {
            return None;
        };
        if !commit {
            self.go(origin);
        }
        self.focus = Focus::Surface(SurfaceFocus::Grid);
        commit.then_some(&self.row)
    }

    pub(super) fn refresh_tray(&mut self, tray: Vec<String>) {
        if let Some(i) = self.tray_index() {
            let focus = tray.iter().position(|key| key == &self.tray[i]);
            self.focus = Focus::Surface(focus.map_or(SurfaceFocus::Grid, SurfaceFocus::Tray));
        }
        self.tray = tray;
        self.invalidate();
    }
    pub(super) fn shift_tray(&mut self, delta: i32) -> Option<&[String]> {
        let i = self.tray_index()?;
        let j = (i as i64 + delta as i64).rem_euclid(self.tray.len() as i64) as usize;
        self.tray.swap(i, j);
        self.focus_surface(SurfaceFocus::Tray(j));
        self.invalidate();
        Some(&self.tray)
    }
    pub(super) fn invalidate(&mut self) {
        self.version += 1;
    }
    pub(super) fn update_backdrop(&mut self, keys: Vec<String>) {
        self.row.backdrop = keys;
        self.invalidate();
    }
    pub(super) fn refresh_illustration(&mut self, store: &CatalogIndex) {
        self.has_art =
            self.row.tab != Tab::Apps
                && self.row.items.iter().any(|key| {
                    illustrated(&store.index[key], matches!(self.row.tab, Tab::Folder(_)))
                });
        self.invalidate();
    }
    pub(super) fn jumps(&self, store: &CatalogIndex) -> Option<&JumpList> {
        if !store.loaded
            || matches!(self.row.tab, Tab::Home | Tab::Recent)
            || self.moving()
            || self.row.items.len() < 2
        {
            return None;
        }
        Some(self.jumps.get_or_init(|| {
            JumpList::new(self.row.items.iter().filter_map(|key| store.index.get(key)))
        }))
    }
    pub(super) fn reset(&mut self, tray: &[String]) {
        *self = Self {
            version: self.version + 1,
            tray: tray.to_vec(),
            ..Self::default()
        };
    }
    pub(super) fn refresh(&mut self, row: Row, store: &CatalogIndex) {
        let surface = self.surface();
        let selected = self.row.items.get(self.cursor).cloned();
        self.open(row, store);
        if let Some(key) = selected {
            self.focus(&key);
        }
        self.focus_surface(surface);
    }
    pub(super) fn preview_home(&mut self, mut items: Vec<String>, store: &CatalogIndex) {
        let Some(key) = self.row.items.get(self.cursor).cloned() else {
            return;
        };
        let slot = items.iter().position(|k| k == &key).unwrap_or_else(|| {
            let slot = items
                .iter()
                .position(|k| k == self.row.tab.as_key())
                .map_or(items.len(), |i| i + 1);
            items.insert(slot, key);
            slot
        });
        self.open(
            Row {
                tab: Tab::Home,
                items,
                backdrop: vec![],
            },
            store,
        );
        self.go(slot);
        self.lift();
    }
    pub(super) fn open(&mut self, row: Row, store: &CatalogIndex) {
        // The row is about to be replaced. Remember the pre-drag slot.
        let cursor = match self.focus {
            Focus::Dragging { origin } => origin,
            Focus::Surface(_) => self.cursor,
        };
        self.positions
            .insert(self.row.tab.as_key().to_owned(), cursor);
        self.focus = Focus::Surface(SurfaceFocus::Grid);
        self.row = row;
        self.jumps.take();
        self.cursor = self.position(self.row.tab.as_key(), self.row.items.len());
        self.refresh_illustration(store);
    }

    pub(super) fn bottom_row(&self) -> bool {
        let columns = self.grid.columns.max(1) as usize;
        (self.cursor / columns + 1) * columns
            >= self.row.items.len().min(self.start() + self.capacity())
    }
    pub(super) fn capacity(&self) -> usize {
        (self.grid.columns * self.grid.rows).max(1) as usize
    }
    pub(super) fn page_index(&self) -> usize {
        self.cursor / self.capacity()
    }
    pub(super) fn start(&self) -> usize {
        self.page_index() * self.capacity()
    }
    pub(super) fn pages(&self) -> usize {
        self.row.items.len().div_ceil(self.capacity()).max(1)
    }
    pub(super) fn go(&mut self, to: usize) {
        if to >= self.row.items.len() || to == self.cursor {
            return;
        }
        if matches!(self.focus, Focus::Dragging { .. }) {
            let item = self.row.items.remove(self.cursor);
            self.row.items.insert(to, item);
            self.jumps.take();
            self.invalidate();
        }
        self.cursor = to;
    }
    pub(super) fn page(&mut self, delta: i32) {
        let pages = self.pages();
        if pages > 1 {
            let page = (self.page_index() as i64 + delta as i64).rem_euclid(pages as i64) as usize;
            self.go((page * self.capacity() + self.cursor % self.capacity())
                .min(self.row.items.len() - 1));
        }
    }
}
#[cfg(test)]
impl Navigation {
    pub(super) fn layout_fixture(&mut self, count: usize, art: bool) {
        self.row.items.resize(count, String::new());
        self.has_art = art;
    }
}
