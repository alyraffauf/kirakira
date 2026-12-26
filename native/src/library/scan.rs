//! Library discovery runs off the UI thread. Each contributing volume can
//! supply a different default emulator. The first root wins duplicate keys.
use crate::{
    library::storage::{self, Storage},
    library::{
        catalog::{Catalog, Platform, valid_id},
        entry::{Component, Entry, Fields},
        media::{self, SystemMedia},
        screenshots,
    },
    library::{
        files::{self, extension, name},
        prefs::{Prefs, Snapshot},
        xml,
    },
};
use indexmap::IndexMap;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::{
    collections::{BTreeMap, HashMap, HashSet},
    fs::{File, Metadata},
    path::{Path, PathBuf},
    sync::Arc,
};

#[derive(Debug, Deserialize, Clone)]
pub struct Launchable {
    pub package: String,
    pub class: String,
    pub title: String,
}
impl Launchable {
    pub fn entry(self, prefs: &Prefs, private: &Path) -> Entry {
        let mut e = Entry::application(
            Component {
                package: self.package,
                class: self.class,
            },
            self.title,
        );
        e.restore(prefs);
        media::apply_custom(&mut e, prefs, private);
        e
    }
}
#[derive(Debug, Default)]
pub struct Scan {
    pub restored: Snapshot,
    pub roots: Vec<PathBuf>,
    pub catalog: Catalog,
    pub games: Vec<Entry>,
    pub apps: Vec<Entry>,
    pub systems: Vec<Arc<Platform>>,
    pub warnings: Vec<String>,
    pub fingerprint: String,
}
impl Scan {
    pub fn read_storage(storage: &Storage, prefs: &Prefs) -> Self {
        let roots = storage.roots(prefs);
        let volumes = storage.media_roots(&roots);
        let catalog = Catalog::load(&volumes, storage.frontend.as_deref());
        Self::read(roots, volumes, catalog, prefs, &storage.private)
    }
    pub fn set_apps(&mut self, apps: Vec<Launchable>, prefs: &Prefs, private: &Path) {
        self.apps = apps.into_iter().map(|a| a.entry(prefs, private)).collect();
        self.apps.sort_by_cached_key(|e| e.title.to_lowercase());
    }
    #[cfg(test)]
    pub fn run(storage: &Storage, prefs: &Prefs, apps: Vec<Launchable>) -> Self {
        let mut scan = Self::read_storage(storage, prefs);
        scan.set_apps(apps, prefs, &storage.private);
        scan
    }
    pub fn read(
        roots: Vec<PathBuf>,
        volumes: Vec<PathBuf>,
        catalog: Catalog,
        prefs: &Prefs,
        private: &Path,
    ) -> Self {
        let mut warnings = catalog.warnings.clone();
        let mut jobs = BTreeMap::<String, Vec<Job>>::new();
        for root in &roots {
            schedule(&files::normalize(root), &volumes, &catalog, &mut jobs);
        }
        // Installed titles belong to their ES-DE profile, independent of how
        // many ROM roots are mounted. Never add the profile to the ROM provider.
        for system in catalog.systems.values() {
            let dir = Path::new(&system.dir);
            if dir.is_absolute()
                && let Some(profile) = dir.parent()
            {
                let list = profile
                    .join("gamelists")
                    .join(&system.id)
                    .join("gamelist.xml");
                jobs.entry(system.id.clone()).or_default().push(Job {
                    system: system.clone(),
                    dir: dir.to_owned(),
                    list: list.is_file().then_some(list),
                });
            }
        }
        let mut games = Vec::new();
        let mut systems = Vec::new();
        let jobs: Vec<_> = jobs.into_values().collect();
        let parallel = std::thread::available_parallelism()
            .map_or(1, usize::from)
            .clamp(1, 4);
        let mut completed = std::thread::scope(|scope| {
            let mut workers = Vec::new();
            for lane in 0..parallel.min(jobs.len()) {
                let jobs = &jobs;
                let volumes = &volumes;
                workers.push(scope.spawn(move || {
                    jobs.iter()
                        .skip(lane)
                        .step_by(parallel)
                        .filter_map(|jobs| scan_system(jobs, volumes, private))
                        .collect::<Vec<_>>()
                }));
            }
            let mut results = Vec::new();
            for w in workers {
                match w.join() {
                    Ok(batch) => results.extend(batch),
                    Err(_) => warnings.push("A system could not be read".into()),
                }
            }
            results
        });
        completed.sort_by(|a, b| a.system.id.cmp(&b.system.id));
        for result in completed {
            for warning in result.warnings {
                if !warnings.contains(&warning) {
                    warnings.push(warning);
                }
            }
            if !result.games.is_empty() {
                systems.push(result.system);
                games.extend(result.games);
            }
        }
        let shots = prefs.string("screenshotDir").trim();
        if !shots.is_empty() {
            screenshots::user(
                Path::new(shots),
                catalog.systems.keys().chain(systems.iter().map(|s| &s.id)),
                &mut games,
            );
        }
        let has_custom = prefs.strings("customArt.cover/").next().is_some()
            || prefs.strings("customArt.hero/").next().is_some();
        for game in &mut games {
            game.restore(prefs);
            if has_custom {
                media::apply_custom(game, prefs, private);
            }
        }
        let fingerprint = fingerprint(&games);
        Self {
            roots,
            catalog,
            apps: Vec::new(),
            games,
            systems,
            warnings,
            fingerprint,
            restored: prefs.snapshot(),
        }
    }
}
pub fn fingerprint(games: &[Entry]) -> String {
    let mut stamps: Vec<_> = games
        .iter()
        .filter_map(|e| e.data().map(|g| (&e.key, g.size, g.modified)))
        .collect();
    // String comparison on the old launcher was lexicographic over UTF-16.
    stamps.sort_by(|a, b| {
        a.0.encode_utf16()
            .cmp(b.0.encode_utf16())
            .then(a.1.cmp(&b.1))
            .then(a.2.cmp(&b.2))
    });
    let mut hash = Sha256::new();
    hash.update((stamps.len() as u32).to_be_bytes());
    for (id, size, mtime) in stamps {
        hash.update((id.len() as u32).to_be_bytes());
        hash.update(id.as_bytes());
        hash.update(size.to_be_bytes());
        hash.update(mtime.to_be_bytes());
    }
    format!("{:x}", hash.finalize())
}

