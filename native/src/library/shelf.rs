//! References survive removal of an SD card, a package or a system from Home.
#[cfg(test)]
use crate::library::prefs::{Prefs, SHELF};
use indexmap::{IndexMap, IndexSet};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

pub const HOME: &str = ":home";
pub const SETTINGS: &str = "folder:settings";
pub const TRAY: &str = ":tray";
pub const TRAY_SIZE: usize = 8;
pub const APP_PREFIX: &str = "app:";
const STARTERS: [&str; 4] = [
    "com.android.chrome",
    "psplay.grill.com",
    "com.nvidia.geforcenow",
    "com.pokedaisy.app",
];

type Names = IndexMap<String, String>;
type Rows = IndexMap<String, Vec<String>>;

fn yes() -> bool {
    true
}
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Shelf {
    names: Names,
    #[serde(with = "rows")]
    rows: Rows,
    #[serde(default)]
    covers: Names,
    #[serde(default)]
    banners: Names,
    #[serde(default)]
    hidden_systems: IndexSet<String>,
    // System → game → destination. Additional shortcuts do not own the move.
    #[serde(default, skip_serializing_if = "IndexMap::is_empty")]
    relocated: IndexMap<String, Names>,
    #[serde(default = "yes")]
    add_new_systems: bool,
    #[serde(default)]
    legacy_pins: Option<IndexSet<String>>,
}

impl Default for Shelf {
    fn default() -> Self {
        Self {
            names: Names::new(),
            rows: Rows::new(),
            covers: Names::new(),
            banners: Names::new(),
            hidden_systems: IndexSet::new(),
            relocated: IndexMap::new(),
            add_new_systems: true,
            legacy_pins: None,
        }
    }
}

// v1 uses literal "systems"/"tray". Preserve actual systems with these names.
mod rows {
    use super::*;
    use serde::{Deserializer, Serializer};
    pub(super) fn serialize<S: Serializer>(rows: &Rows, serializer: S) -> Result<S::Ok, S::Error> {
        serializer.collect_map(rows.iter().map(|(id, keys)| {
            (
                match id.as_str() {
                    HOME => "systems",
                    TRAY => "tray",
                    "systems" => "system:systems",
                    "tray" => "system:tray",
                    s => s,
                },
                keys,
            )
        }))
    }
    pub(super) fn deserialize<'de, D: Deserializer<'de>>(
        deserializer: D,
    ) -> Result<Rows, D::Error> {
        let saved = Rows::deserialize(deserializer)?;
        Ok(saved
            .into_iter()
            .map(|(name, mut keys)| {
                let name = match name.as_str() {
                    "systems" => HOME.into(),
                    "tray" => TRAY.into(),
                    "system:systems" => "systems".into(),
                    "system:tray" => "tray".into(),
                    _ => name,
                };
                dedup(&name, &mut keys);
                (name, keys)
            })
            .collect())
    }
}
fn dedup(folder: &str, keys: &mut Vec<String>) {
    let mut unique = HashSet::new();
    keys.retain(|k| unique.insert(k.clone()));
    if folder == TRAY {
        keys.truncate(TRAY_SIZE);
    }
}

