use super::*;

pub struct FolderPreview<'a> {
    pub(super) keys: Cow<'a, [String]>,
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
pub(super) struct ShelfView {
    pub(super) shelf: Shelf,
    pub(super) order: Order,
}
impl Browser {
    pub(super) fn refresh_tray(&mut self) {
        let tray = self.view.resolve(&self.store, TRAY);
        let focus = self
            .tray_index()
            .and_then(|i| self.nav.tray.get(i))
            .and_then(|key| tray.iter().position(|candidate| candidate == key));
        self.nav.tray = tray;
        if self.tray_focused() {
            self.focus_tray(focus);
        }
    }
    pub(super) fn select_order(&mut self, prefs: &mut Prefs, order: Order) {
        if self.view.order != order {
            self.view.order = order;
            // Gallery tie breaks and preview order follow the sorted games.
            let galleries: Vec<_> = self
                .store
                .systems
                .iter()
                .filter(|id| self.store.index[*id].art.hero.exists())
                .cloned()
                .collect();
            for id in galleries {
                self.refresh_folder(&id);
            }
        }
        prefs.set("sortOrder", order.key());
        self.refresh();
    }
    pub(super) fn toggle_auto_add(&mut self, prefs: &mut Prefs) {
        self.view.shelf.toggle_auto_add();
        prefs.save_shelf(&self.view.shelf);
    }
    pub(super) fn show_system(&mut self, prefs: &mut Prefs, id: &str, show: bool) {
        if show {
            self.view.shelf.remove(TRAY, id);
        }
        self.view.shelf.show(id, show);
        self.refresh_tray();
        self.save_shelf(prefs);
        self.refresh();
    }
    #[cfg(test)]
    pub fn set_pin(&mut self, prefs: &mut Prefs, row: &str, key: &str, pinned: bool) {
        let changed = if pinned {
            self.view.shelf.add(row, key)
        } else {
            self.view.shelf.remove(row, key)
        };
        if changed {
            self.save_shelf(prefs);
            self.rebuild();
        }
    }
    pub fn save_shelf(&self, prefs: &mut Prefs) {
        prefs.save_shelf(&self.view.shelf);
    }
    pub(super) fn rebuild(&mut self) {
        self.store
            .index
            .retain(|k, e| !matches!(e.kind, Kind::Collection) || self.view.shelf.custom(k));
        for key in &self.store.systems {
            if let Some(entry) = self.store.index.get_mut(key) {
                entry.title = self
                    .view
                    .shelf
                    .name(key)
                    .unwrap_or_else(|| entry.platform())
                    .to_owned();
            }
        }
        for (id, name) in self.view.shelf.collections() {
            self.store
                .index
                .insert(id.clone(), Entry::collection(id, name));
        }
        self.refresh_folders(|_, _| true);
        self.refresh_tray();
        self.refresh();
    }
    pub(super) fn refresh_folders(&mut self, affected: impl Fn(&Self, &str) -> bool) {
        self.query.invalidate();
        let folders: Vec<_> = self
            .view
            .shelf
            .collections()
            .map(|(id, _)| id)
            .chain(&self.store.systems)
            .filter(|id| affected(self, id))
            .cloned()
            .collect();
        for key in folders {
            self.refresh_folder(&key);
        }
    }
    pub fn folders(&self) -> impl Iterator<Item = &String> {
        self.view
            .shelf
            .row(HOME)
            .iter()
            .chain(
                self.view
                    .shelf
                    .row(TRAY)
                    .iter()
                    .filter(|key| !self.view.shelf.contains(HOME, key)),
            )
            .filter(|key| self.store.index.get(*key).is_some_and(Entry::folder))
    }
    pub(super) fn refresh_folder(&mut self, id: &str) {
        let Some(e) = self.store.index.get(id) else {
            return;
        };
        let entries = self.view.contents(&self.store, id);
        let items: Vec<_> = entries
            .iter()
            .filter_map(|k| self.store.index.get(k))
            .collect();
        let art = gallery::select(e, &items, &self.view.shelf);
        let count = entries.len();
        let illustrated = items.into_iter().any(Self::illustrated);
        let folder = self.store.index.get_mut(id).unwrap();
        folder.art = art;
        folder.count = count;
        folder.illustrated_folder = illustrated;
    }
    fn refresh_containers(&mut self, keys: &[impl AsRef<str>]) {
        self.refresh_folders(|b, id| {
            keys.iter().any(|k| {
                let key = k.as_ref();
                b.store.index.get(key).is_some_and(|e| e.system_id() == id)
                    || b.view.shelf.contains(id, key)
            })
        });
    }
    pub(super) fn metadata_changed(&mut self, keys: &[impl AsRef<str>]) {
        self.refresh_containers(keys);
        if self.sortable() {
            // Reopening a manually ordered grid would undo an in-progress move.
            self.refresh_illustration();
        } else {
            self.refresh();
        }
    }
    pub(super) fn art_changed(&mut self, key: &str) {
        self.refresh_containers(&[key]);
        self.refresh_illustration();
    }
    pub(super) fn refresh_illustration(&mut self) {
        self.nav.has_art = self.nav.tab != Tab::Apps
            && self
                .nav
                .items
                .iter()
                .any(|k| Self::illustrated(&self.store.index[k]));
        self.nav.version += 1;
    }
    pub(super) fn favorite(&mut self, prefs: &mut Prefs, key: &str) {
        let Some(e) = self.store.index.get_mut(key) else {
            return;
        };
        e.set_favorite(prefs, !e.favorite);
        // Only games with pictures can change a folder's choice of banner.
        if e.art.box_art().exists() {
            self.refresh_containers(&[key]);
        } else {
            self.query.search_revision += 1;
        }
        // Favorites affect membership in these lists, never the sort order.
        if self.nav.tab == Tab::Favorites
            || (self.nav.tab == Tab::Search && self.query.filter.favorites)
        {
            self.refresh();
        } else {
            self.nav.version += 1;
        }
    }
    fn illustrated(e: &Entry) -> bool {
        e.folder()
            || e.setting().is_some()
            || e.art.hero.exists()
            || e.art.logo.is_some()
            || crate::library::embedded::supported(e, true)
    }
    pub fn preview(&self, id: &str) -> Option<FolderPreview<'_>> {
        if !self.view.cheap_preview(&self.store, id) {
            return None;
        }
        let keys = self.view.contents(&self.store, id);
        Some(FolderPreview {
            cursor: self.position(id, keys.len()),
            has_art: self.store.index.get(id)?.illustrated_folder,
            keys,
        })
    }
}