struct Job {
    system: Arc<Platform>,
    dir: PathBuf,
    list: Option<PathBuf>,
}
struct Scanned {
    system: Arc<Platform>,
    games: Vec<Entry>,
    warnings: Vec<String>,
}
fn schedule(
    root: &Path,
    volumes: &[PathBuf],
    catalog: &Catalog,
    work: &mut BTreeMap<String, Vec<Job>>,
) {
    let Ok(entries) = root.read_dir() else { return };
    let mut dirs: Vec<_> = entries
        .flatten()
        .map(|e| e.path())
        .filter(|p| valid_id(name(p)) && p.is_dir())
        .collect();
    dirs.sort();
    let local = storage::ancestors(root);
    let lookup = |id: &str| {
        let filename = format!("ES-DE/gamelists/{id}/gamelist.xml");
        local
            .iter()
            .copied()
            .chain(volumes.iter().map(PathBuf::as_path))
            .map(|p| p.join(&filename))
            .find(|p| p.is_file())
    };
    let list_for = |id: &str, path: &Path| {
        let inline = path.join("gamelist.xml");
        if inline.is_file() {
            Some(inline)
        } else {
            lookup(id)
        }
    };
    for dir in dirs {
        let id = name(&dir);
        let mut matched = false;
        for platform in catalog
            .systems
            .values()
            .filter(|p| p.top().eq_ignore_ascii_case(id))
        {
            if !files::same(&dir, &root.join(platform.top())) {
                continue;
            }
            matched = true;
            let directory = platform
                .dir
                .split_once('/')
                .map_or_else(|| dir.clone(), |(_, tail)| dir.join(tail));
            if !directory.is_dir() {
                continue;
            }
            work.entry(platform.id.clone()).or_default().push(Job {
                system: platform.clone(),
                list: list_for(&platform.id, &directory),
                dir: directory,
            });
        }
        if !matched
            && !catalog.systems.contains_key(id)
            && let Some(file) = list_for(id, &dir)
            && !catalog
                .systems
                .keys()
                .any(|other| lookup(other).is_some_and(|f| files::same(&f, &file)))
        {
            work.entry(id.into()).or_default().push(Job {
                system: Platform::new(id, id, id, "").into(),
                dir,
                list: Some(file),
            });
        }
    }
}

