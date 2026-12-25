//! Android volume order, document IDs, and the read-only ROM provider.
use crate::library::{
    files::{self, name},
    prefs::{EXTRAS, MAX_EXTRA, Prefs},
};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashSet,
    path::{Path, PathBuf},
};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Volume {
    pub path: PathBuf,
    pub id: String,
    pub removable: bool,
}
#[derive(Debug, Default, Clone, Serialize, Deserialize)]
pub struct Storage {
    pub volumes: Vec<Volume>,
    pub private: PathBuf,
    pub cache: PathBuf,
    pub frontend: Option<PathBuf>,
}
fn child(path: &Path, req: &str) -> Option<PathBuf> {
    // Use the spelling returned by the filesystem even on case-folding SD cards.
    let mut candidate = None;
    for entry in path.read_dir().ok()?.flatten() {
        let n = entry.file_name();
        if n == req {
            return Some(entry.path());
        }
        if candidate.is_none() && n.eq_ignore_ascii_case(req) {
            candidate = Some(entry.path());
        }
    }
    candidate
}
fn sub(path: &Path, a: &str, b: &str) -> Option<PathBuf> {
    child(&child(path, a)?, b).filter(|p| p.is_dir())
}
fn frontend(path: &Path) -> bool {
    ["ES-DE", "Cocoon"]
        .iter()
        .any(|name| child(path, name).is_some_and(|p| p.is_dir()))
}
pub fn ancestors(root: &Path) -> Vec<&Path> {
    let mut out = Vec::new();
    if let Some(parent) = root.parent() {
        if frontend(parent) {
            out.push(parent);
        }
        let standard = matches!(
            name(parent).to_ascii_lowercase().as_str(),
            "roms" | "emulation"
        );
        if let Some(grand) = parent.parent()
            && (standard || frontend(grand))
        {
            out.push(grand);
        } else if !standard && out.is_empty() {
            out.push(parent);
        }
    }
    out
}
pub fn extras(prefs: &Prefs) -> Vec<PathBuf> {
    let mut seen = HashSet::new();
    prefs
        .load::<Vec<String>>(EXTRAS)
        .unwrap_or_default()
        .into_iter()
        .map(|s| PathBuf::from(s.trim()))
        .filter(|p| !p.as_os_str().is_empty() && seen.insert(p.clone()))
        .take(MAX_EXTRA)
        .collect()
}
pub fn add_extra(prefs: &mut Prefs, path: &Path) -> bool {
    let mut dirs = extras(prefs);
    let primary = prefs.string("romRoot");
    if path.as_os_str().is_empty()
        || dirs.len() >= MAX_EXTRA
        || (!primary.is_empty() && files::same(Path::new(primary), path))
        || dirs.iter().any(|p| files::same(p, path))
    {
        return false;
    }
    dirs.push(path.into());
    prefs.store(EXTRAS, &dirs);
    true
}
pub fn remove_extra(prefs: &mut Prefs, path: &Path) {
    let mut dirs = extras(prefs);
    dirs.retain(|p| !files::same(p, path));
    if dirs.is_empty() {
        prefs.remove(EXTRAS);
    } else {
        prefs.store(EXTRAS, &dirs);
    }
}
impl Storage {
    pub fn primary(&self) -> Option<&Path> {
        self.volumes
            .iter()
            .find(|v| !v.removable)
            .map(|v| v.path.as_path())
    }
    pub fn candidates(&self) -> Vec<(String, PathBuf)> {
        let mut out = Vec::new();
        let mut seen = HashSet::new();
        for vol in &self.volumes {
            let base = &vol.path;
            let label = if vol.removable { "SD card" } else { "Internal" };
            let mut offer = |path: Option<PathBuf>| {
                if let Some(p) = path
                    && p.is_dir()
                    && seen.insert(files::canonical(&p))
                {
                    let relative = p.strip_prefix(base).unwrap_or(&p);
                    out.push((format!("{label} · {}", relative.display()), p));
                }
            };
            offer(sub(base, "ROMs", "roms").or_else(|| child(base, "ROMs")));
            offer(sub(base, "Emulation", "roms"));
            offer(child(base, "Games"));
        }
        out
    }
    pub fn roots(&self, prefs: &Prefs) -> Vec<PathBuf> {
        let configured = Path::new(prefs.string("romRoot").trim());
        let root = configured
            .is_dir()
            .then(|| configured.to_path_buf())
            .or_else(|| {
                self.volumes
                    .iter()
                    .find_map(|v| sub(&v.path, "ROMs", "roms"))
            })
            .or_else(|| {
                self.volumes.iter().find_map(|v| {
                    child(&v.path, "ROMs")
                        .filter(|p| p.is_dir())
                        .or_else(|| sub(&v.path, "Emulation", "roms"))
                })
            });
        let mut seen = HashSet::new();
        root.into_iter()
            .chain(extras(prefs))
            .filter(|dir| dir.is_dir() && seen.insert(files::canonical(dir)))
            .collect()
    }
    pub fn media_roots(&self, roots: &[PathBuf]) -> Vec<PathBuf> {
        let mut out = vec![];
        for root in roots {
            for dir in ancestors(root).into_iter().chain(self.primary()) {
                if !out.iter().any(|d| d == dir) {
                    out.push(dir.to_path_buf());
                }
            }
        }
        if out.is_empty()
            && let Some(dir) = self.primary()
        {
            out.push(dir.into());
        }
        out
    }
    pub fn document(&self, id: &str, directory: bool) -> Option<PathBuf> {
        let (volume, path) = id.split_once(':')?;
        let path = path.replace('\\', "/");
        let path = path.trim_matches('/');
        if volume.is_empty() || path.split('/').any(|c| c == "..") {
            return None;
        }
        let base = if volume.eq_ignore_ascii_case("primary") {
            self.primary()?
        } else {
            &self
                .volumes
                .iter()
                .find(|v| volume.eq_ignore_ascii_case(&v.id))?
                .path
        };
        let file = base.join(path);
        if (if directory {
            file.is_dir()
        } else {
            file.is_file()
        }) && file
            .canonicalize()
            .ok()?
            .starts_with(base.canonicalize().ok()?)
        {
            Some(file)
        } else {
            None
        }
    }
    pub fn document_id(&self, path: &Path) -> Option<String> {
        self.volumes.iter().find_map(|v| {
            let rel = path.strip_prefix(&v.path).ok()?;
            let id = if v.removable { &v.id } else { "primary" };
            Some(format!("{id}:{}", rel.to_str()?))
        })
    }
    pub fn game_file(&self, prefs: &Prefs, path: &Path) -> Option<PathBuf> {
        if !path.is_absolute() {
            return None;
        }
        let game = path.canonicalize().ok()?;
        (game.is_file()
            && self
                .roots(prefs)
                .iter()
                .any(|p| p.canonicalize().is_ok_and(|root| game.starts_with(root))))
        .then_some(game)
    }
}
#[cfg(test)]
pub fn fixture(base: &Path) -> Storage {
    Storage {
        volumes: vec![Volume {
            path: base.into(),
            id: "primary".into(),
            removable: false,
        }],
        private: base.join("files"),
        cache: base.join("cache"),
        frontend: None,
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    #[test]
    fn prioritizes_external_nested_layout_and_honors_explicit_extras() {
        let dir = tempfile::tempdir().unwrap();
        let mut s = fixture(dir.path());
        let sd = dir.path().join("sd");
        s.volumes.insert(
            0,
            Volume {
                path: sd.clone(),
                id: "CAFE-0123".into(),
                removable: true,
            },
        );
        let internal = dir.path().join("ROMs/roms");
        let external = sd.join("roms/RoMs");
        fs::create_dir_all(&internal).unwrap();
        fs::create_dir_all(&external).unwrap();
        let mut prefs = Prefs::default();
        assert_eq!(s.roots(&prefs), std::slice::from_ref(&external));
        assert_eq!(s.candidates()[0].0, "SD card · roms/RoMs");
        assert!(add_extra(&mut prefs, &internal));
        assert!(!add_extra(&mut prefs, &internal.join(".")));
        assert_eq!(s.roots(&prefs), [external.clone(), internal.clone()]);
        let game = external.join("Game.gba");
        fs::write(&game, "game").unwrap();
        assert_eq!(
            s.document_id(&game).unwrap(),
            "CAFE-0123:roms/RoMs/Game.gba"
        );
        assert_eq!(
            s.document("cafe-0123:roms/RoMs/Game.gba", false),
            Some(game.clone())
        );
        assert_eq!(s.game_file(&prefs, &game), game.canonicalize().ok());
        prefs.set("romRoot", internal.to_str().unwrap());
        assert!(s.game_file(&prefs, &game).is_none());
        assert!(!add_extra(&mut prefs, &internal));
        assert_eq!(s.roots(&prefs), [internal]);
    }
    #[test]
    fn document_and_provider_check_file_kind_and_resolved_parent() {
        let d = tempfile::tempdir().unwrap();
        let s = fixture(d.path());
        let roms = d.path().join("roms");
        fs::create_dir(&roms).unwrap();
        let other = tempfile::tempdir().unwrap();
        let outside = other.path().join("other");
        fs::write(&outside, b"x").unwrap();
        std::os::unix::fs::symlink(outside, roms.join("link")).unwrap();
        assert!(s.document("primary:roms/link", false).is_none());
        assert!(s.document("primary:../roms", true).is_none());
        assert!(s.document("primary:roms", false).is_none());
        assert_eq!(s.document("primary:roms", true), Some(roms.clone()));
        assert!(s.game_file(&Prefs::default(), &roms.join("link")).is_none());
    }
}
