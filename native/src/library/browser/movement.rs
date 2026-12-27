use super::*;
impl Browser {
    pub fn shift_tray(&mut self, prefs: &mut Prefs, delta: i32) {
        if let Some(tray) = self.nav.shift_tray(delta) {
            self.view.shelf.reorder(TRAY, tray);
            self.save_shelf(prefs);
        }
    }
    fn displaced_system(&self, old: &str) -> String {
        // A removed card can leave both games and hidden system folders in the tray.
        self.store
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
            .to_owned()
    }
    pub(super) fn replace_tray(&mut self, old: &str, key: &str) -> bool {
        let mut order = self.view.shelf.row(TRAY).to_vec();
        let Some(slot) = order.iter_mut().find(|id| id.as_str() == old) else {
            return false;
        };
        let Some(item) = self.store.index.get(key) else {
            return false;
        };
        *slot = key.to_owned();
        let system = self.displaced_system(old);
        self.view.shelf.relocate(old, &system, HOME);
        self.view.shelf.relocate(key, item.system_id(), TRAY);
        self.view.shelf.reorder(TRAY, &order);
        true
    }
    pub(super) fn relocate(&mut self, key: &str, to: &str) {
        let Some(item) = self.store.index.get(key) else {
            return;
        };
        self.view.shelf.relocate(key, item.system_id(), to);
        self.finish_move(to == HOME);
    }
    pub(super) fn can_drag(&self, item: &Entry) -> bool {
        !item.is_setup() && (!item.folder() || (self.sortable() && self.items_count() > 1))
    }
    pub(super) fn destination_folder(&self, id: &str) -> bool {
        id != SETTINGS
            && (self.view.shelf.visible(id) || self.view.shelf.contains(TRAY, id))
            && self.entry(id).is_some_and(Entry::folder)
    }
    /// Stage a tile on the visible grid without editing the saved shelf.
    pub(super) fn preview_home(&mut self) {
        let items = self.view.resolve(&self.store, HOME);
        self.preview_source = Some(self.tab().clone());
        self.nav.preview_home(items, &self.store);
    }
    pub(super) fn finish_move(&mut self, save: bool) {
        if let Some(row) = self.nav.end_drag(save && self.sortable()) {
            self.view.shelf.reorder(row.tab.as_key(), &row.items);
            if self.view.shelf.custom(row.tab.as_key()) {
                let id = row.tab.as_key().to_owned();
                self.refresh_folder(&id);
            }
        }
    }
    fn adjacent(&self, delta: i32) -> Option<&str> {
        if self.moving() || !self.system() {
            return None;
        }
        let home = self.view.shelf.row(HOME);
        if let Some(start) = home.iter().position(|k| k == self.tab().as_key()) {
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
        if let Some(index) =
            self.grid()
                .destination(self.cursor() as i32, self.items().len() as i32, delta, 0)
        {
            return (None, index as usize);
        }
        let adjacent = self.adjacent(delta);
        let row = (self.cursor() - self.start()) as i32 / self.grid().columns.max(1);
        let (grid, count) = if let Some(id) = adjacent {
            let folder = &self.store.index[id];
            (folder_grid(folder.illustrated_folder), folder.count)
        } else {
            (self.grid(), self.items().len())
        };
        (adjacent, grid.enter(row, delta, count as i32) as usize)
    }
    pub fn predict(&self, delta: i32, folder_grid: impl FnOnce(bool) -> Grid) -> Option<&Entry> {
        if self.moving() {
            return self.selected();
        }
        match self.destination(delta, folder_grid) {
            (None, i) => self.entry_at(self.items(), i),
            (Some(id), i) => self.entry_at(&self.preview(id)?.keys, i),
        }
    }
    pub fn step(&mut self, delta: i32, folder_grid: impl FnOnce(bool) -> Grid) {
        if self.items().is_empty() {
            return;
        }
        let (adjacent, index) = self.destination(delta, folder_grid);
        if let Some(id) = adjacent {
            self.open(Tab::Folder(id.to_owned()));
        }
        self.go(index);
    }
}