#[derive(Default)]
struct GameList {
    records: IndexMap<PathBuf, Fields>,
    preferred: Option<String>,
}
impl GameList {
    fn parse(&mut self, file: &Path, base: &Path) -> Result<(), xml::XmlError> {
        let mut has_root = false;
        let mut fields = Fields::new();
        let mut path = None;
        xml::visit(File::open(file)?, xml::GAME_LIST, |parents, e| {
            let v = e.text.trim();
            match parents {
                [] if matches!(e.name.as_str(), "gameList" | "alternativeEmulator") => {
                    has_root = true
                }
                [section] if section.name == "alternativeEmulator" && e.name == "label" => {
                    self.preferred = Some(v.into());
                }
                [section, game]
                    if section.name == "gameList" && game.name == "game" && !v.is_empty() =>
                {
                    match e.name.as_str() {
                        "path" if !v.contains('\0') => {
                            let p = files::normalize(&base.join(v.replace('\\', "/")));
                            if p.starts_with(base) {
                                path = Some(p);
                            }
                        }
                        "name" | "sortname" | "hidden" | "favorite" | "altemulator" | "genre"
                        | "players" | "rating" | "desc" | "developer" | "publisher"
                        | "releasedate" | "playcount" => {
                            fields.insert(e.name, v.into());
                        }
                        _ => {}
                    }
                }
                [section] if section.name == "gameList" && e.name == "game" => {
                    if let Some(p) = path.take() {
                        self.records.insert(p, std::mem::take(&mut fields));
                    }
                    fields.clear();
                }
                _ => {}
            }
        })?;
        if !has_root {
            return Err(xml::XmlError::Malformed);
        }
        Ok(())
    }
}
fn cue_track(line: &str) -> Option<&str> {
    if !line.get(..4)?.eq_ignore_ascii_case("file") || !line[4..].starts_with(char::is_whitespace) {
        return None;
    }
    let s = line[4..].trim();
    if let Some(q) = s.strip_prefix('"') {
        q.split_once('"').map(|(track, _)| track.trim())
    } else {
        s.split_whitespace().next()
    }
}
fn directory_game(path: &Path) -> bool {
    matches!(
        extension(path).to_ascii_lowercase().as_str(),
        "scummvm" | "ps3" | "dos" | "m3u" | "pc" | "daphne" | "singe" | "wine" | "xbox360" | "wiiu"
    ) || path.read_dir().is_ok_and(|mut d| d.next().is_some())
}
fn candidates(
    job: &Job,
    list: &mut GameList,
    warnings: &mut Vec<String>,
) -> IndexMap<PathBuf, Metadata> {
    let listed_only = !job.system.configured();
    let mut discovered = Vec::new();
    if !listed_only && let Ok(entries) = job.dir.read_dir() {
        discovered.extend(entries.flatten().map(|e| e.path()));
        discovered.sort();
    }
    discovered.extend(list.records.keys().cloned());
    let mut candidates = IndexMap::<PathBuf, Metadata>::new();
    let mut ids = HashMap::<_, PathBuf>::new();
    for file in discovered {
        if candidates.contains_key(&file) || (!listed_only && !job.system.playable(name(&file))) {
            continue;
        }
        let Ok(relative) = file.strip_prefix(&job.dir) else {
            continue;
        };
        if !relative.to_str().is_some_and(files::relative) {
            continue;
        }
        let Ok(info) = file.metadata() else { continue };
        if !(info.is_file() || info.is_dir() && (listed_only || directory_game(&file))) {
            continue;
        }
        let id = files::identity(&info);
        if let Some(existing) = ids.get(&id) {
            if !list.records.contains_key(existing)
                && let Some(record) = list.records.shift_remove(&file)
            {
                list.records.insert(existing.clone(), record);
            }
        } else {
            ids.insert(id, file.clone());
            candidates.insert(file, info);
        }
    }
    unreferenced(candidates, &job.dir, warnings)
}
/// Drops the files that a playlist or cue sheet under `root` stands in for.
pub(crate) fn unreferenced(
    mut candidates: IndexMap<PathBuf, Metadata>,
    root: &Path,
    warnings: &mut Vec<String>,
) -> IndexMap<PathBuf, Metadata> {
    let mut hidden = HashSet::new();
    for (owner, info) in &candidates {
        let cue = extension(owner).eq_ignore_ascii_case("cue");
        if (!cue && !extension(owner).eq_ignore_ascii_case("m3u"))
            || !info.is_file()
            || info.len() > 1_048_576
        {
            continue;
        }
        let Ok(bytes) = files::read(owner, 1_048_576) else {
            warnings.push(format!("Could not read {}", name(owner)));
            continue;
        };
        // Legacy comments can contain non-UTF-8 bytes even when all track paths are ASCII.
        let text = String::from_utf8_lossy(&bytes);
        for line in text.split(['\r', '\n']) {
            let line = line.trim_start_matches('\u{feff}').trim();
            let Some(target) = (if cue { cue_track(line) } else { Some(line) }) else {
                continue;
            };
            if target.is_empty() || (!cue && target.starts_with('#')) || target.contains('\0') {
                continue;
            }
            let path = files::normalize(&owner.with_file_name(target.replace('\\', "/")));
            if !path.starts_with(root) {
                continue;
            }
            if let Ok(other) = path.metadata()
                && files::identity(info) != files::identity(&other)
            {
                hidden.insert(files::identity(&other));
            }
        }
    }
    candidates.retain(|_, meta| !hidden.contains(&files::identity(meta)));
    candidates
}