impl Shelf {
    /// Seed one ordinary folder. The row survives an unpin, so rescanning
    /// a library or restoring a backup never re-pins it or loses its order.
    pub fn settings(
        &mut self,
        sections: impl Iterator<Item = &'static str>,
        new_layout: bool,
    ) -> bool {
        // Preserve the order of existing pins, including an unpinned folder.
        let mut changed = !self.names.contains_key(SETTINGS);
        if changed {
            self.create_folder(SETTINGS, "Settings", new_layout.then_some(3));
        }
        for section in sections {
            changed |= self.add(SETTINGS, section);
        }
        changed
    }
    pub fn visible(&self, id: &str) -> bool {
        !self.hidden_systems.contains(id)
    }
    pub fn show_new(&self) -> bool {
        self.add_new_systems
    }
    pub fn toggle_auto_add(&mut self) {
        self.add_new_systems = !self.add_new_systems;
    }
    pub fn rename(&mut self, id: &str, title: &str) {
        self.names.insert(id.to_owned(), title.to_owned());
    }
    pub fn name(&self, id: &str) -> Option<&str> {
        self.names.get(id).map(String::as_str)
    }
    pub fn collections(&self) -> impl Iterator<Item = (&String, &String)> {
        self.names.iter().filter(|(k, _)| self.custom(k))
    }
    pub fn banner(&self, id: &str) -> Option<&String> {
        self.banners.get(id)
    }
    pub fn cover(&self, id: &str) -> Option<&String> {
        self.covers.get(id)
    }
    pub fn set_banner(&mut self, id: &str, game: &str) {
        self.banners.insert(id.into(), game.into());
    }
    pub fn set_cover(&mut self, id: &str, game: &str) {
        self.covers.insert(id.into(), game.into());
    }
    pub fn row(&self, folder: &str) -> &[String] {
        self.rows.get(folder).map_or(&[], Vec::as_slice)
    }
    pub fn contains(&self, folder: &str, key: &str) -> bool {
        self.row(folder).iter().any(|id| id == key)
    }
    pub fn custom(&self, id: &str) -> bool {
        id.starts_with("folder:") && self.names.contains_key(id)
    }
    fn create_folder(&mut self, id: &str, title: &str, slot: Option<usize>) {
        self.rename(id, title.trim());
        let home = self.rows.entry(HOME.into()).or_default();
        if !home.iter().any(|k| k == id) {
            let index = slot.unwrap_or(home.len()).min(home.len());
            home.insert(index, id.into());
        }
    }
    fn next_id(&self) -> String {
        let time = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos();
        let mut id = format!("folder:{time:x}");
        while self.names.contains_key(&id) {
            id.push('0');
        }
        id
    }
    pub fn create(&mut self, title: &str) -> String {
        let id = self.next_id();
        self.create_folder(&id, title, None);
        id
    }
    pub fn delete(&mut self, id: &str) -> bool {
        if !self.custom(id) {
            return false;
        }
        self.clear_art(id);
        self.names.shift_remove(id);
        self.rows.shift_remove(id);
        self.relocated.retain(|_, games| {
            games.retain(|_, destination| destination != id);
            !games.is_empty()
        });
        self.remove(HOME, id);
        self.remove(TRAY, id);
        true
    }
    pub fn clear_art(&mut self, id: &str) {
        self.covers.shift_remove(id);
        self.banners.shift_remove(id);
    }
    #[cfg(test)]
    pub fn replace_pin(&mut self, old: &str, key: &str) -> bool {
        if self.contains(TRAY, key) {
            return false;
        }
        let Some(pin) = self
            .rows
            .get_mut(TRAY)
            .and_then(|v| v.iter_mut().find(|id| id.as_str() == old))
        else {
            return false;
        };
        *pin = key.into();
        true
    }
    pub fn add(&mut self, folder: &str, key: &str) -> bool {
        let keys = self.rows.entry(folder.into()).or_default();
        if (folder == TRAY && keys.len() >= TRAY_SIZE) || keys.iter().any(|x| x == key) {
            return false;
        }
        keys.push(key.to_owned());
        true
    }
    pub fn moved_from(&self, system: &str) -> Option<&Names> {
        self.relocated.get(system)
    }
    /// Older layouts can contain several copies. Consolidate only the tile being moved.
    pub fn relocate(&mut self, key: &str, system: &str, to: &str) {
        if to == TRAY && !self.contains(TRAY, key) && self.row(TRAY).len() >= TRAY_SIZE {
            return;
        }
        // Keep the system's Home slot so rescans cannot add it a second time.
        if key == system {
            self.show(key, to != TRAY);
        }
        for (id, keys) in &mut self.rows {
            if id != to && id != SETTINGS && !(id == HOME && key == system) {
                keys.retain(|k| k != key);
            }
        }
        if to != system {
            self.add(to, key);
        }
        if !system.is_empty() && key != system {
            if to == system {
                if let Some(games) = self.relocated.get_mut(system) {
                    games.shift_remove(key);
                    if games.is_empty() {
                        self.relocated.shift_remove(system);
                    }
                }
            } else {
                self.relocated
                    .entry(system.into())
                    .or_default()
                    .insert(key.into(), to.into());
            }
        }
    }
    pub fn remove(&mut self, folder: &str, key: &str) -> bool {
        let Some(keys) = self.rows.get_mut(folder) else {
            return false;
        };
        self.relocated.retain(|_, games| {
            if games.get(key).is_some_and(|id| id == folder) {
                games.shift_remove(key);
            }
            !games.is_empty()
        });
        let len = keys.len();
        keys.retain(|k| k != key);
        keys.len() != len
    }
    /// Leave gaps for missing games and hidden folders so they return in place.
    pub fn reorder(&mut self, folder: &str, visible: &[String]) {
        let mut replacement: IndexSet<&String> = visible.iter().collect();
        if folder == TRAY {
            replacement.truncate(TRAY_SIZE);
        }
        let keys = self.rows.entry(folder.into()).or_default();
        let mut it = replacement.iter();
        for key in keys.iter_mut() {
            if replacement.contains(key)
                && let Some(next) = it.next()
            {
                key.clone_from(next);
            }
        }
        keys.extend(it.copied().cloned());
        if folder == TRAY {
            keys.truncate(TRAY_SIZE);
        }
    }
    pub fn show(&mut self, folder: &str, show: bool) {
        if show {
            self.hidden_systems.shift_remove(folder);
        } else {
            self.hidden_systems.insert(folder.into());
        }
    }

