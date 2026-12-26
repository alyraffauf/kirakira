use super::wall;
use crate::library::{files, prefs::Prefs};
use anyhow::{Context, Result};
use serde_json::{Map, Value};
use std::path::{Path, PathBuf};

pub(super) struct PrefsStore {
    path: PathBuf,
    saved: Map<String, Value>,
}
impl PrefsStore {
    pub(super) fn load(path: PathBuf) -> Result<(Self, Prefs)> {
        let saved = load_prefs(&path)?;
        let prefs = Prefs::new(saved.clone());
        Ok((Self { path, saved }, prefs))
    }
    pub(super) fn flush(&mut self, prefs: &mut Prefs) -> std::io::Result<()> {
        let Self { saved, path } = self;
        prefs.flush(|changes| {
            for (key, value) in changes {
                if value.is_null() {
                    saved.remove(*key);
                } else {
                    saved.insert((*key).to_owned(), (*value).clone());
                }
            }
            let bytes = serde_json::to_vec(&*saved)?;
            files::replace(path, &bytes)
        })
    }
}
/// Start fresh only without a file. A damaged file is set aside rather than
/// overwritten, so favorites and play history can still be recovered.
fn load_prefs(path: &Path) -> Result<Map<String, Value>> {
    let bytes = match std::fs::read(path) {
        Ok(bytes) => bytes,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(Map::new()),
        Err(e) => return Err(e).with_context(|| format!("Reading {}", path.display())),
    };
    match serde_json::from_slice(&bytes) {
        Ok(map) => Ok(map),
        Err(e) => {
            let aside = unique_damaged_path(path);
            std::fs::rename(path, &aside)
                .with_context(|| format!("Moving aside {}", path.display()))?;
            eprintln!(
                "KiraKira: Moved unreadable settings to {}: {e}",
                aside.display()
            );
            Ok(Map::new())
        }
    }
}
fn unique_damaged_path(path: &Path) -> PathBuf {
    let base = path.with_extension("json.damaged");
    if !base.exists() {
        return base;
    }
    for n in 1u32..=1000 {
        let candidate = path.with_extension(format!("json.damaged.{n}"));
        if !candidate.exists() {
            return candidate;
        }
    }
    path.with_extension(format!("json.damaged.{}", wall()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recovery_preserves_previous_backups_and_flushes_new_settings() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("prefs.json");
        let backup = dir.path().join("prefs.json.damaged");
        std::fs::write(&backup, b"old").unwrap();
        std::fs::write(&path, b"{").unwrap();
        let (mut store, mut prefs) = PrefsStore::load(path.clone()).unwrap();
        prefs.set("favorite", true);
        store.flush(&mut prefs).unwrap();
        assert!(PrefsStore::load(path).unwrap().1.flag("favorite", false));
        assert_eq!(std::fs::read(backup).unwrap(), b"old");
        assert_eq!(
            std::fs::read(dir.path().join("prefs.json.damaged.1")).unwrap(),
            b"{"
        );
    }
}
