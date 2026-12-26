use super::*;
impl Browser {
    pub(super) fn shift_tray(&mut self, delta: i32) {
        if let Some(i) = self.tray_index()
            && i < self.nav.tray.len()
        {
            let j = (i as i64 + delta as i64).rem_euclid(self.nav.tray.len() as i64) as usize;
            self.nav.tray.swap(i, j);
            self.focus_tray(Some(j));
            self.view.shelf.reorder(TRAY, &self.nav.tray);
            self.nav.version += 1;
        }
    }
    pub(super) fn replace_tray(&mut self, prefs: &mut Prefs, old: &str, key: &str) {
        let mut order = self.view.shelf.row(TRAY).to_vec();
        let Some(slot) = order.iter_mut().find(|id| id.as_str() == old) else {
            return;
        };
        let Some(item) = self.store.index.get(key) else {
            return;
        };
        *slot = key.to_owned();
        // A removed card can leave both games and hidden system folders in the tray.
        let system = self
            .store
            .index
            .get(old)
            .map_or_else(
                || {
                    if !self.view.shelf.visible(old) {
                        old
                    } else if old.starts_with(crate::library::shelf::APP_PREFIX) {
                        ""
                    } else {
                        old.split_once('/').map_or("", |(id, _)| id)
                    }
                },
                Entry::system_id,
            )
            .to_owned();
        self.view.shelf.relocate(old, &system, HOME);
        self.view.shelf.relocate(key, item.system_id(), TRAY);
        self.view.shelf.reorder(TRAY, &order);
        self.save_shelf(prefs);
        self.rebuild();
        self.focus_tray(self.nav.tray.iter().position(|k| k == key));
    }
    pub(super) fn transfer(&mut self, prefs: &mut Prefs, key: &str, to: &str) {
        let Some(item) = self.store.index.get(key) else {
            return;
        };
        self.view.shelf.relocate(key, item.system_id(), to);
        self.finish_move(to == HOME);
        self.save_shelf(prefs);
        self.rebuild();
    }
    pub fn can_drag(&self, item: &Entry) -> bool {
        !item.is_setup() && (!item.folder() || (self.sortable() && self.items_count() > 1))
    }
    pub fn destination_folder(&self, id: &str) -> bool {
        id != SETTINGS
            && (self.view.shelf.visible(id) || self.view.shelf.contains(TRAY, id))
            && self.entry(id).is_some_and(Entry::folder)
    }
    /// Stage a tile on the visible grid without editing the saved shelf.
    pub(super) fn preview_home(&mut self) {
        let Some(key) = self.nav.items.get(self.nav.cursor).cloned() else {
            return;
        };
        let source = self.nav.tab.as_key().to_owned();
        self.open(Tab::Home);
        self.nav.items.retain(|k| !self.store.index[k].is_setup());
        self.nav.cursor = self
            .nav
            .items
            .iter()
            .position(|k| k == &key)
            .unwrap_or_else(|| {
                let slot = self
                    .nav
                    .items
                    .iter()
                    .position(|k| k == &source)
                    .map_or(self.nav.items.len(), |i| i + 1);
                self.nav.items.insert(slot, key);
                slot
            });
        self.refresh_illustration();
        self.lift();
    }
    pub(super) fn finish_move(&mut self, save: bool) {
        if self.end_drag(save && self.sortable()) {
            self.view
                .shelf
                .reorder(self.nav.tab.as_key(), &self.nav.items);
            if self.view.shelf.custom(self.nav.tab.as_key()) {
                self.refresh_folder(self.nav.tab.clone().as_key());
            }
        }
    }
    fn adjacent(&self, delta: i32) -> Option<&str> {
        if self.moving() || !self.system() {
            return None;
        }
        let home = self.view.shelf.row(HOME);
        if let Some(start) = home.iter().position(|k| k == self.nav.tab.as_key()) {
            for step in 1..home.len() {
                let i = (start as i64 + step as i64 * delta.signum() as i64)
                    .rem_euclid(home.len() as i64) as usize;
                let id = &home[i];
                if self.view.shelf.visible(id)
                    && self
                        .store
                        .index
                        .get(id)
                        .is_some_and(|e| matches!(e.kind, Kind::System(_)) && e.count > 0)
                {
                    return Some(id);
                }
            }
        }
        None
    }
    fn destination(
        &self,
        delta: i32,
        folder_grid: impl FnOnce(bool) -> Grid,
    ) -> (Option<&str>, usize) {
        if let Some(index) = self.nav.grid.destination(
            self.nav.cursor as i32,
            self.nav.items.len() as i32,
            delta,
            0,
        ) {
            return (None, index as usize);
        }
        let adjacent = self.adjacent(delta);
        let row = (self.nav.cursor - self.start()) as i32 / self.nav.grid.columns.max(1);
        let (grid, count) = if let Some(id) = adjacent {
            let folder = &self.store.index[id];
            (folder_grid(folder.illustrated_folder), folder.count)
        } else {
            (self.nav.grid, self.nav.items.len())
        };
        (adjacent, grid.enter(row, delta, count as i32) as usize)
    }
    pub fn predict(&self, delta: i32, folder_grid: impl FnOnce(bool) -> Grid) -> Option<&Entry> {
        if self.moving() {
            return self.selected();
        }
        match self.destination(delta, folder_grid) {
            (None, i) => self.entry_at(&self.nav.items, i),
            (Some(id), i) => self.entry_at(&self.preview(id)?.keys, i),
        }
    }
    pub fn step(&mut self, delta: i32, folder_grid: impl FnOnce(bool) -> Grid) {
        if self.nav.items.is_empty() {
            return;
        }
        let (adjacent, index) = self.destination(delta, folder_grid);
        if let Some(id) = adjacent {
            self.open(Tab::Folder(id.to_owned()));
        }
        self.go(index);
    }
}
