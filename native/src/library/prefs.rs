//! In-memory snapshot of Android's "kirakira" preferences. We return only the
//! changes, so another activity or an older install can own unrelated keys.
use crate::library::shelf::Shelf;
use indexmap::IndexSet;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use std::sync::{Arc, Weak};

#[derive(Debug, thiserror::Error)]
pub enum BackupError {
    #[error("Backup file too large")]
    TooLarge,
    #[error("Unsupported backup version")]
    UnsupportedVersion,
    #[error("Missing backup sections")]
    MissingSections,
    #[error("Invalid prefs section")]
    InvalidPrefs,
    #[error("Invalid shelf section ({SHELF})")]
    InvalidShelf,
    #[error("Invalid preference {0}")]
    InvalidPreference(String),
    #[error("Invalid string for {0}")]
    InvalidString(String),
    #[error("Invalid type for {0}")]
    InvalidType(String),
    #[error("Invalid backup JSON: {0}")]
    Json(#[from] serde_json::Error),
}

pub type Snapshot = Weak<Map<String, Value>>;
pub type Backup = Map<String, Value>;

pub const MAX_BACKUP_BYTES: usize = 8 * 1024 * 1024;
pub const SHELF: &str = "shelf.v1";
pub const HISTORY: &str = "activity.log.v1";
pub const EXTRAS: &str = "romExtraRoots";
pub const MAX_EXTRA: usize = 8;
pub const AMBIENT_MUSIC: &str = "appearance.ambientMusic";
pub const CUSTOM_TRACK: &str = "appearance.ambientMusicCustom";
pub const CUSTOM_LABEL: &str = "appearance.ambientMusicLabel";
pub const CUSTOM_SHA: &str = "appearance.ambientMusicSha256";

pub const MAX_HISTORY: usize = 500;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct HistoryRow {
    pub key: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub system: String,
    pub started_at: i64,
    pub duration_ms: i64,
}
impl HistoryRow {
    pub(crate) fn decode(value: Value) -> Option<Self> {
        // Serde also decodes positional arrays, but v1 stores named fields.
        if !value.is_object() {
            return None;
        }
        let mut row: Self = serde_json::from_value(value).ok()?;
        row.key = row.key.trim().into();
        if row.key.is_empty() || row.duration_ms <= 0 || row.started_at < 0 {
            return None;
        }
        Some(row)
    }
}

#[derive(Clone, Default)]
pub struct Prefs {
    data: Arc<Map<String, Value>>,
    recovered_shelf: bool,
    dirty: IndexSet<String>,
}

impl Prefs {
    pub fn new(data: Map<String, Value>) -> Self {
        Self {
            data: Arc::new(data),
            ..Self::default()
        }
    }
    // Scans borrow a snapshot identity without retaining past preference maps.
    // Any edit invalidates it, even when the edit has already been flushed.
    pub fn snapshot(&self) -> Snapshot {
        Arc::downgrade(&self.data)
    }
    pub fn keys(&self) -> impl Iterator<Item = &String> {
        self.data.keys()
    }
    pub fn strings(&self, prefix: &str) -> impl Iterator<Item = &str> {
        self.data
            .iter()
            .filter(move |(k, _)| k.starts_with(prefix))
            .filter_map(|(_, v)| v.as_str())
    }
    pub fn load_or_recover_shelf(&mut self) -> Shelf {
        let raw = self.string(SHELF);
        if raw.is_empty() {
            return Shelf::default();
        }
        if let Some(saved) = self.load(SHELF).and_then(|value| decode_shelf(value).ok()) {
            return saved;
        }
        self.set("shelf.v1.backup", raw.to_owned());
        self.remove(SHELF);
        self.recovered_shelf = true;
        Shelf::default()
    }
    pub fn take_recovery_notice(&mut self) -> Option<&'static str> {
        std::mem::take(&mut self.recovered_shelf)
            .then_some("Could not read your Home layout. KiraKira kept a backup and restored the default layout.")
    }
    pub fn save_shelf(&mut self, shelf: &Shelf) {
        self.store(SHELF, shelf);
    }
    pub fn string(&self, key: &str) -> &str {
        self.data
            .get(key)
            .and_then(Value::as_str)
            .unwrap_or_default()
    }
    pub fn flag(&self, key: &str, default: bool) -> bool {
        self.data
            .get(key)
            .and_then(Value::as_bool)
            .unwrap_or(default)
    }
    pub fn number(&self, key: &str) -> i64 {
        self.data
            .get(key)
            .and_then(Value::as_i64)
            .unwrap_or_default()
    }
    pub fn has(&self, key: &str) -> bool {
        self.data.contains_key(key)
    }
    pub fn load<T: DeserializeOwned>(&self, key: &str) -> Option<T> {
        serde_json::from_str(self.string(key)).ok()
    }
    pub fn store(&mut self, key: &str, value: &impl Serialize) {
        if let Ok(s) = serde_json::to_string(value) {
            self.set(key, s);
        }
    }
    pub fn set(&mut self, key: impl Into<String>, value: impl Into<Value>) {
        let key = key.into();
        let value = value.into();
        if value.is_null() {
            self.remove(&key);
        } else if self.data.get(&key) != Some(&value) {
            Arc::make_mut(&mut self.data).insert(key.clone(), value);
            self.dirty.insert(key);
        }
    }
    pub fn remove(&mut self, key: &str) {
        if self.has(key) {
            Arc::make_mut(&mut self.data).remove(key);
            self.dirty.insert(key.to_owned());
        }
    }
    /// A superseded cache writer may publish additions, but can no longer
    /// decide which entries are safe to prune.
    pub fn discard_removals(&mut self) {
        self.dirty.retain(|key| self.data.contains_key(key));
    }
    /// Only keys changed by a background document operation are handed back
    /// to Home. Unrelated edits made while the picker was open must survive.
    pub fn changes(&self) -> Map<String, Value> {
        self.dirty
            .iter()
            .map(|k| (k.clone(), self.data.get(k).cloned().unwrap_or(Value::Null)))
            .collect()
    }
    pub fn accept_saved(&mut self, changes: Map<String, Value>) {
        for (key, value) in changes {
            if self.dirty.contains(&key) {
                continue;
            }
            if value.is_null() {
                Arc::make_mut(&mut self.data).remove(&key);
            } else {
                Arc::make_mut(&mut self.data).insert(key, value);
            }
        }
    }
    /// Keep pending edits (including removals) if Android rejects a write.
    pub fn flush<E>(
        &mut self,
        write: impl FnOnce(&[(&str, &Value)]) -> std::result::Result<(), E>,
    ) -> std::result::Result<(), E> {
        if self.dirty.is_empty() {
            return Ok(());
        }
        let changes: Vec<_> = self
            .dirty
            .iter()
            .map(|key| (key.as_str(), self.data.get(key).unwrap_or(&Value::Null)))
            .collect();
        write(&changes)?;
        self.dirty.clear();
        // A large import should not leave its full pending set in every future snapshot.
        self.dirty.shrink_to(32);
        Ok(())
    }
    /// Export only explicitly portable keys. Accounts, task handles and grants
    /// are never copied to an external document.
    pub fn export(&self) -> Result<Vec<u8>, BackupError> {
        let mut root = json!({"version":1});
        if let Some(raw) = self.data.get(SHELF) {
            let raw = raw.as_str().ok_or(BackupError::InvalidShelf)?;
            let shelf =
                decode_shelf(serde_json::from_str(raw).map_err(|_| BackupError::InvalidShelf)?)?;
            root["shelf"] = serde_json::to_value(shelf)?;
        }
        let mut out = Map::new();
        for (k, v) in self.data.iter() {
            if let Some(t) = portable(k) {
                validate(k, t, v)?;
                out.insert(k.clone(), json!({"type":t,"value":v}));
            }
        }
        root["prefs"] = out.into();
        let bytes = serde_json::to_vec_pretty(&root)?;
        if bytes.len() > MAX_BACKUP_BYTES {
            return Err(BackupError::TooLarge);
        }
        Ok(bytes)
    }
    #[cfg(test)]
    pub fn restore(&mut self, bytes: &[u8]) -> Result<(), BackupError> {
        self.apply_backup(decode_backup(bytes)?);
        Ok(())
    }
    pub fn apply_backup(&mut self, edits: Backup) {
        if edits.contains_key("dense") && !edits.contains_key("gridDensity") {
            self.remove("gridDensity");
        }
        for (k, v) in edits {
            self.set(k, v);
        }
    }
}

