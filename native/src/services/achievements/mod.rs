pub mod cache;
pub mod cartridge;
pub mod progress;

use crate::library::prefs::Prefs;
use crate::{
    library::files,
    library::{browser::Browser, catalog::Platform},
    services::{
        account::Retro,
        net::{Cancel, Client, Error, Result},
    },
};
use indexmap::IndexMap;
use progress::Score;
use std::{
    collections::{HashMap, HashSet},
    path::{Path, PathBuf},
    sync::Arc,
};

#[derive(Default, Clone)]
pub struct Book {
    pub sets: Prefs,
    pub earned: Prefs,
}
impl Book {
    pub fn id(&self, key: &str) -> Option<i32> {
        let id = i32::try_from(self.sets.number(key)).ok()?;
        (id > 0).then_some(id)
    }
    pub fn score(&self, key: &str) -> Option<Score> {
        Some(Score::saved(self.id(key)?, &self.sets, &self.earned))
    }
    /// The companion displays one game and never owns the account totals.
    pub fn for_game(&self, key: &str) -> Self {
        let mut book = Self::default();
        if let Some(id) = self.id(key) {
            book.sets.set(key, id);
            Score::saved(id, &self.sets, &self.earned).update(id, &mut book.sets, &mut book.earned);
        }
        book
    }
    pub fn plan(&self, manual: bool, now: i64, fingerprint: &str) -> SyncScope {
        let prior = self.earned.number("time");
        let time = |p: &Prefs, k: &str| if p.has(k) { p.number(k) } else { prior };
        let progress = time(&self.earned, "progressTime");
        let matched = time(&self.sets, "matchTime");
        if manual || progress <= 0 || !(0..300_000).contains(&now.saturating_sub(progress)) {
            SyncScope::Full {
                force_rehash: manual,
            }
        } else if self.sets.string("fingerprint") != fingerprint || matched <= 0 || now < matched {
            SyncScope::LibraryOnly
        } else {
            SyncScope::None
        }
    }
    pub fn count(&self) -> Option<i64> {
        self.earned
            .has("total")
            .then(|| self.earned.number("total"))
    }
    pub fn recent(&self) -> Vec<String> {
        ["recent/0", "recent/1"]
            .into_iter()
            .map(|k| self.earned.string(k))
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .collect()
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SyncScope {
    None,
    LibraryOnly,
    Full { force_rehash: bool },
}

struct Rom {
    system: Arc<Platform>,
    key: String,
    file: PathBuf,
}
pub struct Library {
    fingerprint: String,
    groups: IndexMap<i32, Vec<Rom>>,
}
impl Library {
    pub fn snapshot(b: &Browser) -> Self {
        let mut groups = IndexMap::new();
        for entry in b.games() {
            let Some(g) = entry.data() else {
                continue;
            };
            let key = &entry.key;
            let id = cartridge::console(&g.system);
            if id == 0 {
                continue;
            }
            groups.entry(id).or_insert_with(Vec::new).push(Rom {
                system: g.system.clone(),
                key: key.clone(),
                file: g.rom.clone(),
            });
        }
        Self {
            fingerprint: b.fingerprint().to_owned(),
            groups,
        }
    }
}
fn hash(
    game: &Rom,
    cache: &mut Prefs,
    active: &mut HashSet<String>,
    force_rehash: bool,
) -> Option<String> {
    let meta = game.file.metadata().ok()?;
    let stamp = cartridge::stamp(
        &game.system,
        &game.key,
        meta.len() as i64,
        files::timestamp(&meta),
    );
    active.insert(stamp.clone());
    let prior = cache.string(&stamp);
    if !force_rehash && prior.len() == 32 {
        return Some(prior.to_ascii_lowercase());
    }
    if let Ok(hash) = cartridge::compute(&game.system, &game.file) {
        cache.set(stamp, hash.as_str());
        Some(hash)
    } else {
        cache.remove(&stamp);
        None
    }
}
pub fn clear(p: &mut Prefs) {
    retain(p, |_| false);
}
fn retain(p: &mut Prefs, mut keep: impl FnMut(&str) -> bool) {
    let remove: Vec<_> = p.keys().filter(|k| !keep(k)).cloned().collect();
    for key in remove {
        p.remove(&key);
    }
}
pub struct Sync {
    pub book: Book,
    pub hashes: Prefs,
    pub library: Library,
    pub scope: SyncScope,
    pub cancel: Cancel,
}
impl Sync {
    pub fn run(
        &mut self,
        client: &mut impl Client,
        account: &Retro,
        dir: &Path,
        now: i64,
    ) -> Result<String> {
        self.cancel.check()?;
        let force_rehash = match self.scope {
            SyncScope::None => return Ok(String::new()),
            SyncScope::LibraryOnly => false,
            SyncScope::Full { force_rehash } => {
                let progress = progress::completion(|offset| {
                    self.cancel.check()?;
                    account.fetch(
                        client,
                        "GetUserCompletionProgress",
                        &format!("c=500&o={offset}"),
                    )
                })?;
                progress.apply(&mut self.book.earned, now);
                force_rehash
            }
        };
        let mut active = HashSet::new();
        let mut matches = HashMap::new();
        let mut totals = HashMap::new();
        for (&id, games) in &self.library.groups {
            let mut local: HashMap<String, Vec<&str>> = HashMap::new();
            for game in games {
                self.cancel.check()?;
                if let Some(h) = hash(game, &mut self.hashes, &mut active, force_rehash) {
                    local.entry(h).or_default().push(&game.key);
                }
            }
            if local.is_empty() {
                continue;
            }
            self.cancel.check()?;
            let catalog = cache::catalog(dir, id, now, || {
                account.bytes(client, "GetGameList", &format!("i={id}&f=1&h=1"))
            })?;
            for (hash, keys) in local {
                if let Some(&(game, total)) = catalog.get(&hash) {
                    for key in keys {
                        matches.insert(key, game);
                    }
                    totals.insert(format!("total/{game}"), total);
                }
            }
        }
        self.cancel.check()?;
        // Publish and prune matched IDs together. A partially downloaded
        // catalog cannot clear the user's previous library.
        retain(&mut self.hashes, |k| active.contains(k));
        retain(&mut self.book.sets, |k| {
            matches.contains_key(k)
                || totals.contains_key(k)
                || matches!(k, "fingerprint" | "matchTime")
        });
        for (&key, &id) in &matches {
            self.book.sets.set(key, id);
        }
        for (key, total) in totals {
            self.book.sets.set(key, total);
        }
        self.book
            .sets
            .set("fingerprint", self.library.fingerprint.as_str());
        self.book.sets.set("matchTime", now);
        if matches!(self.scope, SyncScope::Full { .. }) {
            self.book.earned.set("time", now);
        }
        Ok(format!(
            "RetroAchievements  ·  {} matched  ·  {} played",
            matches.len(),
            self.book.earned.number("played")
        ))
    }
}

pub fn failure(e: Error) -> &'static str {
    match e {
        Error::Credentials => "RetroAchievements sign-in expired. Please sign in again.",
        Error::Denied => {
            "RetroAchievements declined the request. Check the username and Web API key."
        }
        Error::Limited(_) => "RetroAchievements rate limit reached. Try again later.",
        Error::Cancelled => "Sync cancelled.",
        _ => "Could not sync RetroAchievements. Check your connection and try again.",
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::services::net::Request;
    #[test]
    fn a_companion_update_keeps_other_games_in_the_account_total() {
        let mut owner = Book::default();
        for (i, key) in [(1, "one"), (2, "two")] {
            owner.sets.set(key, i);
            Score {
                earned: 3,
                total: 9,
                ..Default::default()
            }
            .update(i, &mut owner.sets, &mut owner.earned);
        }
        let mut lower = owner.for_game("one");
        assert!(lower.score("two").is_none());
        assert_eq!(owner.score("one"), lower.score("one"));
        let score = Score {
            earned: 4,
            total: 9,
            ..Default::default()
        };
        score.update(1, &mut lower.sets, &mut lower.earned);
        assert_eq!(owner.count(), Some(6));
        score.update(1, &mut owner.sets, &mut owner.earned);
        assert_eq!(owner.count(), Some(7));
        assert_eq!(owner.score("one"), lower.score("one"));
    }

    #[test]
    fn automatic_sync_only_rechecks_when_stale_or_changed() {
        let mut b = Book::default();
        b.sets.set("fingerprint", "a");
        b.earned.set("time", 1000);
        assert_eq!(b.plan(false, 1050, "a"), SyncScope::None);
        assert_eq!(b.plan(false, 1050, "b"), SyncScope::LibraryOnly);
        assert_eq!(
            b.plan(true, 1050, "a"),
            SyncScope::Full { force_rehash: true }
        );
        for now in [301000, 5] {
            assert_eq!(
                b.plan(false, now, "a"),
                SyncScope::Full {
                    force_rehash: false
                }
            );
        }
    }
    #[test]
    fn fresh_sync_skips_uncached_rom_network_and_preference_writes() {
        struct NoNetwork;
        impl Client for NoNetwork {
            fn get(&mut self, _: Request) -> Result<Vec<u8>> {
                panic!("unexpected request");
            }
        }
        let (mut job, account, dir) = sync_fixture(SyncScope::None);
        job.run(&mut NoNetwork, &account, dir.path(), 1000).unwrap();
        assert!(job.hashes.changes().is_empty());
        assert!(job.book.sets.changes().is_empty());
        assert!(job.book.earned.changes().is_empty());
    }

    #[test]
    fn library_only_does_not_postpone_progress_for_legacy_books() {
        let (mut job, account, dir) = sync_fixture(SyncScope::LibraryOnly);
        job.book.earned.set("time", 1000);
        job.run(&mut Mock(false), &account, dir.path(), 2000)
            .unwrap();
        assert_eq!(job.book.id("x"), Some(23));
        assert_eq!(job.book.plan(false, 2000, "test"), SyncScope::None);
        assert_eq!(
            job.book.plan(false, 301000, "test"),
            SyncScope::Full {
                force_rehash: false
            }
        );
    }

    struct Mock(bool);
    impl Client for Mock {
        fn get(&mut self, request: Request) -> Result<Vec<u8>> {
            if request.url.contains("GetGameList") {
                assert!(!request.url.contains("&u="));
                if self.0 {
                    return Err(Error::Offline);
                }
                Ok(br#"[{"ID":23,"NumAchievements":33,"Hashes":["900150983CD24FB0D6963F7D28E17F72"]}]"#.to_vec())
            } else {
                assert!(request.url.contains("&u="));
                Ok(br#"{"Total":1,"Results":[{"GameID":23,"NumAwarded":5}]}"#.to_vec())
            }
        }
    }
    fn sync_fixture(scope: SyncScope) -> (Sync, Retro, tempfile::TempDir) {
        let dir = tempfile::tempdir().unwrap();
        let file = dir.path().join("hello.gb");
        std::fs::write(&file, b"abc").unwrap();
        let system = Arc::new(Platform::new("gb", "Test", "gb", "gb"));
        let games = ["x", "y"]
            .into_iter()
            .map(|k| Rom {
                system: system.clone(),
                key: k.into(),
                file: file.clone(),
            })
            .collect();
        let job = Sync {
            book: Book::default(),
            hashes: Prefs::default(),
            library: Library {
                groups: IndexMap::from([(4, games)]),
                fingerprint: "test".into(),
            },
            scope,
            cancel: Cancel::default(),
        };
        let account = Retro {
            user: "user".into(),
            key: "test".into(),
        };
        (job, account, dir)
    }
    #[test]
    fn matching_duplicates_cache_invalidation_and_partial_network_errors() {
        let (mut job, account, dir) = sync_fixture(SyncScope::Full { force_rehash: true });
        job.book.sets.set("gone", 42);
        job.book.sets.set("total/42", 12);
        job.hashes.set("old", true);
        assert!(
            job.run(&mut Mock(true), &account, dir.path(), 1000)
                .is_err()
        );
        assert_eq!(job.book.id("gone"), Some(42));
        let result = job
            .run(&mut Mock(false), &account, dir.path(), 1000)
            .unwrap();
        assert!(result.contains("2 matched"));
        assert_eq!(job.book.score("x").unwrap().label(), "5 / 33 earned");
        assert_eq!(job.book.id("y"), Some(23));
        assert_eq!(job.book.id("gone"), None);
        assert!(!job.hashes.has("old") && !job.book.sets.has("total/42"));
        job.cancel.cancel();
        assert_eq!(
            job.run(&mut Mock(false), &account, dir.path(), 2000),
            Err(Error::Cancelled)
        );
    }
}
