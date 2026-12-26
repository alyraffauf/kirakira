use super::*;
#[derive(Default)]
pub(super) struct CatalogIndex {
    pub(super) catalog: Arc<Catalog>,
    pub(super) roots: Vec<PathBuf>,
    pub(super) warnings: Vec<String>,
    pub(super) fingerprint: String,
    pub(super) loaded: bool,
    pub(super) index: HashMap<String, Entry>,
    pub(super) apps: Vec<String>,
    pub(super) games: Vec<String>,
    pub(super) systems: Vec<String>,
    pub(super) by_system: HashMap<String, Vec<String>>,
    pub(super) achievements: HashSet<String>,
}
impl CatalogIndex {
    pub(super) fn companion(&self, key: &str, tray: &[String]) -> Option<Self> {
        let current = self.index.get(key)?;
        let mut subset = Self {
            catalog: Arc::clone(&self.catalog),
            apps: self.apps.clone(),
            loaded: true,
            ..Self::default()
        };
        subset.index.insert(key.to_owned(), current.clone());
        for id in self.apps.iter().chain(tray) {
            if let Some(item) = self.index.get(id) {
                subset.index.insert(id.clone(), item.clone());
            }
        }
        if self.achievements.contains(key) {
            subset.achievements.insert(key.to_owned());
        }
        Some(subset)
    }
    pub(super) fn update_matches(&mut self, matched: impl Fn(&str) -> bool) {
        self.achievements.clear();
        self.achievements
            .extend(self.games.iter().filter(|k| matched(k)).cloned());
    }

    pub(super) fn favorites(&self) -> Vec<String> {
        self.games
            .iter()
            .chain(&self.apps)
            .chain(
                Setting::ALL
                    .into_iter()
                    .filter_map(|s| self.index.get(s.key()).map(|e| &e.key)),
            )
            .filter(|k| self.index[*k].favorite)
            .cloned()
            .collect()
    }
    pub(super) fn recent(&self) -> Vec<String> {
        let mut keys: Vec<_> = self
            .games
            .iter()
            .filter(|k| self.index[*k].last_played > 0)
            .cloned()
            .collect();
        keys.sort_by_key(|k| Reverse(self.index[k].last_played));
        keys
    }

    pub(super) fn install(&mut self, scan: Scan, prefs: &Prefs, dual: bool) {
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
        let restore = updated.then_some(prefs);
        self.index_games(scan.games, restore);
        self.index_apps(scan.apps, restore);
        for system in scan.systems {
            self.systems.push(system.id.clone());
            self.index
                .insert(system.id.clone(), Entry::system_folder(system));
        }
        self.loaded = true;
        for section in Setting::ALL {
            if section != Setting::Companion || dual {
                self.add_setting(section, prefs);
            }
        }
    }
    fn index_games(&mut self, games: Vec<Entry>, restore: Option<&Prefs>) {
        for mut g in games {
            if let Some(prefs) = restore {
                g.restore(prefs);
            }
            self.by_system
                .entry(g.system_id().into())
                .or_default()
                .push(g.key.clone());
            self.games.push(g.key.clone());
            self.index.insert(g.key.clone(), g);
        }
    }
    fn index_apps(&mut self, apps: Vec<Entry>, restore: Option<&Prefs>) {
        for mut app in apps {
            if let Some(prefs) = restore {
                app.restore(prefs);
            }
            self.apps.push(app.key.clone());
            self.index.insert(app.key.clone(), app);
        }
    }
    pub(super) fn add_setting(&mut self, section: Setting, prefs: &Prefs) {
        let mut e = Entry::shortcut(section);
        e.restore(prefs);
        self.index.insert(e.key.clone(), e);
    }
    pub(super) fn replace_apps(
        &mut self,
        packages: &HashSet<String>,
        replacements: Vec<Entry>,
    ) -> HashSet<String> {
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
            return changed;
        }
        self.apps
            .sort_by_cached_key(|key| self.index[key].title.to_lowercase());
        changed
    }
}
impl Browser {
    pub fn first_warning(&self) -> Option<&str> {
        self.store.warnings.first().map(String::as_str)
    }
    pub fn has_achievements(&self, key: &str) -> bool {
        self.store.achievements.contains(key)
    }
    pub fn any_achievements(&self) -> bool {
        !self.store.achievements.is_empty()
    }
    pub fn entry(&self, key: &str) -> Option<&Entry> {
        self.store.index.get(key)
    }
    pub fn games(&self) -> impl Iterator<Item = &Entry> {
        self.store.games.iter().filter_map(|k| self.entry(k))
    }
    pub fn apps(&self) -> impl Iterator<Item = &Entry> {
        self.store.apps.iter().filter_map(|k| self.entry(k))
    }
    pub fn systems(&self) -> impl Iterator<Item = &Entry> {
        self.store.systems.iter().filter_map(|k| self.entry(k))
    }
    pub fn catalog(&self) -> Arc<Catalog> {
        Arc::clone(&self.store.catalog)
    }
}