fn portable(key: &str) -> Option<&'static str> {
    Some(match key {
        "swap"
        | "swapAB"
        | "singleScreen"
        | "companion"
        | "linkBrightness"
        | "dimCompanion"
        | "dense"
        | "nowPlaying.autoClosePrevious"
        | "nowPlaying.closeCompanionOnQuit"
        | "appearance.videoSnaps"
        | "appearance.seasonalEffects"
        | "appearance.uiSounds"
        | "appearance.haptics"
        | AMBIENT_MUSIC => "boolean",
        "iconPack" | "iconShape" | "uiLanguage" | "appearance" | "lightTheme" | "darkTheme"
        | "sortOrder" | "homeFocus" | "buttonStyle" | "romRoot" | EXTRAS | "screenshotDir"
        | "gridDensity" | HISTORY | CUSTOM_TRACK | CUSTOM_LABEL | CUSTOM_SHA => "string",
        _ => match key.split_once('/')?.0 {
            "star" | "dual" | "hideLogo" => "boolean",
            "dualMode" | "player" => "string",
            "manualPage" => "int",
            "play" | "playtime" | "plays" => "long",
            _ => return None,
        },
    })
}

fn validate(key: &str, t: &str, v: &Value) -> Result<(), BackupError> {
    let invalid = || BackupError::InvalidPreference(key.into());
    let valid = match t {
        "boolean" => v.is_boolean(),
        "int" => v.as_i64().is_some_and(|x| i32::try_from(x).is_ok()),
        "long" => v.is_i64(),
        "string" => {
            let Some(s) = v.as_str() else {
                return Err(BackupError::InvalidString(key.into()));
            };
            match key {
                "uiLanguage" => matches!(s, "system" | "en" | "ja" | "zh"),
                EXTRAS => {
                    serde_json::from_str::<Vec<String>>(s)
                        .map_err(|_| invalid())?
                        .len()
                        <= MAX_EXTRA
                }
                HISTORY => {
                    let log: Vec<Value> = serde_json::from_str(s).map_err(|_| invalid())?;
                    log.len() <= MAX_HISTORY
                        && log
                            .into_iter()
                            .all(|entry| HistoryRow::decode(entry).is_some())
                }
                CUSTOM_LABEL | CUSTOM_TRACK => {
                    !s.chars().any(char::is_control)
                        && s.encode_utf16().count() <= if key == CUSTOM_LABEL { 72 } else { 1024 }
                }
                CUSTOM_SHA => {
                    s.len() == 64
                        && s.bytes()
                            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
                }
                _ => true,
            }
        }
        _ => false,
    };
    valid.then_some(()).ok_or_else(invalid)
}

