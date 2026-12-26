//! Match numbered and timestamped screen captures without borrowing another
//! ROM's image when base names or regions collide.
use crate::{
    library::files,
    library::{entry::Entry, media},
};
use regex::Regex;
use std::{
    collections::{HashMap, HashSet},
    path::{Path, PathBuf},
    sync::LazyLock,
};
use unicode_normalization::UnicodeNormalization;

pub fn key(s: &str) -> String {
    if s.is_ascii() && !s.contains('\\') {
        return s.to_ascii_lowercase();
    }
    s.replace('\\', "/")
        .nfc()
        .collect::<String>()
        .to_lowercase()
}
pub fn variant(stem: &str) -> Option<(&str, u64)> {
    static VARIANT: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"^(.+?)[-_]([0-9]{6,8}[-_][0-9]{6}|[0-9]{4}(?:[-_][0-9]{2}){5}|[0-9]{1,5})$")
            .unwrap()
    });
    let caps = VARIANT.captures(stem)?;
    let n = caps.get(2)?.as_str().replace(['-', '_'], "").parse().ok()?;
    Some((caps.get(1)?.as_str(), n))
}
pub fn caption(path: &Path) -> String {
    let dirs: Vec<_> = path.ancestors().skip(1).take(6).map(files::name).collect();
    let has = |needle: &str| dirs.iter().any(|d| d.eq_ignore_ascii_case(needle));
    let number = variant(files::stem(path)).map(|(_, n)| n);
    let suffix = number
        .filter(|n| (1..=999).contains(n))
        .map(|n| format!(" {n}"))
        .unwrap_or_default();
    if has("titlescreens") || has("screenshot_title") {
        format!("Title screen{suffix}")
    } else if has("screenshot_gameplay")
        || (has("screenshots")
            && (has("downloaded_media")
                || (!has("pictures") && dirs.first() == Some(&"screenshots")))
            && number.is_none_or(|n| n < 100_000))
    {
        format!("Gameplay{suffix}")
    } else {
        files::name(path).to_owned()
    }
}

#[derive(Default)]
struct Names {
    stems: HashMap<String, usize>,
    rels: HashMap<String, usize>,
    parents: HashMap<String, usize>,
}
impl Names {
    fn register(&mut self, rel: &str) {
        let (dir, name) = rel.rsplit_once('/').unwrap_or(("", rel));
        *self.stems.entry(name.into()).or_default() += 1;
        *self.rels.entry(rel.into()).or_default() += 1;
        if !dir.is_empty() {
            *self
                .parents
                .entry(dir.rsplit('/').next().unwrap().to_owned())
                .or_default() += 1;
        }
    }
    fn contains(&self, s: &str) -> bool {
        self.stems.contains_key(s) || self.rels.contains_key(s)
    }
}

