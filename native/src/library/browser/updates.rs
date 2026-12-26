use super::*;
use crate::library::entry::{Fields, Media};
impl Browser {
    pub fn install(&mut self, scan: Scan, prefs: &mut Prefs, dual: bool) {
        let first_load = !self.store.loaded;
        self.store.install(scan, prefs, dual);
        self.reconcile_scan(prefs);
        self.rebuild();
        if first_load && self.home() {
            self.focus(prefs.string("homeFocus"));
        }
    }
    fn reconcile_scan(&mut self, prefs: &mut Prefs) {
        let new_layout = self.view.shelf.row(HOME).is_empty();
        let changed =
            self.view
                .shelf
                .reconcile(&self.store.systems, &self.store.games, &self.store.apps);
        if self
            .view
            .shelf
            .settings(Setting::ALL.into_iter().map(Setting::key), new_layout)
            || changed
        {
            prefs.save_shelf(&self.view.shelf);
        }
    }
    pub fn companion_available(&mut self, prefs: &Prefs, dual: bool) {
        let section = Setting::Companion;
        if !self.store.index.contains_key(SETTINGS)
            || self.store.index.contains_key(section.key()) == dual
        {
            return;
        }
        if dual {
            self.store.add_setting(section, prefs);
        } else {
            self.store.index.remove(section.key());
        }
        self.rebuild();
    }
    pub fn replace_apps(
        &mut self,
        packages: &HashSet<String>,
        replacements: Vec<Entry>,
        prefs: &mut Prefs,
    ) -> bool {
        let changed = self.store.replace_apps(packages, replacements);
        if changed.is_empty() {
            return false;
        }
        if self
            .view
            .shelf
            .reconcile(&self.store.systems, &self.store.games, &self.store.apps)
        {
            prefs.save_shelf(&self.view.shelf);
            self.rebuild();
            return true;
        }
        self.refresh_apps(&changed);
        true
    }
    fn refresh_apps(&mut self, changed: &HashSet<String>) {
        let affected = |row: &[String]| row.iter().any(|key| changed.contains(key));
        self.refresh_folders(|b, id| affected(b.view.shelf.row(id)));
        self.refresh_tray();
        if matches!(self.nav.tab, Tab::Apps | Tab::Favorites | Tab::Search)
            || affected(self.view.shelf.row(self.nav.tab.as_key()))
        {
            self.refresh();
        } else if self.game_folder() && affected(self.view.shelf.row(HOME)) {
            self.nav.home_backdrop = self.view.resolve(&self.store, HOME);
            self.nav.version += 1;
        } else if affected(self.view.shelf.row(TRAY)) {
            self.nav.version += 1;
        }
    }
    /// The lower screen needs the app drawer, tray, and current game only.
    /// Do not retain ROMs or shortcuts left over from a previous launch.
    pub fn bind_companion(&mut self, source: &Self, key: &str) -> bool {
        let Some(store) = source.store.companion(key, &source.nav.tray) else {
            return false;
        };
        self.store = store;
        self.nav.reset();
        self.nav.tray.clone_from(&source.nav.tray);
        self.query.invalidate();
        true
    }
    pub fn update_matches(&mut self, matched: impl Fn(&str) -> bool) {
        self.query.search_revision += 1;
        self.store.update_matches(matched);
        if self.nav.tab == Tab::Search && self.query.filter.achievements {
            self.refresh();
        }
    }
    pub fn edit_art(&mut self, key: &str, edit: impl FnOnce(&mut Media)) -> bool {
        let Some(entry) = self.store.index.get_mut(key) else {
            return false;
        };
        edit(&mut entry.art);
        self.art_changed(key);
        true
    }
    pub fn toggle_companion_favorite(&mut self, key: &str) -> Option<bool> {
        let entry = self.store.index.get_mut(key)?;
        entry.favorite = !entry.favorite;
        let favorite = entry.favorite;
        self.query.search_revision += 1;
        self.nav.version += 1;
        Some(favorite)
    }
    pub fn update_metadata(
        &mut self,
        mut update: impl FnMut(&Entry) -> Option<(Media, Fields)>,
    ) -> bool {
        let mut changed = Vec::new();
        for entry in self.store.index.values_mut().filter(|e| e.data().is_some()) {
            if let Some((art, fields)) = update(entry) {
                entry.art = art;
                entry.merge(fields);
                changed.push(entry.key.clone());
            }
        }
        if changed.is_empty() {
            return false;
        }
        self.metadata_changed(&changed);
        true
    }
}