    /// On older installs app keys had no namespace. An existing ROM always
    /// wins a collision. Never migrate a known ROM later if its card is out.
    fn migrate(&mut self, games: &[String], apps: &[String]) -> bool {
        if self.legacy_pins.as_ref().is_some_and(IndexSet::is_empty) {
            return false;
        }
        let old = self.legacy_pins.take();
        let mut pending = old.clone().unwrap_or_else(|| {
            self.rows
                .values()
                .flatten()
                .filter(|id| id.contains('/') && !id.starts_with(APP_PREFIX))
                .cloned()
                .collect()
        });
        if !pending.is_empty() {
            // Once migrated, a package update has no reason to index the ROM collection.
            for key in games {
                pending.swap_remove(key);
                if pending.is_empty() {
                    break;
                }
            }
        }
        let apps: HashMap<_, _> = apps
            .iter()
            .filter_map(|k| Some((k.strip_prefix(APP_PREFIX)?, k.as_str())))
            .collect();
        for (folder, keys) in &mut self.rows {
            let mut changed = false;
            for key in keys.iter_mut() {
                if pending.contains(key.as_str())
                    && let Some(&new) = apps.get(key.as_str())
                {
                    *key = new.to_owned();
                    changed = true;
                }
            }
            if changed {
                dedup(folder, keys);
            }
        }
        pending.retain(|id| !apps.contains_key(id.as_str()));
        self.legacy_pins = Some(pending);
        self.legacy_pins != old
    }
    pub fn reconcile(&mut self, systems: &[String], games: &[String], apps: &[String]) -> bool {
        let mut changed = self.migrate(games, apps);
        changed |= self.add_systems(systems);
        changed |= self.seed_tray(apps);
        changed
    }
    fn add_systems(&mut self, systems: &[String]) -> bool {
        let mut changed = false;
        let home = self.rows.entry(HOME.to_owned()).or_default();
        let mut seen: HashSet<String> = home.iter().cloned().collect();
        for key in systems {
            if seen.insert(key.clone()) {
                home.push(key.clone());
                if !self.add_new_systems {
                    self.hidden_systems.insert(key.clone());
                }
                changed = true;
            }
        }
        changed
    }
    fn seed_tray(&mut self, apps: &[String]) -> bool {
        if self.rows.contains_key(TRAY) {
            return false;
        }
        self.rows.insert(TRAY.to_owned(), Vec::new());
        for package in STARTERS {
            let prefix = format!("{APP_PREFIX}{package}/");
            if let Some(app) = apps.iter().find(|key| key.starts_with(&prefix)) {
                self.add(TRAY, app);
            }
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn moving_a_legacy_tile_consolidates_copies_and_deleting_its_folder_restores_it() {
        let mut shelf = Shelf::default();
        let folder = shelf.create("Weekend");
        let key = "gba/example.gba";
        shelf.add(HOME, key);
        shelf.add(TRAY, key);
        shelf.relocate(key, "gba", &folder);
        assert!(!shelf.contains(HOME, key));
        assert!(!shelf.contains(TRAY, key));
        assert_eq!(shelf.moved_from("gba").unwrap()[key], folder);
        shelf.delete(&folder);
        assert!(shelf.moved_from("gba").is_none());
    }

    #[test]
    fn v1_reserved_names_and_malformed_values() {
        let raw = r#"{"names":{},"rows":{"systems":["gb","tray","systems","gb","folder:one"],"tray":["tray"],"system:tray":["one"],"system:systems":["two"]}}"#;
        let mut p = Prefs::default();
        p.set(SHELF, raw);
        let s = p.shelf();
        assert_eq!(s.row(HOME), ["gb", "tray", "systems", "folder:one"]);
        assert_eq!(s.row(TRAY), ["tray"]);
        assert_eq!(s.row("systems"), ["two"]);
        assert_eq!(s.row("tray"), ["one"]);
        p.save_shelf(&s);
        assert_eq!(p.shelf(), s);
        p.set(SHELF, "broken");
        assert_eq!(p.shelf(), Shelf::default());
        assert_eq!(p.string("shelf.v1.backup"), "broken");
        assert!(p.take_recovery_notice().is_some());
        assert_eq!(p.shelf(), Shelf::default());
        assert!(p.take_recovery_notice().is_none());
        p.save_shelf(&s);
        let mut restarted = Prefs::new(p.changes());
        assert_eq!(restarted.shelf(), s);
        assert!(restarted.take_recovery_notice().is_none());
    }
    #[test]
    fn missing_game_is_not_replaced_by_app_and_an_empty_tray_stays_empty() {
        let mut s = Shelf::default();
        s.add(HOME, "org.game/A");
        s.add(HOME, "org.game/B");
        let apps = [
            "app:org.game/A".to_owned(),
            "app:com.android.chrome/Main".into(),
        ];
        s.reconcile(&[], &["org.game/A".into()], &apps);
        assert!(s.remove(TRAY, &apps[1]));
        s.reconcile(
            &[],
            &[],
            &[apps[0].clone(), apps[1].clone(), "app:org.game/B".into()],
        );
        assert!(s.row(TRAY).is_empty());
        assert_eq!(s.row(HOME), ["org.game/A", "app:org.game/B"]);
    }
    #[test]
    fn hidden_and_missing_slots_survive_arranging() {
        let mut s = Shelf::default();
        for k in ["gb", "gb/title", "gba", "app:p/a"] {
            s.add(HOME, k);
        }
        s.show("gb", false);
        s.reorder(HOME, &["app:p/a".into(), "gba".into()]);
        assert_eq!(s.row(HOME), ["gb", "gb/title", "app:p/a", "gba"]);
        s.add_new_systems = false;
        s.reconcile(&["gb".into(), "new".into()], &[], &[]);
        assert!(s.hidden_systems.contains("new"));
        let personal = s.create("Weekend");
        s.add(TRAY, &personal);
        s.add(&personal, "gba/foo");
        assert!(!s.delete("gba"));
        assert!(s.delete(&personal));
        assert!(!s.contains(TRAY, &personal));
        assert!(s.row(&personal).is_empty());
    }
}