struct Query<'a> {
    system: &'a Names,
    global: Option<&'a Names>,
    sys: &'a str,
    rel: &'a str,
    folder: &'a str,
    stem: &'a str,
}
struct Shot {
    identity: (u64, u64),
    path: PathBuf,
    source: usize,
    name: String,
    stem: String,
    base: Option<String>,
    dir: String,
    scoped: Option<String>,
    rank: Option<u64>,
}
#[derive(Default)]
struct Index {
    shots: Vec<Shot>,
    keys: HashMap<String, Vec<usize>>,
    by_dir: HashMap<String, Vec<usize>>,
    nested: HashMap<String, Option<String>>,
}
impl Index {
    fn add(
        &mut self,
        rel: &str,
        path: PathBuf,
        source: usize,
        scope: Option<&str>,
        identity: (u64, u64),
    ) {
        let (dir, name) = rel.rsplit_once('/').unwrap_or(("", rel));
        let v = variant(name);
        let i = self.shots.len();
        for s in std::iter::once(name).chain(v.map(|(s, _)| s)) {
            self.keys.entry(s.into()).or_default().push(i);
            if !dir.is_empty() {
                self.nested
                    .entry(s.into())
                    .and_modify(|old| {
                        if old.as_deref() != Some(dir) {
                            *old = None;
                        }
                    })
                    .or_insert_with(|| Some(dir.into()));
            }
        }
        if !dir.is_empty() {
            self.by_dir
                .entry(dir.rsplit('/').next().unwrap().to_owned())
                .or_default()
                .push(i);
        }
        self.shots.push(Shot {
            identity,
            name: key(files::name(&path)),
            stem: name.into(),
            source,
            dir: dir.into(),
            base: v.map(|(s, _)| s.into()),
            rank: v.map(|(_, n)| n),
            scoped: scope.map(str::to_string),
            path,
        });
    }
    fn scan(&mut self, rel: &str, p: PathBuf, source: usize, scope: Option<&str>) {
        if let Ok(info) = p.metadata() {
            self.add(rel, p, source, scope, files::identity(&info));
        }
    }
    fn consider(
        &self,
        q: &Query,
        by_folder: Option<&str>,
        i: usize,
    ) -> Option<(usize, bool, bool, u64, usize)> {
        let Query {
            system,
            global,
            sys,
            rel,
            folder,
            stem,
        } = *q;
        let shot = &self.shots[i];
        if shot.scoped.as_deref().is_some_and(|s| s != sys) {
            return None;
        }
        let names = if shot.scoped.is_some() {
            system
        } else {
            global.unwrap_or(system)
        };
        let unique = names.stems.get(stem) == Some(&1);
        let is_variant = shot.stem != stem || by_folder.is_some();
        if let Some(dir) = by_folder {
            if dir == stem {
                if !unique {
                    return None;
                }
            } else if dir == sys || names.parents.get(dir) != Some(&1) || names.contains(dir) {
                return None;
            }
        } else if shot.dir == folder && (!folder.is_empty() || (global.is_none() && !is_variant)) {
            if shot.scoped.is_none() && global.is_some() && names.rels.get(rel) != Some(&1) {
                return None;
            }
        } else if !unique
            || (global.is_none() && folder.is_empty() && !shot.dir.is_empty())
            || (!shot.dir.is_empty() && self.nested.get(stem).is_some_and(Option::is_none))
        {
            return None;
        }
        if is_variant {
            for k in std::iter::once(&shot.stem).chain(shot.base.as_ref()) {
                if k != stem && k != rel && Some(k.as_str()) != by_folder && names.contains(k) {
                    return None;
                }
            }
            if !shot.dir.is_empty()
                && shot.stem != stem
                && names.contains(&format!("{}/{}", shot.dir, shot.stem))
            {
                return None;
            }
        }
        let rank = shot
            .rank
            .unwrap_or(if by_folder.is_some() { u64::MAX } else { 0 });
        Some((shot.source, shot.scoped.is_none(), is_variant, rank, i))
    }
    fn collect(&self, entry: &Entry, system: &Names, global: Option<&Names>) -> Vec<&Shot> {
        let rel = key(media::relative_stem(entry.relative()));
        let (folder, stem) = rel.rsplit_once('/').unwrap_or(("", &rel));
        let parent = folder.rsplit('/').next().unwrap_or_default();
        let sys = key(entry.system_id());
        let mut candidates = Vec::new();
        let q = Query {
            system,
            global,
            sys: &sys,
            rel: &rel,
            folder,
            stem,
        };
        if let Some(shots) = self.keys.get(stem) {
            for &i in shots {
                candidates.extend(self.consider(&q, None, i));
            }
        }
        if global.is_some() {
            for dir in [stem, parent] {
                if let Some(shots) = self.by_dir.get(dir) {
                    for &i in shots {
                        candidates.extend(self.consider(&q, Some(dir), i));
                    }
                }
            }
        }
        candidates.sort_by(|a, b| {
            a.0.cmp(&b.0)
                .then(a.1.cmp(&b.1))
                .then(a.2.cmp(&b.2))
                .then(a.3.cmp(&b.3))
                .then(self.shots[a.4].name.cmp(&self.shots[b.4].name))
        });
        candidates
            .into_iter()
            .map(|(_, _, _, _, i)| &self.shots[i])
            .collect()
    }
    fn apply(&self, entry: &mut Entry, system: &Names, global: Option<&Names>) {
        let shots = self.collect(entry, system, global);
        if shots.is_empty() {
            return;
        }
        let mut ids: HashSet<_> = entry
            .art
            .screenshots
            .iter()
            .filter_map(|p| p.metadata().ok().map(|m| files::identity(&m)))
            .collect();
        for shot in shots {
            if ids.insert(shot.identity) {
                entry.art.screenshots.push(shot.path.clone());
            }
        }
    }
}
pub fn local(system: &str, volumes: &[PathBuf], games: &mut [Entry]) {
    local_with_limit(system, volumes, games, media::MAX_SYSTEM_MEDIA_FILES);
}
fn local_with_limit(system: &str, volumes: &[PathBuf], games: &mut [Entry], limit: usize) {
    let mut names = Names::default();
    for g in games.iter() {
        names.register(&key(media::relative_stem(g.relative())));
    }
    let mut index = Index::default();
    for (order, (app, folder)) in [
        ("ES-DE", "screenshots"),
        ("Cocoon", "screenshot_gameplay"),
        ("ES-DE", "titlescreens"),
        ("Cocoon", "screenshot_title"),
    ]
    .into_iter()
    .enumerate()
    {
        for (i, volume) in volumes.iter().enumerate() {
            let dir = volume
                .join(app)
                .join("downloaded_media")
                .join(system)
                .join(folder);
            media::images(&dir, 4, limit, |rel, p| {
                let rel = key(rel);
                let stem = rel.rsplit('/').next().unwrap_or_default();
                // Local shots only match by stem. Skip metadata for unrelated files.
                if names.stems.contains_key(stem)
                    || variant(stem).is_some_and(|(base, _)| names.stems.contains_key(base))
                {
                    index.scan(&rel, p, order * volumes.len() + i, None);
                }
            });
        }
    }
    if index.shots.is_empty() {
        return;
    }
    for g in games {
        index.apply(g, &names, None);
    }
}