fn decode_shelf(value: Value) -> Result<Shelf, BackupError> {
    // Serde also accepts positional arrays for named structs. V1 requires an object.
    if !value.is_object() {
        return Err(BackupError::InvalidShelf);
    }
    serde_json::from_value(value).map_err(|_| BackupError::InvalidShelf)
}

pub fn decode_backup(bytes: &[u8]) -> Result<Backup, BackupError> {
    if bytes.len() > MAX_BACKUP_BYTES {
        return Err(BackupError::TooLarge);
    }
    let mut root: Map<String, Value> = serde_json::from_slice(bytes)?;
    if root.get("version").is_some_and(|v| *v != 1) {
        return Err(BackupError::UnsupportedVersion);
    }
    if !root.contains_key("prefs") && !root.contains_key("shelf") {
        return Err(BackupError::MissingSections);
    }
    let mut out = Map::new();
    if let Some(value) = root.remove("shelf") {
        let shelf = decode_shelf(value)?;
        out.insert(SHELF.into(), serde_json::to_string(&shelf)?.into());
    }
    if let Some(section) = root.get("prefs") {
        let Some(entries) = section.as_object() else {
            return Err(BackupError::InvalidPrefs);
        };
        for (k, entry) in entries {
            if let Some(t) = portable(k) {
                if entry["type"] != t {
                    return Err(BackupError::InvalidType(k.clone()));
                }
                validate(k, t, &entry["value"])?;
                out.insert(k.clone(), entry["value"].clone());
            }
        }
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn take_changes(p: &mut Prefs) -> Option<Map<String, Value>> {
        let mut edits = None;
        p.flush(|changes| {
            edits = Some(
                changes
                    .iter()
                    .map(|(k, v)| (k.to_string(), (*v).clone()))
                    .collect(),
            );
            Ok::<_, ()>(())
        })
        .unwrap();
        edits
    }
    #[test]
    fn document_edits_only_replace_the_saved_keys() {
        let mut home = Prefs::new(Map::from_iter([
            ("old".into(), json!("old.jpg")),
            ("favorite".into(), json!(false)),
        ]));
        let mut document = home.clone();
        document.remove("old");
        document.set("new", "new.jpg");
        document.set("overlap", "worker");
        home.set("favorite", true);
        home.set("overlap", "local");
        home.accept_saved(document.changes());
        assert!(!home.has("old"));
        assert_eq!(home.string("new"), "new.jpg");
        assert!(home.flag("favorite", false));
        assert_eq!(home.string("overlap"), "local");
        assert_eq!(home.changes().len(), 2);
    }
    #[test]
    fn retry_retains_removals_and_uses_newest_value() {
        let mut p = Prefs::new(serde_json::from_str(r#"{"old":true}"#).unwrap());
        p.remove("old");
        p.set("density", 3);
        let result = p.flush(|_| Err("write failed"));
        assert_eq!(result, Err("write failed"));
        p.set("density", 4);
        let edits = take_changes(&mut p).unwrap();
        assert_eq!(edits["old"], Value::Null);
        assert_eq!(edits["density"], 4);
        assert!(take_changes(&mut p).is_none());
    }

    #[test]
    fn delta_roundtrip_and_legacy_density() {
        let mut p = Prefs::default();
        p.set("gridDensity", "COMPACT");
        p.set("star/rom:x/a", false);
        p.set(AMBIENT_MUSIC, false);
        p.set("playtime/gb/game", i64::MAX);
        p.set("account", "excluded");
        p.set("customArt.1", "path");
        let mut restored = Prefs::default();
        restored.restore(&p.export().unwrap()).unwrap();
        assert_eq!(restored.number("playtime/gb/game"), i64::MAX);
        assert!(!restored.has("account") && !restored.has("customArt.1"));
        assert_eq!(take_changes(&mut restored).unwrap().len(), 4);
        restored
            .restore(br#"{"prefs":{"dense":{"type":"boolean","value":true}}}"#)
            .unwrap();
        assert!(restored.flag("dense", false));
        assert_eq!(
            take_changes(&mut restored).unwrap()["gridDensity"],
            Value::Null
        );
        assert!(take_changes(&mut restored).is_none());
    }

    #[test]
    fn export_identifies_malformed_local_values() {
        let mut prefs = Prefs::default();
        prefs.set(HISTORY, "{");
        assert!(
            matches!(prefs.export(), Err(BackupError::InvalidPreference(key)) if key == HISTORY)
        );
        prefs.set(HISTORY, false);
        assert!(matches!(prefs.export(), Err(BackupError::InvalidString(key)) if key == HISTORY));
        prefs.set(SHELF, false);
        assert!(matches!(prefs.export(), Err(BackupError::InvalidShelf)));
    }
    #[test]
    fn malformed_backup_does_not_apply_any_edits() {
        let mut prefs = Prefs::default();
        prefs.set("swap", false);
        take_changes(&mut prefs);
        for extra in [
            r#""shelf":{"names":{},"rows":{"tray":[42]}}"#,
            r#""shelf":{"names":{},"rows":{},"covers":[]}"#,
            r#""version":2"#,
            r#""shelf":{"names":[],"rows":{}}"#,
        ] {
            let raw =
                format!(r#"{{"prefs":{{"swap":{{"type":"boolean","value":true}}}},{extra}}}"#);
            assert!(matches!(
                prefs.restore(raw.as_bytes()),
                Err(BackupError::InvalidShelf | BackupError::UnsupportedVersion)
            ));
        }
        for (k, t, v) in [
            ("swap", "string", json!(true)),
            ("swap", "boolean", json!("true")),
            ("plays/a", "long", json!(1.5)),
            ("manualPage/g", "int", json!(2147483648_i64)),
            (EXTRAS, "string", json!("[1]")),
            (HISTORY, "string", json!("[{}]")),
            (CUSTOM_LABEL, "string", json!("bad\ninput")),
            (CUSTOM_SHA, "string", json!("x")),
        ] {
            let val = json!({"prefs":{(k):{"type":t,"value":v}}});
            assert!(
                matches!(prefs.restore(&serde_json::to_vec(&val).unwrap()), Err(BackupError::InvalidType(key) | BackupError::InvalidPreference(key)) if key == k)
            );
        }
        for raw in [
            b"null".as_slice(),
            b"{}",
            br#"{"prefs":{}}junk"#,
            &vec![b' '; MAX_BACKUP_BYTES + 1],
        ] {
            assert!(matches!(
                prefs.restore(raw),
                Err(BackupError::Json(_) | BackupError::MissingSections | BackupError::TooLarge)
            ));
        }
        assert!(!prefs.flag("swap", true));
        assert!(take_changes(&mut prefs).is_none());
    }
}