impl ShelfView {
    pub(super) fn resolve(&self, store: &CatalogIndex, id: &str) -> Vec<String> {
        self.shelf
            .row(id)
            .iter()
            .filter(|key| {
                store.index.get(*key).is_some_and(|e| {
                    if !e.folder() || id == TRAY {
                        return true;
                    }
                    id == HOME && (e.system().is_none() || self.shelf.visible(key))
                })
            })
            .cloned()
            .collect()
    }
    pub(super) fn sort(&self, store: &CatalogIndex, keys: &mut [String]) {
        keys.sort_by_cached_key(|key| {
            let e = &store.index[key];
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
    pub(super) fn contents<'a>(&self, store: &'a CatalogIndex, id: &str) -> Cow<'a, [String]> {
        let mut pins = self.resolve(store, id);
        let Some(games) = store.by_system.get(id) else {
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
            self.sort(store, &mut rest);
        }
        if pins.is_empty() {
            return Cow::Owned(rest);
        }
        let seen: HashSet<_> = pins.iter().collect();
        rest.retain(|k| !seen.contains(k));
        pins.extend(rest);
        Cow::Owned(pins)
    }
    // Never sort a large folder just to guess what to decode during a frame.
    // Borrowed lists are cheap at any size.
    fn cheap_preview(&self, store: &CatalogIndex, id: &str) -> bool {
        let pins = self.shelf.row(id).len();
        (pins == 0 && self.order == Order::Title && self.shelf.moved_from(id).is_none())
            || pins + store.by_system.get(id).map_or(0, Vec::len) <= 256
    }
}