fn scan_system(jobs: &[Job], volumes: &[PathBuf], private: &Path) -> Option<Scanned> {
    let mut system = jobs.first()?.system.clone();
    let mut games = Vec::new();
    let mut seen = HashSet::new();
    let mut warnings = Vec::new();
    for job in jobs {
        let mut list = GameList::default();
        if let Some(file) = &job.list
            && let Err(error) = list.parse(file, &job.dir)
        {
            warnings.push(error.warning(format_args!("the ES-DE game list for {}", system.title)));
            list = GameList::default();
        }
        for (file, info) in candidates(job, &mut list, &mut warnings) {
            let fields = list.records.shift_remove(&file).unwrap_or_default();
            if fields.get("hidden").is_some_and(|hidden| hidden == "true") {
                continue;
            }
            let Some(rel) = file.strip_prefix(&job.dir).ok().and_then(Path::to_str) else {
                continue;
            };
            if !seen.insert(rel.to_owned()) {
                continue;
            }
            let mut game = Entry::game(system.clone(), file.clone(), rel, fields);
            if let Some(data) = game.game_mut() {
                data.player = Some(list.preferred.clone().unwrap_or_default());
                data.size = info.len() as i64;
                data.modified = files::timestamp(&info);
            }
            games.push(game);
        }
    }
    if let Some(first) = games.first() {
        let preference = first
            .data()
            .and_then(|g| g.player.clone())
            .filter(|s| !s.trim().is_empty());
        if preference.is_some() {
            Arc::make_mut(&mut system).preferred = preference;
            for game in &mut games {
                if let Some(data) = game.game_mut() {
                    data.system = system.clone();
                }
            }
        }
        games.sort_by_cached_key(|e| (e.sort_name().to_lowercase(), e.title.to_lowercase()));
        screenshots::local(&system.id, volumes, &mut games);
        let mut media = SystemMedia::load(&system.id, volumes, private);
        for game in &mut games {
            media.apply(game);
        }
    }
    Some(Scanned {
        system,
        games,
        warnings,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    fn scan(root: &Path) -> Scan {
        Scan::read(
            vec![root.join("roms/../roms"), root.join("extra")],
            vec![root.into()],
            Catalog::default(),
            &Prefs::default(),
            &root.join("files"),
        )
    }
    fn put(root: &Path, file: &str, text: &str) {
        files::replace(&root.join(file), text.as_bytes()).unwrap();
    }
    #[test]
    fn installed_vita_shortcuts_follow_the_declaring_profile() {
        use crate::players::{Installed, intent::Extra};
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        let es = root.join("ES-DE");
        let dir = es.join("installed-vita");
        let sd = root.join("card");
        put(&sd, "ROMs/roms/psvita/Disc.zip", "archive");
        put(&sd, "ROMs/roms/psvita/Disc.dpt", "other launcher");
        put(&dir, "Disc.psvita", "PCSE00001\n");
        put(&dir, "Wrong.zip", "not a shortcut");
        put(&es, "downloaded_media/psvita/covers/Disc.jpg", "cover");
        put(
            &es,
            "custom_systems/es_systems.xml",
            &format!(
                r#"<systemList><system><name>psvita</name><path>{}</path>
            <extension>.psvita</extension><command label="Vita3K">%EMULATOR_VITA3K% %EXTRAARRAY_AppStartParameters%=-r,%INJECT%=%BASENAME%.psvita</command>
            </system></systemList>"#,
                dir.display()
            ),
        );
        put(
            &es,
            "custom_systems/es_find_rules.xml",
            r#"<ruleList><emulator name="VITA3K"><rule type="androidpackage"><entry>org.vita3k.emulator/.Emulator</entry></rule></emulator></ruleList>"#,
        );
        let mut storage = storage::fixture(root);
        storage.volumes.insert(
            0,
            storage::Volume {
                path: sd.clone(),
                id: "ABCD-1234".into(),
                removable: true,
            },
        );
        let prefs = Prefs::default();
        let scan = Scan::run(&storage, &prefs, vec![]);
        assert_eq!(scan.roots, [sd.join("ROMs/roms")]);
        assert_eq!(scan.games.len(), 1);
        let game = &scan.games[0];
        assert_eq!(game.key, "psvita/Disc.psvita");
        assert!(game.art.cover.exists());
        let player = Component::parse("org.vita3k.emulator/.Emulator").unwrap();
        let installed = Installed([player.clone()].into());
        let intent = installed
            .intent(&scan.catalog, &prefs, game, &storage, "test")
            .unwrap();
        assert_eq!(intent.component, Some(player));
        assert_eq!(
            intent.extras["AppStartParameters"],
            Extra::Strings(vec!["-r".into(), "PCSE00001".into()])
        );
        assert!(storage.game_file(&prefs, game.rom().unwrap()).is_none());
    }
    #[test]
    fn rejected_game_list_cannot_hide_an_earlier_game() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        put(root, "roms/gba/Example.gba", "");
        put(
            root,
            "roms/gba/gamelist.xml",
            "<gameList><game><path>./Example.gba</path><hidden>true</hidden></game><broken>",
        );
        let result = scan(root);
        assert_eq!(result.warnings.len(), 1);
        assert_eq!(result.games.len(), 1);
        assert_eq!(result.games[0].key, "gba/Example.gba");
    }
    #[test]
    fn list_in_sibling_root_can_follow_roms() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path();
        for r in [
            "roms/gba/A.gba",
            "roms/gba/B.gba",
            "roms/gba/.hidden/Foo.gba",
            "roms/gba/Region/C.gba",
            "roms/gba/Region/D.gba",
            "roms/gba/E.gba",
            "roms/Bad.gba",
        ] {
            put(p, r, "");
        }
        put(
            p,
            "ES-DE/gamelists/gba/gamelist.xml",
            r#"<?xml version="1.0"?>
        <gameList>
        <game><name>Zed</name><sortname>Aardvark</sortname><playcount>4</playcount><path>./A.gba</path><x><name>nested</name></x></game>
        <game><path>Region\C.gba</path><favorite>true</favorite></game>
        <game><path>../Bad.gba</path></game><game><path>.hidden/Foo.gba</path></game>
        <game><path>E.gba</path><hidden>true</hidden></game>
        </gameList><alternativeEmulator><label>mGBA</label><x><label>Bad</label></x></alternativeEmulator>"#,
        );
        let s = scan(p);
        assert!(s.warnings.is_empty(), "{:?}", s.warnings);
        assert_eq!(
            s.games.iter().map(|g| &*g.title).collect::<Vec<_>>(),
            ["Zed", "B", "C"]
        );
        assert!(s.games[2].favorite);
        assert_eq!(s.games[0].field("playcount"), "4");
        assert!(
            s.games
                .iter()
                .all(|g| g.data().unwrap().player.as_deref() == Some("mGBA"))
        );
    }
    #[test]
    fn playlists_cues_and_aliases_collapse_only_their_tracks() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path();
        let psx = p.join("roms/psx");
        put(&psx, "Saga.m3u", "\u{feff}  #EXTM3U\r\nSaga\\Disc1.cue\r\n");
        put(&psx, "Saga/Disc1.cue", "FILE Disc1.bin BINARY\n");
        put(&psx, "Saga/Disc1.bin", "");
        put(
            &psx,
            "Single.cue",
            "\u{feff} FILE \"Single Track.bin\" BINARY\n",
        );
        put(&psx, "Single Track.bin", "");
        put(&psx, "Self.m3u", "Self.m3u");
        put(
            &psx,
            "gamelist.xml",
            r#"<gameList><game><path>./Saga/Disc1.bin</path></game><game><path>./Saga/Disc1.cue</path></game></gameList>"#,
        );
        let mut catalog = Catalog::default();
        catalog.layer(r#"<systemList><system><name>psx</name><fullname>PS</fullname><path>%ROMPATH%/psx</path><extension>.m3u .cue .bin</extension><command label="DuckStation">%EMULATOR_PLAYER%</command></system></systemList>"#.as_bytes(),Some(&p.join("ES-DE"))).unwrap();
        let s = Scan::read(
            vec![p.join("roms")],
            vec![p.into()],
            catalog,
            &Prefs::default(),
            p,
        );
        assert_eq!(
            s.games.iter().map(|e| e.key.as_str()).collect::<Vec<_>>(),
            ["psx/Saga.m3u", "psx/Self.m3u", "psx/Single.cue"]
        );
    }
    #[test]
    fn configured_compound_zip_does_not_enable_unrelated_archives() {
        let temp = tempfile::tempdir().unwrap();
        let root = temp.path();
        put(root, "roms/gba/Game.gba.ZIP", "");
        put(root, "roms/gba/Patch.zip", "");
        put(
            root,
            "ES-DE/custom_systems/es_systems.xml",
            "<systemList><system><name>gba</name><extension>.gba.zip</extension>\
             <command>%EMULATOR_MGBA%</command></system></systemList>",
        );
        let scan = Scan::run(&storage::fixture(root), &Prefs::default(), vec![]);
        assert!(scan.warnings.is_empty());
        assert_eq!(scan.games.len(), 1);
        assert_eq!(scan.games[0].key, "gba/Game.gba.ZIP");
    }

    #[test]
    fn installing_a_scan_keeps_edits_already_flushed_by_home() {
        use crate::library::browser::Browser;
        let dir = tempfile::tempdir().unwrap();
        put(dir.path(), "roms/gba/Game.gba", "");
        let mut prefs = Prefs::default();
        let mut home = Browser::new(&mut prefs);
        let scan = Scan::run(&storage::fixture(dir.path()), &prefs.clone(), vec![]);
        let mut game = scan.games[0].clone();
        game.set_favorite(&mut prefs, true);
        prefs.flush(|_| Ok::<_, ()>(())).unwrap();
        home.install(scan, &mut prefs, false);
        assert!(home.entry(&game.key).unwrap().favorite);
    }
    #[test]
    fn legacy_playlist_comments_do_not_expose_individual_tracks() {
        let temp = tempfile::tempdir().unwrap();
        let root = temp.path();
        files::replace(
            &root.join("roms/psx/Game.cue"),
            b"TITLE \"Pok\xe9mon\"\nFILE \"Game.bin\" BINARY\n",
        )
        .unwrap();
        put(root, "roms/psx/Game.bin", "");
        files::replace(&root.join("roms/psx/Set.m3u"), b"# Pok\xe9mon\nGame.cue\n").unwrap();
        let scan = scan(root);
        assert!(scan.warnings.is_empty(), "{:?}", scan.warnings);
        assert_eq!(
            scan.games
                .iter()
                .map(|e| e.key.as_str())
                .collect::<Vec<_>>(),
            ["psx/Set.m3u"]
        );
    }

    #[test]
    fn cue_file_names_can_begin_with_a_hash() {
        let temp = tempfile::tempdir().unwrap();
        let root = temp.path();
        put(root, "roms/psx/Disc.cue", r##"FILE "#1.bin" BINARY"##);
        put(root, "roms/psx/#1.bin", "");
        let scan = scan(root);
        assert_eq!(scan.games.len(), 1);
        assert_eq!(scan.games[0].key, "psx/Disc.cue");
    }

    #[test]
    fn playlist_accepts_carriage_return_line_endings() {
        let temp = tempfile::tempdir().unwrap();
        let root = temp.path();
        put(root, "roms/psx/Set.m3u", "#EXTM3U\rDisc.bin\r");
        put(root, "roms/psx/Disc.bin", "");
        let scan = scan(root);
        assert_eq!(scan.games.len(), 1);
        assert_eq!(scan.games[0].key, "psx/Set.m3u");
    }

    #[test]
    fn volumes_keep_separate_defaults_and_stable_keys() {
        let dir = tempfile::tempdir().unwrap();
        let p = dir.path();
        for r in [
            "roms/gba/A.gba",
            "extra/gba/A.gba",
            "extra/gba/X.gba",
            "roms/n3ds/G.zip",
            "roms/n3ds/G.3ds",
            "roms/obscure/Unknown.rom",
            "roms/obscure/Listed.rom",
        ] {
            put(p, r, "");
        }
        put(
            p,
            "roms/obscure/gamelist.xml",
            "<gameList><game><path>./Listed.rom</path></game></gameList>",
        );
        put(
            p,
            "roms/gba/gamelist.xml",
            "<alternativeEmulator><label>A</label></alternativeEmulator>",
        );
        let s = scan(p);
        assert_eq!(s.games.len(), 4);
        assert_eq!(s.games[0].rom(), Some(p.join("roms/gba/A.gba").as_path()));
        assert_eq!(s.games[0].data().unwrap().player.as_deref(), Some("A"));
        assert_eq!(s.games[1].data().unwrap().player.as_deref(), Some(""));
        assert_eq!(s.games[3].key, "obscure/Listed.rom");
        let mut reversed = s.games.clone();
        reversed.reverse();
        assert_eq!(fingerprint(&reversed), s.fingerprint);
        reversed[0].game_mut().unwrap().size += 1;
        assert_ne!(fingerprint(&reversed), s.fingerprint);
    }
}
