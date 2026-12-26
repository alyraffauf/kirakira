use crate::library::{
    files,
    prefs::{AMBIENT_MUSIC, CUSTOM_LABEL, CUSTOM_SHA, CUSTOM_TRACK, Prefs},
};
use sha2::{Digest, Sha256};
use std::{
    fs,
    io::{self, Write},
    path::{Path, PathBuf},
    sync::Mutex,
};

#[derive(Debug, thiserror::Error)]
pub enum TrackError {
    #[error("Selected audio file is empty")]
    Empty,
    #[error("Audio file exceeds {} MB limit", max_bytes / (1024 * 1024))]
    TooLarge { max_bytes: usize },
    #[error("Unsupported audio format: .{0}")]
    UnsupportedFormat(String),
    #[error("This device cannot play the selected file.")]
    Unplayable,
    #[error(transparent)]
    Io(#[from] io::Error),
}
pub const LIMIT_BYTES: usize = 24 * 1024 * 1024;
const TYPES: [&str; 9] = [
    "mp3", "ogg", "oga", "opus", "flac", "wav", "m4a", "aac", "mp4",
];
static FILES: Mutex<()> = Mutex::new(());

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Track {
    pub path: String,
    pub sha: String,
    pub label: String,
}
fn leaf(name: &str) -> &str {
    name.rsplit(['/', '\\']).next().unwrap_or("").trim()
}
fn extension(name: &str) -> Option<String> {
    let (stem, ext) = leaf(name).rsplit_once('.')?;
    if !stem.is_empty() && !ext.is_empty() && ext.bytes().all(|c| c.is_ascii_alphanumeric()) {
        Some(ext.to_ascii_lowercase())
    } else {
        None
    }
}
pub fn label(name: &str) -> String {
    let name: String = name.chars().filter(|c| !c.is_control()).collect();
    let name = leaf(&name);
    let name = name
        .rsplit_once('.')
        .filter(|(s, _)| !s.is_empty())
        .map_or(name, |(s, _)| s);
    let normalized = name.split_whitespace().collect::<Vec<_>>().join(" ");
    let mut n = 0;
    normalized
        .chars()
        .take_while(|c| {
            n += c.len_utf16();
            n <= 72
        })
        .collect()
}
fn available(path: &Path) -> bool {
    path.metadata().is_ok_and(|m| m.is_file() && m.len() > 0)
}
impl Track {
    pub fn save(
        private: &Path,
        name: &str,
        external: Option<&Path>,
        bytes: &[u8],
        validator: impl FnOnce(&Path) -> bool,
    ) -> Result<Self, TrackError> {
        if bytes.is_empty() {
            return Err(TrackError::Empty);
        }
        if bytes.len() > LIMIT_BYTES {
            return Err(TrackError::TooLarge {
                max_bytes: LIMIT_BYTES,
            });
        }
        let path = external.and_then(Path::to_str).unwrap_or("");
        let ext = extension(name)
            .or_else(|| extension(path))
            .unwrap_or_else(|| "ogg".into());
        if !TYPES.contains(&ext.as_str()) {
            return Err(TrackError::UnsupportedFormat(ext));
        }
        let relative = format!("home-bgm.{ext}");
        let dir = private.join("custom-audio");
        let sha = format!("{:x}", Sha256::digest(bytes));
        let _guard = FILES.lock().unwrap_or_else(|x| x.into_inner());
        // Preferences select the copy. A failed or interrupted import can
        // never overwrite bytes still in use by the previous selection.
        let target = dir.join(format!("{sha}.{ext}"));
        files::checked(
            &target,
            |w| w.write_all(bytes),
            |tmp| {
                if validator(tmp) {
                    Ok(())
                } else {
                    Err(TrackError::Unplayable)
                }
            },
        )?;
        let saved = if path.starts_with('/')
            && path.encode_utf16().count() <= 1024
            && !path.chars().any(char::is_control)
            && available(Path::new(path))
        {
            path.into()
        } else {
            relative
        };
        let label = [label(name), label(path)]
            .into_iter()
            .find(|s| !s.is_empty())
            .unwrap_or_else(|| "Custom".into());
        Ok(Self {
            path: saved,
            sha,
            label,
        })
    }
    pub fn install(self, p: &mut Prefs) {
        p.set(CUSTOM_TRACK, self.path);
        p.set(CUSTOM_SHA, self.sha);
        p.set(CUSTOM_LABEL, self.label);
        p.set(AMBIENT_MUSIC, true);
    }
}
pub fn resolve(p: &Prefs, private: &Path) -> Option<PathBuf> {
    let name = p.string(CUSTOM_TRACK).trim();
    if name.is_empty() {
        return None;
    }
    let path = Path::new(name);
    if path.is_absolute() && available(path) {
        return Some(path.into());
    }
    let sha = p.string(CUSTOM_SHA);
    if !valid_sha(sha) {
        return None;
    }
    let _guard = FILES.lock().unwrap_or_else(|x| x.into_inner());
    let dir = private.join("custom-audio");
    let mut legacy = None;
    for ext in TYPES {
        let old_name = format!("home-bgm.{ext}");
        if !path.is_absolute() && name != old_name {
            continue;
        }
        let file = dir.join(format!("{sha}.{ext}"));
        if available(&file) {
            return Some(file);
        }
        let old = dir.join(old_name);
        if available(&old) {
            legacy = Some(old);
        }
    }
    let file = legacy?;
    let hash = files::text(&dir.join("home-bgm.sha256"), 128)
        .ok()
        .filter(|s| s.trim().len() == 64)
        .or_else(|| {
            files::read(&file, LIMIT_BYTES)
                .ok()
                .map(|data| format!("{:x}", Sha256::digest(&data)))
        })?;
    (sha == hash.trim()).then_some(file)
}
fn valid_sha(sha: &str) -> bool {
    sha.len() == 64 && sha.bytes().all(|byte| byte.is_ascii_hexdigit())
}
pub fn clear(p: &mut Prefs) {
    for key in [CUSTOM_TRACK, CUSTOM_LABEL, CUSTOM_SHA] {
        p.remove(key);
    }
}
pub fn prune(p: &Prefs, private: &Path) {
    let dir = private.join("custom-audio");
    let _guard = FILES.lock().unwrap_or_else(|x| x.into_inner());
    let Ok(entries) = dir.read_dir() else { return };
    let keep = p.string(CUSTOM_SHA);
    for entry in entries.flatten() {
        let file = entry.path();
        let stem = files::stem(&file);
        if (stem == "home-bgm" || (valid_sha(stem) && stem != keep))
            && (TYPES.contains(&files::extension(&file)) || files::name(&file) == "home-bgm.sha256")
        {
            let _ = fs::remove_file(file);
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn failed_audio_import_preserves_the_previous_file_and_preference() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        let mut p = Prefs::default();
        let installed = Track::save(root, "a/Star     Moon\t .OGG", None, b"audio", |file| {
            fs::read(file).unwrap() == b"audio"
        })
        .unwrap();
        assert_eq!(installed.label, "Star Moon");
        installed.install(&mut p);
        assert!(matches!(
            Track::save(root, "bad.ogg", None, b"bad", |_| false),
            Err(TrackError::Unplayable)
        ));
        assert!(
            matches!(Track::save(root, "image.png", None, b"bad", |_| true), Err(TrackError::UnsupportedFormat(ext)) if ext == "png")
        );
        assert!(matches!(
            Track::save(root, "empty.ogg", None, b"", |_| true),
            Err(TrackError::Empty)
        ));
        assert!(matches!(
            Track::save(root, "big.ogg", None, &vec![0; LIMIT_BYTES + 1], |_| true),
            Err(TrackError::TooLarge {
                max_bytes: LIMIT_BYTES
            })
        ));
        assert!(matches!(
            Track::save(
                &resolve(&p, root).unwrap(),
                "file.ogg",
                None,
                b"abc",
                |_| true
            ),
            Err(TrackError::Io(_))
        ));
        assert_eq!(fs::read(resolve(&p, root).unwrap()).unwrap(), b"audio");
        p.set(CUSTOM_TRACK, "/sdcard/not-present.ogg");
        assert!(resolve(&p, root).is_some());
        p.set(CUSTOM_SHA, "0".repeat(64));
        assert!(resolve(&p, root).is_none());
        clear(&mut p);
        prune(&p, root);
        assert!(resolve(&p, root).is_none());
    }
    #[test]
    fn replacing_an_import_preserves_the_old_copy_until_preferences_are_saved() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        let mut prefs = Prefs::default();
        let old = root.join("custom-audio/home-bgm.ogg");
        files::replace(&old, b"previous").unwrap();
        prefs.set(CUSTOM_TRACK, "home-bgm.ogg");
        prefs.set(CUSTOM_SHA, format!("{:x}", Sha256::digest(b"previous")));
        let update = Track::save(root, "new.ogg", None, b"replacement", |_| true).unwrap();
        assert_eq!(resolve(&prefs, root).as_ref(), Some(&old));
        assert_eq!(fs::read(&old).unwrap(), b"previous");
        update.install(&mut prefs);
        prune(&prefs, root);
        assert!(!old.exists());
        let selected = resolve(&prefs, root).unwrap();
        assert_eq!(fs::read(&selected).unwrap(), b"replacement");
        let _interrupted = Track::save(root, "different.ogg", None, b"later", |_| true).unwrap();
        assert_eq!(resolve(&prefs, root), Some(selected));
    }
    #[test]
    fn track_label_respects_utf16_and_discards_directories() {
        assert_eq!(label("C:\\test\\Tide  roll.mp3"), "Tide roll");
        assert_eq!(label(&"🌸".repeat(40)).encode_utf16().count(), 72);
        assert_eq!(extension("foo/.no"), None);
    }
}