pub fn user<'a>(path: &Path, systems: impl Iterator<Item = &'a String>, games: &mut [Entry]) {
    if !path.is_dir() {
        return;
    }
    let known: HashSet<_> = systems.map(|id| key(id)).collect();
    let mut index = Index::default();
    media::images(path, 3, 4096, |rel, p| {
        let rel = key(rel);
        if let Some((sys, tail)) = rel.split_once('/')
            && known.contains(sys)
        {
            index.scan(tail, p, 0, Some(sys));
        } else {
            index.scan(&rel, p, 0, None);
        }
    });
    if index.shots.is_empty() {
        return;
    }
    let mut global = Names::default();
    let mut scoped = HashMap::<String, Names>::new();
    for g in games.iter() {
        let rel = key(media::relative_stem(g.relative()));
        global.register(&rel);
        scoped
            .entry(g.system_id().to_owned())
            .or_default()
            .register(&rel);
    }
    for g in games {
        index.apply(g, &scoped[g.system_id()], Some(&global));
        g.use_screenshot();
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::{catalog::Platform, entry::Fields};
    fn rom(id: &str, rel: &str) -> Entry {
        Entry::game(
            Platform::new(id, id, id, "gba").into(),
            rel.into(),
            rel,
            Fields::new(),
        )
    }
    #[test]
    fn local_screenshots_stop_at_the_file_limit() {
        let root = tempfile::tempdir().unwrap();
        let dir = root.path().join("ES-DE/downloaded_media/gba/screenshots");
        for name in ["Act.png", "Act-1.png", "Act-2.png"] {
            files::replace(&dir.join(name), b"shot").unwrap();
        }
        let mut games = [rom("gba", "Act.gba")];
        local_with_limit("gba", &[root.path().into()], &mut games, 2);
        assert_eq!(games[0].art.screenshots.len(), 2);
    }
    #[test]
    fn sibling_names_win_against_variants() {
        let dir = Path::new("shots");
        let mut index = Index::default();
        for (i, n) in [
            "Act-1", "Act-1-2", "Act", "Act-12", "Act-3", "usa/Twin", "jpn/Twin", "Twin",
        ]
        .into_iter()
        .enumerate()
        {
            index.add(
                &key(n),
                dir.join(format!("{n}.png")),
                0,
                None,
                (1, i as u64),
            );
        }
        let mut games = [
            "Act.gba",
            "Act-1.gba",
            "usa/Twin.gba",
            "jpn/Twin.gba",
            "eur/Twin.gba",
        ]
        .map(|r| rom("gba", r));
        let mut registered = Names::default();
        for g in &games {
            registered.register(&key(media::relative_stem(g.relative())));
        }
        for g in &mut games {
            g.art.screenshots = index
                .collect(g, &registered, None)
                .into_iter()
                .map(|shot| shot.path.clone())
                .collect();
        }
        let names = |g: &Entry| {
            g.art
                .screenshots
                .iter()
                .map(|s| files::stem(s).to_string())
                .collect::<Vec<_>>()
        };
        assert_eq!(names(&games[0]), ["Act", "Act-3", "Act-12"]);
        assert_eq!(names(&games[1]), ["Act-1", "Act-1-2"]);
        assert_eq!(games[2].art.screenshots, [dir.join("usa/Twin.png")]);
        assert!(games[4].art.screenshots.is_empty());
    }
    #[test]
    fn local_root_match_beats_an_ambiguous_stem_but_global_images_stay_ambiguous() {
        let root = tempfile::tempdir().unwrap();
        let dir = root.path().join("ES-DE/downloaded_media/gba/screenshots");
        let shot = dir.join("Twin.png");
        files::replace(&shot, b"shot").unwrap();
        let mut games = [rom("gba", "Twin.gba"), rom("gba", "usa/Twin.gba")];
        user(&dir, ["gba".into()].iter(), &mut games);
        assert!(games.iter().all(|g| g.art.screenshots.is_empty()));
        local("gba", &[root.path().into()], &mut games);
        assert_eq!(games[0].art.screenshots, [shot]);
        assert!(games[1].art.screenshots.is_empty());
    }
    #[test]
    fn scoped_images_do_not_cross_systems() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path();
        for n in [
            "gba/Mario",
            "gba/Mario/level",
            "Mario",
            "snes/Mario",
            "Saga/Boss",
            "usa/Mario",
            "Glyphs/stage",
        ] {
            files::replace(&p.join(format!("{n}.jpg")), b"shot").unwrap();
        }
        let mut games = [
            rom("gba", "Mario.gba"),
            rom("snes", "Mario.sfc"),
            rom("gba", "Saga/Disc1.gba"),
            rom("gba", "usa/Hero.gba"),
            rom("gba", "Glyphs/Disc1.gba"),
            rom("snes", "Glyphs.sfc"),
        ];
        user(p, ["gba".into(), "snes".into()].iter(), &mut games);
        assert_eq!(
            games[0].art.screenshots,
            [p.join("gba/Mario.jpg"), p.join("gba/Mario/level.jpg")]
        );
        assert_eq!(games[1].art.screenshots, [p.join("snes/Mario.jpg")]);
        assert_eq!(games[2].art.screenshots, [p.join("Saga/Boss.jpg")]);
        assert!(games[3].art.screenshots.is_empty() && games[4].art.screenshots.is_empty());
        assert_eq!(games[5].art.screenshots, [p.join("Glyphs/stage.jpg")]);
        assert_eq!(
            variant("game_2025-04-12_19-01-22"),
            Some(("game", 20250412190122))
        );
    }
}
