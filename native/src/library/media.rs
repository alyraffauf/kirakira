//! Indexed artwork lookup. Local ES-DE art takes precedence, then existing
//! Cocoon art, then private downloads. User overrides always retain a fallback.
use crate::{
    library::{
        catalog::valid_id,
        entry::{Entry, Fields, Picture, SCRAPED_FIELDS},
    },
    library::{files, prefs::Prefs},
};
use anyhow::{Context, Result, ensure};
use serde_json::{Map, Value, json};
use sha2::{Digest, Sha256};
use std::{
    collections::{HashMap, HashSet},
    fs,
    path::{Path, PathBuf},
};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Slot {
    Cover,
    Hero,
    Logo,
}
impl Slot {
    pub fn directory(self) -> &'static str {
        match self {
            Self::Cover => "covers",
            Self::Hero => "heroes",
            Self::Logo => "logos",
        }
    }
}

pub fn key_hash(key: &str) -> String {
    let digest = Sha256::digest(key.as_bytes());
    format!("{digest:x}")[..32].to_string()
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Custom {
    Wallpaper { upper: bool },
    Cover(String),
    Hero(String),
}
impl Custom {
    pub fn key(&self) -> String {
        match self {
            Self::Wallpaper { upper } => format!(
                "customArt.wallpaper.{}",
                if *upper { "upper" } else { "lower" }
            ),
            Self::Cover(id) => format!("customArt.cover/{id}"),
            Self::Hero(id) => format!("customArt.hero/{id}"),
        }
    }
    pub fn path(&self) -> String {
        match self {
            Self::Wallpaper { upper } => {
                format!("wallpapers/{}.jpg", if *upper { "upper" } else { "lower" })
            }
            Self::Cover(id) => format!("covers/{}.png", key_hash(id)),
            Self::Hero(id) => format!("heroes/{}.jpg", key_hash(id)),
        }
    }
    pub fn store(&self, private: &Path, bytes: &[u8]) -> Result<String> {
        ensure!(!bytes.is_empty(), "Empty image");
        let name = self.path();
        let (base, ext) = name
            .rsplit_once('.')
            .context("Missing custom art extension")?;
        let path = format!("{base}.{:x}.{ext}", Sha256::digest(bytes));
        files::replace(&private.join("custom-art").join(&path), bytes)?;
        Ok(path)
    }
    pub fn resolve(&self, prefs: &Prefs, private: &Path) -> Option<PathBuf> {
        let relative = prefs.string(&self.key()).trim();
        if !files::relative(relative) {
            return None;
        }
        let base = private.join("custom-art");
        let path = base.join(relative);
        if path.is_file()
            && path.metadata().ok()?.len() > 0
            && path
                .canonicalize()
                .ok()?
                .starts_with(base.canonicalize().ok()?)
        {
            Some(path)
        } else {
            None
        }
    }
    pub fn clear(&self, prefs: &mut Prefs) {
        prefs.remove(&self.key());
    }
    pub fn size(&self) -> (i32, i32) {
        match self {
            Self::Cover(_) => (640, 640),
            _ => (1920, 1080),
        }
    }
}

pub fn wallpapers(prefs: &Prefs, private: &Path) -> [Option<PathBuf>; 2] {
    std::array::from_fn(|i| Custom::Wallpaper { upper: i == 1 }.resolve(prefs, private))
}

pub fn game_art(key: &str, prefs: &Prefs, private: &Path) -> [Option<PathBuf>; 2] {
    [Custom::Cover(key.into()), Custom::Hero(key.into())].map(|art| art.resolve(prefs, private))
}
pub fn apply_custom(entry: &mut Entry, prefs: &Prefs, private: &Path) {
    if entry.folder() {
        return;
    }
    let [cover, hero] = game_art(&entry.key, prefs, private);
    entry.art.cover.override_with(cover);
    entry.art.hero.override_with(hero);
}
pub fn prune_custom(prefs: &Prefs, private: &Path) -> usize {
    let base = private.join("custom-art");
    if base.is_symlink() {
        return 0;
    }
    let keep: HashSet<_> = prefs
        .strings("customArt.")
        .map(str::trim)
        .filter(|v| files::relative(v))
        .map(|v| base.join(v))
        .collect();
    let mut removed = 0;
    for dir in ["wallpapers", "covers", "heroes"] {
        let dir = base.join(dir);
        if dir.is_symlink() {
            continue;
        }
        if let Ok(entries) = dir.read_dir() {
            for file in entries.flatten() {
                let p = file.path();
                if !keep.contains(&p) && p.is_file() && fs::remove_file(&p).is_ok() {
                    removed += 1;
                }
            }
        }
    }
    removed
}

pub fn relative_stem(filename: &str) -> &str {
    let base = filename.rfind('/').map_or(0, |i| i + 1);
    match filename.rfind('.') {
        Some(i) if i > base => &filename[..i],
        _ => filename,
    }
}
pub fn downloaded(
    private: &Path,
    system: &str,
    slot: Slot,
    relative: &str,
    extension: &str,
) -> Result<PathBuf> {
    ensure!(
        valid_id(system) && files::relative(relative),
        "Invalid media path"
    );
    ensure!(
        relative.matches('/').count() <= SCRAPED_MEDIA_DEPTH,
        "Media path too deep"
    );
    let ext = match extension
        .trim_start_matches('.')
        .to_ascii_lowercase()
        .as_str()
    {
        "png" => "png",
        "jpg" | "jpeg" => "jpg",
        "webp" => "webp",
        _ => anyhow::bail!("Unsupported image format"),
    };
    Ok(private
        .join("scraped_media")
        .join(system)
        .join(slot.directory())
        .join(format!("{}.{ext}", relative_stem(relative))))
}
fn record_dir(private: &Path, system: &str) -> PathBuf {
    private.join("scraped_meta/records").join(system)
}
fn metadata_file(private: &Path, system: &str, game: &str) -> PathBuf {
    record_dir(private, system).join(format!("{}.json", key_hash(game)))
}
// Per directory tree, including nested folders for multi-disc games.
pub(super) const MAX_SYSTEM_MEDIA_FILES: usize = 32_768;
const MAX_METADATA_RECORDS: usize = 32_768;
const SCRAPED_MEDIA_DEPTH: usize = 8;
const MAX_RECORD: usize = 4 * 1024 * 1024;
fn read_map(path: &Path, max: usize) -> Result<Map<String, Value>> {
    Ok(serde_json::from_slice(&files::read(path, max)?)?)
}
pub fn save_metadata(private: &Path, system: &str, relative: &str, fields: &Fields) -> Result<()> {
    ensure!(
        valid_id(system) && files::relative(relative),
        "Invalid metadata path"
    );
    let path = metadata_file(private, system, relative);
    let mut saved = json!({});
    if path.exists() {
        let mut map = read_map(&path, MAX_RECORD)?;
        ensure!(map.len() == 1, "Invalid metadata sidecar");
        saved = map
            .remove(relative)
            .filter(Value::is_object)
            .context("Invalid metadata sidecar")?;
    }
    for name in SCRAPED_FIELDS {
        if let Some(value) = fields.get(name).map(|s| s.trim()).filter(|s| !s.is_empty()) {
            saved[name] = value.into();
        }
    }
    if saved.as_object().is_none_or(Map::is_empty) {
        return Ok(());
    }
    let bytes = serde_json::to_vec(&json!({(relative):saved}))?;
    ensure!(bytes.len() <= MAX_RECORD, "Metadata sidecar too large");
    files::replace(&path, &bytes)?;
    Ok(())
}
fn metadata(private: &Path, system: &str, limit: usize) -> HashMap<String, Fields> {
    let mut out = HashMap::<String, Fields>::new();
    let mut load = |file: &Path, max: usize| {
        let Ok(map) = read_map(file, max) else { return };
        for (game, record) in map {
            for key in SCRAPED_FIELDS {
                if let Some(value) = record[key]
                    .as_str()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                {
                    out.entry(game.clone())
                        .or_default()
                        .insert(key.into(), value.into());
                }
            }
        }
    };
    load(
        &private.join("scraped_meta").join(format!("{system}.json")),
        32 * 1024 * 1024,
    );
    walk(
        &record_dir(private, system),
        WalkLimits {
            max_depth: 0,
            max_files: limit,
        },
        |p| files::extension(p) == "json",
        |_, p| load(&p, MAX_RECORD),
    );
    out
}
pub(super) fn images(root: &Path, depth: usize, limit: usize, visit: impl FnMut(&str, PathBuf)) {
    walk(
        root,
        WalkLimits {
            max_depth: depth,
            max_files: limit,
        },
        files::image,
        visit,
    );
}
struct WalkLimits {
    max_depth: usize,
    max_files: usize,
}

fn walk(
    root: &Path,
    WalkLimits {
        max_depth,
        max_files,
    }: WalkLimits,
    accept: fn(&Path) -> bool,
    mut visit: impl FnMut(&str, PathBuf),
) {
    let mut queue = vec![(root.to_path_buf(), 0usize)];
    let mut seen = 0;
    // Bound enumeration before sorting. A mixed screenshot directory can
    // contain saves and logs that shouldn't use up its image allowance.
    let mut remaining = max_files.saturating_mul(8);
    while let Some((dir, depth)) = queue.pop() {
        if remaining == 0 || seen == max_files {
            break;
        }
        let Ok(files) = fs::read_dir(&dir) else {
            continue;
        };
        let mut entries: Vec<_> = files
            .take(remaining)
            .inspect(|_| remaining -= 1)
            .flatten()
            .filter(|entry| !entry.file_name().to_string_lossy().starts_with('.'))
            .collect();
        entries.sort_unstable_by_key(|e| e.file_name());
        for entry in entries {
            if seen >= max_files {
                return;
            }
            let Ok(ft) = entry.file_type() else { continue };
            if ft.is_dir() {
                if depth < max_depth {
                    queue.push((entry.path(), depth + 1));
                }
            } else if ft.is_file() || ft.is_symlink() {
                let path = entry.path();
                if accept(&path)
                    && (ft.is_file() || path.is_file())
                    && let Some(key) = path.strip_prefix(root).ok().and_then(Path::to_str)
                {
                    seen += 1;
                    let key = relative_stem(key).to_owned();
                    visit(&key, path);
                }
            }
        }
    }
}
#[derive(Default)]
struct Index {
    exact: HashMap<String, PathBuf>,
    flat: HashMap<String, Option<PathBuf>>,
}
impl Index {
    fn add(&mut self, key: &str, path: PathBuf) {
        if self.exact.contains_key(key) {
            return;
        }
        if let Some((_, stem)) = key.rsplit_once('/') {
            self.flat
                .entry(stem.into())
                .and_modify(|item| *item = None)
                .or_insert_with(|| Some(path.clone()));
        }
        self.exact.insert(key.into(), path);
    }
    fn lookup(&self, key: &str) -> Option<PathBuf> {
        self.exact.get(key).cloned().or_else(|| {
            let (_, flat) = key.rsplit_once('/')?;
            self.exact
                .get(flat)
                .cloned()
                .or_else(|| self.flat.get(flat).cloned().flatten())
        })
    }
    fn images(&mut self, path: &Path, depth: usize) {
        images(path, depth, MAX_SYSTEM_MEDIA_FILES, |k, p| self.add(k, p));
    }
}
#[derive(Default)]
pub struct SystemMedia {
    covers: [Index; 3],
    heroes: [Index; 3],
    logos: [Index; 3],
    manuals: Index,
    videos: Index,
    meta: HashMap<String, Fields>,
}
impl SystemMedia {
    pub fn load(system: &str, volumes: &[PathBuf], private: &Path) -> Self {
        let mut result = Self::default();
        if !valid_id(system) {
            return result;
        }
        let mut pages = Vec::new();
        for (i, app) in ["ES-DE", "Cocoon"].into_iter().enumerate() {
            for volume in volumes {
                let base = volume.join(app).join("downloaded_media").join(system);
                if !base.is_dir() {
                    continue;
                }
                let covers: &[&str] = if i == 0 {
                    &["covers", "miximages", "3dboxes"]
                } else {
                    &["icon"]
                };
                for slot in covers {
                    result.covers[i].images(&base.join(slot), 4);
                }
                result.logos[i].images(&base.join(if i == 0 { "marquees" } else { "logo" }), 4);
                result.heroes[i].images(&base.join(if i == 0 { "fanart" } else { "hero" }), 4);
                walk(
                    &base.join("manuals"),
                    WalkLimits {
                        max_depth: 4,
                        max_files: MAX_SYSTEM_MEDIA_FILES,
                    },
                    |p| files::extension(p).eq_ignore_ascii_case("pdf") || files::image(p),
                    |k, p| {
                        if files::extension(&p).eq_ignore_ascii_case("pdf") {
                            result.manuals.add(k, p);
                        } else {
                            pages.push((k.to_owned(), p));
                        }
                    },
                );
                walk(
                    &base.join("videos"),
                    WalkLimits {
                        max_depth: 4,
                        max_files: MAX_SYSTEM_MEDIA_FILES,
                    },
                    |p| {
                        matches!(
                            files::extension(p).to_ascii_lowercase().as_str(),
                            "mp4" | "mkv" | "webm" | "m4v"
                        )
                    },
                    |k, p| result.videos.add(k, p),
                );
            }
        }
        for (k, p) in pages {
            result.manuals.add(&k, p);
        }
        let base = private.join("scraped_media").join(system);
        if base.is_dir() {
            result.covers[2].images(&base.join("covers"), SCRAPED_MEDIA_DEPTH);
            result.heroes[2].images(&base.join("heroes"), SCRAPED_MEDIA_DEPTH);
            result.logos[2].images(&base.join("logos"), SCRAPED_MEDIA_DEPTH);
        }
        result.meta = metadata(private, system, MAX_METADATA_RECORDS);
        result
    }
    pub fn apply(&mut self, item: &mut Entry) {
        if let Some(fields) = self.meta.remove(item.relative()) {
            item.merge(fields);
        }
        let k = relative_stem(item.relative()).to_owned();
        let art = &mut item.art;
        art.cover = Picture::file(self.covers.iter().find_map(|i| i.lookup(&k)));
        art.hero = Picture::file(self.heroes[..2].iter().find_map(|i| i.lookup(&k)));
        art.logo = self.logos.iter().find_map(|i| i.lookup(&k));
        art.manual = self.manuals.lookup(&k);
        art.video = self.videos.lookup(&k);
        item.use_screenshot();
        if !item.art.hero.exists() {
            item.art.hero.path = self.heroes[2].lookup(&k);
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::catalog::Platform;
    fn game() -> Entry {
        Entry::game(
            Platform::new("gb", "Game Boy", "gb", "gb").into(),
            "folder/G.gb".into(),
            "folder/G.gb",
            Fields::default(),
        )
    }
    fn put(base: &Path, path: &str) -> PathBuf {
        let target = base.join(path);
        files::replace(&target, b"art").unwrap();
        target
    }
    #[test]
    fn scraped_art_stops_at_the_depth_limit() {
        let root = tempfile::tempdir().unwrap();
        let dir = root.path().join("scraped_media/gb/covers/a/b/c/d/e/f/g/h");
        let path = |game| downloaded(root.path(), "gb", Slot::Cover, game, "jpg");
        assert_eq!(
            path("a/b/c/d/e/f/g/h/inside.gb").unwrap(),
            dir.join("inside.jpg")
        );
        assert!(path("a/b/c/d/e/f/g/h/i/outside.gb").is_err());
        put(&dir, "inside.jpg");
        put(&dir, "i/outside.jpg");
        let media = SystemMedia::load("gb", &[], root.path());
        assert!(media.covers[2].exact.contains_key("a/b/c/d/e/f/g/h/inside"));
        assert_eq!(media.covers[2].exact.len(), 1);
    }
    #[test]
    fn mixed_directories_spend_the_image_allowance_only_on_images() {
        let root = tempfile::tempdir().unwrap();
        for name in ["a.log", "b.sav", "c.txt", "d.png", "e.jpg", "f.jpg"] {
            put(root.path(), name);
        }
        let mut matches = Vec::new();
        images(root.path(), 3, 2, |name, _| matches.push(name.to_owned()));
        assert_eq!(matches, ["d", "e"]);
    }
    #[test]
    fn replacing_custom_art_retains_the_latest_original_including_none() {
        let private = Path::new("/private");
        let a = private.join("custom-art/a.png");
        let b = private.join("custom-art/b.png");
        let downloaded = private.join("scraped_media/gb/covers/G.png");
        for original in [None, Some(PathBuf::from("/covers/original.png"))] {
            let mut picture = Picture::file(original.clone());
            assert_eq!(picture.replace_custom(private, Some(a.clone())), None);
            assert_eq!(
                picture.replace_custom(private, Some(b.clone())),
                Some(a.clone())
            );
            assert_eq!(picture.fallback, original);
            assert_eq!(picture.replace_custom(private, None), Some(b.clone()));
            assert_eq!(picture, Picture::file(original));
            picture.replace_custom(private, Some(a.clone()));
            picture.fallback = Some(downloaded.clone());
            picture.replace_custom(private, None);
            assert_eq!(picture, Picture::file(Some(downloaded.clone())));
        }
    }
    #[test]
    fn fallback_priority_manual_and_video() {
        let root = tempfile::tempdir().unwrap();
        let r = root.path();
        let mut e = game();
        put(r, "Cocoon/downloaded_media/gb/icon/folder/G.webp");
        let es = put(r, "ES-DE/downloaded_media/gb/covers/G.jpg");
        put(r, "ES-DE/downloaded_media/gb/manuals/G.jpg");
        let pdf = put(r, "Cocoon/downloaded_media/gb/manuals/G.pdf");
        let video = put(r, "ES-DE/downloaded_media/gb/videos/folder/G.m4v");
        put(r, "scraped_media/gb/heroes/G.png");
        let shot = put(r, "ES-DE/downloaded_media/gb/screenshots/G.png");
        e.art.screenshots.push(shot.clone());
        SystemMedia::load("gb", &[r.to_owned()], r).apply(&mut e);
        assert_eq!(e.art.cover.path, Some(es.clone()));
        assert_eq!(e.art.hero.path, Some(shot));
        assert_eq!(e.art.manual, Some(pdf));
        assert_eq!(e.art.video, Some(video));
        let mut p = Prefs::default();
        let custom = Custom::Cover(e.key.clone());
        p.set(custom.key(), custom.path());
        let file = put(&r.join("custom-art"), &custom.path());
        apply_custom(&mut e, &p, r);
        assert_eq!(e.art.cover.path, Some(file));
        assert_eq!(e.art.cover.fallback, Some(es));
        p.set(custom.key(), "../../outside");
        assert!(custom.resolve(&p, r).is_none());
        assert_eq!(prune_custom(&p, r), 1);
    }
    #[test]
    fn metadata_limits_sidecars_without_counting_unrelated_files() {
        let root = tempfile::tempdir().unwrap();
        let dir = record_dir(root.path(), "gb");
        put(&dir, "0.log");
        for name in ["A", "B", "C"] {
            save_metadata(
                root.path(),
                "gb",
                name,
                &[("genre".into(), "RPG".into())].into(),
            )
            .unwrap();
        }
        assert_eq!(metadata(root.path(), "gb", 2).len(), 2);
    }
    #[test]
    fn partial_scrapes_preserve_legacy_metadata() {
        let root = tempfile::tempdir().unwrap();
        let r = root.path();
        files::replace(
            &r.join("scraped_meta/gb.json"),
            br#"{"folder/G.gb":{"desc":"Story"}}"#,
        )
        .unwrap();
        save_metadata(
            r,
            "gb",
            "folder/G.gb",
            &[
                ("genre".into(), "RPG".into()),
                ("name".into(), "forbidden".into()),
            ]
            .into(),
        )
        .unwrap();
        let mut g = game();
        SystemMedia::load("gb", &[], r).apply(&mut g);
        assert_eq!(g.field("genre"), "RPG");
        assert_eq!(g.field("desc"), "Story");
        assert_eq!(g.title, "G");
        assert!(downloaded(r, "gb", Slot::Logo, "../x", "webp").is_err());
        assert!(downloaded(r, "../gb", Slot::Cover, "ok", "png").is_err());
    }
}
